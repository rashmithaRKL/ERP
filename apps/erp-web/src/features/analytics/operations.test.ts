import { describe, expect, it } from 'vitest';
import { readOperationsRange, validOperationsRange } from './operations';

const fallback = { from: '2026-11-19', to: '2026-12-02' };

describe('operations analytics dates', () => {
  it('restores a complete range from a shared link', () => {
    const params = new URLSearchParams('from=2024-02-29&to=2024-03-01');
    expect(readOperationsRange(params, fallback)).toEqual({ from: '2024-02-29', to: '2024-03-01' });
  });

  it.each([
    'to=2026-12-02',
    'from=2025-02-29&to=2025-03-01',
    'from=2026-12-01&to=2026-12-03',
    'from=2026-12-02&to=2026-12-01',
    'from=2026-11-19T00%3A00%3A00Z&to=2026-12-02',
  ])('falls back on a missing or invalid URL range (%s)', (query) => {
    expect(readOperationsRange(new URLSearchParams(query), fallback)).toEqual(fallback);
  });

  it('counts inclusive leap-year days and rejects ranges beyond 366 days', () => {
    expect(validOperationsRange({ from: '2024-01-01', to: '2024-12-31' }, fallback.to)).toBe(true);
    expect(validOperationsRange({ from: '2024-01-01', to: '2025-01-01' }, fallback.to)).toBe(false);
  });
});
