import { describe, expect, it } from 'vitest';
import type { State } from '../../lib/api';
import { buildAttention } from '../attention/attention';

/** The minimal shared state with V26 receivables counts. */
function state(receivables: State['receivables']): State {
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
    receivables,
  };
}

const summary = (overrides: Partial<NonNullable<State['receivables']>> = {}): State['receivables'] => ({
  overdue_invoices: 0,
  overdue_amount: 0,
  open_invoices: 0,
  open_amount: 0,
  drafts: 0,
  ready_to_invoice: 0,
  ready_customers: 0,
  unapplied_receipts: 0,
  unapplied_amount: 0,
  overdue: [],
  ...overrides,
});

const overdue = (id: string, days: number) => ({
  id,
  number: `INV-2026-${id}`,
  customer: 'Ceylon Beverages',
  open_amount: 125000.5,
  due_date: '2026-11-01',
  days_overdue: days,
});

describe('receivables attention (V26)', () => {
  it('lists overdue invoices oldest first, each linking to its invoice', () => {
    const attention = buildAttention({
      data: state(
        summary({
          overdue_invoices: 2,
          overdue_amount: 250001,
          overdue: [overdue('A1', 30), overdue('B2', 1)],
        }),
      ),
      user: { id: 'u-finance', role: 'FINANCE' },
      today: '2026-12-01',
      purchaseApprovers: ['PLANNER'],
      canOpen: (path) => path === '/receivables',
    });
    const group = attention.groups.find((g) => g.key === 'invoices-overdue')!;
    expect(group.count).toBe(2);
    expect(group.title).toBe('2 customer invoices are overdue');
    expect(group.body).toBe('Rs. 250,001 is past its due date. Follow up or record the payments.');
    expect(group.path).toBe('/receivables?status=overdue');
    expect(group.items.map((i) => i.path)).toEqual([
      '/receivables?status=overdue&invoice=A1',
      '/receivables?status=overdue&invoice=B2',
    ]);
    expect(group.items[0].title).toBe('INV-2026-A1 is 30 days overdue');
    expect(group.items[1].title).toBe('INV-2026-B2 is 1 day overdue');
    expect(group.items[0].body).toBe('Ceylon Beverages · Rs. 125,000.5 open · due 2026-11-01');
  });

  it('links a single overdue invoice directly and counts deliveries ready to invoice', () => {
    const attention = buildAttention({
      data: state(
        summary({
          overdue_invoices: 1,
          overdue_amount: 10,
          overdue: [overdue('C3', 4)],
          ready_to_invoice: 3,
          ready_customers: 2,
          drafts: 1,
        }),
      ),
      user: { id: 'u-sales', role: 'SALES' },
      today: '2026-12-01',
      purchaseApprovers: ['PLANNER'],
      canOpen: () => true,
    });
    expect(attention.groups.find((g) => g.key === 'invoices-overdue')!.path).toBe(
      '/receivables?status=overdue&invoice=C3',
    );
    const ready = attention.groups.find((g) => g.key === 'invoices-ready')!;
    expect(ready.count).toBe(3);
    expect(ready.title).toBe('3 deliveries are ready to invoice');
    expect(ready.body).toBe('Delivered to 2 customers and not yet on an invoice.');
    expect(ready.items).toHaveLength(1);
    expect(ready.items[0].body).toBe('2 customers · 1 draft invoice waiting');
    expect(attention.total).toBe(4);
  });

  it('stays quiet for roles that cannot open the Receivables page', () => {
    const attention = buildAttention({
      data: state(
        summary({
          overdue_invoices: 1,
          overdue: [overdue('D4', 2)],
          ready_to_invoice: 5,
          ready_customers: 1,
        }),
      ),
      user: { id: 'u-planner', role: 'PLANNER' },
      today: '2026-12-01',
      purchaseApprovers: ['PLANNER'],
      canOpen: (path) => path !== '/receivables',
    });
    expect(attention.groups.some((g) => g.key.startsWith('invoices-'))).toBe(false);
  });
});
