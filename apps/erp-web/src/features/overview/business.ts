import type { BakerySummary, BranchesSummary, Row, User, WasteSummary } from '../../lib/api';
import { fmt, num } from '../../lib/format';
import { isStockedType } from '../products/itemMaster';
import { canNavigate, pageModule } from '../subscription/modules';
import type { CalendarDay } from '../pos/cakeOrders';

/**
 * The overview of a workspace without the Manufacturing module (a shop, bakery or trading business): what it shows is
 * derived here from data the workspace already reads, so the page stays a thin layout.
 */

/** Today's till takings from `GET /pos/reports/summary` days (one row per day and register). */
export function salesTotals(days: Row[] | undefined) {
  return (days ?? []).reduce(
    (total, day) => ({ net: total.net + num(day.net_sales), receipts: total.receipts + num(day.receipts) }),
    { net: 0, receipts: 0 },
  );
}

/** Active stocked products at or below their safety stock, the emptiest first (from `/api/state` items). */
export function lowStock(items: Row[] | undefined): Row[] {
  return (items ?? [])
    .filter(
      (item) =>
        item.active !== false &&
        isStockedType(item.type) &&
        num(item.reorder_level) > 0 &&
        num(item.available) <= num(item.reorder_level),
    )
    .sort((a, b) => num(a.available) / num(a.reorder_level) - num(b.available) / num(b.reorder_level));
}

/** Cake orders to collect on `day` and the day after, from `GET /pos/pickups/calendar`. */
export function cakesDue(days: CalendarDay[] | undefined, day: string, tomorrow: string) {
  const of = (date: string) => days?.find((d) => d.date === date);
  return {
    today: num(of(day)?.cakes),
    tomorrow: num(of(tomorrow)?.cakes),
    ready: num(of(day)?.ready) + num(of(tomorrow)?.ready),
  };
}

/** The shortcuts of the business overview, only those the user may open. */
export const BUSINESS_LINKS = [
  { path: '/pos', label: 'Point of sale', roles: ['ADMIN', 'SALES', 'FINANCE', 'CASHIER'] },
  { path: '/products', label: 'Products & materials', roles: ['ADMIN', 'PLANNER', 'WAREHOUSE'] },
  { path: '/inventory', label: 'Inventory' },
  { path: '/accounting', label: 'Accounting', roles: ['ADMIN', 'FINANCE'] },
].map((link) => ({ ...link, module: pageModule(link.path) }));

export function businessLinks(user: User) {
  return BUSINESS_LINKS.filter((link) => canNavigate(user, link));
}

/** V132: the active branches the overview filters by, or none in simple mode (one branch: no filter is shown). */
export function branchChoices(branches: BranchesSummary | undefined) {
  if (!branches || branches.simple) return [];
  return branches.list.filter((b) => b.active);
}

/** V132: the overview's branch line: tomorrow's branch orders still to submit and the transfers on the road. */
export function branchLine(branches: BranchesSummary | undefined) {
  if (!branches || branches.simple) return null;
  const drafts = num(branches.orders_tomorrow.find((o) => o.status === 'DRAFT')?.n);
  const submitted = num(branches.orders_tomorrow.find((o) => o.status === 'SUBMITTED')?.n);
  const transit = num(branches.in_transit);
  if (!drafts && !submitted && !transit) return null;
  const parts = [];
  if (submitted) parts.push(`${fmt(submitted)} branch ${submitted === 1 ? 'order' : 'orders'} for tomorrow`);
  if (drafts) parts.push(`${fmt(drafts)} still in draft`);
  if (transit) parts.push(`${fmt(transit)} ${transit === 1 ? 'transfer' : 'transfers'} in transit`);
  return { title: 'Branches', body: parts.join(' · '), tone: drafts || transit ? 'amber' : 'neutral' };
}

/** V125: the bake plan and margins pages the overview links to (their routes' roles). */
export const BAKERY_LINKS = [
  { path: '/bake-plan', roles: ['ADMIN', 'PLANNER', 'SALES'] },
  { path: '/margins', roles: ['ADMIN', 'PLANNER', 'SALES', 'FINANCE'] },
].map((link) => ({ ...link, module: pageModule(link.path) }));

/** V128: the waste page the overview's expiry card links to (its route's roles). */
export const WASTE_LINK = {
  path: '/waste',
  roles: ['ADMIN', 'SALES', 'PLANNER', 'FINANCE'],
  module: pageModule('/waste'),
};

/**
 * The overview's expiry card from the `waste` state key: the cost of the stock that expires this week ("Rs. 4,200 of
 * stock expires this week") and what has already expired; null when there is none or the user cannot open the page.
 */
export function expiryCard(waste: WasteSummary | null | undefined, user: User) {
  const e = waste?.expiring;
  if (!e || !canNavigate(user, WASTE_LINK) || !(num(e.week_lots) || num(e.expired_lots))) return null;
  const expired = num(e.expired_lots);
  return {
    value: `Rs. ${fmt(e.week_value, 0)}`,
    note:
      `of stock expires this week (${count(num(e.week_lots), 'lot', 'lots')})` +
      (expired ? ` · ${count(expired, 'lot', 'lots')} already expired` : ''),
    tone: 'amber',
  };
}

const count = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/**
 * The bakery lines of the business overview from the `bakery` state key: tomorrow's bake and the products below their
 * target margin, each linking to its page; only the pages the user may open.
 */
export function bakeryLines(bakery: BakerySummary | null | undefined, user: User) {
  if (!bakery) return [];
  const open = (path: string) => BAKERY_LINKS.some((link) => link.path === path && canNavigate(user, link));
  const lines: { key: string; title: string; body: string; action: string; path: string; tone: string }[] =
    [];
  const t = bakery.tomorrow;
  if (open('/bake-plan')) {
    const short = num(t.ingredients_short);
    lines.push({
      key: 'bake-plan',
      path: '/bake-plan',
      tone: short ? 'amber' : 'blue',
      title:
        t.status === 'NO_WAREHOUSE'
          ? "Tomorrow's bake: choose the shop to bake into"
          : `Tomorrow's bake: ${count(num(t.products), 'product', 'products')} · ${
              short ? `${count(short, 'ingredient', 'ingredients')} short` : 'all ingredients in stock'
            }`,
      body:
        (t.calendar ? `${t.calendar}. ` : '') +
        (t.status === 'CONFIRMED'
          ? 'The plan is confirmed; print the baker’s sheet.'
          : t.status === 'BAKED'
            ? 'Already baked.'
            : 'Suggested from the sales of the same weekday and the cake orders due.'),
      action: t.status === 'SUGGESTED' ? 'Review and confirm' : 'Open the bake plan',
    });
  }
  if (open('/margins') && num(bakery.below_margin) > 0) {
    lines.push({
      key: 'margins',
      path: '/margins',
      tone: 'amber',
      title: `${count(num(bakery.below_margin), 'product', 'products')} below target margin`,
      body: 'An ingredient price moved. Check the cost or try a new price.',
      action: 'Open margins',
    });
  }
  return lines;
}
