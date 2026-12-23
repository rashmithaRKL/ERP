import { describe, expect, it } from 'vitest';
import { parseFavorites, summarize, withStateDefaults } from './workspace';

describe('workspace state for a till-only cashier (V84)', () => {
  it('summarizes a state without manufacturing sections', () => {
    expect(summarize({ mrp: [] })).toEqual({
      active: [],
      shortages: [],
      pendingQc: [],
      output: 0,
      scrap: 0,
      yieldPct: 0,
    });
  });

  it('fills the sections the API leaves out and keeps the ones it sends', () => {
    const state = withStateDefaults({ company: { id: 'c', name: 'Dex' }, sync: { id: 'sync', pending: 0 } });
    expect(state.orders).toEqual([]);
    expect(state.items).toEqual([]);
    expect(state.trend).toEqual([]);
    expect(state.metrics).toEqual({ id: 'metrics' });
    expect(state.company).toEqual({ id: 'c', name: 'Dex' });
    expect(state.sync).toEqual({ id: 'sync', pending: 0 });
    expect(withStateDefaults({ orders: [{ id: 'o1' }] }).orders).toEqual([{ id: 'o1' }]);
  });
});

describe('stored favorites (MB-1f)', () => {
  it('reads the saved page paths', () => {
    expect(parseFavorites('["/orders","/pos"]')).toEqual(['/orders', '/pos']);
    expect(parseFavorites(null)).toEqual([]);
  });

  it('ignores a damaged or unexpected value instead of failing the workspace', () => {
    expect(parseFavorites('{not json')).toEqual([]);
    expect(parseFavorites('{"a":1}')).toEqual([]);
    expect(parseFavorites('"/orders"')).toEqual([]);
    expect(parseFavorites('["/orders",7,null,{"x":1}]')).toEqual(['/orders']);
  });
});
