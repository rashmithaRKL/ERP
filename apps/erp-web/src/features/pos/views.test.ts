import { describe, expect, it } from 'vitest';
import type { PosSummary, State } from '../../lib/api';
import { buildAttention } from '../attention/attention';
import { posViews } from './api';

const as =
  (role: string) =>
  (...roles: string[]) =>
    role === 'ADMIN' || roles.includes(role);

describe('point-of-sale tabs per role (V84)', () => {
  it('gives a cashier the till and their own receipts only', () => {
    expect(posViews(as('CASHIER'))).toEqual(['till', 'receipts']);
  });

  it('gives sales managers and administrators every tab', () => {
    const all = [
      'till',
      'sessions',
      'pickup-monitor',
      'bank-transfers',
      'receipts',
      'prices',
      'setup',
      'reports',
    ];
    expect(posViews(as('SALES'))).toEqual(all);
    expect(posViews(as('ADMIN'))).toEqual(all);
  });

  it('gives finance sessions, receipts, configuration and reports', () => {
    expect(posViews(as('FINANCE'))).toEqual([
      'sessions',
      'bank-transfers',
      'receipts',
      'prices',
      'setup',
      'reports',
    ]);
  });

  it('drops Bank transfers without the Finance module (V118)', () => {
    expect(posViews(as('FINANCE'), false)).toEqual(['sessions', 'receipts', 'prices', 'setup', 'reports']);
    expect(posViews(as('SALES'), false)).not.toContain('bank-transfers');
    expect(posViews(as('CASHIER'))).not.toContain('bank-transfers');
  });

  it('gives other roles nothing', () => {
    expect(posViews(as('WAREHOUSE'))).toEqual([]);
  });
});

function state(pos: PosSummary | undefined): State {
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
    pos,
  };
}

const summary = (over: Partial<PosSummary>): PosSummary => ({
  open_sessions: 0,
  stale_sessions: 0,
  review_sessions: 0,
  parked_sales: 0,
  receipts_today: 0,
  sales_today: 0,
  ...over,
});

describe('point-of-sale attention (V84)', () => {
  const attention = (pos: PosSummary, canOpen: (path: string) => boolean = () => true) =>
    buildAttention({
      data: state(pos),
      user: { id: 'u-sales', role: 'SALES' },
      today: '2026-12-12',
      purchaseApprovers: [],
      canOpen,
    }).groups.filter((g) => g.key.startsWith('pos-'));

  it('lists counts to review and sessions left open from an earlier day', () => {
    const groups = attention(summary({ review_sessions: 2, stale_sessions: 1, open_sessions: 3 }));
    expect(groups.map((g) => [g.key, g.title, g.path])).toEqual([
      ['pos-review', '2 till counts await a manager review', '/pos?tab=sessions&shiftFilter=review'],
      [
        'pos-stale',
        '1 till session is still open from an earlier day',
        '/pos?tab=sessions&shiftFilter=stale',
      ],
    ]);
  });

  it('stays quiet without exceptions or when the page is not open to the viewer', () => {
    expect(attention(summary({ open_sessions: 2, parked_sales: 1, receipts_today: 9 }))).toEqual([]);
    expect(attention(summary({ review_sessions: 1 }), (path) => path !== '/pos')).toEqual([]);
  });
});
