import { centsToDecimal, toCents } from '../../accounting/cents';
import type { Row } from '../../../lib/api';
import { text } from '../../../lib/format';
import type { Receipt, Rec } from '../api';
import { cartBody, fromMicros, validQuantity } from '../cart';
import type { Cart, TenderDraft } from '../cart';
import { estimateSale, percentOf } from '../sale';
import { colomboTime, offlineMarkdowns, withMarkdowns } from '../markdowns';
import type { LineMarkdown, PackMarkdowns } from '../markdowns';
import { englishText } from '../../i18n/catalog';
import type { ShopText } from '../../i18n/shop/keys';
import type { Translate } from '../../i18n/LocaleProvider';

/**
 * V123 (Phase A) offline till: what a till may do without the server and how it numbers, prices and prints an offline
 * sale. The server's offline pack (`GET /pos/offline/pack`) is the only source: the catalogue and prices of the shift's
 * business date, the cash and card methods, the unit codes in stock and this device's block of offline receipt
 * numbers. The import (`POST /pos/offline/sales`) re-prices every sale and flags any difference for the manager.
 */

export type OfflineBlock = {
  id: string;
  first_no: number;
  last_no: number;
  last_used_no: number | null;
  prefix: string;
};

export type OfflinePack = {
  version: string;
  generated_at: string;
  expires_at: string;
  cashier: { id: string; name: string };
  register: Row;
  session: Row | null;
  business_date: string;
  methods: Row[];
  items: Row[];
  units: { item_id: string; serial: string }[];
  block: OfflineBlock | null;
  block_size: number;
  /** V128: the evening markdown rules and day-old units (absent in a pack from an earlier release). */
  markdowns?: PackMarkdowns;
  /** V126: present when a shop server answered for its unreachable cloud (its name, cloud state, its queue). */
  shop_server?: ShopServerLink | null;
  /** When this device stored the pack. */
  saved_at: string;
};

export type ShopServerLink = {
  name: string;
  cloud: 'ONLINE' | 'OFFLINE' | 'REVOKED';
  offline_since: string | null;
  queued: number;
};

/** A new block is reserved while online once fewer numbers than this are left. */
export const REFILL_AT = 50;
/** How often an online till refreshes its pack. */
export const PACK_REFRESH_MS = 5 * 60_000;

// ------------------------------------------------------------------ pack state

/** Why the till cannot sell offline with this pack (empty when it can). */
export function packProblem(
  pack: OfflinePack | null | undefined,
  sessionId: string,
  lastUsed: number,
  now = Date.now(),
  t: Translate = englishText,
): string {
  if (!pack) return t('This till has no offline pack yet. Stay online for a moment to download it.');
  if (!sessionId || text(pack.session?.id) !== sessionId)
    return t('The offline pack is for another shift. Reconnect to refresh it.');
  if (Date.parse(pack.expires_at) <= now) return t('The offline pack has expired. Reconnect to refresh it.');
  if (!pack.block)
    return t('No offline receipt numbers are reserved for this till. Reconnect to reserve them.');
  if (remainingNumbers(pack.block, lastUsed) <= 0)
    return t('This till has used all its offline receipt numbers. Reconnect to sync and reserve more.');
  return '';
}

/** "updated 2 min ago" for the offline-ready badge. */
export function packAge(savedAt: string | undefined, now = Date.now(), t: Translate = englishText): string {
  const at = savedAt ? Date.parse(savedAt) : NaN;
  if (Number.isNaN(at)) return t('not downloaded');
  const minutes = Math.max(0, Math.floor((now - at) / 60_000));
  if (minutes < 1) return t('updated just now');
  if (minutes < 60) return t('updated {minutes} min ago', { minutes });
  const hours = Math.floor(minutes / 60);
  return t('updated {hours} h ago', { hours });
}

// ------------------------------------------------------------------ offline receipt numbers

/** The highest number this device used in the block (its own counter or what the server recorded). */
export function lastUsedNumber(block: OfflineBlock, counter: number | null | undefined): number {
  return Math.max(block.first_no - 1, block.last_used_no ?? 0, counter ?? 0);
}

export function remainingNumbers(block: OfflineBlock, lastUsed: number): number {
  return Math.max(0, block.last_no - Math.max(lastUsed, block.first_no - 1));
}

/** The next offline receipt number of the block, or null when it is used up (selling stops with a message). */
export function nextOfflineNumber(
  block: OfflineBlock,
  lastUsed: number,
): { no: number; number: string } | null {
  const no = Math.max(lastUsed, block.first_no - 1) + 1;
  if (no > block.last_no) return null;
  return { no, number: block.prefix + String(no).padStart(6, '0') };
}

/** Whether the device should reserve a new block now (none, or fewer than `REFILL_AT` numbers left). */
export function needsBlock(block: OfflineBlock | null, lastUsed: number): boolean {
  return !block || remainingNumbers(block, lastUsed) < REFILL_AT;
}

// ------------------------------------------------------------------ what works offline

/** Payment types taken offline: cash, and card on the external terminal with its approval code. */
export const OFFLINE_TENDERS = ['CASH', 'CARD'];

/** What needs the network, and why (shown on the till and in Help). */
export const OFFLINE_BLOCKED: { action: ShopText; reason: ShopText }[] = [
  { action: 'Bank transfer', reason: 'the transfer is checked against the bank by the server' },
  { action: 'Credit and on-account sales', reason: 'the customer’s credit limit lives on the server' },
  {
    action: 'Cake orders and pickups',
    reason: 'bookings, advances and production are shared with the kitchen',
  },
  { action: 'Cash on delivery', reason: 'the courier hand-over is recorded on the server' },
  { action: 'Returns and refunds', reason: 'the original receipt must be checked on the server' },
  { action: 'Supervisor approvals', reason: 'a supervisor PIN is checked by the server' },
  { action: 'Line voids and parked bills', reason: 'every void is logged on the server' },
  { action: 'New or named customers', reason: 'an offline sale is a walk-in sale' },
];

export const offlineMethods = (methods: Row[]) =>
  methods.filter((m) => OFFLINE_TENDERS.includes(text(m.type)));

/** Why this cart cannot be sold offline (empty when it can). V128: the cashier's own discount is held to the limit of
 * what is left after the line's markdown, as online. */
export function offlineCartProblem(
  cart: Cart,
  pack: OfflinePack,
  at = new Date(),
  t: Translate = englishText,
): string {
  if (cart.customerId)
    return t('Named customers need the network: sell this as a walk-in sale or reconnect.');
  if (cart.exchangeReturnId) return t('Exchanges need the network.');
  if (cart.parkedId) return t('Parked bills need the network.');
  if (cart.approvals.length) return t('Supervisor approvals need the network.');
  const limit = toCents(text(pack.register.max_discount_pct) || '0') ?? 0n;
  const above = (pct: string | null) => !!pct && (toCents(pct) ?? 0n) > limit;
  const madeToOrder = new Set(
    pack.items.filter((i) => i.availability === 'MADE_TO_ORDER').map((i) => text(i.item_id)),
  );
  const estimate = estimateSale(cart);
  const markdowns = offlineMarkdowns(cart, pack.markdowns, colomboTime(at));
  for (const [index, line] of cart.lines.entries()) {
    const label = line.sku || line.description;
    if (line.itemId && madeToOrder.has(line.itemId))
      return t('{item} is made to order: book cake orders when the network is back.', { item: label });
    if (line.unitPrice !== null && !line.openPrice)
      return t('A price override on {item} needs a supervisor: not offline.', { item: label });
    if (above(line.discountPct))
      return t('Discounts above {limit}% need a supervisor: not offline.', { limit: centsToDecimal(limit) });
    const md = markdowns[index]?.amount ?? 0n;
    const full = estimate.lines[index];
    const gross = full === null ? null : full - md;
    if (line.discountAmount && gross !== null && gross > 0n) {
      const amount = toCents(line.discountAmount) ?? 0n;
      if (amount * 10000n > gross * limit)
        return t('Discounts above {limit}% need a supervisor: not offline.', {
          limit: centsToDecimal(limit),
        });
    }
  }
  if (above(cart.saleDiscountPct))
    return t('Discounts above {limit}% need a supervisor: not offline.', { limit: centsToDecimal(limit) });
  if (cart.saleDiscountAmount && estimate.subtotal > 0n) {
    const amount = toCents(cart.saleDiscountAmount) ?? 0n;
    if (amount * 10000n > estimate.subtotal * limit)
      return t('Discounts above {limit}% need a supervisor: not offline.', { limit: centsToDecimal(limit) });
  }
  return '';
}

/** Why these tenders cannot be taken offline (empty when they can). */
export function offlineTenderProblem(tenders: TenderDraft[], t: Translate = englishText): string {
  if (tenders.some((tender) => !OFFLINE_TENDERS.includes(tender.type)))
    return t('Offline, take cash or card only.');
  if (tenders.some((tender) => tender.type === 'CARD' && !tender.approvalCode.trim()))
    return t('Type the terminal’s approval code for a card payment taken offline.');
  return '';
}

// ------------------------------------------------------------------ pricing

export type OfflineQuote = {
  total: bigint;
  tax: bigint;
  net: bigint;
  subtotal: bigint;
  discount: bigint;
  /** Per line: amount after discounts, tax, and the price used (what the import is told the till charged). */
  lines: { amount: bigint; tax: bigint; price: string; taxCode: string; taxRate: string }[];
  problem: string;
  /** V128: the cart as priced, each line's markdown folded into its discount (what the import is sent). */
  cart?: Cart;
  markdowns?: (LineMarkdown | null)[];
};

const half = (value: bigint, divisor: bigint) => (value + divisor / 2n) / divisor;

function packRow(pack: OfflinePack, line: Cart['lines'][number]): Row | undefined {
  if (!line.itemId)
    return pack.items.find((i) => !i.item_id && text(i.charge_code) === text(line.chargeCode));
  return pack.items.find(
    (i) => text(i.item_id) === line.itemId && (!line.unit || text(i.unit) === text(line.unit)),
  );
}

/**
 * The till's own price of the cart, with the server's steps: line amount = round2(quantity × price) less discounts
 * (`estimateSale`), and on a register that adds tax, the line's tax at the pack's combined rate. A register whose
 * prices include tax charges exactly the estimate.
 */
export function offlineQuote(
  sold: Cart,
  pack: OfflinePack,
  at = new Date(),
  t: Translate = englishText,
): OfflineQuote {
  const markdowns = offlineMarkdowns(sold, pack.markdowns, colomboTime(at));
  const cart = withMarkdowns(sold, markdowns);
  const estimate = estimateSale(cart);
  const inclusive = pack.register.prices_include_tax !== false;
  // Each line's share after the line discount and the sale discount (spread by amount, like the server).
  const afterLine = cart.lines.map((line, index) => {
    const gross = estimate.lines[index] ?? 0n;
    let discount = 0n;
    if (line.discountPct) discount = percentOf(gross, line.discountPct) ?? 0n;
    else if (line.discountAmount) discount = toCents(line.discountAmount) ?? 0n;
    return gross - (discount > gross ? gross : discount);
  });
  const left = afterLine.reduce((a, b) => a + b, 0n);
  const saleDiscount = left - estimate.total;
  let spread = 0n;
  const lines = cart.lines.map((line, index) => {
    const row = packRow(pack, line);
    let share = 0n;
    if (saleDiscount > 0n && left > 0n) {
      share =
        index === cart.lines.length - 1 ? saleDiscount - spread : (saleDiscount * afterLine[index]) / left;
      spread += share;
    }
    const amount = afterLine[index] - share;
    const rate = text(row?.tax_rate) || '0';
    // The rate is a percentage with up to four decimals: in ten-thousandths of a percent, 1 % = 10 000.
    const units = BigInt(Math.round((Number(rate) || 0) * 10000));
    const tax = inclusive ? 0n : half(amount * units, 1_000_000n);
    const price = line.unitPrice ?? (row ? text(row.unit_price) : line.listPrice);
    return { amount, tax, price, taxCode: text(row?.tax_code), taxRate: rate };
  });
  const tax = lines.reduce((sum, l) => sum + l.tax, 0n);
  const missing = cart.lines.find((line) => !packRow(pack, line));
  return {
    subtotal: estimate.subtotal,
    discount: estimate.discount,
    net: estimate.total,
    tax,
    total: estimate.total + tax,
    lines,
    cart,
    markdowns,
    problem:
      estimate.lines.some((l) => l === null) || !cart.lines.length
        ? t('Finish the quantities and prices first.')
        : missing
          ? t("{item} is not in this till's offline catalogue.", { item: missing.sku || missing.description })
          : '',
  };
}

// ------------------------------------------------------------------ scan

/** A scanned code looked up in the pack: a product barcode or SKU, or a unit's own code (sold once per device). */
export function offlineLookup(
  pack: OfflinePack,
  code: string,
  soldUnits: string[],
  t: Translate = englishText,
): { row: Row; unitSerial?: string } | { problem: string; status: number } {
  const wanted = code.trim();
  if (!wanted) return { problem: t('Scan a code.'), status: 404 };
  for (const item of pack.items) {
    const barcodes = (item.barcodes as unknown as { barcode: string; unit: string }[] | undefined) ?? [];
    const match = barcodes.find((b) => b.barcode === wanted);
    if (match) {
      const row = pack.items.find(
        (i) => text(i.item_id) === text(item.item_id) && text(i.unit) === text(match.unit),
      );
      return { row: row ?? item };
    }
  }
  const bySku = pack.items.find((i) => text(i.sku).toLowerCase() === wanted.toLowerCase());
  if (bySku) return { row: bySku };
  const serial = wanted.toUpperCase();
  const unit = pack.units.find((u) => u.serial.toUpperCase() === serial);
  if (unit) {
    if (soldUnits.includes(unit.serial))
      return { problem: t('Code {code} was already sold on this till.', { code: unit.serial }), status: 409 };
    const row = pack.items.find((i) => text(i.item_id) === unit.item_id);
    if (row) return { row, unitSerial: unit.serial };
  }
  return {
    problem: t("No item has barcode {code} in this till's offline catalogue.", { code: wanted }),
    status: 404,
  };
}

/** Catalogue search on the pack: name, SKU or barcode. */
export function searchPack(items: Row[], term: string, limit = 60): Row[] {
  const q = term.trim().toLowerCase();
  if (!q) return items.slice(0, limit);
  return items
    .filter(
      (i) =>
        text(i.name).toLowerCase().includes(q) ||
        text(i.sku).toLowerCase().includes(q) ||
        ((i.barcodes as unknown as { barcode: string }[] | undefined) ?? []).some(
          (b) => b.barcode === term.trim(),
        ),
    )
    .slice(0, limit);
}

// ------------------------------------------------------------------ the offline sale

/** The import body (`POST /pos/offline/sales`); its JSON is also the idempotency payload, so it is built once. */
export type OfflineSaleBody = {
  registerId: string;
  sessionId: string;
  blockId: string;
  deviceId: string;
  offlineNo: number;
  number: string;
  soldAt: string;
  packVersion: string;
  cart: ReturnType<typeof cartBody>;
  packPrices: string[];
  tenders: {
    methodId: string;
    amount: string;
    reference: string | null;
    cardLast4: string | null;
    approvalCode: string | null;
  }[];
  expectedTotal: string;
};

/** A sale waiting on this device: removed only after the server confirmed it. */
export type QueuedSale = {
  key: string;
  offlineNo: number;
  number: string;
  total: string;
  soldAt: string;
  body: OfflineSaleBody;
  /** `rejected`: the server refused it (kept for the manager, not resent on its own). */
  state: 'queued' | 'rejected';
  failure?: string;
  receipt: Receipt;
};

/** The printable receipt of an offline sale, marked OFFLINE SALE · WILL SYNC. */
export function offlineReceipt(
  pack: OfflinePack,
  cart: Cart,
  quote: OfflineQuote,
  tenders: TenderDraft[],
  number: string,
  soldAt: string,
): Receipt {
  const paid = tenders.reduce((sum, t) => sum + (toCents(t.amount) ?? 0n), 0n);
  const change = paid > quote.total ? paid - quote.total : 0n;
  const money = (cents: bigint) => centsToDecimal(cents);
  const sale: Rec = {
    id: number,
    number,
    completed_at: soldAt,
    cashier: pack.cashier.name,
    session_number: text(pack.session?.number),
    business_date: pack.business_date,
    register_name: text(pack.register.name),
    register_code: text(pack.register.code),
    receipt_width: text(pack.register.receipt_width),
    receipt_language: text(pack.register.receipt_language),
    header_text: text(pack.register.header_text),
    footer_text: text(pack.register.footer_text),
    prices_include_tax: pack.register.prices_include_tax !== false,
    subtotal: money(quote.subtotal),
    discount_total: money(quote.discount),
    tax_amount: money(quote.tax),
    total_amount: money(quote.total),
    change_amount: money(change),
    status: 'COMPLETED',
  };
  const taxes = new Map<string, { net: bigint; tax: bigint }>();
  const lines = cart.lines.map((line, index) => {
    const priced = quote.lines[index];
    if (priced.taxCode) {
      const t = taxes.get(priced.taxCode) ?? { net: 0n, tax: 0n };
      taxes.set(priced.taxCode, { net: t.net + priced.amount, tax: t.tax + priced.tax });
    }
    return {
      description: line.description,
      sku: line.sku,
      quantity: fromMicros(validQuantity(line.quantity) ?? 0n),
      unit: text(line.unit),
      unit_price: priced.price,
      tax_code: priced.taxCode,
      amount: money(priced.amount),
      line_discount: 0,
      sale_discount: 0,
      ...(line.serials?.length ? { serials: line.serials, serial_format: line.serialFormat ?? null } : {}),
    } as unknown as Rec;
  });
  return {
    copy: false,
    offline: true,
    sale,
    lines,
    tenders: tenders.map((t) => ({
      name: t.name,
      type: t.type,
      amount: t.amount,
      tendered: t.amount,
      card_last4: t.cardLast4 || null,
      approval_code: t.approvalCode || null,
      reference: t.reference || null,
    })),
    tax: [...taxes].map(([code, t]) => ({ code, net_amount: money(t.net), tax_amount: money(t.tax) })),
    returns: [],
  };
}
