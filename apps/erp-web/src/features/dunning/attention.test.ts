import { describe, expect, it } from 'vitest';
import type { DunningSummary, State } from '../../lib/api';
import { buildAttention } from '../attention/attention';
import { levelsProblem } from './levels';

/** The minimal shared state with the V47 dunning summary. */
function state(dunning: DunningSummary | undefined): State {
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
    dunning,
  };
}

const summary = (overrides: Partial<DunningSummary> = {}): DunningSummary => ({
  as_of: '2026-12-04',
  due_customers: 0,
  due_amount: 0,
  due: [],
  active_holds: 0,
  holds_clearable: 0,
  holds: [],
  active_blocks: 0,
  open_disputes: 0,
  last_run: null,
  last_run_date: null,
  ...overrides,
});

const attention = (dunning: DunningSummary, canOpen: (path: string) => boolean = () => true) =>
  buildAttention({
    data: state(dunning),
    user: { id: 'u-finance', role: 'FINANCE' },
    today: '2026-12-04',
    purchaseApprovers: ['PLANNER'],
    canOpen,
  });

describe('dunning attention (V47)', () => {
  it('lists customers due for a letter, each linking to its dunning history', () => {
    const result = attention(
      summary({
        due_customers: 2,
        due_amount: 254880,
        due: [
          {
            customer_id: 'serendib',
            customer: 'Serendib Foods',
            level_no: 3,
            level_name: 'Final notice',
            invoice_count: 1,
            total: 236000,
          },
          {
            customer_id: 'lakfood',
            customer: 'Lanka Fresh Dairy',
            level_no: 2,
            level_name: 'Second notice',
            invoice_count: 2,
            total: 18880,
          },
        ],
      }),
    );
    const group = result.groups.find((g) => g.key === 'dunning-due')!;
    expect(group.tone).toBe('amber');
    expect(group.count).toBe(2);
    expect(group.title).toBe('2 customers are due for a dunning letter');
    expect(group.path).toBe('/receivables?tab=collections');
    expect(group.items.map((i) => i.path)).toEqual([
      '/receivables?tab=collections&history=serendib',
      '/receivables?tab=collections&history=lakfood',
    ]);
    expect(group.items[0].title).toBe('Serendib Foods: Final notice');
    expect(group.items[1].body).toBe('2 invoices · Rs. 18,880 overdue');
  });

  it('suggests reviewing only the holds whose customer has nothing overdue', () => {
    const result = attention(
      summary({
        active_holds: 2,
        holds_clearable: 1,
        holds: [
          {
            id: 'h1',
            customer_id: 'a',
            customer: 'Acme',
            level_name: 'Final notice',
            placed_at: '2026-11-02T10:00:00Z',
            clearable: true,
          },
          {
            id: 'h2',
            customer_id: 'b',
            customer: 'Bravo',
            level_name: 'Final notice',
            placed_at: '2026-11-03T10:00:00Z',
            clearable: false,
          },
        ],
      }),
    );
    expect(result.groups.some((g) => g.key === 'dunning-due')).toBe(false);
    const group = result.groups.find((g) => g.key === 'dunning-holds-clearable')!;
    expect(group.tone).toBe('blue');
    expect(group.count).toBe(1);
    expect(group.title).toBe('1 credit hold can be reviewed');
    expect(group.path).toBe('/receivables?tab=collections&view=holds');
    expect(group.items).toEqual([
      {
        key: 'dunning-hold:h1',
        title: 'Acme has nothing overdue',
        body: 'On hold since 2026-11-02 (Final notice)',
        path: '/receivables?tab=collections&history=a',
      },
    ]);
  });

  it('stays quiet without the state key or for roles that cannot open Receivables', () => {
    const due = summary({ due_customers: 1, due: [], holds_clearable: 1 });
    expect(attention(summary()).groups.some((g) => g.key.startsWith('dunning-'))).toBe(false);
    expect(
      attention(due, (path) => path !== '/receivables').groups.some((g) => g.key.startsWith('dunning-')),
    ).toBe(false);
  });
});

describe('dunning levels editor checks', () => {
  const level = (name: string, days: string, min = '0') => ({ name, days, min });
  it('accepts strictly increasing days and asks for the rest', () => {
    expect(levelsProblem([level('Reminder', '7'), level('Final', '45', '5000')])).toBe('');
    expect(levelsProblem([])).toBe('Keep at least one level.');
    expect(levelsProblem([level(' ', '7')])).toBe('Level 1 needs a name.');
    expect(levelsProblem([level('A', '7'), level('a ', '14')])).toBe('Two levels are called a.');
    expect(levelsProblem([level('A', '0')])).toBe('Level 1: days overdue must be a whole number from 1.');
    expect(levelsProblem([level('A', '7.5')])).toBe('Level 1: days overdue must be a whole number from 1.');
    expect(levelsProblem([level('A', '21'), level('B', '21')])).toBe(
      "Level 2: days overdue must be more than level 1's (21).",
    );
    expect(levelsProblem([level('A', '7', '-1')])).toBe('Level 1: the minimum amount must be zero or more.');
  });
});
