import { selectField } from '../../components';
import type { Field } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { today } from '../../lib/format';
import type { Activation } from '../activation/activation';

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

export const operatorKey = ['platform-operator'] as const;
export const workspacePath = (id: string) => `/operator/workspaces/${encodeURIComponent(id)}`;

const trialEnd: Field = {
  name: 'trialEndsOn',
  label: 'Trial end',
  type: 'date',
  optional: true,
  hint: 'The first read-only date. Leave blank to use the plan’s default trial length.',
};
const reason: Field = { name: 'reason', label: 'Reason', type: 'textarea', hint: 'Enter 5–400 characters.' };
const planField = (plans: Plan[]) =>
  selectField(
    'planCode',
    'Plan',
    plans.filter((plan) => plan.active).map((plan) => ({ value: plan.code, label: plan.name })),
  );

export type StarterPackage = { code: string; name: string };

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
      const workspace = await request<ProvisionedWorkspace>(
        '/operator/workspaces',
        {
          ...values,
          currency: values.currency.trim().toUpperCase(),
          taxRegime: values.taxRegime.trim().toUpperCase(),
          trialEndsOn: values.trialEndsOn || undefined,
          location: values.location.trim() || undefined,
          industryPackage: values.industryPackage || undefined,
        },
        key,
      );
      issued(workspace);
    },
  };
}

export function planChangeForm(workspace: WorkspaceDetail, plans: Plan[]) {
  return {
    title: 'Change plan',
    description: workspace.name,
    fields: [
      planField(plans),
      { name: 'effectiveFrom', label: 'Effective from', type: 'date', defaultValue: today(), min: today() },
      trialEnd,
      reason,
    ],
    submit: 'Change plan',
    run: (values: Record<string, string>, key: string) =>
      request(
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
    fields: [reason],
    submit: verb,
    run: (values: Record<string, string>, key: string) =>
      request(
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
    fields: [reason],
    submit: 'Issue new link',
    run: async (values: Record<string, string>, key: string) => {
      const access = await request<AdminActivation>(
        `${workspacePath(workspace.id)}/activation-link`,
        { reason: values.reason.trim() },
        key,
      );
      issued(access);
    },
  };
}
