/** EP-1b: labels for the sign-in history and the audit trail's before/after values. */

export type SignInEvent =
  | 'SIGN_IN_SUCCEEDED'
  | 'SIGN_IN_FAILED'
  | 'MFA_FAILED'
  | 'ACCOUNT_LOCKED'
  | 'SIGN_IN_BLOCKED'
  | 'ACTIVATION_ISSUED'
  | 'ACTIVATION_SUCCEEDED'
  | 'ACTIVATION_FAILED'
  | 'ACTIVATION_BLOCKED'
  | 'POS_PIN_FAILED'
  | 'POS_PIN_LOCKED';

export const SIGN_IN_EVENTS: { value: SignInEvent; label: string; tone: 'green' | 'amber' | 'red' }[] = [
  { value: 'SIGN_IN_SUCCEEDED', label: 'Signed in', tone: 'green' },
  { value: 'SIGN_IN_FAILED', label: 'Sign-in failed', tone: 'amber' },
  { value: 'MFA_FAILED', label: 'Wrong two-step code', tone: 'amber' },
  { value: 'ACCOUNT_LOCKED', label: 'Account locked', tone: 'red' },
  { value: 'SIGN_IN_BLOCKED', label: 'Refused while locked', tone: 'red' },
  { value: 'ACTIVATION_ISSUED', label: 'Activation link issued', tone: 'green' },
  { value: 'ACTIVATION_SUCCEEDED', label: 'Account activated', tone: 'green' },
  { value: 'ACTIVATION_FAILED', label: 'Activation link refused', tone: 'amber' },
  { value: 'ACTIVATION_BLOCKED', label: 'Activation refused (too many attempts)', tone: 'red' },
  { value: 'POS_PIN_FAILED', label: 'Supervisor PIN refused', tone: 'amber' },
  { value: 'POS_PIN_LOCKED', label: 'Supervisor PIN locked', tone: 'red' },
];

export function signInEvent(code: unknown) {
  return (
    SIGN_IN_EVENTS.find((e) => e.value === code) ?? {
      value: String(code ?? ''),
      label: String(code ?? '')
        .replaceAll('_', ' ')
        .toLowerCase(),
      tone: 'gray' as const,
    }
  );
}

/** `{"before": {...}, "after": {...}}` of a sensitive change, as recorded by the API (either side may be null). */
export type AuditChanges = {
  before?: Record<string, unknown> | null;
  after?: Record<string, unknown> | null;
};

const FIELD_LABELS: Record<string, string> = {
  credit_limit: 'Credit limit',
  payment_days: 'Payment terms (days)',
  billing_address: 'Billing address',
  shipping_address: 'Shipping address',
  tax_id: 'Tax ID',
  approval_required: 'Approval required',
  amount_threshold: 'Amount threshold',
  approver_roles: 'Approver roles',
  reopen_reason: 'Reopen reason',
  mfa_enabled: 'Two-step sign-in',
};

export function fieldLabel(field: string) {
  if (FIELD_LABELS[field]) return FIELD_LABELS[field];
  const words = field.replaceAll('_', ' ');
  return words.charAt(0).toUpperCase() + words.slice(1);
}

function shown(value: unknown): string {
  if (value === null || value === undefined || value === '') return '—';
  if (typeof value === 'boolean') return value ? 'Yes' : 'No';
  if (Array.isArray(value)) return value.length ? value.map(shown).join(', ') : '—';
  if (typeof value === 'object') return JSON.stringify(value);
  return String(value);
}

/** One `Field: before → after` line per changed field (a created record shows only its values). */
export function changeLines(changes: unknown): string[] {
  if (!changes || typeof changes !== 'object') return [];
  const { before, after } = changes as AuditChanges;
  const fields = [...new Set([...Object.keys(before ?? {}), ...Object.keys(after ?? {})])];
  return fields.map((field) => {
    const to = shown(after?.[field]);
    if (!before) return `${fieldLabel(field)}: ${to}`;
    if (!after) return `${fieldLabel(field)}: ${shown(before[field])} (removed)`;
    return `${fieldLabel(field)}: ${shown(before[field])} → ${to}`;
  });
}

/** The first eight characters of a request id, enough to find it in the server log. */
export const shortRequestId = (id: unknown) => (id ? String(id).slice(0, 8) : '');
