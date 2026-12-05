import { describe, expect, it } from 'vitest';
import type { PayablesSettlementSummary, State } from '../../lib/api';
import { buildAttention } from '../attention/attention';
import { STATEMENT_KIND_LABELS } from './api';

/** The minimal shared state with V48 settlement counts. */
function state(settlement: PayablesSettlementSummary | undefined): State {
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
    payables_settlement: settlement,
  };
}

const summary = (patch: Partial<PayablesSettlementSummary>): PayablesSettlementSummary => ({
  awaiting_approval: 0,
  awaiting_my_approval: 0,
  drafts: 0,
  old_advances: 0,
  old_advances_amount: 0,
  old_advance_days: 60,
  awaiting: [],
  advances: [],
  ...patch,
});

const build = (
  settlement: PayablesSettlementSummary | undefined,
  canOpen: (path: string) => boolean = (path) => path === '/payables',
) =>
  buildAttention({
    data: state(settlement),
    user: { id: 'u-admin', role: 'ADMIN' },
    today: '2026-12-04',
    purchaseApprovers: ['PLANNER'],
    canOpen,
  });

describe('supplier refunds and write-offs attention (V48)', () => {
  it('lists the write-offs the viewer may approve, linking straight to a single one', () => {
    const writeOff = {
      id: 'W1',
      number: 'SWO-2026-0002',
      kind: 'INVOICE',
      supplier: 'EcoPack Corrugators',
      amount: 14040,
      write_off_date: '2026-12-04',
    };
    const one = build(summary({ awaiting_approval: 1, awaiting_my_approval: 1, awaiting: [writeOff] }));
    const group = one.groups.find((g) => g.key === 'supplier-write-off-approvals')!;
    expect(group.title).toBe('1 supplier write-off awaits your approval');
    expect(group.path).toBe('/payables?tab=write-offs&writeOff=W1');
    expect(group.items[0].body).toBe('EcoPack Corrugators · Rs. 14,040 · invoice remainder');

    const two = build(
      summary({
        awaiting_my_approval: 2,
        awaiting: [writeOff, { ...writeOff, id: 'W2', kind: 'ADVANCE' }],
      }),
    );
    const both = two.groups.find((g) => g.key === 'supplier-write-off-approvals')!;
    expect(both.path).toBe('/payables?tab=write-offs');
    expect(both.items[1].body).toContain('unused advance');
  });

  it('lists supplier advances open over 60 days, each linking to its payment', () => {
    const attention = build(
      summary({
        old_advances: 1,
        old_advances_amount: 30000,
        advances: [
          {
            id: 'P9',
            number: 'PAY-2026-0009',
            supplier: 'Lanka Polymer Trading',
            payment_date: '2026-09-01',
            open_amount: 30000,
          },
        ],
      }),
    );
    const group = attention.groups.find((g) => g.key === 'supplier-advances-old')!;
    expect(group.tone).toBe('blue');
    expect(group.title).toBe('1 supplier advance is open over 60 days');
    expect(group.body).toContain('Rs. 30,000');
    expect(group.items[0]).toMatchObject({
      title: 'PAY-2026-0009 · Rs. 30,000 advance open',
      body: 'Lanka Polymer Trading · paid 2026-09-01',
      path: '/payables?tab=payments&payment=P9',
    });
    expect(attention.total).toBe(1);
  });

  it('keeps supplier and customer write-off approvals in separate groups', () => {
    const data = state(summary({ awaiting_approval: 1, awaiting_my_approval: 1 }));
    data.receivables_settlement = {
      write_offs_awaiting_approval: 1,
      write_offs_awaiting_amount: 1100,
      write_offs_awaiting_my_approval: 1,
      write_off_drafts: 0,
      refundable_advances: 0,
      refundable_amount: 0,
      refundable_after_days: 30,
      awaiting: [],
      refundable: [],
    };
    const { groups } = buildAttention({
      data,
      user: { id: 'u-admin', role: 'ADMIN' },
      today: '2026-12-04',
      purchaseApprovers: ['PLANNER'],
      canOpen: (path) => path === '/payables' || path === '/receivables',
    });
    expect(groups.map(({ key, path }) => [key, path])).toEqual([
      ['write-off-approvals', '/receivables?tab=write-offs'],
      ['supplier-write-off-approvals', '/payables?tab=write-offs'],
    ]);
  });

  it('stays quiet without the state key or when the role cannot open payables', () => {
    expect(build(undefined).caughtUp).toBe(true);
    expect(build(summary({ awaiting_my_approval: 1, old_advances: 2 }), () => false).groups).toHaveLength(0);
    expect(build(summary({ awaiting_approval: 3, drafts: 2 })).caughtUp).toBe(true);
  });

  it('labels the new statement lines', () => {
    expect(STATEMENT_KIND_LABELS.REFUND).toBe('Refund received');
    expect(STATEMENT_KIND_LABELS.WRITE_OFF_REVERSAL).toBe('Write-off reversed');
  });
});
