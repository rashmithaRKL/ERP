import { useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { RequestError, Row, Value } from '../../lib/api';
import { text } from '../../lib/format';
import { POS, qs } from './api';

/**
 * V116 cash on delivery (`docs/api/bakery-cod-operations.md`). Deliveries are operational records on an open pickup:
 * planning, dispatch, failure or refusal, retry, cancellation and handback move no money, stock value or drawer cash.
 * The server switches the endpoints on with `app.pos.cod-operations`; while it is off they answer 404.
 */

export const DELIVERY_STATUSES = [
  'PLANNED',
  'DISPATCHED',
  'FAILED',
  'REFUSED',
  'RETURNED',
  'CANCELLED',
] as const;
export type DeliveryStatus = (typeof DELIVERY_STATUSES)[number];

export const DELIVERY_STATUS: Record<DeliveryStatus, { label: string; tone: string }> = {
  PLANNED: { label: 'To dispatch', tone: 'blue' },
  DISPATCHED: { label: 'Out with courier', tone: 'violet' },
  FAILED: { label: 'Failed attempt', tone: 'red' },
  REFUSED: { label: 'Refused', tone: 'red' },
  RETURNED: { label: 'Returned to shop', tone: 'gray' },
  CANCELLED: { label: 'Cancelled', tone: 'gray' },
};

/** The timeline wording of each recorded event. */
export const EVENT_LABEL: Record<string, string> = {
  PLANNED: 'Delivery booked',
  DISPATCHED: 'Handed to courier',
  FAILED: 'Delivery attempt failed',
  REFUSED: 'Customer refused delivery',
  RETURNED: 'Goods returned to the shop',
  CANCELLED: 'Delivery cancelled',
};

export function deliveryStatus(value: Value): { label: string; tone: string } {
  return DELIVERY_STATUS[text(value) as DeliveryStatus] ?? { label: text(value).toLowerCase(), tone: 'gray' };
}

export type DeliveryAction = 'dispatch' | 'cancel' | 'fail' | 'refuse' | 'retry' | 'return';

/** What a manager may record next (the server's transition table: V116 `check_pos_cod_event`). */
export function deliveryActions(status: Value): DeliveryAction[] {
  switch (text(status)) {
    case 'PLANNED':
      return ['dispatch', 'cancel'];
    case 'DISPATCHED':
      return ['fail', 'refuse'];
    case 'FAILED':
    case 'REFUSED':
      return ['retry', 'return'];
    default:
      return [];
  }
}

/** The board's tabs. `OPEN` omits the status: planned, out with courier, failed and refused together. */
export const BOARD_TABS = [
  { value: 'OPEN', label: 'All open' },
  { value: 'PLANNED', label: 'To dispatch' },
  { value: 'DISPATCHED', label: 'With courier' },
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
  return Number.isNaN(ms) ? localTime(raw) : colomboInput(ms).replace('T', ' ');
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
  return `${days} day${days === 1 ? '' : 's'} late`;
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
};
export type Outstanding = {
  items: Row[];
  next: string;
  totals: OutstandingTotals;
  balancesAvailable: boolean;
};

export type DeliveryDetail = {
  delivery: Row;
  events: Row[];
  lines: Row[];
  custody: Row[];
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
      return {
        key: 'event-' + text(event.event_no),
        status,
        label: retry ? 'Retried with the same courier' : (EVENT_LABEL[status] ?? status),
        at: localTime(event.occurred_at),
        reason: first
          ? [courierName, event.tracking ? 'tracking ' + text(event.tracking) : '']
              .filter(Boolean)
              .join(' · ')
          : text(event.reason),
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

/** `POST /pos/deliveries`. Delivery charges wait for approved posting rules, so the charge is always zero. */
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

/** A plain check before sending: the server repeats it. Returns the first problem, or ''. */
export function planProblem(input: PlanInput, now: number = Date.now()): string {
  if (!input.recipient.trim()) return 'Enter the recipient.';
  if (!/^[0-9+()\-\s]{7,40}$/.test(input.phone.trim())) return 'Enter a phone number of 7 to 40 digits.';
  if (input.address.trim().length < 5) return 'Enter the delivery address.';
  if (!input.promisedAt || input.promisedAt <= colomboInput(now))
    return 'Choose a delivery slot in the future.';
  return '';
}

export function outcomeBody(action: 'fail' | 'refuse' | 'retry', occurredAt: string, reason: string) {
  if (action === 'retry') return { status: 'DISPATCHED', occurredAt, reason: null };
  return { status: action === 'fail' ? 'FAILED' : 'REFUSED', occurredAt, reason: reason.trim() };
}

// ------------------------------------------------------------------ availability and couriers

/** True when an error means the COD endpoints are switched off on this server. */
export function codSwitchedOff(error: unknown): boolean {
  return (error as RequestError | null)?.status === 404;
}

/**
 * Whether this server records cash on delivery. Probed with the smallest outstanding read (SALES, FINANCE and ADMIN);
 * a 404 means `app.pos.cod-operations` is off. Other roles never ask.
 */
export function useCodEnabled(canRead: boolean): boolean {
  const probe = useQuery({
    queryKey: [POS, 'cod', 'enabled'],
    queryFn: ({ signal }) =>
      request<Outstanding>('/pos/deliveries/outstanding?limit=1', undefined, undefined, { signal }),
    enabled: canRead,
    retry: false,
    staleTime: 5 * 60_000,
  });
  if (!canRead) return false;
  if (probe.isSuccess) return true;
  return probe.isError && !codSwitchedOff(probe.error) && (probe.error as RequestError).status !== 403;
}

/** Active couriers (`GET /pos/cod-couriers`, managers only), all pages. */
export function useCouriers(enabled: boolean) {
  return useQuery({
    queryKey: [POS, 'cod', 'couriers'],
    queryFn: async ({ signal }) => {
      const all: Row[] = [];
      let after = '';
      for (let page = 0; page < 20; page++) {
        const result = await request<{ items: Row[]; next: string }>(
          '/pos/cod-couriers' + qs({ after, limit: 100 }),
          undefined,
          undefined,
          { signal },
        );
        all.push(...result.items);
        if (!result.next) break;
        after = result.next;
      }
      return all;
    },
    enabled,
  });
}

/** The courier names known from report rows (FINANCE cannot list couriers). */
export function couriersFromRows(rows: readonly Row[]): Row[] {
  const seen = new Map<string, Row>();
  for (const row of rows)
    if (row.courier_id && !seen.has(text(row.courier_id)))
      seen.set(text(row.courier_id), { id: text(row.courier_id), name: row.courier });
  return [...seen.values()].sort((a, b) => text(a.name).localeCompare(text(b.name)));
}
