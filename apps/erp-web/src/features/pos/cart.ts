import { centsToDecimal, toCents } from '../accounting/cents';
import { posCents } from './money';
import { serverCents } from '../receivables/money';
import { lineSerialProblem } from '../serials/serials';
import type { SerialFormat } from '../serials/serials';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';

/**
 * Point-of-sale cart and tender maths (V84). The server prices every cart (`POST /pos/registers/{id}/quote`) and is the
 * only authority on totals and tax; these helpers keep the cart the cashier edits, its request body, and the tender
 * check of the Pay dialog, which mirrors the server's rules exactly (whole cents in `bigint`, never floats).
 */

/** One cart line as the cashier sees it. Quantities and prices are the decimal strings typed or chosen. */
export type CartLine = {
  /** Client key (stable across edits). */
  key: string;
  itemId: string | null;
  chargeCode: string | null;
  unit: string | null;
  description: string;
  sku: string;
  quantity: string;
  /** The price-book price at the time the line was added (display only). */
  listPrice: string;
  /** A price entered for an open-price entry, or a manager-approved price override; null = the price book. */
  unitPrice: string | null;
  openPrice: boolean;
  minPrice: string | null;
  maxPrice: string | null;
  discountPct: string | null;
  discountAmount: string | null;
  /** V112: one serial per base unit of a serial-tracked item (sent with the line); tracking comes from the till row,
   * the factor (base units per entered unit) from the item's selling units (`CartSerialFactors`). */
  serials?: string[];
  serialTracked?: boolean;
  serialFormat?: SerialFormat;
  serialFactor?: number;
};

export type Cart = {
  /** Identifies this cart to the server's void control; renewed whenever a new cart starts. */
  cartId: string;
  customerId: string | null;
  customerName: string;
  lines: CartLine[];
  saleDiscountPct: string | null;
  saleDiscountAmount: string | null;
  /** Supervisor approvals granted for this cart (bound to their action, subject and amount by the server). */
  approvals: Approval[];
  /** The parked sale this cart was resumed from (completed with it). */
  parkedId: string | null;
  /** The return this sale is the exchange for. */
  exchangeReturnId: string | null;
};

export const emptyCart = (): Cart => ({
  cartId: crypto.randomUUID(),
  customerId: null,
  customerName: '',
  lines: [],
  saleDiscountPct: null,
  saleDiscountAmount: null,
  approvals: [],
  parkedId: null,
  exchangeReturnId: null,
});

// ------------------------------------------------------------------ exact quantities (six decimals)

const SCALE = 1_000_000n;

/** A quantity (`"1.5"`, `"0.000001"`) in millionths, or null when blank, malformed or over six decimals. */
export function toMicros(value: string): bigint | null {
  const text = value.trim().replaceAll(',', '');
  const match = /^(\d{1,12})(?:\.(\d{0,6}))?$/.exec(text);
  if (!match) return null;
  return BigInt(match[1]) * SCALE + BigInt((match[2] ?? '').padEnd(6, '0'));
}

/** Millionths as the shortest decimal string (`1500000n` → `"1.5"`). */
export function fromMicros(micros: bigint): string {
  const whole = micros / SCALE;
  const fraction = (micros % SCALE).toString().padStart(6, '0').replace(/0+$/, '');
  return fraction ? `${whole}.${fraction}` : `${whole}`;
}

/** A positive quantity, or null. */
export function validQuantity(value: string): bigint | null {
  const micros = toMicros(value);
  return micros !== null && micros > 0n ? micros : null;
}

// ------------------------------------------------------------------ cart edits

/** What a search result, scan or quick key adds. */
export type Entry = {
  itemId: string | null;
  chargeCode: string | null;
  unit: string | null;
  description: string;
  sku: string;
  unitPrice: unknown;
  openPrice: boolean;
  minPrice?: unknown;
  maxPrice?: unknown;
  /** V112: from the till row's `serial_tracked`/`serial_format` (left out for untracked items). */
  serialTracked?: boolean;
  serialFormat?: SerialFormat;
  /** V133: a prescription medicine (the till reminds the cashier to check the prescription). */
  prescription?: boolean;
};

const sameEntry = (line: CartLine, entry: Entry) =>
  line.itemId === entry.itemId && line.chargeCode === entry.chargeCode && line.unit === entry.unit;

let sequence = 0;
/** A cart line key, unique within the page (and across reloads: it is only a React key and a subject suffix). */
export const lineKey = () => `l${Date.now().toString(36)}${(sequence++).toString(36)}`;

/**
 * Adds `quantity` of an entry. A priced item already in the cart (same item and unit, no price override or discount)
 * gets the quantity added; an open-price entry is always a new line (each has its own price).
 */
export function addToCart(cart: Cart, entry: Entry, quantity = '1', price: string | null = null): Cart {
  const add = validQuantity(quantity) ?? SCALE;
  const index = entry.openPrice
    ? -1
    : cart.lines.findIndex(
        (l) => sameEntry(l, entry) && l.unitPrice === null && !l.discountPct && !l.discountAmount,
      );
  if (index >= 0) {
    const lines = cart.lines.slice();
    const line = lines[index];
    lines[index] = { ...line, quantity: fromMicros((validQuantity(line.quantity) ?? 0n) + add) };
    return { ...cart, lines };
  }
  const line: CartLine = {
    key: lineKey(),
    itemId: entry.itemId,
    chargeCode: entry.chargeCode,
    unit: entry.unit,
    description: entry.description,
    sku: entry.sku,
    quantity: fromMicros(add),
    listPrice: centsToDecimal(serverCents(entry.unitPrice)),
    unitPrice: entry.openPrice ? price : null,
    openPrice: entry.openPrice,
    minPrice: entry.minPrice == null ? null : centsToDecimal(serverCents(entry.minPrice)),
    maxPrice: entry.maxPrice == null ? null : centsToDecimal(serverCents(entry.maxPrice)),
    discountPct: null,
    discountAmount: null,
    ...(entry.serialTracked ? { serialTracked: true, serialFormat: entry.serialFormat ?? 'ANY' } : {}),
  };
  return { ...cart, lines: [...cart.lines, line] };
}

export function updateLine(cart: Cart, key: string, changes: Partial<CartLine>): Cart {
  return { ...cart, lines: cart.lines.map((l) => (l.key === key ? { ...l, ...changes } : l)) };
}

export function removeLine(cart: Cart, key: string): Cart {
  return { ...cart, lines: cart.lines.filter((l) => l.key !== key) };
}

/** The first problem of the cart in words ('' when it can be quoted). */
export function cartProblem(cart: Cart, t: Translate = englishText): string {
  if (!cart.lines.length) return t('Add an item to the sale.');
  for (const [i, l] of cart.lines.entries()) {
    const line = i + 1;
    if (!validQuantity(l.quantity))
      return t('Line {line}: enter a quantity above zero (up to six decimals).', { line });
    if (l.openPrice && toCents(l.unitPrice ?? '') === null)
      return t('Enter a price for {item}.', { item: l.description });
    if (l.unitPrice !== null && toCents(l.unitPrice) === null)
      return t('Line {line}: the price is not valid.', { line });
    if (l.discountPct && l.discountAmount)
      return t('Line {line}: give a percentage or an amount, not both.', { line });
    if (l.discountPct && !validPercent(l.discountPct))
      return t('Line {line}: the discount percentage is not valid.', { line });
    if (l.discountAmount && toCents(l.discountAmount) === null)
      return t('Line {line}: the discount is not valid.', { line });
    const serials = lineSerialProblem(l);
    if (serials) return serials;
  }
  if (cart.saleDiscountPct && !validPercent(cart.saleDiscountPct))
    return t('The sale discount is not valid.');
  if (cart.saleDiscountAmount && toCents(cart.saleDiscountAmount) === null)
    return t('The sale discount is not valid.');
  return '';
}

function validPercent(value: string) {
  const cents = toCents(value);
  return cents !== null && cents <= 10000n;
}

const blankToNull = (value: string | null) =>
  value && value.trim() ? value.trim().replaceAll(',', '') : null;

/** The `Cart` request body of quote, park and complete. */
export function cartBody(cart: Cart) {
  return {
    customerId: cart.customerId,
    lines: cart.lines.map((l) => ({
      itemId: l.itemId,
      chargeCode: l.chargeCode,
      unit: l.unit,
      quantity: fromMicros(validQuantity(l.quantity) ?? 0n),
      unitPrice: blankToNull(l.unitPrice),
      discountPct: blankToNull(l.discountPct),
      discountAmount: blankToNull(l.discountAmount),
      // V112: left out for untracked lines, so their request body (and idempotency hash) is unchanged.
      ...(l.serials?.length ? { serials: l.serials } : {}),
    })),
    saleDiscountPct: blankToNull(cart.saleDiscountPct),
    saleDiscountAmount: blankToNull(cart.saleDiscountAmount),
    overrideIds: cart.approvals.map((a) => a.id),
  };
}

// ------------------------------------------------------------------ supervisor approvals

/** What the server asks a supervisor to approve (`quote.overrides`, or a 409 OVERRIDE_REQUIRED). */
export type Requirement = { action: string; subject: string; amount: unknown; reason: string };

/** A granted approval (`POST /pos/overrides`): single use, for exactly this action, subject and amount. */
export type Approval = { id: string; action: string; subject: string; amount: string };

const sameRequirement = (a: Approval, r: Requirement) =>
  a.action === r.action && a.subject === r.subject && toCents(a.amount) === serverCents(r.amount);

/** The requirements no granted approval covers yet (each approval covers one requirement). */
export function missingApprovals(required: Requirement[], approvals: Approval[]): Requirement[] {
  const used = new Set<string>();
  return required.filter((r) => {
    const match = approvals.find((a) => !used.has(a.id) && sameRequirement(a, r));
    if (match) used.add(match.id);
    return !match;
  });
}

/** Approvals still matching a requirement (a changed cart drops the ones that no longer apply). */
export function keepApprovals(required: Requirement[], approvals: Approval[]): Approval[] {
  return approvals.filter((a) => required.some((r) => sameRequirement(a, r)));
}

/** A parked cart (`POST /pos/parked/{id}/resume`) back as an editable cart. */
export function cartFromBody(
  body: {
    customerId?: string | null;
    lines?: Record<string, unknown>[];
    saleDiscountPct?: unknown;
    saleDiscountAmount?: unknown;
  },
  describe: (line: Record<string, unknown>) => {
    description: string;
    sku: string;
    listPrice: unknown;
    openPrice: boolean;
  },
): Cart {
  const str = (v: unknown) => (v === null || v === undefined || v === '' ? null : String(v));
  return {
    ...emptyCart(),
    customerId: str(body.customerId),
    lines: (body.lines ?? []).map((l) => {
      const d = describe(l);
      return {
        key: lineKey(),
        itemId: str(l.itemId),
        chargeCode: str(l.chargeCode),
        unit: str(l.unit),
        description: d.description,
        sku: d.sku,
        quantity: str(l.quantity) ?? '1',
        listPrice: centsToDecimal(serverCents(d.listPrice)),
        unitPrice: str(l.unitPrice),
        openPrice: d.openPrice,
        minPrice: null,
        maxPrice: null,
        discountPct: str(l.discountPct),
        discountAmount: str(l.discountAmount),
        ...(Array.isArray(l.serials) ? { serials: l.serials.map(String) } : {}),
      };
    }),
    saleDiscountPct: str(body.saleDiscountPct),
    saleDiscountAmount: str(body.saleDiscountAmount),
  };
}

// ------------------------------------------------------------------ tenders

/** Payment method types (`pos_payment_methods.type`). */
export type MethodType = 'CASH' | 'CARD' | 'BANK' | 'ON_ACCOUNT' | 'STORE_CREDIT';

export type TenderDraft = {
  key: string;
  methodId: string;
  type: MethodType;
  name: string;
  referenceRequired: boolean;
  amount: string;
  reference: string;
  cardLast4: string;
  approvalCode: string;
  /** V127: what the card terminal printed (card tenders only, optional). */
  cardBrand?: string;
  terminalId?: string;
};

/** V127 card brands a terminal slip names. */
export const CARD_BRANDS = [
  'VISA',
  'MASTERCARD',
  'AMEX',
  'UNIONPAY',
  'JCB',
  'DISCOVER',
  'DINERS',
  'LANKAPAY',
  'OTHER',
];

export type TenderCheck = {
  /** Sum of card, bank, account and store-credit payments. */
  nonCash: bigint;
  /** Cash handed over. */
  cash: bigint;
  /** Still to pay (0 when covered). */
  remaining: bigint;
  /** Change to give back from the cash. */
  change: bigint;
  /** First problem in words, or '' when the sale can be completed. */
  problem: string;
};

const rs = posCents;

/**
 * The server's tender rules: card, bank, account and store credit first, never more than the total; one cash line
 * covers the rest and gives change (cash only when something is still due); account and store credit need a named
 * customer; methods marked so need a reference. `storeCredit` is the customer's available advances (null = unknown).
 */
export function checkTenders(
  total: bigint,
  tenders: TenderDraft[],
  named: boolean,
  storeCredit: bigint | null = null,
  tr: Translate = englishText,
): TenderCheck {
  let nonCash = 0n;
  let cash: bigint | null = null;
  let credit = 0n;
  let problem = '';
  const fail = (message: string) => {
    if (!problem) problem = message;
  };
  for (const t of tenders) {
    const amount = toCents(t.amount);
    if (amount === null || amount <= 0n) {
      fail(tr('Enter the {method} amount.', { method: t.name }));
      continue;
    }
    if (t.referenceRequired && !t.reference.trim())
      fail(tr('{method} needs a reference.', { method: t.name }));
    if (t.cardLast4 && !/^\d{4}$/.test(t.cardLast4)) fail(tr('Card digits are the last four numbers.'));
    if (t.approvalCode && !/^[A-Za-z0-9]{1,12}$/.test(t.approvalCode))
      fail(tr('The approval code is letters and digits.'));
    if (t.terminalId?.trim() && !/^[A-Za-z0-9_-]{1,20}$/.test(t.terminalId.trim()))
      fail(tr('The terminal ID is letters, digits, dashes (up to 20).'));
    if ((t.type === 'ON_ACCOUNT' || t.type === 'STORE_CREDIT') && !named)
      fail(tr('{method} needs a named customer.', { method: t.name }));
    if (t.type === 'CASH') {
      if (cash !== null) fail(tr('Take cash as one payment line.'));
      cash = (cash ?? 0n) + amount;
    } else nonCash += amount;
    if (t.type === 'STORE_CREDIT') credit += amount;
  }
  if (storeCredit !== null && credit > storeCredit)
    fail(tr('The customer has {amount} of store credit.', { amount: rs(storeCredit) }));
  if (nonCash > total)
    fail(
      tr('Card, bank, account and store-credit payments cannot be more than {amount}.', {
        amount: rs(total),
      }),
    );
  const due = total - nonCash > 0n ? total - nonCash : 0n;
  let change = 0n;
  let remaining = due;
  if (cash !== null) {
    if (due === 0n) fail(tr('No cash is due: the other payments cover the total.'));
    else if (cash < due) fail(tr('The cash given is {amount} short.', { amount: rs(due - cash) }));
    else change = cash - due;
    remaining = cash >= due ? 0n : due - cash;
  } else if (due > 0n) fail(tr('{amount} still to pay.', { amount: rs(due) }));
  if (!tenders.length) fail(tr('Choose a payment method.'));
  return { nonCash, cash: cash ?? 0n, remaining, change, problem };
}

/** The amount a new tender line proposes: what is still due (cash rounded up to the next 100 is the cashier's call). */
export function proposeAmount(total: bigint, tenders: TenderDraft[]): string {
  const paid = tenders.reduce((sum, t) => sum + (toCents(t.amount) ?? 0n), 0n);
  return total > paid ? centsToDecimal(total - paid) : '';
}

/** Quick cash amounts for a due amount: exact, then the next 100, 500, 1,000 and 5,000 (distinct, ascending). */
export function quickCash(due: bigint): bigint[] {
  if (due <= 0n) return [];
  const up = (step: bigint) => ((due + step - 1n) / step) * step;
  return [...new Set([due, up(10000n), up(50000n), up(100000n), up(500000n)])].sort((a, b) =>
    a < b ? -1 : a > b ? 1 : 0,
  );
}

/** Tender request bodies. */
export function tenderBody(tenders: TenderDraft[]) {
  return tenders.map((t) => ({
    methodId: t.methodId,
    amount: centsToDecimal(toCents(t.amount) ?? 0n),
    reference: t.reference.trim() || null,
    cardLast4: t.cardLast4.trim() || null,
    approvalCode: t.approvalCode.trim() || null,
    ...(t.type === 'CARD' && t.cardBrand ? { cardBrand: t.cardBrand } : {}),
    ...(t.type === 'CARD' && t.terminalId?.trim() ? { terminalId: t.terminalId.trim() } : {}),
  }));
}
