import { describe, expect, it } from 'vitest';
import { allocationBody, checkAllocations, fillOldestFirst, serverCents, sumServer } from './money';

describe('receivables money (V26)', () => {
  it('reads server amounts as cents, half-up on the magnitude', () => {
    expect(serverCents(1593)).toBe(159300n);
    expect(serverCents('1593.000000')).toBe(159300n);
    expect(serverCents(1234.5)).toBe(123450n);
    expect(serverCents('0.004999')).toBe(0n);
    expect(serverCents('0.005')).toBe(1n);
    expect(serverCents('-12.345')).toBe(-1235n);
    expect(serverCents(null)).toBe(0n);
    expect(serverCents('abc')).toBe(0n);
    expect(sumServer([0.1, 0.2, '0.30'])).toBe(60n);
  });

  it('fills a receipt oldest due first up to each open amount', () => {
    const invoices = [
      { id: 'a', open: 50000n },
      { id: 'b', open: 30000n },
      { id: 'c', open: 10000n },
    ];
    expect(fillOldestFirst(65000n, invoices)).toEqual({ a: '500.00', b: '150.00', c: '' });
    expect(fillOldestFirst(100000n, invoices)).toEqual({ a: '500.00', b: '300.00', c: '100.00' });
    expect(fillOldestFirst(0n, invoices)).toEqual({ a: '', b: '', c: '' });
  });

  it('keeps the remainder as an advance and refuses over-allocation', () => {
    const invoices = [
      { id: 'a', number: 'INV-A', open: 50000n },
      { id: 'b', number: 'INV-B', open: 30000n },
    ];
    const ok = checkAllocations(100000n, invoices, { a: '500', b: '120.5' });
    expect(ok.allocated).toBe(62050n);
    expect(ok.remainder).toBe(37950n);
    expect(ok.problem).toBe('');
    const tooMuch = checkAllocations(100000n, invoices, { a: '500', b: '300.01' });
    expect(tooMuch.invalid).toEqual(['b']);
    expect(tooMuch.problem).toContain('INV-B');
    const over = checkAllocations(40000n, invoices, { a: '300', b: '200' });
    expect(over.remainder).toBe(-10000n);
    expect(over.problem).toBe('The allocations are more than the amount available.');
    const malformed = checkAllocations(100000n, invoices, { a: '1.234' });
    expect(malformed.invalid).toEqual(['a']);
    expect(allocationBody({ a: '500', b: '', c: '0', d: '12.5' })).toEqual([
      { invoiceId: 'a', amount: '500.00' },
      { invoiceId: 'd', amount: '12.50' },
    ]);
    expect(allocationBody({ a: '500', b: '20' }, [{ id: 'b' }])).toEqual([
      { invoiceId: 'b', amount: '20.00' },
    ]);
  });
});
