import { describe, expect, it } from 'vitest';
import type { PayablesSummary, State } from '../../lib/api';
import { buildAttention } from '../attention/attention';

/** The minimal shared state with V27 payables counts. */
function state(payables: PayablesSummary | undefined): State {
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
    payables,
  };
}

const summary = (patch: Partial<PayablesSummary>): PayablesSummary => ({
  awaiting_approval: 0,
  awaiting_my_approval: 0,
  drafts: 0,
  due_soon: 0,
  due_soon_amount: 0,
  overdue: 0,
  overdue_amount: 0,
  awaiting: [],
  ...patch,
});

const build = (
  payables: PayablesSummary | undefined,
  canOpen: (path: string) => boolean = (path) => path === '/payables',
) =>
  buildAttention({
    data: state(payables),
    user: { id: 'u-finance', role: 'FINANCE' },
    today: '2026-12-01',
    purchaseApprovers: ['PLANNER'],
    canOpen,
  });

describe('payables attention (V27)', () => {
  it('lists the supplier payments the viewer may approve, linking straight to a single one', () => {
    const payment = {
      id: 'P1',
      number: 'PAY-2026-0001',
      supplier: 'Lanka Resins',
      amount: 59000,
      payment_date: '2026-11-30',
    };
    const one = build(summary({ awaiting_approval: 2, awaiting_my_approval: 1, awaiting: [payment] }));
    const group = one.groups.find((g) => g.key === 'payment-approvals')!;
    expect(group.title).toBe('1 supplier payment awaits your approval');
    expect(group.path).toBe('/payables?tab=payments&payment=P1');
    expect(group.items[0].body).toBe('Lanka Resins · Rs. 59,000 · dated 2026-11-30');

    const two = build(
      summary({
        awaiting_my_approval: 2,
        awaiting: [payment, { ...payment, id: 'P2', number: 'PAY-2026-0002' }],
      }),
    );
    expect(two.groups.find((g) => g.key === 'payment-approvals')!.path).toBe('/payables?tab=payments');
  });

  it('summarises overdue supplier invoices in one row that covers them all', () => {
    const attention = build(summary({ overdue: 3, overdue_amount: 125000.5, due_soon: 2 }));
    const group = attention.groups.find((g) => g.key === 'payables-overdue')!;
    expect(group.count).toBe(3);
    expect(group.title).toBe('3 supplier invoices are overdue');
    expect(group.items).toHaveLength(1);
    expect(group.items[0].title).toBe('Rs. 125,000.5 overdue to suppliers');
    expect(group.items[0].body).toBe('2 more invoices fall due in the next 7 days');
    expect(attention.total).toBe(3);
  });

  it('stays quiet without the state key or when the role cannot open payables', () => {
    expect(build(undefined).caughtUp).toBe(true);
    expect(build(summary({ overdue: 1, awaiting_my_approval: 1 }), () => false).groups).toHaveLength(0);
  });
});
