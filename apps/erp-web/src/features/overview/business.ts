import type { Row, User } from '../../lib/api';
import { num } from '../../lib/format';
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
