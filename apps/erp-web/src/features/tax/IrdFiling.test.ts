import { describe, expect, it } from 'vitest';
import { codeMonth, periodCode } from './IrdFiling';

describe('IRD period codes', () => {
  it('builds monthly and quarterly codes as the IRD guide names them', () => {
    expect(periodCode('2026-09', false)).toBe('2633');
    expect(periodCode('2026-09', true)).toBe('2630');
    expect(periodCode('2026-01', false)).toBe('2611');
    expect(periodCode('2026-12', false)).toBe('2643');
    expect(periodCode('', false)).toBe('');
  });

  it('reads a code back into the month picker', () => {
    expect(codeMonth('2633')).toBe('2026-09');
    expect(codeMonth('2630')).toBe('2026-07');
    expect(codeMonth('2650')).toBe('');
  });
});
