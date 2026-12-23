import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { serverCents } from '../receivables/money';
import { MANAGERS, TILL_ROLES } from './api';

/** V115: the cake details a booking carries (`cake` on every pickup read; null for a reservation). */
export type CakeDetails = {
  event?: string | null;
  production_at: string | null;
  design?: string | null;
  flavour?: string | null;
  size?: string | null;
  allergens?: string | null;
  maker_id: string | null;
};

export type CakePickup = Row & { cake: CakeDetails | null };

type Can = (...roles: string[]) => boolean;

/** Who books cake orders and reservations at a till (ADMIN always). */
export const canBookCakes = (can: Can) => can(...TILL_ROLES);
/**
 * Who opens the cake calendar, moves production stages and assigns makers. The API allows the POS managers
 * (`POST /pos/pickups/{id}/production`); there is no separate production role yet.
 */
export const CAKE_PRODUCTION = MANAGERS;
export const canRunProduction = (can: Can) => can(...CAKE_PRODUCTION);
/** Who sees the deposit, balance and payment status of a booking: the till that took the deposit, managers, finance. */
export const canSeePayments = (can: Can) => can('SALES', 'FINANCE', 'CASHIER');

export type Tone = 'blue' | 'teal' | 'green' | 'gray' | 'amber' | 'violet' | 'red';
type Status = { label: string; tone: Tone };

export const ORDER_STATUS: Record<string, Status> = {
  OPEN: { label: 'open', tone: 'blue' },
  COMPLETED: { label: 'completed', tone: 'green' },
  CANCELLED: { label: 'cancelled', tone: 'gray' },
  EXPIRED: { label: 'expired', tone: 'amber' },
};

export const FULFILMENT_STATUS: Record<string, Status> = {
  AWAITING_PRODUCTION: { label: 'awaiting production', tone: 'amber' },
  IN_PRODUCTION: { label: 'in production', tone: 'blue' },
  READY: { label: 'ready', tone: 'teal' },
  HELD: { label: 'held', tone: 'violet' },
  COLLECTED: { label: 'collected', tone: 'green' },
  RELEASED: { label: 'released', tone: 'gray' },
};

export const PAYMENT_STATUS: Record<string, Status> = {
  UNPAID: { label: 'unpaid', tone: 'red' },
  DEPOSIT_PAID: { label: 'deposit paid', tone: 'amber' },
  PAID: { label: 'paid', tone: 'green' },
  CREDIT_AVAILABLE: { label: 'advance held as credit', tone: 'violet' },
  NO_PAYMENT: { label: 'no payment', tone: 'gray' },
};

/** The cake production stages in order; a cake moves one step at a time. */
export const PRODUCTION_STAGES = ['AWAITING_PRODUCTION', 'IN_PRODUCTION', 'READY'] as const;

export function nextStage(stage: unknown): string | null {
  const index = PRODUCTION_STAGES.indexOf(text(stage) as (typeof PRODUCTION_STAGES)[number]);
  return index >= 0 && index < PRODUCTION_STAGES.length - 1 ? PRODUCTION_STAGES[index + 1] : null;
}

export const STAGE_ACTION: Record<string, string> = {
  IN_PRODUCTION: 'Start production',
  READY: 'Mark ready',
};

/** `OPEN`, `COMPLETED`, `CANCELLED` or `EXPIRED`, with older reads (`status` only) mapped onto the same codes. */
export function orderStatus(row: Row): string {
  const code = text(row.order_status);
  if (code) return code;
  const legacy = text(row.status);
  return legacy === 'COLLECTED' ? 'COMPLETED' : legacy || 'OPEN';
}

/** The fulfilment code; a legacy read without one falls back on the order status. */
export function fulfilmentStatus(row: Row): string {
  const code = text(row.fulfilment_status);
  if (code) return code;
  const order = orderStatus(row);
  if (order === 'COMPLETED') return 'COLLECTED';
  if (order !== 'OPEN') return 'RELEASED';
  return row.kind === 'CAKE' ? 'AWAITING_PRODUCTION' : 'HELD';
}

/** What the customer still owes on an open booking (never negative), in cents. */
export function balanceDueCents(row: Row): bigint {
  const due = serverCents(row.quoted_total) - serverCents(row.advance_amount);
  return due > 0n ? due : 0n;
}

/**
 * The payment status: the server's `payment_status` when it sends one, otherwise derived from the booked total, the
 * advance and the order status. A collected booking was paid in full by its sale; a closed booking's advance stays with
 * the customer as credit.
 */
export function paymentStatus(row: Row): string {
  const server = text(row.payment_status);
  if (server) return server;
  const order = orderStatus(row);
  const advance = serverCents(row.advance_amount);
  if (order === 'COMPLETED') return 'PAID';
  if (order === 'CANCELLED' || order === 'EXPIRED') return advance > 0n ? 'CREDIT_AVAILABLE' : 'NO_PAYMENT';
  if (balanceDueCents(row) === 0n && serverCents(row.quoted_total) > 0n) return 'PAID';
  return advance > 0n ? 'DEPOSIT_PAID' : 'UNPAID';
}

export function statusOf(map: Record<string, Status>, code: string): Status {
  return map[code] ?? { label: code.toLowerCase().replaceAll('_', ' '), tone: 'gray' };
}

/** `YYYY-MM-DD` plus `days` (calendar arithmetic, no time zone). */
export function addDays(day: string, days: number) {
  const time = new Date(day + 'T00:00:00Z');
  time.setUTCDate(time.getUTCDate() + days);
  return time.toISOString().slice(0, 10);
}

/** The Monday of the week holding `day`. */
export function weekStart(day: string) {
  const weekday = new Date(day + 'T00:00:00Z').getUTCDay();
  return addDays(day, -((weekday + 6) % 7));
}

export type CalendarView = 'day' | 'week';

/** The days a view shows and the half-open `[from, to)` range sent to `GET /pos/pickups/production`. */
export function calendarRange(view: CalendarView, anchor: string) {
  const start = view === 'week' ? weekStart(anchor) : anchor;
  const length = view === 'week' ? 7 : 1;
  const days = Array.from({ length }, (_, index) => addDays(start, index));
  return { days, from: start + 'T00:00', to: addDays(start, length) + 'T00:00' };
}

/** Where a cake sits on the calendar: its production time, or its pickup time when production is not scheduled. */
export function scheduleTime(pickup: CakePickup) {
  return pickup.cake?.production_at || text(pickup.pickup_at);
}

/** The cakes per day, in the order the server returned them (production time, then id). */
export function groupByDay(days: string[], items: CakePickup[]) {
  return days.map((day) => ({ day, items: items.filter((pickup) => scheduleTime(pickup).startsWith(day)) }));
}

/** `2026-12-24T09:30` as `24 Dec 09:30`; empty stays empty. */
export function localTime(value: unknown) {
  const raw = text(value);
  if (!raw) return '';
  const [day, time = ''] = raw.split('T');
  const label = new Date(day + 'T12:00:00Z').toLocaleDateString('en-GB', {
    day: 'numeric',
    month: 'short',
    timeZone: 'UTC',
  });
  return time ? `${label} ${time.slice(0, 5)}` : label;
}

export type ProductionChange = {
  stage?: string;
  productionAt?: string;
  makerId?: string;
  reason?: string;
};

/**
 * The body of `POST /pos/pickups/{id}/production`. Only changed fields are sent: an omitted field is kept, an empty
 * schedule or maker is sent as null (cleared).
 */
export function productionBody(pickup: CakePickup, change: ProductionChange) {
  const body: Record<string, unknown> = { expectedVersion: Number(pickup.version ?? 0) };
  const stage = fulfilmentStatus(pickup);
  if (change.stage && change.stage !== stage) body.fulfilmentStatus = change.stage;
  const current = pickup.cake?.production_at ?? '';
  if (change.productionAt !== undefined && change.productionAt !== current)
    body.productionAt = change.productionAt || null;
  const maker = pickup.cake?.maker_id ?? '';
  if (change.makerId !== undefined && change.makerId !== maker) body.makerId = change.makerId || null;
  if (change.reason?.trim()) body.reason = change.reason.trim();
  return body;
}

/** True when the body changes something (the API refuses an update without a production change). */
export const hasProductionChange = (body: Record<string, unknown>) =>
  'fulfilmentStatus' in body || 'productionAt' in body || 'makerId' in body;

/** True when an open cake can still move or be rescheduled. */
export const canChangeProduction = (pickup: Row) =>
  pickup.kind === 'CAKE' &&
  orderStatus(pickup) === 'OPEN' &&
  PRODUCTION_STAGES.includes(fulfilmentStatus(pickup) as never);

/** The balance left for pickup after a deposit typed at the till, in cents (never negative). */
export function depositBalance(total: unknown, deposit: unknown): bigint {
  const due = serverCents(total) - serverCents(deposit);
  return due > 0n ? due : 0n;
}

/**
 * True when a cake cannot be collected yet: the API requires a structured cake (one booked with cake details) to be
 * READY. A legacy cake's `cake` carries only the schedule and maker, and stays collectable.
 */
export function awaitsProduction(row: Row): boolean {
  if (row.kind !== 'CAKE' || orderStatus(row) !== 'OPEN') return false;
  const cake = (row as CakePickup).cake;
  const structured = !!cake && Object.keys(cake).some((key) => key !== 'production_at' && key !== 'maker_id');
  return structured && fulfilmentStatus(row) !== 'READY';
}
