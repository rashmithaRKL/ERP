import { describe, expect, it } from 'vitest';
import {
  awaitsProduction,
  balanceDueCents,
  calendarRange,
  canBookCakes,
  canChangeProduction,
  canRunProduction,
  canSeePayments,
  depositBalance,
  fulfilmentStatus,
  groupByDay,
  hasProductionChange,
  localTime,
  nextStage,
  orderStatus,
  paymentStatus,
  productionBody,
  weekStart,
} from './cakeOrders';
import type { CakePickup } from './cakeOrders';

const as =
  (role: string) =>
  (...roles: string[]) =>
    role === 'ADMIN' || roles.includes(role);

const cake = (over: Record<string, unknown> = {}): CakePickup =>
  ({
    id: 'p1',
    number: 'PU-000001',
    kind: 'CAKE',
    status: 'OPEN',
    order_status: 'OPEN',
    fulfilment_status: 'AWAITING_PRODUCTION',
    version: 2,
    pickup_at: '2026-12-24T16:00',
    quoted_total: '5000.00',
    advance_amount: '1500.00',
    cake: {
      event: 'Birthday',
      production_at: '2026-12-24T09:00',
      design: 'Pink roses',
      flavour: 'Chocolate',
      size: '1 kg',
      allergens: 'Nuts',
      maker_id: 'u-baker',
    },
    ...over,
  }) as unknown as CakePickup;

describe('cake roles (V115)', () => {
  it('lets the till book, the POS managers run production and the till, managers and finance see payments', () => {
    expect(canBookCakes(as('CASHIER'))).toBe(true);
    expect(canBookCakes(as('SALES'))).toBe(true);
    expect(canBookCakes(as('FINANCE'))).toBe(false);
    expect(canRunProduction(as('SALES'))).toBe(true);
    expect(canRunProduction(as('ADMIN'))).toBe(true);
    expect(canRunProduction(as('CASHIER'))).toBe(false);
    expect(canRunProduction(as('FINANCE'))).toBe(false);
    expect(canSeePayments(as('FINANCE'))).toBe(true);
    expect(canSeePayments(as('CASHIER'))).toBe(true);
    expect(canSeePayments(as('WAREHOUSE'))).toBe(false);
  });
});

describe('order, fulfilment and payment status (V115)', () => {
  it('reads the server codes and maps older reads onto them', () => {
    expect(orderStatus(cake())).toBe('OPEN');
    expect(orderStatus({ id: 'x', status: 'COLLECTED' })).toBe('COMPLETED');
    expect(orderStatus({ id: 'x', status: 'CANCELLED', order_status: 'EXPIRED' })).toBe('EXPIRED');
    expect(fulfilmentStatus({ id: 'x', kind: 'RESERVATION', status: 'OPEN' })).toBe('HELD');
    expect(fulfilmentStatus({ id: 'x', kind: 'CAKE', status: 'OPEN' })).toBe('AWAITING_PRODUCTION');
    expect(fulfilmentStatus({ id: 'x', kind: 'CAKE', status: 'COLLECTED' })).toBe('COLLECTED');
    expect(fulfilmentStatus({ id: 'x', kind: 'CAKE', status: 'CANCELLED' })).toBe('RELEASED');
  });

  it('derives the payment status from the total, deposit and order status unless the server sends one', () => {
    expect(paymentStatus(cake())).toBe('DEPOSIT_PAID');
    expect(paymentStatus(cake({ advance_amount: '0.00' }))).toBe('UNPAID');
    expect(paymentStatus(cake({ advance_amount: '5000.00' }))).toBe('PAID');
    expect(paymentStatus(cake({ order_status: 'COMPLETED', status: 'COLLECTED' }))).toBe('PAID');
    expect(paymentStatus(cake({ order_status: 'EXPIRED' }))).toBe('CREDIT_AVAILABLE');
    expect(paymentStatus(cake({ order_status: 'CANCELLED', advance_amount: '0' }))).toBe('NO_PAYMENT');
    expect(paymentStatus(cake({ payment_status: 'PART_PAID' }))).toBe('PART_PAID');
  });

  it('computes the balance due in exact cents and never below zero', () => {
    expect(balanceDueCents(cake())).toBe(350000n);
    expect(balanceDueCents(cake({ quoted_total: '0.30', advance_amount: '0.10' }))).toBe(20n);
    expect(balanceDueCents(cake({ advance_amount: '6000.00' }))).toBe(0n);
    expect(depositBalance('5000.00', '1499.99')).toBe(350001n);
    expect(depositBalance('5000.00', '')).toBe(500000n);
    expect(depositBalance('5000.00', '9000')).toBe(0n);
  });

  it('holds a structured cake back from collection until it is ready, but not a legacy cake', () => {
    expect(awaitsProduction(cake())).toBe(true);
    expect(awaitsProduction(cake({ fulfilment_status: 'READY' }))).toBe(false);
    expect(awaitsProduction(cake({ cake: { production_at: null, maker_id: null } }))).toBe(false);
    expect(awaitsProduction(cake({ kind: 'RESERVATION', cake: null }))).toBe(false);
    expect(awaitsProduction(cake({ order_status: 'COMPLETED' }))).toBe(false);
  });
});

describe('production stages (V115)', () => {
  it('moves one stage at a time and stops at ready', () => {
    expect(nextStage('AWAITING_PRODUCTION')).toBe('IN_PRODUCTION');
    expect(nextStage('IN_PRODUCTION')).toBe('READY');
    expect(nextStage('READY')).toBeNull();
    expect(nextStage('HELD')).toBeNull();
    expect(canChangeProduction(cake())).toBe(true);
    expect(canChangeProduction(cake({ order_status: 'COMPLETED', fulfilment_status: 'COLLECTED' }))).toBe(
      false,
    );
    expect(
      canChangeProduction({ id: 'x', kind: 'RESERVATION', order_status: 'OPEN', fulfilment_status: 'HELD' }),
    ).toBe(false);
  });

  it('sends the version and only the changed fields; an emptied schedule or maker is cleared with null', () => {
    expect(productionBody(cake(), { stage: 'IN_PRODUCTION' })).toEqual({
      expectedVersion: 2,
      fulfilmentStatus: 'IN_PRODUCTION',
    });
    const unchanged = productionBody(cake(), {
      stage: 'AWAITING_PRODUCTION',
      productionAt: '2026-12-24T09:00',
      makerId: 'u-baker',
      reason: '  ',
    });
    expect(unchanged).toEqual({ expectedVersion: 2 });
    expect(hasProductionChange(unchanged)).toBe(false);
    expect(productionBody(cake(), { productionAt: '', makerId: '', reason: ' Oven 2 ' })).toEqual({
      expectedVersion: 2,
      productionAt: null,
      makerId: null,
      reason: 'Oven 2',
    });
    expect(productionBody(cake({ version: undefined }), { makerId: 'u-2' })).toEqual({
      expectedVersion: 0,
      makerId: 'u-2',
    });
  });
});

describe('calendar ranges (V115)', () => {
  it('shows a Monday-to-Sunday week or a single day as a half-open local range', () => {
    expect(weekStart('2026-12-23')).toBe('2026-12-21');
    expect(weekStart('2026-12-27')).toBe('2026-12-21');
    expect(weekStart('2026-12-21')).toBe('2026-12-21');
    const week = calendarRange('week', '2026-12-31');
    expect(week.days).toEqual([
      '2026-12-28',
      '2026-12-29',
      '2026-12-30',
      '2026-12-31',
      '2027-01-01',
      '2027-01-02',
      '2027-01-03',
    ]);
    expect(week.from).toBe('2026-12-28T00:00');
    expect(week.to).toBe('2027-01-04T00:00');
    expect(calendarRange('day', '2026-12-24')).toEqual({
      days: ['2026-12-24'],
      from: '2026-12-24T00:00',
      to: '2026-12-25T00:00',
    });
  });

  it('places a cake on its production day, or its pickup day while unscheduled', () => {
    const scheduled = cake({ id: 'a' });
    const unscheduled = cake({
      id: 'b',
      pickup_at: '2026-12-25T10:00',
      cake: { production_at: null, maker_id: null },
    });
    const days = groupByDay(['2026-12-24', '2026-12-25'], [scheduled, unscheduled]);
    expect(days.map((day) => day.items.map((item) => item.id))).toEqual([['a'], ['b']]);
  });

  it('formats local times without shifting them through a time zone', () => {
    expect(localTime('2026-12-24T09:30')).toBe('24 Dec 09:30');
    expect(localTime('2026-12-24')).toBe('24 Dec');
    expect(localTime(null)).toBe('');
  });
});
