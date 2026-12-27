import type { BakerySummary, BranchesSummary, Row, User, WasteSummary } from '../../lib/api';
import { fmt, num } from '../../lib/format';
import { isStockedType } from '../products/itemMaster';
import { canNavigate, pageModule } from '../subscription/modules';
import type { CalendarDay } from '../pos/cakeOrders';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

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
export const BUSINESS_LINKS: { path: string; label: ShopText; roles?: string[] }[] = [
  { path: '/pos', label: 'Point of sale', roles: ['ADMIN', 'SALES', 'FINANCE', 'CASHIER'] },
  { path: '/products', label: 'Products & materials', roles: ['ADMIN', 'PLANNER', 'WAREHOUSE'] },
  { path: '/inventory', label: 'Inventory' },
  { path: '/accounting', label: 'Accounting', roles: ['ADMIN', 'FINANCE'] },
];

const LINKS = BUSINESS_LINKS.map((link) => ({ ...link, module: pageModule(link.path) }));

export function businessLinks(user: User) {
  return LINKS.filter((link) => canNavigate(user, link));
}

/** V132: the active branches the overview filters by, or none in simple mode (one branch: no filter is shown). */
export function branchChoices(branches: BranchesSummary | undefined) {
  if (!branches || branches.simple) return [];
  return branches.list.filter((b) => b.active);
}

/** V132: the overview's branch line: tomorrow's branch orders still to submit and the transfers on the road. */
export function branchLine(branches: BranchesSummary | undefined, t: Translate = englishText) {
  if (!branches || branches.simple) return null;
  const drafts = num(branches.orders_tomorrow.find((o) => o.status === 'DRAFT')?.n);
  const submitted = num(branches.orders_tomorrow.find((o) => o.status === 'SUBMITTED')?.n);
  const transit = num(branches.in_transit);
  if (!drafts && !submitted && !transit) return null;
  const parts = [];
  if (submitted)
    parts.push(
      submitted === 1
        ? t('1 branch order for tomorrow')
        : t('{count} branch orders for tomorrow', { count: fmt(submitted) }),
    );
  if (drafts) parts.push(t('{count} still in draft', { count: fmt(drafts) }));
  if (transit)
    parts.push(
      transit === 1 ? t('1 transfer in transit') : t('{count} transfers in transit', { count: fmt(transit) }),
    );
  return { title: t('Branches'), body: parts.join(' · '), tone: drafts || transit ? 'amber' : 'neutral' };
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
export function expiryCard(waste: WasteSummary | null | undefined, user: User, t: Translate = englishText) {
  const e = waste?.expiring;
  if (!e || !canNavigate(user, WASTE_LINK) || !(num(e.week_lots) || num(e.expired_lots))) return null;
  const expired = num(e.expired_lots);
  const lots = num(e.week_lots);
  return {
    value: `Rs. ${fmt(e.week_value, 0)}`,
    note:
      (lots === 1
        ? t('of stock expires this week (1 lot)')
        : t('of stock expires this week ({count} lots)', { count: lots })) +
      (expired
        ? ` · ${expired === 1 ? t('1 lot already expired') : t('{count} lots already expired', { count: expired })}`
        : ''),
    tone: 'amber',
  };
}

/**
 * The bakery lines of the business overview from the `bakery` state key: tomorrow's bake and the products below their
 * target margin, each linking to its page; only the pages the user may open.
 */
export function bakeryLines(
  bakery: BakerySummary | null | undefined,
  user: User,
  t: Translate = englishText,
) {
  if (!bakery) return [];
  const open = (path: string) => BAKERY_LINKS.some((link) => link.path === path && canNavigate(user, link));
  const lines: { key: string; title: string; body: string; action: string; path: string; tone: string }[] =
    [];
  const next = bakery.tomorrow;
  if (open('/bake-plan')) {
    const short = num(next.ingredients_short);
    const products = num(next.products);
    lines.push({
      key: 'bake-plan',
      path: '/bake-plan',
      tone: short ? 'amber' : 'blue',
      title:
        next.status === 'NO_WAREHOUSE'
          ? t("Tomorrow's bake: choose the shop to bake into")
          : `${
              products === 1
                ? t("Tomorrow's bake: 1 product")
                : t("Tomorrow's bake: {count} products", { count: products })
            } · ${
              short
                ? short === 1
                  ? t('1 ingredient short')
                  : t('{count} ingredients short', { count: short })
                : t('all ingredients in stock')
            }`,
      body:
        (next.calendar ? `${next.calendar}. ` : '') +
        (next.status === 'CONFIRMED'
          ? t('The plan is confirmed; print the baker’s sheet.')
          : next.status === 'BAKED'
            ? t('Already baked.')
            : t('Suggested from the sales of the same weekday and the cake orders due.')),
      action: next.status === 'SUGGESTED' ? t('Review and confirm') : t('Open the bake plan'),
    });
  }
  const below = num(bakery.below_margin);
  if (open('/margins') && below > 0) {
    lines.push({
      key: 'margins',
      path: '/margins',
      tone: 'amber',
      title:
        below === 1
          ? t('1 product below target margin')
          : t('{count} products below target margin', { count: below }),
      body: t('An ingredient price moved. Check the cost or try a new price.'),
      action: t('Open margins'),
    });
  }
  return lines;
}
