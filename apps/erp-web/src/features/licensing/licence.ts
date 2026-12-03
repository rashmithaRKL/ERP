import type { LicenceSummary } from '../../lib/api';

export type LicenceState = LicenceSummary['state'];
export type Tone = 'green' | 'amber' | 'red' | 'blue' | 'gray';

/** A header banner: `manage` adds the "Manage licence" link (administrators). */
export type Banner = { tone: 'amber' | 'red' | 'blue'; title: string; message: string; manage: boolean };

/** Tooltip on write buttons while the workspace is read-only. */
export const READ_ONLY_HINT =
  'Read-only: the licence does not allow changes. Your data is safe and can still be viewed and exported.';

const LABELS: Record<LicenceState, string> = {
  VALID: 'Valid',
  GRACE: 'Grace period',
  EXPIRED: 'Expired',
  EVALUATION: 'Evaluation',
  MISSING: 'No licence',
  INVALID: 'Invalid licence',
  DEMO: 'Demonstration',
};

export const stateLabel = (state: string | undefined) =>
  (state && LABELS[state as LicenceState]) || 'Unknown';

export function stateTone(state: string | undefined): Tone {
  switch (state) {
    case 'VALID':
      return 'green';
    case 'GRACE':
      return 'amber';
    case 'EXPIRED':
    case 'MISSING':
    case 'INVALID':
      return 'red';
    case 'EVALUATION':
      return 'blue';
    default:
      return 'gray';
  }
}

/**
 * The header banner for `role`, or null. Everyone sees read-only mode and the grace period; administrators also see
 * the 30-day expiry warning, the evaluation period, a clock set back behind the trusted time and, with enforcement
 * off, a licence that would make a production workspace read-only.
 */
export function licenceBanner(l: LicenceSummary | undefined, role: string | undefined): Banner | null {
  if (!l) return null;
  const admin = role === 'ADMIN';
  if (l.readOnly) return { tone: 'red', title: 'Read-only workspace', message: l.message, manage: admin };
  if (l.state === 'GRACE')
    return {
      tone: 'amber',
      title: l.revoked ? 'Licence revoked: grace period' : 'Licence expired: grace period',
      message: l.message,
      manage: admin,
    };
  if (!admin) return null;
  if (l.clockWarning)
    return {
      tone: 'amber',
      title: 'Check the computer’s clock',
      message:
        'The system clock is behind the latest trusted time. Licence dates are evaluated with the trusted time; set the correct date and time on the server.',
      manage: true,
    };
  if (!l.enforced && (l.state === 'EXPIRED' || l.state === 'MISSING' || l.state === 'INVALID'))
    return {
      tone: 'amber',
      title: `${stateLabel(l.state)} (not enforced)`,
      message: `${l.message} Licence enforcement is off on this server, so nothing is blocked.`,
      manage: true,
    };
  if (l.state === 'VALID' && l.expiringSoon)
    return { tone: 'amber', title: 'Licence expires soon', message: l.message, manage: true };
  if (l.state === 'EVALUATION')
    return { tone: 'blue', title: 'Evaluation period', message: l.message, manage: true };
  return null;
}

/** "7 of 10 users", or "7 active users" when no limit applies. */
export function usageLabel(active: number, max: number | null | undefined) {
  return max ? `${active} of ${max} users` : `${active} active ${active === 1 ? 'user' : 'users'}`;
}

/** True when no further account can be activated under the enforced limit. */
export const atUserLimit = (active: number, max: number | null | undefined, enforced: boolean) =>
  enforced && !!max && active >= max;

/** `24 Nov 2026` in Asia/Colombo for an ISO instant, or an em dash. */
export function licenceDate(value: string | null | undefined) {
  if (!value) return '—';
  const d = new Date(value);
  if (Number.isNaN(d.getTime())) return '—';
  return d.toLocaleDateString('en-GB', {
    day: 'numeric',
    month: 'short',
    year: 'numeric',
    timeZone: 'Asia/Colombo',
  });
}

/** "in 12 days", "today" (less than a day) or "1 day". */
export function daysText(days: number) {
  return days <= 0 ? 'less than a day' : days === 1 ? '1 day' : `${days} days`;
}

export const MAX_LICENCE_BYTES = 64 * 1024;

/** Client-side pre-check of a chosen file (the server validates everything again). */
export function checkLicenceFile(name: string, size: number): string | null {
  if (!/\.(json|lic|licence|license)$/i.test(name))
    return 'Choose the licence file you received from DexLanka (a .json file).';
  if (size > MAX_LICENCE_BYTES)
    return 'The licence file is larger than 64 KB. Choose the original licence file.';
  if (size === 0) return 'The file is empty.';
  return null;
}
