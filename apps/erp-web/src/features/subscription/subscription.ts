import type { LicenceSummary, SubscriptionEntitlements } from '../../lib/api';
import { date, fmt } from '../../lib/format';
import { READ_ONLY_HINT } from '../licensing/licence';

export const TRIAL_READ_ONLY_HINT =
  'Your trial has ended. Contact your service provider to resume making changes.';

export function writeBlock(licence?: LicenceSummary, subscription?: SubscriptionEntitlements) {
  if (licence?.readOnly && subscription?.readOnly)
    return 'Your trial has ended and the licence does not allow changes. Contact your service provider.';
  if (licence?.readOnly) return READ_ONLY_HINT;
  return subscription?.readOnly ? TRIAL_READ_ONLY_HINT : undefined;
}

export function seatsLabel(used: number | null, limit: number | null) {
  if (used === null) return limit === null ? 'Unlimited' : fmt(limit);
  return limit === null ? `${fmt(used)} used · unlimited` : `${fmt(used)} of ${fmt(limit)} used`;
}

export function trialEndedMessage(end: string | null) {
  return `Your trial has ended${end ? ` (${date(end)})` : ''}. You can still view and export your data. Contact your service provider to resume making changes.`;
}
