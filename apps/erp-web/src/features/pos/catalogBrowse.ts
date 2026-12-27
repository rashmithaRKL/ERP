import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { toMicros } from './cart';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';

/**
 * Retail browsing on the till (Bakery POS Phase 2): instant search ranking, categories with subcategories, variant
 * families and live stock. Catalog rows come from `GET /pos/catalog`; the V104 retail fields (`type`, `brand`,
 * `category`, `subcategory`, `availability`, variant fields) are read when the server sends them and are optional, so
 * this works before and after V104. Without them the till uses `GET /pos/insights/details` (item categories, variant
 * families and stock that exist since V4 and V84) and, last, the manager's quick-key categories.
 */

/** Stock and browse attributes of one item (`GET /pos/insights/details`). */
export type ItemDetail = {
  item_id: string;
  sku?: string;
  uom?: string;
  reorder_level?: unknown;
  category?: string | null;
  subcategory?: string | null;
  family_id?: string | null;
  family?: string | null;
  variant?: Record<string, unknown>;
  variant_label?: string | null;
  /** Base quantity checkout can sell today (released, unexpired, unreserved). */
  sellable?: unknown;
  /** Base quantity left only in expired lots (never sold). */
  expired?: unknown;
  /** Selling-unit factors (`box` → 50 base units). */
  units?: Record<string, unknown>;
};

export type Details = Map<string, ItemDetail>;

const lower = (value: unknown) => text(value).toLowerCase();
const num = (value: unknown): number | null => {
  if (value === null || value === undefined || value === '') return null;
  const n = Number(value);
  return Number.isFinite(n) ? n : null;
};

/** The row's identity (an item in a unit, or a charge). */
export const rowKey = (row: Row) =>
  `${text(row.kind) || (row.item_id ? 'ITEM' : 'CHARGE')}:${text(row.item_id || row.charge_code)}:${text(row.unit)}`;

// ------------------------------------------------------------------ search ranking

/**
 * How well a row matches what the cashier typed (higher first; 0 = no match). Exact SKU or barcode beats a SKU prefix,
 * then a name prefix, a word prefix, the brand, and text anywhere. Every word of a multi-word query must match.
 */
export function searchScore(row: Row, query: string): number {
  const q = query.trim().toLowerCase();
  if (!q) return 1;
  const sku = lower(row.sku || row.charge_code);
  const name = lower(row.name || row.label);
  const brand = lower(row.brand);
  const barcode = lower(row.barcode);
  if (barcode && barcode === q) return 1000;
  if (sku === q) return 950;
  if (sku.startsWith(q)) return 800;
  if (name === q) return 760;
  if (name.startsWith(q)) return 700;
  const words = name.split(/[^\p{L}\p{N}]+/u).filter(Boolean);
  if (words.some((w) => w.startsWith(q))) return 600;
  if (brand && brand === q) return 560;
  if (brand && brand.startsWith(q)) return 520;
  if (name.includes(q)) return 400;
  if (sku.includes(q)) return 350;
  if (brand && brand.includes(q)) return 300;
  const tokens = q.split(/\s+/).filter(Boolean);
  if (tokens.length > 1) {
    const haystack = `${name} ${sku} ${brand}`;
    if (tokens.every((t) => haystack.includes(t))) return 250;
  }
  return 0;
}

/**
 * Rows ranked for the query. `serverMatched` rows came back from the server's search (which also matches barcodes
 * the row does not carry), so they stay even without a text match, after the text matches.
 */
export function rankRows(rows: Row[], query: string, serverMatched = false): Row[] {
  const q = query.trim();
  if (!q) return rows;
  return rows
    .map((row, index) => ({ row, index, score: searchScore(row, q) || (serverMatched ? 100 : 0) }))
    .filter((r) => r.score > 0)
    .sort(
      (a, b) =>
        b.score - a.score ||
        text(a.row.name).length - text(b.row.name).length ||
        text(a.row.name).localeCompare(text(b.row.name)) ||
        a.index - b.index,
    )
    .map((r) => r.row);
}

/**
 * Instant results: matches among the rows already on the till (the unfiltered catalog page), merged with the server's
 * search results when they arrive (server rows win, no duplicates), best match first.
 */
export function mergeResults(local: Row[], server: Row[] | undefined, query: string): Row[] {
  const seen = new Set<string>();
  const all: Row[] = [];
  for (const row of [...(server ?? []), ...local]) {
    const key = rowKey(row);
    if (seen.has(key)) continue;
    seen.add(key);
    all.push(row);
  }
  const serverKeys = new Set((server ?? []).map(rowKey));
  const ranked = rankRows(all, query, false);
  const rankedKeys = new Set(ranked.map(rowKey));
  // Server matches without a text match (barcode hits) follow the text matches.
  return [...ranked, ...all.filter((r) => serverKeys.has(rowKey(r)) && !rankedKeys.has(rowKey(r)))];
}

// ------------------------------------------------------------------ categories and subcategories

/** A row's category and subcategory: the V104 fields when present, else the item's category from the details. */
export function rowCategory(row: Row, details: Details): { category: string; subcategory: string } {
  const detail = row.item_id ? details.get(text(row.item_id)) : undefined;
  return {
    category: text(row.category) || text(detail?.category),
    subcategory: text(row.subcategory) || text(detail?.subcategory),
  };
}

export type CategoryNode = { name: string; count: number; subcategories: { name: string; count: number }[] };

/** Product categories of the rows, each with its subcategories (alphabetical; rows without one are left out). */
export function categoryTree(rows: Row[], details: Details): CategoryNode[] {
  const tree = new Map<string, Map<string, number>>();
  const counts = new Map<string, number>();
  for (const row of rows) {
    const { category, subcategory } = rowCategory(row, details);
    if (!category) continue;
    counts.set(category, (counts.get(category) ?? 0) + 1);
    const subs = tree.get(category) ?? new Map<string, number>();
    if (subcategory) subs.set(subcategory, (subs.get(subcategory) ?? 0) + 1);
    tree.set(category, subs);
  }
  return [...tree.entries()]
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([name, subs]) => ({
      name,
      count: counts.get(name) ?? 0,
      subcategories: [...subs.entries()]
        .sort(([a], [b]) => a.localeCompare(b))
        .map(([sub, count]) => ({ name: sub, count })),
    }));
}

/** Rows in a category, and in one of its subcategories when `subcategory` is given. */
export function inCategory(rows: Row[], details: Details, category: string, subcategory = ''): Row[] {
  return rows.filter((row) => {
    const at = rowCategory(row, details);
    return at.category === category && (!subcategory || at.subcategory === subcategory);
  });
}

// ------------------------------------------------------------------ variants (size, colour, flavour) and packs

const AXIS_FIELDS: [field: string, axis: string][] = [
  ['size', 'Size'],
  ['colour', 'Colour'],
  ['color', 'Colour'],
  ['flavour', 'Flavour'],
  ['flavor', 'Flavour'],
];

/** The row's variant attributes: V104 fields (`variant` object, or size/colour/flavour), else the item family's. */
export function variantOf(row: Row, details: Details): Record<string, string> {
  const out: Record<string, string> = {};
  const add = (attributes: unknown) => {
    if (attributes && typeof attributes === 'object' && !Array.isArray(attributes))
      for (const [name, value] of Object.entries(attributes as Record<string, unknown>))
        if (text(value)) out[name] = text(value);
  };
  add(row.variant);
  for (const [field, axis] of AXIS_FIELDS) if (text(row[field]) && !out[axis]) out[axis] = text(row[field]);
  if (!Object.keys(out).length && row.item_id) add(details.get(text(row.item_id))?.variant);
  return out;
}

/** The family a row belongs to: V104 `family_id`/`variant_group`, else the item's template, else the item itself. */
function familyOf(row: Row, details: Details): { key: string; name: string } {
  const detail = row.item_id ? details.get(text(row.item_id)) : undefined;
  const family = text(row.family_id || row.variant_group) || text(detail?.family_id);
  if (family)
    return {
      key: `family:${family}`,
      name: text(row.family || row.variant_group_name) || text(detail?.family),
    };
  if (row.item_id) return { key: `item:${text(row.item_id)}`, name: '' };
  return { key: `row:${rowKey(row)}`, name: '' };
}

/** A pack (selling unit) label: `box (50 pcs)` when the factor is known. */
export function packLabel(row: Row, details: Details): string {
  const unit = text(row.unit);
  const detail = row.item_id ? details.get(text(row.item_id)) : undefined;
  const factor = num(detail?.units?.[unit]);
  if (!unit) return '';
  if (factor === null || factor === 1 || unit === text(detail?.uom)) return unit;
  return `${unit} (${factor.toLocaleString('en-LK', { maximumFractionDigits: 3 })} ${text(detail?.uom)})`.trim();
}

export type ProductGroup = {
  key: string;
  name: string;
  rows: Row[];
  /** Choices the cashier makes: variant attributes (Size, Colour, Flavour) and Pack when there are several units. */
  axes: { name: string; values: string[] }[];
};

/** Shortest common start of the names, trimmed of separators ("Piping bag - Small", "Piping bag - Large"). */
function commonName(names: string[]): string {
  if (!names.length) return '';
  let prefix = names[0];
  for (const name of names.slice(1)) while (!name.startsWith(prefix)) prefix = prefix.slice(0, -1);
  return prefix.replace(/[\s\-–(/,:]+$/u, '').trim() || names[0];
}

/**
 * Catalog rows grouped into one tile per product family: variants of one family (V104 or an item template) and the
 * selling units of one item (single, pack, box). A group of one row adds straight away; a larger one opens a picker.
 */
export function groupVariants(rows: Row[], details: Details): ProductGroup[] {
  const groups = new Map<string, ProductGroup>();
  for (const row of rows) {
    const family = familyOf(row, details);
    const group = groups.get(family.key) ?? { key: family.key, name: family.name, rows: [], axes: [] };
    group.rows.push(row);
    groups.set(family.key, group);
  }
  for (const group of groups.values()) {
    const axes = new Map<string, string[]>();
    for (const row of group.rows)
      for (const [name, value] of Object.entries(variantOf(row, details))) {
        const values = axes.get(name) ?? [];
        if (!values.includes(value)) values.push(value);
        axes.set(name, values);
      }
    const packs = [...new Set(group.rows.map((row) => packLabel(row, details)).filter(Boolean))];
    group.axes = [...axes.entries()].map(([name, values]) => ({ name, values }));
    if (packs.length > 1) group.axes.push({ name: 'Pack', values: packs });
    if (!group.name) group.name = commonName(group.rows.map((r) => text(r.name || r.label)));
  }
  return [...groups.values()];
}

/** The row of a group matching every chosen value (axes not chosen yet match anything). */
export function pickVariant(group: ProductGroup, chosen: Record<string, string>, details: Details): Row[] {
  return group.rows.filter((row) => {
    const variant = variantOf(row, details);
    return Object.entries(chosen).every(([axis, value]) =>
      axis === 'Pack' ? packLabel(row, details) === value : variant[axis] === value,
    );
  });
}

// ------------------------------------------------------------------ live availability

export type StockState = 'ok' | 'low' | 'out' | 'expired' | 'unknown';

export type Stock = {
  state: StockState;
  /** Sellable quantity in the row's selling unit (whole packs for a pack unit), or null when unknown. */
  quantity: number | null;
  /** In the base unit. */
  sellable: number | null;
  expired: number;
};

/**
 * Stock of a row in its selling unit. `details` are authoritative (unexpired, unreserved stock, the same rule checkout
 * issues by); without them the catalog's `available` is used. V104 `availability` (e.g. `UNAVAILABLE`) marks a row
 * that cannot be sold whatever the count. `low` = at or under the item's reorder level, or under one more pack.
 */
export function stockOf(row: Row, details: Details): Stock {
  if (!row.item_id) return { state: 'unknown', quantity: null, sellable: null, expired: 0 };
  const detail = details.get(text(row.item_id));
  const availability = lower(row.availability);
  const sellable = num(detail?.sellable) ?? num(row.available);
  const expired = num(detail?.expired) ?? 0;
  if (availability && /unavailable|discontinued|blocked|not_sellable|inactive/.test(availability))
    return { state: 'out', quantity: 0, sellable: 0, expired };
  if (sellable === null) return { state: 'unknown', quantity: null, sellable: null, expired };
  const unit = text(row.unit);
  const factor = (unit && unit !== text(detail?.uom) ? num(detail?.units?.[unit]) : null) ?? 1;
  const quantity = factor === 1 ? sellable : Math.floor(sellable / factor + 1e-9);
  if (sellable <= 0 || quantity <= 0)
    return { state: expired > 0 ? 'expired' : 'out', quantity: 0, sellable, expired };
  const reorder = num(detail?.reorder_level) ?? 0;
  const low = (reorder > 0 && sellable <= reorder) || (factor > 1 && quantity < 2);
  return { state: low ? 'low' : 'ok', quantity, sellable, expired };
}

/** The tile and cart wording of a stock state. */
export function stockText(stock: Stock, unit: string, t: Translate = englishText): string {
  const amount =
    stock.quantity === null
      ? ''
      : Number.isInteger(stock.quantity)
        ? stock.quantity.toLocaleString('en-LK')
        : stock.quantity.toLocaleString('en-LK', { maximumFractionDigits: 3 });
  const shown = amount ? `${amount}${unit ? ` ${unit}` : ''}` : '';
  switch (stock.state) {
    case 'ok':
      return shown ? t('In stock ({amount})', { amount: shown }) : t('In stock');
    case 'low':
      return shown ? t('Low stock ({amount})', { amount: shown }) : t('Low stock');
    case 'expired':
      return t('Expired stock only');
    case 'out':
      return t('Out of stock');
    default:
      return '';
  }
}

/**
 * A cart line asking for more than can be sold: the shortfall in the line's unit, or null. Lines of the same item
 * in other units share the stock, so `alreadyInCart` is the base quantity of the item's other lines.
 */
export function lineShortfall(
  line: { itemId: string | null; unit: string | null; quantity: string },
  details: Details,
  alreadyInCart = 0,
): number | null {
  if (!line.itemId) return null;
  const detail = details.get(line.itemId);
  const sellable = num(detail?.sellable);
  const micros = toMicros(line.quantity);
  if (!detail || sellable === null || micros === null) return null;
  const factor = (line.unit && line.unit !== text(detail.uom) ? num(detail.units?.[line.unit]) : null) ?? 1;
  const wanted = (Number(micros) / 1_000_000) * factor + alreadyInCart;
  return wanted > sellable + 1e-9 ? (wanted - Math.max(sellable, 0)) / factor : null;
}

/** Base quantity of each item across all cart lines (lines in packs count their factor). */
export function cartBaseQuantities(
  lines: { itemId: string | null; unit: string | null; quantity: string }[],
  details: Details,
): Map<string, number> {
  const out = new Map<string, number>();
  for (const line of lines) {
    if (!line.itemId) continue;
    const detail = details.get(line.itemId);
    const micros = toMicros(line.quantity);
    if (micros === null) continue;
    const factor =
      (line.unit && detail && line.unit !== text(detail.uom) ? num(detail.units?.[line.unit]) : null) ?? 1;
    out.set(line.itemId, (out.get(line.itemId) ?? 0) + (Number(micros) / 1_000_000) * factor);
  }
  return out;
}
