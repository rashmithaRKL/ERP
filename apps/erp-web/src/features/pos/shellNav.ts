import type { PosView } from './api';

/**
 * The sections under the till route, selected through `?panel=`.
 */
export const POS_PANELS = ['parked', 'pickups', 'reservations', 'return', 'shift'] as const;
export type PosPanel = (typeof POS_PANELS)[number];

export const SESSION_FILTERS = ['open', 'review', 'stale', 'closed', 'all'] as const;
export type SessionFilter = (typeof SESSION_FILTERS)[number];

export function sessionFilter(raw: string | null): SessionFilter {
  return SESSION_FILTERS.find((filter) => filter === raw) ?? 'open';
}

export type PosNavKey = 'sale' | PosPanel | Exclude<PosView, 'till'>;

export type PosNavItem = {
  key: PosNavKey;
  label: string;
  /** The `?tab=` the item shows. */
  tab: PosView;
  /** The cashier section it selects, if any. */
  panel: PosPanel | null;
};

const tillSection = (key: 'sale' | PosPanel, label: string): PosNavItem => ({
  key,
  label,
  tab: 'till',
  panel: key === 'sale' ? null : key,
});
const pageSection = (key: Exclude<PosView, 'till'>, label: string): PosNavItem => ({
  key,
  label,
  tab: key,
  panel: null,
});

/** `?panel=` read from the URL: one of the known panels, else none. */
export function posPanel(raw: string | null | undefined): PosPanel | null {
  return (POS_PANELS as readonly string[]).includes(raw ?? '') ? (raw as PosPanel) : null;
}

/** Admins land on their overview, but existing links to a cashier panel still open checkout. */
export function posView(views: readonly PosView[], tab: string | null, panel: string | null): PosView {
  const explicitView = views.find((view) => view === tab);
  if (explicitView) return explicitView;
  if (posPanel(panel) && views.includes('till')) return 'till';
  return views[0] ?? 'till';
}

/**
 * The tabs a role sees, from its views (`posViews(can)`): the till's items only with the till, Receipts with the
 * readers, and the back-office views (sessions, price book, registers, reports) for SALES, FINANCE and ADMIN.
 */
export function posNavItems(views: readonly PosView[]): PosNavItem[] {
  const items: PosNavItem[] = [];
  const admin = views.includes('overview');
  const till = views.includes('till');
  if (admin) items.push(pageSection('overview', 'POS overview'));
  if (till) {
    items.push(
      tillSection('sale', admin ? 'Open checkout' : 'New sale'),
      tillSection('parked', 'Parked bills'),
    );
  }
  if (till) items.push(tillSection('pickups', 'Cake orders'), tillSection('reservations', 'Reservations'));
  if (views.includes('receipts')) items.push(pageSection('receipts', 'Receipts'));
  if (till) items.push(tillSection('return', 'Returns'), tillSection('shift', 'My shift'));
  if (views.includes('sessions')) items.push(pageSection('sessions', admin ? 'Cashier shifts' : 'Sessions'));
  if (views.includes('pickup-monitor'))
    items.push(pageSection('pickup-monitor', admin ? 'Orders & pickups' : 'Pickup monitor'));
  if (views.includes('prices'))
    items.push(pageSection('prices', admin ? 'Prices & shortcuts' : 'Price book'));
  if (views.includes('setup'))
    items.push(pageSection('setup', admin ? 'POS settings' : 'Registers & payments'));
  if (views.includes('reports')) items.push(pageSection('reports', admin ? 'Sales reports' : 'Reports'));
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
