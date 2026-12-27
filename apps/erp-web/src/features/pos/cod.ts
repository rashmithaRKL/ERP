import { useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { RequestError, Row, Value } from '../../lib/api';
import { num, text } from '../../lib/format';
import { centsToDecimal, toCents } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import { POS, qs } from './api';
import { posCents } from './money';
import type { Requirement } from './cart';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';

/**
 * V116 cash on delivery (`docs/api/bakery-cod-operations.md`). A delivery takes a whole open pickup. Its status, the
 * customer's payment (collections) and the courier's cash (remittances at a till) change independently:
 * DELIVERED records the POS sale, a collection moves the customer's due to the courier, and a remittance brings the
 * courier's cash into the drawer.
 */

export const DELIVERY_STATUSES = [
  'PLANNED',
  'DISPATCHED',
  'DELIVERED',
  'FAILED',
  'REFUSED',
  'RETURNED',
  'CANCELLED',
] as const;
export type DeliveryStatus = (typeof DELIVERY_STATUSES)[number];

export const DELIVERY_STATUS: Record<DeliveryStatus, { label: string; tone: string }> = {
  PLANNED: { label: 'To dispatch', tone: 'blue' },
  DISPATCHED: { label: 'Out with courier', tone: 'violet' },
  DELIVERED: { label: 'Delivered', tone: 'teal' },
  FAILED: { label: 'Failed attempt', tone: 'red' },
  REFUSED: { label: 'Refused', tone: 'red' },
  RETURNED: { label: 'Returned to shop', tone: 'gray' },
  CANCELLED: { label: 'Cancelled', tone: 'gray' },
};

/** The timeline wording of each recorded event. */
export const EVENT_LABEL: Record<string, string> = {
  PLANNED: 'Delivery booked',
  DISPATCHED: 'Handed to courier',
  DELIVERED: 'Delivered to the customer',
  FAILED: 'Delivery attempt failed',
  REFUSED: 'Customer refused delivery',
  RETURNED: 'Goods returned to the shop',
  CANCELLED: 'Delivery cancelled',
};

export function deliveryStatus(value: Value): { label: string; tone: string } {
  return DELIVERY_STATUS[text(value) as DeliveryStatus] ?? { label: text(value).toLowerCase(), tone: 'gray' };
}

export type DeliveryAction =
  'dispatch' | 'cancel' | 'deliver' | 'fail' | 'refuse' | 'retry' | 'return' | 'collect';

/**
 * What a manager may record next: the server's transition table, plus a collection while a delivered order still has
 * money due from the customer.
 */
export function deliveryActions(status: Value, customerDue: Value = 0): DeliveryAction[] {
  switch (text(status)) {
    case 'PLANNED':
      return ['dispatch', 'cancel'];
    case 'DISPATCHED':
      return ['deliver', 'fail', 'refuse'];
    case 'FAILED':
    case 'REFUSED':
      return ['retry', 'return'];
    case 'DELIVERED':
      return serverCents(customerDue) > 0n ? ['collect'] : [];
    default:
      return [];
  }
}

/**
 * The board's stages. `OPEN` omits the status: every delivery still in operation and every delivered one with money
 * still due from the customer or held by the courier.
 */
export const BOARD_TABS = [
  { value: 'OPEN', label: 'All open' },
  { value: 'PLANNED', label: 'To dispatch' },
  { value: 'DISPATCHED', label: 'With courier' },
  { value: 'DELIVERED', label: 'Delivered' },
  { value: 'FAILED', label: 'Failed' },
  { value: 'REFUSED', label: 'Refused' },
  { value: 'RETURNED', label: 'Returned' },
  { value: 'CANCELLED', label: 'Cancelled' },
] as const;

// ------------------------------------------------------------------ business time (Asia/Colombo, UTC+05:30, no DST)

const OFFSET_MS = 330 * 60_000;
const DAY_MS = 86_400_000;

/** `yyyy-MM-ddTHH:mm` in Colombo time: the format the COD commands take. */
export function colomboInput(now: number = Date.now()): string {
  return new Date(now + OFFSET_MS).toISOString().slice(0, 16);
}

/** Today's business date `yyyy-MM-dd` in Colombo. */
export function colomboToday(now: number = Date.now()): string {
  return colomboInput(now).slice(0, 10);
}

export function shiftDay(day: string, days: number): string {
  return new Date(Date.parse(day + 'T00:00:00Z') + days * DAY_MS).toISOString().slice(0, 10);
}

/** Whole days from `day` to `today` (positive when `day` is earlier). */
export function daysBetween(day: string, today: string): number {
  return Math.round(
    (Date.parse(today + 'T00:00:00Z') - Date.parse(day.slice(0, 10) + 'T00:00:00Z')) / DAY_MS,
  );
}

/** `2026-12-21T14:30:00` shown as `2026-12-21 14:30`. */
export function localTime(value: Value): string {
  const raw = text(value);
  return raw ? raw.replace('T', ' ').slice(0, 16) : '—';
}

/** A server instant (`recorded_at`, `created_at`) in Colombo time. */
export function instantTime(value: Value): string {
  const raw = text(value);
  const ms = Date.parse(raw);
  return Number.isNaN(ms) || !/[zZ]|[+-]\d\d:?\d\d$/.test(raw)
    ? localTime(raw)
    : colomboInput(ms).replace('T', ' ');
}

/**
 * The default promised time for a new delivery: the pickup's own time when it is still at least 30 minutes away, else
 * the next whole hour at least two hours from now.
 */
export function defaultPromise(pickupAt: Value, now: number = Date.now()): string {
  const soonest = colomboInput(now + 30 * 60_000);
  const pickup = text(pickupAt).slice(0, 16);
  if (pickup.length === 16 && pickup > soonest) return pickup;
  const later = new Date(now + OFFSET_MS + 2 * 3_600_000);
  later.setUTCMinutes(0, 0, 0);
  later.setUTCHours(later.getUTCHours() + 1);
  return later.toISOString().slice(0, 16);
}

// ------------------------------------------------------------------ outstanding report: age of the promise

export const AGE_BUCKETS = [
  { value: '', label: 'Any promised date' },
  { value: 'UPCOMING', label: 'Not due yet' },
  { value: 'TODAY', label: 'Due today' },
  { value: 'LATE_1_2', label: '1–2 days late' },
  { value: 'LATE_3_7', label: '3–7 days late' },
  { value: 'LATE_8', label: 'Over 7 days late' },
] as const;
export type AgeBucket = (typeof AGE_BUCKETS)[number]['value'];

/** The inclusive promised-date range (`from`, `to`) of an age bucket. */
export function ageRange(bucket: string, today: string): { from?: string; to?: string } {
  switch (bucket) {
    case 'UPCOMING':
      return { from: shiftDay(today, 1) };
    case 'TODAY':
      return { from: today, to: today };
    case 'LATE_1_2':
      return { from: shiftDay(today, -2), to: shiftDay(today, -1) };
    case 'LATE_3_7':
      return { from: shiftDay(today, -7), to: shiftDay(today, -3) };
    case 'LATE_8':
      return { to: shiftDay(today, -8) };
    default:
      return {};
  }
}

/** "Due today", "Due in 2 days", "3 days late". Closed deliveries have no age. */
export function ageLabel(promisedAt: Value, today: string, status?: Value): string {
  if (status === 'RETURNED' || status === 'CANCELLED') return '—';
  const raw = text(promisedAt);
  if (!raw) return '—';
  const days = daysBetween(raw, today);
  if (days === 0) return 'Due today';
  if (days < 0) return `Due in ${-days} day${days === -1 ? '' : 's'}`;
  return `${days} day${days === 1 ? '' : 's'} ${status === 'DELIVERED' ? 'since promise' : 'late'}`;
}

export type OutstandingFilters = {
  status?: string;
  courierId?: string;
  registerId?: string;
  age?: string;
};

/** `GET /pos/deliveries/outstanding` query for the filters (`OPEN` and empty omit the status). */
export function outstandingPath(filters: OutstandingFilters, today: string, after: string, limit: number) {
  const status = filters.status && filters.status !== 'OPEN' ? filters.status : undefined;
  return (
    '/pos/deliveries/outstanding' +
    qs({
      status,
      courierId: filters.courierId,
      registerId: filters.registerId,
      ...ageRange(filters.age ?? '', today),
      after,
      limit,
    })
  );
}

export type OutstandingTotals = {
  deliveries: Value;
  with_courier: Value;
  exceptions: Value;
  quoted_total: Value;
  delivery_charge: Value;
  cod_amount?: Value;
  customer_due?: Value;
  collected?: Value;
  remitted?: Value;
};
export type Outstanding = {
  items: Row[];
  next: string;
  totals: OutstandingTotals;
  balancesAvailable: boolean;
};

export type DeliveryBalances = {
  cod_amount: Value;
  collected: Value;
  customer_due: Value;
  with_courier: Value;
  remitted: Value;
};

export type DeliveryDetail = {
  delivery: Row;
  events: Row[];
  lines: Row[];
  custody: Row[];
  sale?: { id: string; number: string } | null;
  collections?: Row[];
  balances?: DeliveryBalances | null;
  balancesAvailable: boolean;
};

/** One timeline entry per recorded event, after the booking itself. */
export type TimelineEntry = {
  key: string;
  status: string;
  label: string;
  at: string;
  reason: string;
  by: string;
};

export function timeline(detail: DeliveryDetail, courierName: string): TimelineEntry[] {
  const booked: TimelineEntry = {
    key: 'planned',
    status: 'PLANNED',
    label: EVENT_LABEL.PLANNED,
    at: instantTime(detail.delivery.created_at),
    reason: 'Promised for ' + localTime(detail.delivery.promised_at),
    by: text(detail.delivery.created_by),
  };
  return [
    booked,
    ...detail.events.map((event) => {
      const status = text(event.status);
      const first = Number(event.event_no) === 1 && status === 'DISPATCHED';
      const retry = !first && status === 'DISPATCHED';
      let reason = text(event.reason);
      if (first)
        reason = [courierName, event.tracking ? 'tracking ' + text(event.tracking) : '']
          .filter(Boolean)
          .join(' · ');
      if (status === 'DELIVERED' && event.proof) reason = 'Proof ' + text(event.proof);
      return {
        key: 'event-' + text(event.event_no),
        status,
        label: retry ? 'Retried with the same courier' : (EVENT_LABEL[status] ?? status),
        at: localTime(event.occurred_at),
        reason,
        by: text(event.recorded_by),
      };
    }),
  ];
}

// ------------------------------------------------------------------ command bodies

export type PlanInput = {
  pickupId: string;
  recipient: string;
  phone: string;
  address: string;
  instructions: string;
  promisedAt: string;
  expectedTotal: Value;
};

/** `POST /pos/deliveries`. A delivery charge is a charge line of the booking cart, so the plan's charge is zero. */
export function planBody(input: PlanInput) {
  return {
    pickupId: input.pickupId,
    recipient: input.recipient.trim(),
    phone: input.phone.trim(),
    address: input.address.trim(),
    instructions: input.instructions.trim() || null,
    promisedAt: input.promisedAt,
    deliveryCharge: '0.00',
    expectedTotal: text(input.expectedTotal),
  };
}

/**
 * The plan's `expectedTotal`: what remains of the booking at today's prices, before advances. The till quote of the
 * whole remainder is authoritative; without it (a cake not ready yet cannot be quoted for collection) the booked total
 * stands in only while nothing has been collected. Null when the remainder is unknown.
 */
export function remainingTotal(order: Row, quote: { total_amount: Value } | null | undefined): Value {
  if (quote && quote.total_amount !== null && quote.total_amount !== undefined) return quote.total_amount;
  return serverCents(order.collected_total) === 0n ? order.quoted_total : null;
}

/** The register quote of everything that remains of a booking (V115: no `pickupLines` quotes all remaining units). */
export function useRemainingQuote(registerId: string | undefined, pickupId: string) {
  return useQuery({
    queryKey: [POS, 'cod', 'remaining', registerId, pickupId],
    queryFn: async ({ signal }) => {
      const saved = await request<{ cart: unknown }>(
        `/pos/pickups/${encodeURIComponent(pickupId)}` + qs({ registerId }),
        undefined,
        undefined,
        { signal },
      );
      return request<{ total_amount: Value }>(
        `/pos/registers/${encodeURIComponent(registerId ?? '')}/quote` + qs({ pickupId }),
        saved.cart,
        undefined,
        { signal },
      );
    },
    enabled: !!registerId,
    retry: false,
  });
}

/** A plain check before sending: the server repeats it. Returns the first problem, or ''. */
export function planProblem(input: PlanInput, now: number = Date.now(), t: Translate = englishText): string {
  if (!input.recipient.trim()) return t('Enter the recipient.');
  if (!/^[0-9+()\-\s]{7,40}$/.test(input.phone.trim())) return t('Enter a phone number of 7 to 40 digits.');
  if (input.address.trim().length < 5) return t('Enter the delivery address.');
  if (!input.promisedAt || input.promisedAt <= colomboInput(now))
    return t('Choose a delivery slot in the future.');
  return '';
}

/** `POST /deliveries/{id}/outcomes`: delivered (with optional proof), failed, refused, or a retry. */
export function outcomeBody(
  action: 'deliver' | 'fail' | 'refuse' | 'retry',
  occurredAt: string,
  reason: string,
  proof = '',
) {
  if (action === 'retry') return { status: 'DISPATCHED', occurredAt, reason: null };
  if (action === 'deliver')
    return { status: 'DELIVERED', occurredAt, reason: null, proof: proof.trim() || null };
  return { status: action === 'fail' ? 'FAILED' : 'REFUSED', occurredAt, reason: reason.trim() };
}

/**
 * `POST /deliveries/{id}/returns`. Keeping the stock leaves the pickup open with its holds; releasing it cancels the
 * pickup, frees the stock and moves the damaged units (base units, per courier lot) into quarantine.
 */
export function returnBody(reason: string, releaseStock: boolean, damaged: Record<string, string>) {
  const quarantine = releaseStock
    ? Object.entries(damaged)
        .filter(([, quantity]) => Number(quantity) > 0)
        .map(([lotId, quantity]) => ({ lotId, quantity: quantity.trim() }))
    : [];
  return {
    reason: reason.trim(),
    allCustodyConfirmed: true,
    releaseStock,
    ...(quarantine.length ? { quarantine } : {}),
  };
}

/** `POST /deliveries/{id}/returns` answers these with `releaseStock` (V116 with V115 cancellation). */
export type ReturnResult = {
  pickupCancelled?: boolean;
  advanceAvailableAsCredit?: Value;
  quarantineLotIds?: string[];
};

/** What the manager is told after a handback. */
export function returnMessage(number: string, result: ReturnResult): string {
  if (!result.pickupCancelled)
    return `Goods for ${number} are back. The booking is open again with its stock held.`;
  const credit = serverCents(result.advanceAvailableAsCredit);
  const lots = result.quarantineLotIds?.length ?? 0;
  return [
    `Goods for ${number} are back and the booking is cancelled; its stock is released.`,
    credit > 0n
      ? `${posCents(credit)} of the advance is available to the customer as store credit.`
      : 'No advance is left to credit.',
    lots ? `${lots} quarantine lot${lots === 1 ? '' : 's'} created for damaged units.` : '',
  ]
    .filter(Boolean)
    .join(' ');
}

/** `pickup_line_id` is the booking's line number (V115): "line 2 × 4, line 3 × 1". */
export function handoverSummary(lines: readonly Row[]): string {
  return lines.map((line) => `line ${text(line.pickup_line_id)} × ${num(line.quantity)}`).join(', ');
}

/** A damaged quantity must be a positive number no larger than the lot's custody. Returns the problem, or ''. */
export function damagedProblem(custody: readonly Row[], damaged: Record<string, string>): string {
  for (const lot of custody) {
    const raw = damaged[text(lot.lot_id)]?.trim();
    if (!raw) continue;
    const quantity = Number(raw);
    if (!Number.isFinite(quantity) || quantity < 0) return 'Enter damaged quantities as positive numbers.';
    if (quantity > num(lot.quantity)) return 'A damaged quantity is more than the courier carried.';
  }
  return '';
}

/** `POST /deliveries/{id}/collections`, with the amount checked against the customer's due. */
export function collectionProblem(amount: string, customerDue: Value): string {
  const cents = toCents(amount);
  if (cents === null || cents <= 0n) return 'Enter the amount the courier collected.';
  if (cents > serverCents(customerDue)) return 'The amount is more than the customer owes.';
  return '';
}

/** Cents of a collection already handed in at a till (the detail read omits `remitted`: amount less with courier). */
export function collectionRemitted(collection: Row): bigint {
  if (collection.remitted !== undefined && collection.remitted !== null && collection.remitted !== '')
    return serverCents(collection.remitted);
  return serverCents(collection.amount) - serverCents(collection.with_courier);
}

// ------------------------------------------------------------------ courier remittance at the till

export type Allocation = { collectionId: string; amount: string };

/** The remittance's numbers in cents: what was settled, what the courier should hand in, and the difference. */
export type RemittanceTotals = {
  gross: bigint;
  fee: bigint;
  received: bigint;
  expected: bigint;
  variance: bigint;
  approval: bigint;
};

const cents = (value: string) => toCents(value.trim() || '0') ?? 0n;

/** `gross` = sum of allocations; `expected` = gross − fee; `variance` = received − expected; approval = fee + |variance|. */
export function remittanceTotals(
  allocations: readonly Allocation[],
  fee: string,
  received: string,
): RemittanceTotals {
  const gross = allocations.reduce((sum, allocation) => sum + cents(allocation.amount), 0n);
  const feeCents = cents(fee);
  const receivedCents = cents(received);
  const expected = gross - feeCents;
  const variance = receivedCents - expected;
  return {
    gross,
    fee: feeCents,
    received: receivedCents,
    expected,
    variance,
    approval: feeCents + (variance < 0n ? -variance : variance),
  };
}

/** Problems a cashier can fix before the remittance is sent (the server checks again). */
export function remittanceProblem(
  collections: readonly Row[],
  allocations: readonly Allocation[],
  input: { courierId: string; reference: string; fee: string; received: string },
): string {
  if (!input.courierId) return 'Choose the courier.';
  if (!input.reference.trim()) return 'Enter the courier’s remittance slip or reference.';
  if (!allocations.length) return 'Choose at least one collection the courier is handing in.';
  for (const allocation of allocations) {
    const amount = toCents(allocation.amount.trim());
    const row = collections.find((collection) => collection.id === allocation.collectionId);
    if (amount === null || amount <= 0n) return 'Enter a positive amount for each chosen collection.';
    if (row && amount > serverCents(row.with_courier))
      return `Collection ${text(row.number)} has only ${centsToDecimal(serverCents(row.with_courier))} with the courier.`;
  }
  const fee = toCents(input.fee.trim() || '0');
  const received = toCents(input.received.trim());
  if (fee === null || fee < 0n) return 'Enter the courier fee as an amount (0 if none).';
  if (received === null || received < 0n) return 'Enter the cash counted from the courier.';
  const totals = remittanceTotals(allocations, input.fee, input.received);
  if (totals.fee > totals.gross) return 'The fee cannot be more than the collections settled.';
  return '';
}

/** `POST /pos/cod-remittances`. */
export function remittanceBody(
  sessionId: string,
  courierId: string,
  reference: string,
  fee: string,
  received: string,
  allocations: readonly Allocation[],
  overrideId?: string,
  varianceReason = '',
) {
  const totals = remittanceTotals(allocations, fee, received);
  return {
    sessionId,
    courierId,
    reference: reference.trim(),
    received: centsToDecimal(cents(received)),
    fee: centsToDecimal(cents(fee)),
    allocations: allocations.map((allocation) => ({
      collectionId: allocation.collectionId,
      amount: centsToDecimal(cents(allocation.amount)),
    })),
    ...(overrideId ? { overrideId } : {}),
    // Required (3–200 characters) with a fee or an over/short; the server keeps none otherwise.
    ...(totals.approval > 0n ? { varianceReason: varianceReason.trim() } : {}),
  };
}

/** The supervisor approval a remittance with a fee or a variance needs (server action `COD_REMITTANCE`). */
export function remittanceRequirement(
  courierId: string,
  reference: string,
  totals: RemittanceTotals,
  reason: string,
): Requirement | null {
  if (totals.approval === 0n) return null;
  return {
    action: 'COD_REMITTANCE',
    subject: `${courierId}:${reference.trim()}`,
    amount: centsToDecimal(totals.approval),
    reason: reason.trim() || 'Courier remittance with a fee or a cash difference',
  };
}

// ------------------------------------------------------------------ availability and couriers

/** True when an error means the COD endpoints are not on this server (an API from before V116). */
export function codSwitchedOff(error: unknown): boolean {
  return (error as RequestError | null)?.status === 404;
}

/**
 * Whether this server records cash on delivery, probed with the smallest courier read. Any POS role may ask; a 404
 * means an API from before V116.
 */
export function useCodEnabled(canRead: boolean): boolean {
  const probe = useQuery({
    queryKey: [POS, 'cod', 'enabled'],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>('/pos/cod-couriers?limit=1', undefined, undefined, { signal }),
    enabled: canRead,
    retry: false,
    staleTime: 5 * 60_000,
  });
  if (!canRead) return false;
  if (probe.isSuccess) return true;
  return probe.isError && !codSwitchedOff(probe.error) && (probe.error as RequestError).status !== 403;
}

/** Active couriers with the cash each still holds (`GET /pos/cod-couriers`), all pages. */
export function useCouriers(enabled: boolean) {
  return useQuery({
    queryKey: [POS, 'cod', 'couriers'],
    queryFn: ({ signal }) => allPages('/pos/cod-couriers', {}, signal),
    enabled,
  });
}

/** Every page of a keyset list (at most 20 pages of 100). */
export async function allPages(
  path: string,
  params: Record<string, string>,
  signal?: AbortSignal,
): Promise<Row[]> {
  const all: Row[] = [];
  let after = '';
  for (let page = 0; page < 20; page++) {
    const result = await request<{ items: Row[]; next: string }>(
      path + qs({ ...params, after, limit: 100 }),
      undefined,
      undefined,
      { signal },
    );
    all.push(...result.items);
    if (!result.next) break;
    after = result.next;
  }
  return all;
}
