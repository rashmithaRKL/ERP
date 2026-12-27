import type { PosView } from './api';
import type { ShopText } from '../i18n/shop/keys';

/**
 * The sections under the till route, selected through `?panel=`.
 */
export const POS_PANELS = ['parked', 'pickups', 'reservations', 'return', 'shift', 'courier'] as const;
export type PosPanel = (typeof POS_PANELS)[number];

export const SESSION_FILTERS = ['open', 'review', 'stale', 'closed', 'all'] as const;
export type SessionFilter = (typeof SESSION_FILTERS)[number];

export function sessionFilter(raw: string | null): SessionFilter {
  return SESSION_FILTERS.find((filter) => filter === raw) ?? 'open';
}

export type PosNavKey = 'sale' | PosPanel | Exclude<PosView, 'till'>;

export type PosNavItem = {
  key: PosNavKey;
  /** English key of the shop catalogs; the navigation shows it through `t`. */
  label: ShopText;
  /** The `?tab=` the item shows. */
  tab: PosView;
  /** The cashier section it selects, if any. */
  panel: PosPanel | null;
};

const tillSection = (key: 'sale' | PosPanel, label: ShopText): PosNavItem => ({
  key,
  label,
  tab: 'till',
  panel: key === 'sale' ? null : key,
});
const pageSection = (key: Exclude<PosView, 'till'>, label: ShopText): PosNavItem => ({
  key,
  label,
  tab: key,
  panel: null,
});

/** `?panel=` read from the URL: one of the known panels, else none. */
export function posPanel(raw: string | null | undefined): PosPanel | null {
  return (POS_PANELS as readonly string[]).includes(raw ?? '') ? (raw as PosPanel) : null;
}

/**
 * The tabs a role sees, from its views (`posViews(can)`): the till's items only with the till, Receipts with the
 * readers, and the back-office views (sessions, price book, registers, reports) for SALES, FINANCE and ADMIN.
 */
export function posNavItems(views: readonly PosView[], cod = false): PosNavItem[] {
  const items: PosNavItem[] = [];
  const till = views.includes('till');
  if (till) items.push(tillSection('sale', 'New sale'), tillSection('parked', 'Parked bills'));
  if (till) items.push(tillSection('pickups', 'Cake orders'), tillSection('reservations', 'Reservations'));
  if (views.includes('receipts')) items.push(pageSection('receipts', 'Receipts'));
  if (till) items.push(tillSection('return', 'Returns'), tillSection('shift', 'My shift'));
  // V116: courier cash-in at the till, once the server records cash on delivery.
  if (till && cod) items.push(tillSection('courier', 'Courier cash-in'));
  if (views.includes('sessions')) items.push(pageSection('sessions', 'Sessions'));
  if (views.includes('pickup-monitor')) items.push(pageSection('pickup-monitor', 'Pickup monitor'));
  if (views.includes('cake-calendar')) items.push(pageSection('cake-calendar', 'Cake calendar'));
  if (views.includes('online-cakes')) items.push(pageSection('online-cakes', 'Online cakes'));
  if (views.includes('deliveries')) items.push(pageSection('deliveries', 'Deliveries'));
  if (views.includes('cod-outstanding')) items.push(pageSection('cod-outstanding', 'COD outstanding'));
  if (views.includes('bank-transfers')) items.push(pageSection('bank-transfers', 'Bank transfers'));
  if (views.includes('online-payments')) items.push(pageSection('online-payments', 'Online payments'));
  if (views.includes('card-settlements')) items.push(pageSection('card-settlements', 'Card settlements'));
  if (views.includes('prices')) items.push(pageSection('prices', 'Price book'));
  if (views.includes('setup')) items.push(pageSection('setup', 'Registers & payments'));
  if (views.includes('reports')) items.push(pageSection('reports', 'Reports'));
  return items;
}

/** The highlighted cashier section or back-office view. */
export function activeNavKey(tab: PosView, panel: PosPanel | null): PosNavKey {
  if (tab !== 'till') return tab;
  return panel ?? 'sale';
}

/** The URL change an item makes (`null` removes a parameter; the first view is the page's default tab). */
export function navChange(
  item: PosNavItem,
  defaultTab: PosView,
): { tab: string | null; panel: string | null } {
  return { tab: item.tab === defaultTab ? null : item.tab, panel: item.panel };
}
