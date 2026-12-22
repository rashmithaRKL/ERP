import { selectField } from '../../components';
import type { Field } from '../../components';
import { request } from '../../lib/api';
import type { RequestError, Row } from '../../lib/api';
import { today } from '../../lib/format';
import type { Activation } from '../activation/activation';
import { touchOperatorSession } from './session';
import { withStepUp } from './stepUp';

/*
 * The operator console's API layer: every `/api/operator` call goes through `operatorRequest`, which handles the
 * MB-0i step-up (401 STEP_UP_REQUIRED → password and code → the same request once more, same idempotency key) and
 * keeps the idle clock. Types follow docs/api/API.md "MB-0h client modules (V113 contract)" and "MB-0i super-admin and
 * client admins (V114 contract)".
 */

export function operatorRequest<T>(url: string, body?: unknown, key?: string): Promise<T> {
  return withStepUp(async () => {
    try {
      const result = body === undefined ? await request<T>(url) : await request<T>(url, body, key);
      touchOperatorSession();
      return result;
    } catch (error) {
      if ((error as RequestError).status !== 401) touchOperatorSession();
      throw error;
    }
  });
}

export type Plan = {
  code: string;
  name: string;
  modules: string[];
  seatLimit: number | null;
  trialDays: number | null;
  active: boolean;
  system: boolean;
};

export type WorkspaceDetail = {
  id: string;
  name: string;
  currency: string;
  taxRegime: string;
  status: 'ACTIVE' | 'SUSPENDED';
  createdAt: string;
  planCode: string;
  planName: string;
  seatsUsed: number;
  seatLimit: number | null;
  trialEndsOn: string | null;
  firstAdmin: { name: string; email: string; canResendPassword: boolean } | null;
  history: Row[];
  /** Not in the V113/V114 contracts: shown when a later API sends them. */
  modules?: string[];
  lastActivityAt?: string | null;
};

/**
 * V97 (MB-0g): access for the first administrator is a single-use activation link, never a password. `activation` is
 * null on an idempotent replay: the link was shown once and only its hash is stored, so a new link must be issued.
 */
export type AdminActivation = { adminEmail: string; activation: Activation | null };

/** `POST /api/operator/workspaces`. */
export type ProvisionedWorkspace = AdminActivation & {
  id: string;
  name: string;
  planCode: string;
  trialEndsOn: string | null;
  adminId: string;
};

export type StarterPackage = { code: string; name: string };

/** MB-0h (V113): the module state answered by `GET/POST /operator/workspaces/{id}/modules[/…]`. */
export type WorkspaceModules = {
  workspaceId: string;
  workspaceName?: string;
  status?: string;
  /** Starts at 0 and goes up by one with every change; sent back as `expectedRevision`. */
  revision: number;
  /** `PLAN`: the client follows its package's modules; `CUSTOM`: a set chosen by the operator. */
  source: 'PLAN' | 'CUSTOM';
  templateCode: string | null;
  plan: { code: string; name: string };
  /** Optional codes in catalog order; `CORE` is implied and never listed. */
  planModules: string[];
  modules: string[];
  updatedAt: string | null;
  updatedBy: string | null;
  /** On commands: false when the request set exactly the current set (no new revision). */
  changed?: boolean;
};

/** MB-0i (V114): one row of `GET /operator/workspaces/{id}/admins`. */
export type ClientAdmin = {
  id: string;
  name: string;
  email: string;
  /** `PENDING_ACTIVATION`: must still set a password with an activation link. */
  status: 'ACTIVE' | 'PENDING_ACTIVATION' | 'DISABLED';
  firstAdmin: boolean;
  mfaEnabled: boolean;
  locked: boolean;
  lockedUntil: string | null;
  lastSignInAt: string | null;
  createdAt: string;
  activationExpiresAt: string | null;
};

export type ClientAdmins = {
  workspaceId: string;
  workspaceName: string;
  workspaceStatus: string;
  seatLimit: number | null;
  seatsUsed: number;
  rows: ClientAdmin[];
};

export type AdminActionCode =
  'disable' | 'enable' | 'reset-password' | 'reset-mfa' | 'unlock' | 'activation-link';

/** MB-0i (V114): `POST /operator/step-up`. */
export type StepUpResult = {
  stepUpUntil: string;
  method: 'TOTP' | 'RECOVERY_CODE';
  recoveryCodesLeft: number;
};

/** MB-0i (V114): `GET /operator/audit/verify`. */
export type AuditVerification = {
  intact: boolean;
  rows: number;
  head: { chainNo: number; hash: string } | null;
  firstBroken: { chainNo: number; id: string; reason: 'HASH_MISMATCH' | 'LINK_MISMATCH' | 'GAP' } | null;
  checkedAt: string;
};

export const operatorKey = ['platform-operator'] as const;
export const workspacePath = (id: string) => `/operator/workspaces/${encodeURIComponent(id)}`;
export const adminPath = (workspace: string, admin: string) =>
  `${workspacePath(workspace)}/admins/${encodeURIComponent(admin)}`;

export const operatorApi = {
  plans: () => operatorRequest<Plan[]>('/operator/plans'),
  packages: () => operatorRequest<StarterPackage[]>('/operator/industry-packages'),
  workspace: (id: string) => operatorRequest<WorkspaceDetail>(workspacePath(id)),
  modules: (id: string) => operatorRequest<WorkspaceModules>(`${workspacePath(id)}/modules`),
  saveModules: (
    id: string,
    body: { modules: string[]; expectedRevision: number; reason: string },
    key: string,
  ) => operatorRequest<WorkspaceModules>(`${workspacePath(id)}/modules`, body, key),
  applyTemplate: (
    id: string,
    body: { planCode: string; expectedRevision: number; reason: string },
    key: string,
  ) => operatorRequest<WorkspaceModules>(`${workspacePath(id)}/modules/apply-template`, body, key),
  usePlan: (id: string, body: { expectedRevision: number; reason: string }, key: string) =>
    operatorRequest<WorkspaceModules>(`${workspacePath(id)}/modules/use-plan`, body, key),
  admins: (id: string) => operatorRequest<ClientAdmins>(`${workspacePath(id)}/admins`),
  addAdmin: (id: string, body: { name: string; email: string; reason: string }, key: string) =>
    operatorRequest<{
      id: string;
      name: string;
      email: string;
      status: string;
      activation: Activation | null;
    }>(`${workspacePath(id)}/admins`, body, key),
  adminAction: (workspace: string, admin: string, action: AdminActionCode, reason: string, key: string) =>
    operatorRequest<{ id: string; activation?: Activation | null } | undefined>(
      `${adminPath(workspace, admin)}/${action}`,
      { reason },
      key,
    ),
  /** Not retried through `withStepUp`: a wrong password or code is a 409 shown in the dialog. */
  stepUp: (password: string, code: string) =>
    request<StepUpResult>('/operator/step-up', { password, code }, undefined, {
      refreshSessionOnError: false,
    }),
  /** "Stay signed in": any answered request renews the 15-minute idle period. */
  keepAlive: async () => {
    await request('/auth/me');
    touchOperatorSession();
  },
  verifyAudit: () => operatorRequest<AuditVerification>('/operator/audit/verify'),
};

/** 409 `STALE_REVISION` from a module command: the set changed since the operator loaded it. */
export function isStaleRevision(error: unknown) {
  const e = error as RequestError | undefined;
  return e?.status === 409 && e.code === 'STALE_REVISION';
}

export const reasonField: Field = {
  name: 'reason',
  label: 'Reason',
  type: 'textarea',
  hint: 'Enter 5–400 characters.',
};

const trialEnd: Field = {
  name: 'trialEndsOn',
  label: 'Trial end',
  type: 'date',
  optional: true,
  hint: 'The first read-only date. Leave blank to use the plan’s default trial length.',
};
const planField = (plans: Plan[]) =>
  selectField(
    'planCode',
    'Package',
    plans.filter((plan) => plan.active).map((plan) => ({ value: plan.code, label: plan.name })),
  );

export type ProvisionValues = {
  name: string;
  location: string;
  currency: string;
  taxRegime: string;
  planCode: string;
  industryPackage: string;
  trialEndsOn: string;
  adminName: string;
  adminEmail: string;
};

/** `POST /operator/workspaces`: the client starts with its package's sections (`source: PLAN`). */
export function provisionWorkspace(values: ProvisionValues, key: string) {
  return operatorRequest<ProvisionedWorkspace>(
    '/operator/workspaces',
    {
      ...values,
      name: values.name.trim(),
      adminName: values.adminName.trim(),
      adminEmail: values.adminEmail.trim(),
      currency: values.currency.trim().toUpperCase(),
      taxRegime: values.taxRegime.trim().toUpperCase(),
      trialEndsOn: values.trialEndsOn || undefined,
      location: values.location.trim() || undefined,
      industryPackage: values.industryPackage || undefined,
    },
    key,
  );
}

export function provisionForm(
  plans: Plan[],
  packages: StarterPackage[],
  issued: (access: AdminActivation) => void,
) {
  const fields: Field[] = [
    { name: 'name', label: 'Organization name' },
    { name: 'location', label: 'Site location', optional: true },
    { name: 'currency', label: 'Currency code', defaultValue: 'LKR', hint: 'Enter an ISO currency code.' },
    { name: 'taxRegime', label: 'Tax regime code', defaultValue: 'LK' },
    planField(plans),
    {
      name: 'industryPackage',
      label: 'Industry starter package',
      optional: true,
      options: packages.map((item) => ({ value: item.code, label: item.name })),
      hint: 'Prefills selected industry records and workflows. Leave empty to start with the standard workspace.',
    },
    trialEnd,
    { name: 'adminName', label: 'First administrator’s name' },
    { name: 'adminEmail', label: 'First administrator’s email', type: 'email' },
  ];
  return {
    title: 'Provision workspace',
    submit: 'Create workspace',
    fields,
    run: async (values: Record<string, string>, key: string) => {
      issued(await provisionWorkspace(values as ProvisionValues, key));
    },
  };
}

export function planChangeForm(workspace: WorkspaceDetail, plans: Plan[]) {
  return {
    title: 'Change package',
    description: workspace.name,
    fields: [
      planField(plans),
      { name: 'effectiveFrom', label: 'Effective from', type: 'date', defaultValue: today(), min: today() },
      trialEnd,
      reasonField,
    ],
    submit: 'Change package',
    run: (values: Record<string, string>, key: string) =>
      operatorRequest(
        `${workspacePath(workspace.id)}/change-plan`,
        { ...values, trialEndsOn: values.trialEndsOn || undefined, reason: values.reason.trim() },
        key,
      ),
  };
}

export function statusForm(workspace: WorkspaceDetail) {
  const suspended = workspace.status === 'SUSPENDED';
  const verb = suspended ? 'Reactivate workspace' : 'Suspend workspace';
  return {
    title: verb,
    description: suspended
      ? `${workspace.name} users can sign in again after reactivation.`
      : `${workspace.name} users will be signed out and unable to sign in until reactivation.`,
    fields: [reasonField],
    submit: verb,
    run: (values: Record<string, string>, key: string) =>
      operatorRequest(
        `${workspacePath(workspace.id)}/${suspended ? 'reactivate' : 'suspend'}`,
        { reason: values.reason.trim() },
        key,
      ),
  };
}

/** `POST …/activation-link`: a new link for the first administrator; any earlier link stops working. */
export function activationLinkForm(workspace: WorkspaceDetail, issued: (access: AdminActivation) => void) {
  return {
    title: 'Issue new activation link',
    description: `Create a new activation link for ${workspace.firstAdmin?.email}. Any link issued earlier stops working immediately.`,
    fields: [reasonField],
    submit: 'Issue new link',
    run: async (values: Record<string, string>, key: string) => {
      const access = await operatorRequest<AdminActivation>(
        `${workspacePath(workspace.id)}/activation-link`,
        { reason: values.reason.trim() },
        key,
      );
      issued(access);
    },
  };
}
