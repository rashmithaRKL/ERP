import { describe, expect, it } from 'vitest';
import { posAmount, posCents, posMoney } from './money';

describe('point-of-sale money (V84)', () => {
  it('always shows two decimals', () => {
    expect(posMoney(71.5)).toBe('Rs. 71.50');
    expect(posMoney('7.500000')).toBe('Rs. 7.50');
    expect(posMoney('28.5')).toBe('Rs. 28.50');
    expect(posMoney(100)).toBe('Rs. 100.00');
    expect(posMoney(1234.5)).toBe('Rs. 1,234.50');
    expect(posMoney(0)).toBe('Rs. 0.00');
  });

  it('formats exact cents and negative amounts', () => {
    expect(posCents(2850n)).toBe('Rs. 28.50');
    expect(posCents(123456n)).toBe('Rs. 1,234.56');
    expect(posMoney(-20)).toBe('−Rs. 20.00');
    expect(posAmount(-20)).toBe('-20.00');
  });

  it('treats missing or malformed values as zero', () => {
    expect(posMoney(null)).toBe('Rs. 0.00');
    expect(posAmount('abc')).toBe('0.00');
  });
});
