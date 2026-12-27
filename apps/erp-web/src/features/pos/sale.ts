import { centsToDecimal, toCents } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import { fromMicros, toMicros, validQuantity } from './cart';
import type { Cart, Entry } from './cart';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { serialEntryFields } from '../serials/serials';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

/**
 * Sale-screen helpers of the POS terminal (V90): which till dialog a `?panel=` link opens, the payment tiles a
 * register really supports, the cash-change preview, the sale discount as a percentage or an amount, and the cart
 * estimate shown before (or without) the server's quote. The server's quote stays the authority on every total.
 */

// ------------------------------------------------------------------ ?panel= links from the terminal navigation

/** The `panel` values the terminal navigation links to (`/pos?panel=parked`). */
export const SALE_PANELS = ['parked', 'pickups', 'reservations', 'return', 'shift', 'courier'] as const;
export type SalePanel = (typeof SALE_PANELS)[number];

/** The till dialog a panel opens (`pickups` = the cake-order list, `reservations` = the reservation list). */
export type PanelDialog = 'parked' | 'pickups' | 'reservations' | 'return' | 'shift' | 'courier';

const PANEL_DIALOG: Record<SalePanel, PanelDialog> = {
  parked: 'parked',
  pickups: 'pickups',
  reservations: 'reservations',
  return: 'return',
  shift: 'shift',
  /** V116: a courier hands in cash-on-delivery takings (needs the user's own open shift). */
  courier: 'courier',
};

/**
 * What a `?panel=` value does on the till: open a dialog, explain why it cannot, or nothing (no or unknown panel).
 * My Shift always opens (it is where a session is opened); the rest need the user's own open session and no payment
 * in progress.
 */
export function panelDialog(
  panel: string | null,
  till: { maySell: boolean; hasSession: boolean; locked?: boolean; blocked?: boolean },
  t: Translate = englishText,
): { dialog: PanelDialog } | { problem: string } | null {
  if (!panel || !(SALE_PANELS as readonly string[]).includes(panel)) return null;
  const dialog = PANEL_DIALOG[panel as SalePanel];
  if (dialog === 'shift') return { dialog };
  if (till.maySell && till.locked) return { problem: t('Finish or check the payment in progress first.') };
  if (till.maySell) return { dialog };
  if (till.blocked) return { problem: t('Selling stays paused until the shift is recovered.') };
  return {
    problem: till.hasSession
      ? t('Another cashier has the session on this register. Choose another counter.')
      : t('Open a session on this register first (My Shift).'),
  };
}

// ------------------------------------------------------------------ payment tiles

export type TileKey = 'CASH' | 'CARD' | 'BANK' | 'SPLIT';
/** `label` is an English key of the shop catalogs, shown through `t`. */
export type TenderTile = { key: TileKey; label: ShopText; methodId: string | null };

const TILE_LABELS: Record<Exclude<TileKey, 'SPLIT'>, ShopText> = {
  CASH: 'Cash',
  CARD: 'Card',
  BANK: 'QR / Bank',
};

/**
 * The payment tiles of the register's active methods: Cash, Card and QR / Bank when a method of that type exists (the
 * first one in sort order), and Split when more than one method exists (several tenders, on account, store credit).
 */
export function tenderTiles(methods: { id: string; type?: unknown }[]): TenderTile[] {
  const tiles: TenderTile[] = [];
  for (const key of ['CASH', 'CARD', 'BANK'] as const) {
    const method = methods.find((m) => m.type === key);
    if (method) tiles.push({ key, label: TILE_LABELS[key], methodId: method.id });
  }
  if (methods.length > 1) tiles.push({ key: 'SPLIT', label: 'Split', methodId: null });
  return tiles;
}

/** What the Pay dialog starts with: one tender of the chosen tile (cash: the amount received), or none for Split. */
export type PayPreset = { methodId: string; amount: string } | 'split';

export function payPreset(
  tile: TenderTile | undefined,
  total: bigint,
  received: string,
): PayPreset | undefined {
  if (!tile) return undefined;
  if (tile.key === 'SPLIT' || !tile.methodId) return 'split';
  const cash = tile.key === 'CASH' ? toCents(received) : null;
  const amount = cash !== null && cash > 0n ? cash : total;
  return { methodId: tile.methodId, amount: centsToDecimal(amount) };
}

/** Cash handed over against the total: the change to give, or how much is short (null while blank or invalid). */
export function cashChange(
  total: bigint | null,
  received: string,
): { received: bigint | null; change: bigint | null; short: bigint | null } {
  const cash = received.trim() ? toCents(received) : null;
  if (cash === null || total === null) return { received: cash, change: null, short: null };
  return cash >= total
    ? { received: cash, change: cash - total, short: null }
    : { received: cash, change: null, short: total - cash };
}

// ------------------------------------------------------------------ sale discount (% or LKR)

export type DiscountMode = 'PCT' | 'AMOUNT';

export const discountMode = (cart: Cart): DiscountMode => (cart.saleDiscountAmount ? 'AMOUNT' : 'PCT');

/** The sale discount as a percentage or an amount (one of them: the server refuses both). */
export function withSaleDiscount(cart: Cart, mode: DiscountMode, value: string): Cart {
  const typed = value.trim() ? value : null;
  return mode === 'PCT'
    ? { ...cart, saleDiscountPct: typed, saleDiscountAmount: null }
    : { ...cart, saleDiscountPct: null, saleDiscountAmount: typed };
}

// ------------------------------------------------------------------ estimate (before the quote, or offline)

const half = (value: bigint, divisor: bigint) => (value + divisor / 2n) / divisor;

/** A percentage of an amount in cents, rounded half up like the server (`pct` as typed, e.g. `"12.5"`). */
export function percentOf(cents: bigint, pct: string): bigint | null {
  const hundredths = toCents(pct);
  if (hundredths === null || hundredths > 10000n) return null;
  return half(cents * hundredths, 10000n);
}

export type SaleEstimate = {
  /** Each line's amount (quantity × price, before discounts); null when the quantity or price is not valid yet. */
  lines: (bigint | null)[];
  subtotal: bigint;
  discount: bigint;
  /** Subtotal less discounts, before any tax the register adds. */
  total: bigint;
};

/**
 * The server's pricing steps without tax: line amount = round2(quantity × price), less the line discount, then the
 * sale discount on what is left. Shown until the quote arrives and while offline; never sent anywhere.
 */
export function estimateSale(cart: Cart): SaleEstimate {
  const lines: (bigint | null)[] = [];
  let subtotal = 0n;
  let left = 0n;
  for (const line of cart.lines) {
    const quantity = validQuantity(line.quantity);
    const price =
      line.unitPrice !== null ? toCents(line.unitPrice) : line.openPrice ? null : serverCents(line.listPrice);
    if (quantity === null || price === null) {
      lines.push(null);
      continue;
    }
    const gross = half(quantity * price, 1_000_000n);
    lines.push(gross);
    subtotal += gross;
    let discount = 0n;
    if (line.discountPct) discount = percentOf(gross, line.discountPct) ?? 0n;
    else if (line.discountAmount) discount = toCents(line.discountAmount) ?? 0n;
    left += gross - (discount > gross ? gross : discount);
  }
  let sale = 0n;
  if (cart.saleDiscountPct) sale = percentOf(left, cart.saleDiscountPct) ?? 0n;
  else if (cart.saleDiscountAmount) sale = toCents(cart.saleDiscountAmount) ?? 0n;
  if (sale > left) sale = left;
  return { lines, subtotal, discount: subtotal - left + sale, total: left - sale };
}

// ------------------------------------------------------------------ cart line display

/** A catalog row, scan result or quick key as a cart entry. */
export function toEntry(row: Row): Entry {
  return {
    itemId: text(row.item_id) || null,
    chargeCode: text(row.charge_code) || null,
    unit: text(row.unit) || null,
    description: text(row.name || row.label),
    sku: text(row.sku || row.charge_code),
    unitPrice: row.unit_price,
    openPrice: row.open_price === true,
    minPrice: row.min_price,
    maxPrice: row.max_price,
    ...serialEntryFields(row),
    ...(row.prescription_required === true ? { prescription: true } : {}),
  };
}

/** V133: the reminder shown when a prescription medicine first joins the cart, or null. */
export function prescriptionNotice(entry: Entry, lines: { itemId: string | null }[]) {
  if (!entry.prescription || lines.some((l) => l.itemId === entry.itemId)) return null;
  return `${entry.description} is a prescription medicine: check the customer's prescription before selling it.`;
}

/** The quantity one step up or down (whole units; a weighed 0.4 kg steps to 1.4), or null below or at zero. */
export function stepQuantity(quantity: string, step: 1 | -1): string | null {
  const current = toMicros(quantity) ?? 0n;
  const next = current + BigInt(step) * 1_000_000n;
  return next > 0n ? fromMicros(next) : null;
}

/** Up to two initials for an item's placeholder tile (items have no photo). */
export function initials(name: string): string {
  const words = name
    .trim()
    .split(/[^\p{L}\p{N}]+/u)
    .filter(Boolean);
  if (!words.length) return '?';
  const letters = words.length === 1 ? words[0].slice(0, 2) : words[0][0] + words[1][0];
  return letters.toUpperCase();
}

export type CategoryIcon =
  | 'cake'
  | 'bakery'
  | 'ingredients'
  | 'tools'
  | 'toys'
  | 'celebration'
  | 'packaging'
  | 'drinks'
  | 'food'
  | 'gift'
  | 'tag';

const ICON_WORDS: [RegExp, CategoryIcon][] = [
  [/cake|cupcake|gateau/i, 'cake'],
  [/tool|nozzle|utensil|equipment|hardware/i, 'tools'],
  [/bak|bread|bun|pastr|croissant/i, 'bakery'],
  [/ingredient|flour|sugar|wheat|grocery|spice/i, 'ingredients'],
  [/toy|game|kids/i, 'toys'],
  [/celebrat|party|balloon|candle|festive|decor/i, 'celebration'],
  [/pack|box|bag|wrap|container/i, 'packaging'],
  [/drink|beverage|juice|soda|tea|coffee/i, 'drinks'],
  [/food|meal|snack|sweet|candy|chocolate/i, 'food'],
  [/gift|present|hamper/i, 'gift'],
];

/** An icon for a quick-key category name (categories are free text set up by a manager). */
export function categoryIcon(category: string): CategoryIcon {
  return ICON_WORDS.find(([pattern]) => pattern.test(category))?.[1] ?? 'tag';
}

/** The quick-key categories in their setup order (blank ones grouped as "Quick keys"). */
export function keyCategories(keys: Record<string, unknown>[]): string[] {
  return [...new Set(keys.map((k) => categoryName(k.category)))];
}

/** The group name of quick keys without a category (shown translated; real category names are shop data). */
export const QUICK_KEYS = 'Quick keys';

export const categoryName = (category: unknown) =>
  typeof category === 'string' && category.trim() ? category.trim() : QUICK_KEYS;
