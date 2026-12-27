import type { User } from '../../lib/api';
import type { LastApplied, PackageCard } from '../industry/industry';

export const START = '/admin/start-pack';

/** Where Settings → Shop type opens (the first-run card and the Shop type links point here). */
export const SHOP_TYPE_PATH = '/settings?tab=shop-type';

export type ShopFeature = { code: string; label: string; description: string; pages: string[]; on: boolean };

export type StartPackRole = { key: string; label: string; role: string; description?: string | null };

export type ShopProfileRow = {
  type: string;
  package: string;
  version: string;
  name: string;
  application_id: string | null;
  features: string[];
  overview_cards: string[];
  receipt_header: string;
  receipt_footer: string;
  roles: StartPackRole[];
  applied_at: string;
  updated_at: string;
};

export type ShopPack = PackageCard & { lastApplied: LastApplied | null };

export type SampleItem = { id: string; sku: string; name: string; package_name: string; applied_at: string };

export type StartPackOverview = {
  profile: ShopProfileRow | null;
  features: ShopFeature[];
  overviewCards: string[];
  chosenCards: string[];
  packs: ShopPack[];
  samples: { active: number; items: SampleItem[] };
  firstRun: boolean;
};

export type SamplesRemoved = {
  removed: number;
  prices_ended: number;
  quick_keys_removed: number;
  skus: string[];
};

/** The overview cards of the business overview, in the order it shows them. */
export const CARD_LABEL: Record<string, string> = {
  SALES_TODAY: 'Sales today',
  OPEN_SHIFTS: 'Open shifts',
  CAKE_ORDERS: 'Cake orders due',
  BANK_TRANSFERS: 'Bank transfers to verify',
  EXPIRING: 'Expiring this week',
  LOW_STOCK: 'Low stock',
  REVENUE: 'Sales revenue',
  SHOP_SERVER: 'Shop server',
};

export const cardLabel = (code: string) => CARD_LABEL[code] ?? code;

/** Whether the business overview shows `card`: every card until a shop type chooses them. */
export function showsCard(user: User, card: string) {
  return !user.shop || user.shop.overviewCards.includes(card);
}

/** Adds or removes `code`, keeping the order of `all`. */
export function toggleIn(list: string[], code: string, all: string[]) {
  const next = list.includes(code) ? list.filter((c) => c !== code) : [...list, code];
  return all.filter((c) => next.includes(c));
}

/** "23 sample products, 14 categories, a till and 2 expiry alerts" for a pack card. */
export function packSummary(contents: Record<string, number>) {
  const parts: string[] = [];
  const n = (section: string) => contents[section] ?? 0;
  if (n('ITEMS')) parts.push(`${n('ITEMS')} sample ${n('ITEMS') === 1 ? 'product' : 'products'}`);
  if (n('CATEGORIES')) parts.push(`${n('CATEGORIES')} ${n('CATEGORIES') === 1 ? 'category' : 'categories'}`);
  if (n('UNITS')) parts.push(`${n('UNITS')} ${n('UNITS') === 1 ? 'unit' : 'units'}`);
  if (n('TILL')) parts.push('a till with its receipt');
  if (n('EXPIRY_ALERTS'))
    parts.push(`${n('EXPIRY_ALERTS')} expiry ${n('EXPIRY_ALERTS') === 1 ? 'alert' : 'alerts'}`);
  return parts.join(', ');
}

/** Whether the features or cards differ from the saved profile (the Save button). */
export function changed(profile: ShopProfileRow | null, features: string[], cards: string[]) {
  if (!profile) return false;
  const same = (a: string[], b: string[]) => a.length === b.length && a.every((x) => b.includes(x));
  return !same(profile.features, features) || !same(profile.overview_cards, cards);
}
