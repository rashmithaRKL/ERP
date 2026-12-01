import { describe, expect, it } from 'vitest';
import { allocateOldestFirst, centsText, decimalCents, qs } from './api';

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
});
