import { describe, expect, it } from 'vitest';
import { addToCart, emptyCart, updateLine } from './cart';
import type { Cart } from './cart';
import {
  cashChange,
  categoryIcon,
  discountMode,
  estimateSale,
  initials,
  keyCategories,
  panelDialog,
  payPreset,
  percentOf,
  stepQuantity,
  tenderTiles,
  withSaleDiscount,
} from './sale';

const entry = (itemId: string, unitPrice: string, openPrice = false) => ({
  itemId,
  chargeCode: null,
  unit: 'ea',
  description: itemId,
  sku: itemId.toUpperCase(),
  unitPrice,
  openPrice,
});

describe('?panel= links from the terminal navigation (V90)', () => {
  const selling = { maySell: true, hasSession: true };

  it('opens the matching till dialog, cake orders and reservations each their own list', () => {
    expect(panelDialog('parked', selling)).toEqual({ dialog: 'parked' });
    expect(panelDialog('pickups', selling)).toEqual({ dialog: 'pickups' });
    expect(panelDialog('reservations', selling)).toEqual({ dialog: 'reservations' });
    expect(panelDialog('return', selling)).toEqual({ dialog: 'return' });
    expect(panelDialog('shift', selling)).toEqual({ dialog: 'shift' });
  });

  it('ignores a missing or unknown panel', () => {
    expect(panelDialog(null, selling)).toBeNull();
    expect(panelDialog('', selling)).toBeNull();
    expect(panelDialog('receipts', selling)).toBeNull();
  });

  it('opens My Shift without a session and explains why the other panels cannot open', () => {
    expect(panelDialog('shift', { maySell: false, hasSession: false })).toEqual({ dialog: 'shift' });
    expect(panelDialog('parked', { maySell: false, hasSession: false })).toEqual({
      problem: 'Open a session on this register first (My Shift).',
    });
    expect(panelDialog('return', { maySell: false, hasSession: true })).toEqual({
      problem: 'Another cashier has the session on this register. Choose another counter.',
    });
  });

  it('keeps till dialogs closed while a payment is in progress, but still opens My Shift', () => {
    const paying = { maySell: true, hasSession: true, locked: true };
    expect(panelDialog('parked', paying)).toEqual({
      problem: 'Finish or check the payment in progress first.',
    });
    expect(panelDialog('shift', paying)).toEqual({ dialog: 'shift' });
  });
});

describe('payment tiles (V90)', () => {
  it('shows only the tenders the register has, the first method of each type, and Split for several', () => {
    const methods = [
      { id: 'm-card', type: 'CARD' },
      { id: 'm-cash', type: 'CASH' },
      { id: 'm-amex', type: 'CARD' },
      { id: 'm-acct', type: 'ON_ACCOUNT' },
    ];
    expect(tenderTiles(methods)).toEqual([
      { key: 'CASH', label: 'Cash', methodId: 'm-cash' },
      { key: 'CARD', label: 'Card', methodId: 'm-card' },
      { key: 'SPLIT', label: 'Split', methodId: null },
    ]);
  });

  it('offers QR / Bank for a bank method and no Split for a single method', () => {
    expect(tenderTiles([{ id: 'b', type: 'BANK' }])).toEqual([
      { key: 'BANK', label: 'QR / Bank', methodId: 'b' },
    ]);
    expect(tenderTiles([])).toEqual([]);
  });

  it('presets the Pay dialog: cash with the amount received, card for the total, Split empty', () => {
    const [cash, card, split] = tenderTiles([
      { id: 'c', type: 'CASH' },
      { id: 'k', type: 'CARD' },
    ]);
    expect(payPreset(cash, 104000n, '2,000')).toEqual({ methodId: 'c', amount: '2000.00' });
    expect(payPreset(cash, 104000n, '')).toEqual({ methodId: 'c', amount: '1040.00' });
    expect(payPreset(cash, 104000n, 'abc')).toEqual({ methodId: 'c', amount: '1040.00' });
    expect(payPreset(card, 104000n, '2000')).toEqual({ methodId: 'k', amount: '1040.00' });
    expect(payPreset(split, 104000n, '2000')).toBe('split');
    expect(payPreset(undefined, 104000n, '')).toBeUndefined();
  });
});

describe('cash change preview (V90)', () => {
  it('gives the change from the cash received', () => {
    expect(cashChange(104000n, '2000')).toEqual({ received: 200000n, change: 96000n, short: null });
    expect(cashChange(104000n, '1040.00')).toEqual({ received: 104000n, change: 0n, short: null });
  });

  it('shows how much is short, and nothing for a blank or invalid amount or an unknown total', () => {
    expect(cashChange(104000n, '1000')).toEqual({ received: 100000n, change: null, short: 4000n });
    expect(cashChange(104000n, '')).toEqual({ received: null, change: null, short: null });
    expect(cashChange(104000n, '10.005')).toEqual({ received: null, change: null, short: null });
    expect(cashChange(null, '500')).toEqual({ received: 50000n, change: null, short: null });
  });
});

describe('sale discount as % or LKR (V90)', () => {
  const cart: Cart = addToCart(emptyCart(), entry('cupcake', '250.00'), '4');

  it('keeps one of percentage or amount, never both', () => {
    const pct = withSaleDiscount(cart, 'PCT', '10');
    expect([pct.saleDiscountPct, pct.saleDiscountAmount]).toEqual(['10', null]);
    expect(discountMode(pct)).toBe('PCT');
    const amount = withSaleDiscount(pct, 'AMOUNT', '50');
    expect([amount.saleDiscountPct, amount.saleDiscountAmount]).toEqual([null, '50']);
    expect(discountMode(amount)).toBe('AMOUNT');
    const cleared = withSaleDiscount(amount, 'AMOUNT', '  ');
    expect([cleared.saleDiscountPct, cleared.saleDiscountAmount]).toEqual([null, null]);
  });

  it('rounds a percentage half up to the cent like the server', () => {
    expect(percentOf(33333n, '10')).toBe(3333n);
    expect(percentOf(33335n, '10')).toBe(3334n);
    expect(percentOf(10000n, '12.5')).toBe(1250n);
    expect(percentOf(10000n, '100.01')).toBeNull();
    expect(percentOf(10000n, 'x')).toBeNull();
  });

  it('estimates subtotal, line and sale discounts and the total before the quote', () => {
    let next = addToCart(cart, entry('sprinkles', '290.00'));
    next = addToCart(next, entry('flour', '180.00'), '0.333');
    expect(estimateSale(next)).toEqual({
      lines: [100000n, 29000n, 5994n],
      subtotal: 134994n,
      discount: 0n,
      total: 134994n,
    });
    const [cupcakes] = next.lines;
    next = updateLine(next, cupcakes.key, { discountPct: '10' });
    next = withSaleDiscount(next, 'PCT', '5');
    // Left after the line discount: 1349.94 − 100.00 = 1249.94; 5% of it is 62.497 → 62.50.
    expect(estimateSale(next)).toMatchObject({ subtotal: 134994n, discount: 16250n, total: 118744n });
    next = withSaleDiscount(next, 'AMOUNT', '2000');
    expect(estimateSale(next)).toMatchObject({ discount: 134994n, total: 0n });
  });

  it('uses the entered price of an open-price line and skips lines that are not valid yet', () => {
    let next = addToCart(emptyCart(), entry('cake', '0', true), '1', null);
    expect(estimateSale(next).lines).toEqual([null]);
    next = updateLine(next, next.lines[0].key, { unitPrice: '4500' });
    expect(estimateSale(next)).toMatchObject({ lines: [450000n], total: 450000n });
    next = updateLine(next, next.lines[0].key, { quantity: '0' });
    expect(estimateSale(next)).toMatchObject({ lines: [null], subtotal: 0n });
  });
});

describe('cart line display (V90)', () => {
  it('steps quantities by whole units and stops above zero', () => {
    expect(stepQuantity('4', 1)).toBe('5');
    expect(stepQuantity('2', -1)).toBe('1');
    expect(stepQuantity('1', -1)).toBeNull();
    expect(stepQuantity('0.4', 1)).toBe('1.4');
    expect(stepQuantity('0.4', -1)).toBeNull();
    expect(stepQuantity('', 1)).toBe('1');
  });

  it('makes placeholder initials and category icons', () => {
    expect(initials('Cupcake (Single)')).toBe('CS');
    expect(initials('Sprinkles')).toBe('SP');
    expect(initials('  ')).toBe('?');
    expect(categoryIcon('Cakes')).toBe('cake');
    expect(categoryIcon('Baking Tools')).toBe('tools');
    expect(categoryIcon('Celebration')).toBe('celebration');
    expect(categoryIcon('Misc')).toBe('tag');
    expect(keyCategories([{ category: 'Cakes' }, { category: null }, { category: 'Cakes' }])).toEqual([
      'Cakes',
      'Quick keys',
    ]);
  });
});
