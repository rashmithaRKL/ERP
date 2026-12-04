import { describe, expect, it } from 'vitest';
import type { State } from '../../lib/api';
import { buildAttention } from '../attention/attention';
import { amountProblem, needsApproval, NO_TAX_RELIEF, policyText, selectedTotal } from './settlement';
import type { WriteOffPolicy } from './settlement';
import { STATEMENT_TYPES } from './api';
import { statementTarget } from './statement';

const policy = (overrides: Partial<WriteOffPolicy> = {}): WriteOffPolicy => ({
  documentType: 'CUSTOMER_WRITE_OFF',
  approvalRequired: true,
  amountThreshold: 1000,
  approverRoles: ['FINANCE'],
  customized: false,
  updatedAt: null,
  updatedBy: null,
  ...overrides,
});

describe('write-off approval policy (V46)', () => {
  it('needs a second person only above the threshold, or always without one', () => {
    expect(needsApproval(policy(), '1000.00')).toBe(false);
    expect(needsApproval(policy(), '1000.01')).toBe(true);
    expect(needsApproval(policy({ amountThreshold: '1000.000000' }), 999.99)).toBe(false);
    expect(needsApproval(policy({ amountThreshold: null }), '0.01')).toBe(true);
    expect(needsApproval(policy({ approvalRequired: false }), '1000000')).toBe(false);
    expect(needsApproval(undefined, '5')).toBe(false);
  });

  it('describes the policy in one sentence', () => {
    expect(policyText(policy())).toBe(
      'write-offs above Rs. 1,000 need a second person’s approval; smaller ones post when submitted (an administrator or a finance user, never the person who created, edited or submitted it).',
    );
    expect(policyText(policy({ amountThreshold: null, approverRoles: [] }))).toBe(
      'every write-off needs a second person’s approval (an administrator, never the person who created, edited or submitted it).',
    );
    expect(policyText(policy({ approvalRequired: false }))).toBe(
      'write-offs post when they are submitted (no second approval).',
    );
    expect(policyText(undefined)).toBe('');
    expect(NO_TAX_RELIEF).toContain('does not reverse the output tax');
  });
});

describe('refund and write-off amounts (V46)', () => {
  it('accepts a positive amount to the cent within the limit', () => {
    expect(amountProblem('820', '820.000000', 'is left')).toBe('');
    expect(amountProblem('1,234.50', 1234.5, 'is left')).toBe('');
    expect(amountProblem('820.01', '820.000000', 'is left as an advance')).toBe(
      'At most Rs. 820 is left as an advance.',
    );
    expect(amountProblem('0', 10, 'is left')).toBe('Enter an amount above zero.');
    expect(amountProblem('1.005', 10, 'is left')).toBe('Enter the amount to the cent.');
    expect(amountProblem('', 10, 'is left')).toBe('Enter the amount to the cent.');
  });

  it('totals the selected small balances in cents', () => {
    const items = [
      { id: 'a', amount: '0.40' },
      { id: 'b', amount: 25 },
      { id: 'c', amount: '0.75' },
    ];
    expect(selectedTotal(items, new Set(['a', 'c']))).toBe(115n);
    expect(selectedTotal(items, new Set())).toBe(0n);
  });

  it('opens refunds and write-offs from the statement, their reversals too', () => {
    expect(statementTarget('REFUND')).toBe('refund');
    expect(statementTarget('REFUND_REVERSAL')).toBe('refund');
    expect(statementTarget('WRITE_OFF')).toBe('writeOff');
    expect(statementTarget('WRITE_OFF_REVERSAL')).toBe('writeOff');
    expect(statementTarget('RECEIPT_REVERSAL')).toBe('receipt');
    expect(STATEMENT_TYPES.WRITE_OFF_REVERSAL).toBe('Write-off reversed');
  });
});

/** The minimal shared state with the V46 settlement counts. */
function state(settlement: State['receivables_settlement']): State {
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
    receivables_settlement: settlement,
  };
}

const settlement = (
  overrides: Partial<NonNullable<State['receivables_settlement']>> = {},
): State['receivables_settlement'] => ({
  write_offs_awaiting_approval: 0,
  write_offs_awaiting_amount: 0,
  write_offs_awaiting_my_approval: 0,
  write_off_drafts: 0,
  refundable_advances: 0,
  refundable_amount: 0,
  refundable_after_days: 30,
  awaiting: [],
  refundable: [],
  ...overrides,
});

describe('settlement attention (V46)', () => {
  it('lists the write-offs the viewer may approve and the old advances', () => {
    const attention = buildAttention({
      data: state(
        settlement({
          write_offs_awaiting_approval: 3,
          write_offs_awaiting_my_approval: 2,
          awaiting: [
            {
              id: 'w1',
              number: 'WO-2026-0001',
              customer: 'Serendib Foods',
              invoice_number: 'INV-2026-0004',
              amount: 141600,
              submitted_by_name: 'Sanduni Rajapaksa',
            },
            { id: 'w2', number: 'WO-2026-0002', customer: 'Island', invoice_number: 'INV-2', amount: 2000 },
          ],
          refundable_advances: 1,
          refundable_amount: 110000,
          refundable: [
            {
              id: 'r1',
              number: 'RCT-2026-0002',
              customer: 'Ceylon Beverage Industries',
              receipt_date: '2026-10-20',
              unallocated_amount: 110000,
              days_held: 45,
            },
          ],
        }),
      ),
      user: { id: 'u-admin', role: 'ADMIN' },
      today: '2026-12-04',
      purchaseApprovers: ['PLANNER'],
      canOpen: (path) => path === '/receivables',
    });
    const approvals = attention.groups.find((g) => g.key === 'write-off-approvals')!;
    expect(approvals.count).toBe(2);
    expect(approvals.title).toBe('2 invoice write-offs await your approval');
    expect(approvals.path).toBe('/receivables?tab=write-offs');
    expect(approvals.items.map((i) => i.path)).toEqual([
      '/receivables?tab=write-offs&writeOff=w1',
      '/receivables?tab=write-offs&writeOff=w2',
    ]);
    expect(approvals.items[0].body).toBe(
      'Serendib Foods · INV-2026-0004 · Rs. 141,600 · submitted by Sanduni Rajapaksa',
    );
    const advances = attention.groups.find((g) => g.key === 'refundable-advances')!;
    expect(advances.tone).toBe('blue');
    expect(advances.title).toBe('1 customer advance is unapplied');
    expect(advances.body).toBe('Rs. 110,000 held for more than 30 days. Apply it to invoices or refund it.');
    expect(advances.items[0]).toMatchObject({
      title: 'RCT-2026-0002 has Rs. 110,000 unapplied',
      body: 'Ceylon Beverage Industries · received 2026-10-20 · 45 days ago',
      path: '/receivables?tab=receipts&receipt=r1',
    });
    expect(attention.total).toBe(3);
  });

  it('links a single write-off directly and stays quiet without the key', () => {
    const one = buildAttention({
      data: state(
        settlement({
          write_offs_awaiting_my_approval: 1,
          awaiting: [{ id: 'w9', number: 'WO-9', customer: 'C', invoice_number: 'I', amount: 5 }],
        }),
      ),
      user: { id: 'u-finance', role: 'FINANCE' },
      today: '2026-12-04',
      purchaseApprovers: [],
      canOpen: () => true,
    });
    expect(one.groups.find((g) => g.key === 'write-off-approvals')!.path).toBe(
      '/receivables?tab=write-offs&writeOff=w9',
    );
    expect(one.groups.some((g) => g.key === 'refundable-advances')).toBe(false);
    const none = buildAttention({
      data: state(undefined),
      user: { id: 'u-sales', role: 'SALES' },
      today: '2026-12-04',
      purchaseApprovers: [],
      canOpen: () => true,
    });
    expect(none.groups.some((g) => g.key === 'write-off-approvals' || g.key === 'refundable-advances')).toBe(
      false,
    );
  });
});
