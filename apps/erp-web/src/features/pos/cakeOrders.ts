import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { serverCents } from '../receivables/money';
import { MANAGERS, TILL_ROLES } from './api';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';
import type { Locale } from '../i18n/locale';

/** V115: the cake details a booking carries (`cake` on every pickup read; null for a reservation). */
export type CakeDetails = {
  event?: string | null;
  production_at: string | null;
  design?: string | null;
  flavour?: string | null;
  size?: string | null;
  allergens?: string | null;
  maker_id: string | null;
  maker_name?: string | null;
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
/** `label` is an English key of the shop catalogs (an unknown code falls back on its own words). */
type Status = { label: ShopText; tone: Tone };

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
  PARTIALLY_COLLECTED: { label: 'partly collected', tone: 'blue' },
  COLLECTED: { label: 'collected', tone: 'green' },
  RELEASED: { label: 'released', tone: 'gray' },
};

export const PAYMENT_STATUS: Record<string, Status> = {
  UNPAID: { label: 'unpaid', tone: 'red' },
  DEPOSIT_PAID: { label: 'deposit paid', tone: 'amber' },
  PAID: { label: 'paid', tone: 'green' },
  CREDIT_AVAILABLE: { label: 'deposit held as credit', tone: 'violet' },
  CREDIT_USED: { label: 'credit used', tone: 'gray' },
  REFUNDED: { label: 'refunded', tone: 'gray' },
  NO_PAYMENT: { label: 'no payment', tone: 'gray' },
};

/** The cake production stages in order; a cake moves one step at a time. */
export const PRODUCTION_STAGES = ['AWAITING_PRODUCTION', 'IN_PRODUCTION', 'READY'] as const;

export function nextStage(stage: unknown): string | null {
  const index = PRODUCTION_STAGES.indexOf(text(stage) as (typeof PRODUCTION_STAGES)[number]);
  return index >= 0 && index < PRODUCTION_STAGES.length - 1 ? PRODUCTION_STAGES[index + 1] : null;
}

export const STAGE_ACTION: Record<string, ShopText> = {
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

/** What the customer still owes on an open booking (never negative), in cents: the server's `balance_due` when sent. */
export function balanceDueCents(row: Row): bigint {
  if (row.balance_due !== undefined && row.balance_due !== null) return serverCents(row.balance_due);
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

export function statusOf(map: Record<string, Status>, code: string): { label: string; tone: Tone } {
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

/** `2026-12-24T09:30` as `24 Dec 09:30` (month names in the screen's language); empty stays empty. */
export function localTime(value: unknown, locale?: Locale) {
  const raw = text(value);
  if (!raw) return '';
  const [day, time = ''] = raw.split('T');
  const tag = locale === 'si-LK' || locale === 'ta-LK' ? locale : 'en-GB';
  const label = new Date(day + 'T12:00:00Z').toLocaleDateString(tag, {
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

/** V115 detail read: one saved cart line with its booked, collected, released and remaining quantities. */
export type PickupLine = {
  line_id: number;
  kind: 'ITEM' | 'CHARGE';
  sku?: string | null;
  name: string;
  unit?: string | null;
  booked_quantity: number;
  collected_quantity: number;
  released_quantity: number;
  remaining_quantity: number;
  booked_amount?: number | null;
};

export type PickupSelection = { lineId: number; quantity: string };

const QUANTITY = /^\d+(\.\d{1,6})?$/;

/**
 * The lines a partial collection takes, from the quantities typed per line (blank or 0 = not now). Only item lines with
 * units remaining; at most six decimals; never more than remains. An error names the first bad line.
 */
export function pickupSelection(
  lines: PickupLine[],
  typed: Record<number, string>,
  t: Translate = englishText,
): { selection: PickupSelection[]; error: string } {
  const selection: PickupSelection[] = [];
  for (const line of lines) {
    const raw = (typed[line.line_id] ?? '').trim();
    if (!raw || Number(raw) === 0) continue;
    if (line.kind !== 'ITEM')
      return { selection: [], error: t('{item} is collected with the last items.', { item: line.name }) };
    if (!QUANTITY.test(raw))
      return {
        selection: [],
        error: t('Enter a quantity for {item} with up to six decimals.', { item: line.name }),
      };
    if (Number(raw) > Number(line.remaining_quantity))
      return {
        selection: [],
        error: t('Only {quantity} of {item} remain.', { quantity: line.remaining_quantity, item: line.name }),
      };
    selection.push({ lineId: line.line_id, quantity: raw });
  }
  if (!selection.length) return { selection, error: t('Enter the quantity the customer takes now.') };
  return { selection, error: '' };
}

/** `pickupLines` for the till quote: `1:2,3:0.5`. */
export const pickupLinesParam = (selection: PickupSelection[]) =>
  selection.map((line) => `${line.lineId}:${line.quantity}`).join(',');

/** True for an open reservation that can be collected in parts (cake orders are always collected whole). */
export const canCollectInParts = (row: Row) => row.kind === 'RESERVATION' && orderStatus(row) === 'OPEN';

/** V115 `GET /pos/pickups/calendar`: one zero-filled summary per day. */
export type CalendarDay = {
  date: string;
  cakes: number;
  reservations: number;
  production: number;
  awaiting_production: number;
  in_production: number;
  ready: number;
  collected: number;
  expiring: number;
  balance_due: number;
};

/** The words under a calendar day heading, for example `3 cakes · 1 ready · 2 reservations`. */
export function daySummary(day: CalendarDay | undefined, t: Translate = englishText) {
  if (!day) return '';
  const parts = [
    day.production === 1 ? t('1 cake to make') : t('{count} cakes to make', { count: day.production }),
  ];
  if (day.ready) parts.push(t('{count} ready', { count: day.ready }));
  if (day.cakes)
    parts.push(day.cakes === 1 ? t('1 cake pickup') : t('{count} cake pickups', { count: day.cakes }));
  if (day.reservations)
    parts.push(
      day.reservations === 1 ? t('1 reservation') : t('{count} reservations', { count: day.reservations }),
    );
  if (day.collected) parts.push(t('{count} collected', { count: day.collected }));
  if (day.expiring) parts.push(t('{count} expiring', { count: day.expiring }));
  return parts.join(' · ');
}

/** The maker's name: the server's `maker_name`, else the register users' list, else blank. */
export function makerName(cake: CakeDetails | null | undefined, users?: Row[], t: Translate = englishText) {
  if (!cake?.maker_id) return '';
  if (cake.maker_name) return cake.maker_name;
  const user = users?.find((candidate) => candidate.id === cake.maker_id);
  return user ? text(user.name) : t('Assigned');
}
