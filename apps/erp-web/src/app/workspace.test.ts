import { describe, expect, it } from 'vitest';
import { summarize, withStateDefaults } from './workspace';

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
