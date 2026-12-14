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
  /** Terminal items sit at the top of the navigation, back-office views below them. */
  group: 'terminal' | 'office';
  /** The `?tab=` the item shows. */
  tab: PosView;
  /** The cashier section it selects, if any. */
  panel: PosPanel | null;
};

const terminal = (key: 'sale' | PosPanel, label: string): PosNavItem => ({
  key,
  label,
  group: 'terminal',
  tab: 'till',
  panel: key === 'sale' ? null : key,
});
const office = (key: Exclude<PosView, 'till'>, label: string): PosNavItem => ({
  key,
  label,
  group: key === 'receipts' ? 'terminal' : 'office',
  tab: key,
  panel: null,
});

/** `?panel=` read from the URL: one of the known panels, else none. */
export function posPanel(raw: string | null | undefined): PosPanel | null {
  return (POS_PANELS as readonly string[]).includes(raw ?? '') ? (raw as PosPanel) : null;
}

/**
 * The navigation a role sees, from its views (`posViews(can)`): the till's items only with the till, Receipts with the
 * readers, and the back-office views (sessions, price book, registers, reports) for SALES, FINANCE and ADMIN.
 */
export function posNavItems(views: readonly PosView[]): PosNavItem[] {
  const items: PosNavItem[] = [];
  const till = views.includes('till');
  if (till) items.push(terminal('sale', 'New sale'), terminal('parked', 'Parked bills'));
  if (till) items.push(terminal('pickups', 'Cake orders'), terminal('reservations', 'Reservations'));
  if (views.includes('receipts')) items.push(office('receipts', 'Receipts'));
  if (till) items.push(terminal('return', 'Returns'), terminal('shift', 'My shift'));
  if (views.includes('sessions')) items.push(office('sessions', 'Sessions'));
  if (views.includes('prices')) items.push(office('prices', 'Price book & quick keys'));
  if (views.includes('setup')) items.push(office('setup', 'Registers & payments'));
  if (views.includes('reports')) items.push(office('reports', 'Reports'));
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
