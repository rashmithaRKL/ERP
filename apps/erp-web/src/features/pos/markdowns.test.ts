import { describe, expect, it } from 'vitest';
import { emptyCart } from './cart';
import type { Cart, CartLine } from './cart';
import { colomboTime, markdownLabel, offlineMarkdowns, withMarkdowns } from './markdowns';
import type { PackMarkdowns } from './markdowns';
import { offlineCartProblem, offlineQuote } from './offlineTill/core';
import type { OfflinePack } from './offlineTill/core';

const line = (itemId: string, quantity: string, price: string, patch: Partial<CartLine> = {}): CartLine => ({
  key: `${itemId}-${quantity}-${price}`,
  itemId,
  chargeCode: null,
  unit: 'pcs',
  description: itemId,
  sku: itemId.toUpperCase(),
  quantity,
  listPrice: price,
  unitPrice: null,
  openPrice: false,
  minPrice: null,
  maxPrice: null,
  discountPct: null,
  discountAmount: null,
  ...patch,
});

const cartOf = (...lines: CartLine[]): Cart => ({ ...emptyCart(), lines });

const MARKDOWNS: PackMarkdowns = {
  evening: [
    {
      item_id: 'bun',
      uom: 'pcs',
      rule_id: 'r-evening',
      name: 'Evening bread',
      percent: '30.00',
      starts_at: '18:00',
      ends_at: '21:30',
    },
  ],
  day_old: [
    {
      item_id: 'slice',
      uom: 'pcs',
      rule_id: 'r-day-old',
      percent: '40.00',
      quantity: '3.000000',
      starts_at: null,
      ends_at: null,
    },
  ],
};

describe('markdowns at the till (V128)', () => {
  it('reads the label of a quoted line and the till clock in Sri Lanka', () => {
    expect(markdownLabel({ markdown: { label: 'Evening bread −30%' } as never })).toBe('Evening bread −30%');
    expect(markdownLabel({ markdown: null })).toBe('');
    expect(markdownLabel(undefined)).toBe('');
    expect(colomboTime(new Date('2026-12-25T13:30:00Z'))).toBe('19:00');
  });

  it('gives the evening rule inside its window only, as the server prices it', () => {
    const cart = cartOf(line('bun', '3', '80.00'));
    expect(offlineMarkdowns(cart, MARKDOWNS, '19:00')).toEqual([
      { amount: 7200n, label: 'Evening bread −30%' },
    ]);
    expect(offlineMarkdowns(cart, MARKDOWNS, '12:00')).toEqual([null]);
    expect(offlineMarkdowns(cart, MARKDOWNS, '21:30')).toEqual([null]);
    expect(offlineMarkdowns(cart, undefined, '19:00')).toEqual([null]);
  });

  it('marks down only the day-old units left, counted down across the lines of the cart', () => {
    const four = offlineMarkdowns(cartOf(line('slice', '4', '350.00')), MARKDOWNS, '10:00');
    // Three of four slices at 40 % off: 1 400 × (3 × 40) / (4 × 100) = 420.
    expect(four).toEqual([{ amount: 42000n, label: 'Day-old −40% ×3' }]);
    const split = offlineMarkdowns(
      cartOf(line('slice', '2', '350.00'), line('slice', '2', '350.00')),
      MARKDOWNS,
      '10:00',
    );
    expect(split).toEqual([
      { amount: 28000n, label: 'Day-old −40%' },
      { amount: 14000n, label: 'Day-old −40% ×1' },
    ]);
  });

  it('gives day-old units the larger percentage when an evening rule also applies', () => {
    const both: PackMarkdowns = {
      evening: [{ ...MARKDOWNS.evening[0], item_id: 'slice', percent: '50' }],
      day_old: MARKDOWNS.day_old,
    };
    expect(offlineMarkdowns(cartOf(line('slice', '5', '100.00')), both, '19:00')).toEqual([
      { amount: 25000n, label: 'Day-old −50% ×3 · Evening bread −50% ×2' },
    ]);
  });

  it('leaves lines in another unit and charge lines alone (the pack has no unit factors)', () => {
    const cart = cartOf(
      line('bun', '1', '960.00', { unit: 'tray' }),
      line('bun', '2', '80.00', { unit: null }),
      line('', '1', '50.00', { itemId: null, chargeCode: 'BAG' }),
    );
    expect(offlineMarkdowns(cart, MARKDOWNS, '19:00')).toEqual([
      null,
      { amount: 4800n, label: 'Evening bread −30%' },
      null,
    ]);
  });

  it("folds the markdown and the cashier's own discount into one amount", () => {
    const cart = cartOf(line('bun', '3', '80.00', { discountPct: '10' }), line('cake', '1', '500.00'));
    const folded = withMarkdowns(cart, offlineMarkdowns(cart, MARKDOWNS, '19:00'));
    // 72.00 markdown + 10 % of the 168.00 left.
    expect(folded.lines[0]).toMatchObject({ discountPct: null, discountAmount: '88.80' });
    expect(folded.lines[1]).toBe(cart.lines[1]);
    expect(withMarkdowns(cart, [null, null])).toBe(cart);
  });
});

describe('an offline sale with a markdown', () => {
  const pack = (markdowns?: PackMarkdowns): OfflinePack => ({
    version: 'v1',
    generated_at: '2026-12-25T09:58:00Z',
    expires_at: '2026-12-26T09:58:00Z',
    saved_at: '2026-12-25T09:58:00Z',
    cashier: { id: 'u1', name: 'Nimali' },
    register: {
      id: 'r1',
      code: 'FC',
      name: 'Front counter',
      prices_include_tax: true,
      max_discount_pct: '10',
    },
    session: { id: 's1', number: 'S-1' },
    business_date: '2026-12-25',
    methods: [],
    items: [{ id: 'bun', item_id: 'bun', unit: 'pcs', sku: 'BUN', name: 'Fish bun', unit_price: '80.00' }],
    units: [],
    block: null,
    block_size: 200,
    markdowns,
  });
  const evening = new Date('2026-12-25T13:30:00Z');

  it('charges the marked-down price and sends the markdown inside the line discount', () => {
    const quote = offlineQuote(cartOf(line('bun', '3', '80.00')), pack(MARKDOWNS), evening);
    expect(quote.total).toBe(16800n);
    expect(quote.discount).toBe(7200n);
    expect(quote.cart?.lines[0].discountAmount).toBe('72.00');
    expect(quote.markdowns?.[0]?.label).toBe('Evening bread −30%');
    expect(offlineQuote(cartOf(line('bun', '3', '80.00')), pack(), evening).total).toBe(24000n);
  });

  it("holds only the cashier's own discount to the register's limit", () => {
    const within = cartOf(line('bun', '3', '80.00', { discountAmount: '16.80' }));
    expect(offlineCartProblem(within, pack(MARKDOWNS), evening)).toBe('');
    const above = cartOf(line('bun', '3', '80.00', { discountAmount: '20.00' }));
    expect(offlineCartProblem(above, pack(MARKDOWNS), evening)).toContain('need a supervisor');
    // Without the markdown 20.00 of 240.00 is within 10 %.
    expect(offlineCartProblem(above, pack(), evening)).toBe('');
  });
});
