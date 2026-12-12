import { expect, it } from 'vitest';
import { summarize } from './workspace';

it('opens a cashier workspace when manufacturing sections are omitted by the API', () => {
  expect(summarize({ mrp: [] })).toEqual({
    active: [],
    shortages: [],
    pendingQc: [],
    output: 0,
    scrap: 0,
    yieldPct: 0,
  });
});
