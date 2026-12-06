import { describe, expect, it } from 'vitest';
import type { CostingSummary, State } from '../../lib/api';
import { buildAttention } from '../attention/attention';
import {
  barWidths,
  direction,
  drivers,
  monthLabel,
  monthsBack,
  pctText,
  typeLabel,
  varianceText,
} from './variance';

function state(costing: CostingSummary | undefined): State {
  return {
    company: { id: 't' },
    factories: [],
    warehouses: [],
    partners: [],
    machines: [],
    items: [],
    orders: [],
    boms: [],
    bomLines: [],
    sales: [],
    purchases: [],
    lots: [],
    inspections: [],
    mrp: [],
    trend: [],
    metrics: { id: 'metrics', overdue: 0, pending_qc: 0 },
    sync: { id: 'sync' },
    costing,
  };
}

const summary = (overrides: Partial<CostingSummary> = {}): CostingSummary => ({
  month: '2026-12',
  threshold_pct: 5,
  completed_orders: 0,
  without_standard: 0,
  unfavourable_orders: 0,
  unfavourable: [],
  items_without_standard: 0,
  drafts: 0,
  ...overrides,
});

const attention = (costing: CostingSummary, canOpen: (path: string) => boolean = () => true) =>
  buildAttention({
    data: state(costing),
    user: { id: 'u-planner', role: 'PLANNER' },
    today: '2026-12-05',
    purchaseApprovers: [],
    canOpen,
  });

describe('costing attention (V51)', () => {
  it('lists unfavourable orders above the threshold, each opening its drill-down', () => {
    const result = attention(
      summary({
        completed_orders: 9,
        unfavourable_orders: 2,
        unfavourable: [
          {
            id: 'mo-1',
            number: 'MO-0101',
            sku: 'FG-001',
            variance: 1250.5,
            variance_pct: 12.34,
            completed_on: '2026-12-03',
          },
          {
            id: 'mo-2',
            number: 'MO-0102',
            sku: 'FG-003',
            variance: 80,
            variance_pct: 6,
            completed_on: '2026-12-04',
          },
        ],
      }),
    );
    const group = result.groups.find((g) => g.key === 'costing-variances');
    expect(group?.title).toBe('2 completed orders this month have an unfavourable cost variance above 5 %');
    expect(group?.path).toBe('/costing?tab=variances');
    expect(group?.items.map((i) => i.path)).toEqual([
      '/costing?tab=variances&order=mo-1',
      '/costing?tab=variances&order=mo-2',
    ]);
    expect(group?.items[0].title).toBe('MO-0101 · FG-001: +12.3 % of standard');
    expect(result.groups.some((g) => g.key === 'costing-missing-standards')).toBe(false);
  });

  it('counts items without a standard and hides both groups from roles without the page', () => {
    const result = attention(summary({ items_without_standard: 3 }));
    const missing = result.groups.find((g) => g.key === 'costing-missing-standards');
    expect(missing?.title).toBe('3 items have no approved standard cost');
    expect(missing?.items).toEqual([
      {
        key: 'costing-missing-standards:more',
        title: '3 more items without a standard',
        body: '',
        path: '/costing?tab=standards',
      },
    ]);
    const hidden = attention(
      summary({ items_without_standard: 3, unfavourable_orders: 1 }),
      (p) => p !== '/costing',
    );
    expect(hidden.groups.filter((g) => g.key.startsWith('costing'))).toEqual([]);
    expect(attention(summary()).caughtUp).toBe(true);
  });
});

describe('variance formatting', () => {
  it('shows direction letters, never a minus sign on amounts', () => {
    expect(varianceText(1234.5)).toBe('Rs. 1,234.5 U');
    expect(varianceText(-80)).toBe('Rs. 80 F');
    expect(varianceText(0.001)).toBe('Rs. 0');
    expect(direction('12.5')).toBe('unfavourable');
    expect(direction(-3)).toBe('favourable');
    expect(direction(null)).toBe('none');
  });

  it('formats % of standard and month labels', () => {
    expect(pctText(12.34)).toBe('+12.3 %');
    expect(pctText(-3)).toBe('−3 %');
    expect(pctText(null)).toBe('—');
    expect(monthsBack('2026-03-15', 5)).toBe('2025-10');
    expect(monthsBack('2026-12-05', 0)).toBe('2026-12');
    expect(monthLabel('2026-11')).toBe('Nov 2026');
  });

  it('orders drivers by size and scales diverging bars to the largest', () => {
    const list = drivers({ MATERIAL_PRICE: 200, RUN_EFFICIENCY: -500, LOT_SIZE: 0, UNEXPLAINED: 0.000001 });
    expect(list.map((d) => d.key)).toEqual(['RUN_EFFICIENCY', 'MATERIAL_PRICE']);
    expect(barWidths([200, -500])).toEqual([40, 100]);
    expect(barWidths([])).toEqual([]);
    expect(typeLabel('YIELD')).toBe('Yield / scrap');
    expect(typeLabel('OTHER')).toBe('OTHER');
  });
});
