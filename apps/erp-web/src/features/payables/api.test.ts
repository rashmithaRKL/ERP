import { describe, expect, it } from 'vitest';
import { allocateOldestFirst, centsText, decimalCents, monthStart, qs, startLine } from './api';

describe('payables allocation helpers', () => {
  it('reads server decimals as whole cents without floats', () => {
    expect(decimalCents('1180.000000')).toBe(118000n);
    expect(decimalCents('899.999991')).toBe(89999n);
    expect(decimalCents(12.5)).toBe(1250n);
    expect(centsText(118000n)).toBe('1180.00');
    expect(centsText(-5n)).toBe('-0.05');
  });

  it('allocates oldest due first and leaves the rest as an advance', () => {
    const invoices = [
      { id: 'a', available: '1180.000000' },
      { id: 'b', available: '590' },
      { id: 'c', available: '118' },
    ];
    expect(allocateOldestFirst('1500', invoices)).toEqual({ a: '1180.00', b: '320.00' });
    expect(allocateOldestFirst('5000', invoices)).toEqual({ a: '1180.00', b: '590.00', c: '118.00' });
    expect(allocateOldestFirst('', invoices)).toEqual({});
  });

  it('builds query strings from the filled values only', () => {
    expect(qs({ status: 'open', supplierId: '', q: undefined, limit: 25 })).toBe('?status=open&limit=25');
    expect(qs({})).toBe('');
  });

  it('starts an invoice line in the purchase unit only when the open quantity converts exactly', () => {
    const receipt = { id: 'r', uom: 'kg', invoiceable: '250', unit_cost: '120' };
    expect(startLine(receipt, { id: 'l', unit: 'bag', factor: '25', unit_cost: '3000' })).toEqual({
      unit: 'bag',
      quantity: '10',
      price: '3000',
    });
    expect(
      startLine(
        { ...receipt, invoiceable: '260' },
        { id: 'l', unit: 'bag', factor: '25.5', unit_cost: '3060' },
      ),
    ).toEqual({
      unit: 'kg',
      quantity: '260',
      price: '120',
    });
    expect(startLine(receipt, { id: 'l', unit: 'kg', factor: '1', unit_cost: '120' }).unit).toBe('kg');
    expect(startLine(receipt, undefined).unit).toBe('kg');
  });

  it('gives the first day of a month', () => {
    expect(monthStart('2026-12-17')).toBe('2026-12-01');
  });
});
