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
 * MB-0i step-up (401 STEP_UP_REQUIRED → password and code → the same request once more) and keeps the idle clock.
 *
 * Contracts marked "MB-0h (V113)" or "MB-0i (V114)" follow docs/api/API.md on the `mb0h-v113` and `mb0i-v114`
 * branches. Where those branches had not committed a contract yet, the shape is the console's assumption and is
 * listed in the MB-0h/0i web report so the lead can reconcile it.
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

/** A list endpoint answering either a plain array or the `{rows, nextCursor}` envelope. */
export async function operatorList<T>(url: string): Promise<T[]> {
  const result = await operatorRequest<T[] | { rows: T[] }>(url);
  return Array.isArray(result) ? result : (result?.rows ?? []);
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
  /** MB-0h (V113): the client's effective modules (core included or not). */
  modules?: string[];
  /** MB-0i (V114): the latest sign-in of any of the client's users. */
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

/** MB-0h (V113): `GET /operator/workspaces/{id}/modules`. */
export type WorkspaceModules = {
  modules: string[];
  planCode?: string;
  planModules?: string[];
  /** Optimistic-concurrency revision: sent back on save; a changed revision answers 409. */
  revision: number;
  updatedAt?: string | null;
  updatedBy?: string | null;
};

/** MB-0h (V113): `GET /operator/module-templates`, ready-made module sets (for example "POS + Accounts + Inventory"). */
export type ModuleTemplate = { code: string; name: string; description?: string | null; modules: string[] };

/** MB-0i (V114): one row of `GET /operator/workspaces/{id}/admins`. */
export type ClientAdmin = {
  id: string;
  name: string;
  email: string;
  active: boolean;
  locked?: boolean;
  mfaEnabled?: boolean;
  mustChangePassword?: boolean;
  /** The account has not been activated yet (its activation link is unused). */
  activationPending?: boolean;
  firstAdmin?: boolean;
  lastLoginAt?: string | null;
  lastLoginIp?: string | null;
  createdAt?: string | null;
};

export type AdminActionCode =
  'disable' | 'enable' | 'force-password-reset' | 'reset-mfa' | 'unlock' | 'resend-activation';

/** MB-0i (V114): `GET /operator/session`, also used by "Stay signed in". */
export type OperatorSessionInfo = {
  idleTimeoutSeconds?: number;
  absoluteExpiresAt?: string | null;
  previousSignIn?: { at: string; ip?: string | null } | null;
};

/** MB-0i (V114): `GET /operator/audit/verify`. */
export type AuditVerification = {
  valid: boolean;
  checked?: number;
  verifiedAt?: string;
  /** The first event whose hash does not match the chain. */
  brokenAt?: { id?: string; seq?: number; createdAt?: string } | null;
  message?: string | null;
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
  saveModules: (id: string, body: { modules: string[]; revision: number; reason: string }, key: string) =>
    operatorRequest<WorkspaceModules>(`${workspacePath(id)}/modules`, body, key),
  templates: () => operatorList<ModuleTemplate>('/operator/module-templates'),
  admins: (id: string) => operatorList<ClientAdmin>(`${workspacePath(id)}/admins`),
  addAdmin: (id: string, body: { name: string; email: string; reason: string }, key: string) =>
    operatorRequest<AdminActivation & { id?: string }>(`${workspacePath(id)}/admins`, body, key),
  adminAction: (workspace: string, admin: string, action: AdminActionCode, reason: string, key: string) =>
    operatorRequest<Partial<AdminActivation> | undefined>(
      `${adminPath(workspace, admin)}/${action}`,
      { reason },
      key,
    ),
  stepUp: (password: string, code: string) =>
    request<void>('/operator/step-up', { password, code }, undefined, { refreshSessionOnError: false }),
  session: () => operatorRequest<OperatorSessionInfo>('/operator/session'),
  verifyAudit: () => operatorRequest<AuditVerification>('/operator/audit/verify'),
};

/** 409 from a module save: someone else changed the client's modules since they were loaded. */
export function isStaleRevision(error: unknown) {
  const e = error as RequestError | undefined;
  return e?.status === 409;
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

/**
 * `POST /operator/workspaces`. `modules` (MB-0h, V113) overrides the plan's module set for this client; left out, the
 * client gets the plan's modules.
 */
export function provisionWorkspace(values: ProvisionValues, key: string, modules?: string[]) {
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
      ...(modules ? { modules } : {}),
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
