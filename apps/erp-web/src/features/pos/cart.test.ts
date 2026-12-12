import { describe, expect, it } from 'vitest';
import {
  addToCart,
  cartBody,
  cartProblem,
  checkTenders,
  emptyCart,
  fromMicros,
  keepApprovals,
  missingApprovals,
  proposeAmount,
  quickCash,
  removeLine,
  tenderBody,
  toMicros,
  updateLine,
} from './cart';
import type { Entry, MethodType, TenderDraft } from './cart';

const bottle: Entry = {
  itemId: 'bottle',
  chargeCode: null,
  unit: 'pcs',
  description: 'PET bottle 1L',
  sku: 'BT-1',
  unitPrice: '32.000000',
  openPrice: false,
};
const delivery: Entry = {
  itemId: null,
  chargeCode: 'DELIVERY',
  unit: null,
  description: 'Delivery charge',
  sku: 'DELIVERY',
  unitPrice: 500,
  openPrice: true,
  minPrice: 250,
  maxPrice: 2500,
};

const tender = (type: MethodType, amount: string, extra: Partial<TenderDraft> = {}): TenderDraft => ({
  key: `${type}-${amount}`,
  methodId: type.toLowerCase(),
  type,
  name: type === 'CASH' ? 'Cash' : type === 'CARD' ? 'Card' : type === 'ON_ACCOUNT' ? 'On account' : type,
  referenceRequired: false,
  amount,
  reference: '',
  cardLast4: '',
  approvalCode: '',
  ...extra,
});

describe('cart maths (V84)', () => {
  it('keeps quantities exact to six decimals', () => {
    expect(toMicros('0.1')).toBe(100000n);
    expect(fromMicros(toMicros('0.1')! + toMicros('0.2')!)).toBe('0.3');
    expect(toMicros('1.0000001')).toBeNull();
    expect(toMicros('-1')).toBeNull();
    expect(fromMicros(toMicros('12,500.250')!)).toBe('12500.25');
  });

  it('adds the same item to its line and an open-price entry as a new line', () => {
    let cart = addToCart(emptyCart(), bottle);
    cart = addToCart(cart, bottle, '2.5');
    expect(cart.lines).toHaveLength(1);
    expect(cart.lines[0]).toMatchObject({ quantity: '3.5', listPrice: '32.00', unitPrice: null });
    cart = addToCart(cart, delivery, '1', '750');
    cart = addToCart(cart, delivery, '1', '300');
    expect(cart.lines.map((l) => l.unitPrice)).toEqual([null, '750', '300']);
    expect(cart.lines[1]).toMatchObject({ minPrice: '250.00', maxPrice: '2500.00' });
    // A discounted line is not merged into.
    cart = updateLine(cart, cart.lines[0].key, { discountPct: '5' });
    cart = addToCart(cart, bottle);
    expect(cart.lines).toHaveLength(4);
    expect(removeLine(cart, cart.lines[3].key).lines).toHaveLength(3);
  });

  it('builds the request body and names the first problem', () => {
    expect(cartProblem(emptyCart())).toBe('Add an item to the sale.');
    let cart = addToCart(emptyCart(), bottle, '10');
    cart = addToCart(cart, delivery);
    expect(cartProblem(cart)).toBe('Enter a price for Delivery charge.');
    cart = updateLine(cart, cart.lines[1].key, { unitPrice: '1,250.5' });
    cart = updateLine(cart, cart.lines[0].key, { discountPct: '5', discountAmount: '10' });
    expect(cartProblem(cart)).toBe('Line 1: give a percentage or an amount, not both.');
    cart = updateLine(cart, cart.lines[0].key, { discountAmount: null });
    cart = {
      ...cart,
      customerId: 'c1',
      saleDiscountAmount: ' 20 ',
      approvals: [{ id: 'o1', action: 'DISCOUNT', subject: 'SALE', amount: '20.00' }],
    };
    expect(cartProblem(cart)).toBe('');
    expect(cartBody(cart)).toEqual({
      customerId: 'c1',
      lines: [
        {
          itemId: 'bottle',
          chargeCode: null,
          unit: 'pcs',
          quantity: '10',
          unitPrice: null,
          discountPct: '5',
          discountAmount: null,
        },
        {
          itemId: null,
          chargeCode: 'DELIVERY',
          unit: null,
          quantity: '1',
          unitPrice: '1250.5',
          discountPct: null,
          discountAmount: null,
        },
      ],
      saleDiscountPct: null,
      saleDiscountAmount: '20',
      overrideIds: ['o1'],
    });
    expect(cartProblem({ ...cart, saleDiscountPct: '120' })).toBe('The sale discount is not valid.');
  });
});

describe('supervisor approvals (V84)', () => {
  it('match each requirement once by action, subject and amount to the cent', () => {
    const required = [
      { action: 'DISCOUNT', subject: 'SALE', amount: '20.000000', reason: 'sale discount' },
      { action: 'PRICE_OVERRIDE', subject: 'PRICE:bottle:pcs', amount: 28, reason: 'price' },
    ];
    const granted = [
      { id: 'a', action: 'DISCOUNT', subject: 'SALE', amount: '20.00' },
      { id: 'b', action: 'PRICE_OVERRIDE', subject: 'PRICE:bottle:pcs', amount: '27.00' },
    ];
    expect(missingApprovals(required, granted)).toEqual([required[1]]);
    expect(keepApprovals(required, granted).map((a) => a.id)).toEqual(['a']);
    expect(missingApprovals(required, [...granted, { ...granted[1], id: 'c', amount: '28' }])).toEqual([]);
    expect(missingApprovals([required[0], required[0]], [granted[0]])).toHaveLength(1);
  });
});

describe('tender maths (V84)', () => {
  it('gives change from cash after the other payments', () => {
    const check = checkTenders(123456n, [tender('CARD', '1000'), tender('CASH', '300')], false);
    expect(check).toMatchObject({
      nonCash: 100000n,
      cash: 30000n,
      remaining: 0n,
      change: 6544n,
      problem: '',
    });
  });

  it('refuses short cash, overpaid cards, a second cash line and cash nobody owes', () => {
    expect(checkTenders(10000n, [tender('CASH', '50')], false).problem).toBe(
      'The cash given is Rs. 50.00 short.',
    );
    expect(checkTenders(10000n, [tender('CARD', '150')], false).problem).toMatch(
      /cannot be more than Rs. 100.00/,
    );
    expect(checkTenders(10000n, [tender('CASH', '50'), tender('CASH', '60')], false).problem).toBe(
      'Take cash as one payment line.',
    );
    expect(checkTenders(10000n, [tender('CARD', '100'), tender('CASH', '10')], false).problem).toBe(
      'No cash is due: the other payments cover the total.',
    );
    expect(checkTenders(10000n, [tender('CARD', '40')], false)).toMatchObject({
      remaining: 6000n,
      problem: 'Rs. 60.00 still to pay.',
    });
    expect(checkTenders(10000n, [], false).problem).toBe('Rs. 100.00 still to pay.');
  });

  it('needs a named customer for account and store credit, and references where required', () => {
    expect(checkTenders(10000n, [tender('ON_ACCOUNT', '100')], false).problem).toBe(
      'On account needs a named customer.',
    );
    expect(checkTenders(10000n, [tender('ON_ACCOUNT', '100')], true).problem).toBe('');
    expect(checkTenders(10000n, [tender('STORE_CREDIT', '100')], true, 5000n).problem).toBe(
      'The customer has Rs. 50.00 of store credit.',
    );
    expect(
      checkTenders(10000n, [tender('BANK', '100', { name: 'Bank / QR', referenceRequired: true })], false)
        .problem,
    ).toBe('Bank / QR needs a reference.');
    expect(checkTenders(10000n, [tender('CARD', '100', { cardLast4: '42' })], false).problem).toBe(
      'Card digits are the last four numbers.',
    );
  });

  it('proposes what is still due and quick cash amounts', () => {
    expect(proposeAmount(123456n, [tender('CARD', '1000')])).toBe('234.56');
    expect(proposeAmount(10000n, [tender('CARD', '100')])).toBe('');
    expect(quickCash(123456n)).toEqual([123456n, 130000n, 150000n, 200000n, 500000n]);
    expect(quickCash(100000n)).toEqual([100000n, 500000n]);
    expect(quickCash(0n)).toEqual([]);
    expect(tenderBody([tender('CARD', '1,000.5', { cardLast4: '4242', reference: ' TID 1 ' })])).toEqual([
      { methodId: 'card', amount: '1000.50', reference: 'TID 1', cardLast4: '4242', approvalCode: null },
    ]);
  });
});
