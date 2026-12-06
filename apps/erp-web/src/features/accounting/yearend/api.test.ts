import { describe, expect, it } from 'vitest';
import { endedAgo, equityRows, exact, statementAmount, statementRows } from './api';
import type { AnnualStatement, AnnualStatements } from './api';

describe('year-end statement formatting (V49)', () => {
  it('shows negatives in brackets, two decimals, and blanks for headings and notes', () => {
    expect(statementAmount('1234.5')).toBe('1,234.50');
    expect(statementAmount(-3000)).toBe('(3,000.00)');
    expect(statementAmount('0')).toBe('0.00');
    expect(statementAmount('12', 'section')).toBe('');
    expect(statementAmount(null)).toBe('');
  });

  it('keeps every decimal of a closing line', () => {
    expect(exact('10749.150001')).toBe('10,749.150001');
    expect(exact('250.25')).toBe('250.25');
  });

  it('flattens a statement with its grouped accounts for printing', () => {
    const statement: AnnualStatement = {
      key: 'cash_flows',
      title: 'Statement of cash flows',
      lines: [
        { kind: 'section', label: 'Operating activities', code: null, depth: 0, amount: null, compare: null },
        {
          kind: 'account',
          label: 'Increase/(decrease) in payables and other current liabilities',
          code: null,
          depth: 2,
          amount: '-400.20',
          compare: '400.20',
          accounts: [{ code: 'ACCRUED', name: 'Accrued expenses', amount: '-400.20', compare: '400.20' }],
        },
        {
          kind: 'total',
          label: 'Net cash from operating activities',
          code: null,
          depth: 0,
          amount: '599.8',
          compare: '4900.55',
        },
      ],
    };
    expect(statementRows(statement)).toEqual([
      ['Operating activities', '', ''],
      ['    Increase/(decrease) in payables and other current liabilities', '(400.20)', '400.20'],
      ['      ACCRUED · Accrued expenses', '(400.20)', '400.20'],
      ['Net cash from operating activities', '599.80', '4,900.55'],
    ]);
  });

  it('lays out changes in equity per year with a total column', () => {
    const equity: AnnualStatements['changesInEquity'] = {
      key: 'changes_in_equity',
      title: 'Statement of changes in equity',
      columns: [
        { key: 'STATED_CAPITAL', label: 'Stated capital' },
        { key: 'RETAINED_EARNINGS', label: 'Retained earnings' },
      ],
      years: [
        {
          key: 2025,
          label: '2025/26',
          rows: [
            {
              key: 'closing',
              label: 'Balance at the end of the year',
              values: ['10000', '4300.35'],
              total: '14300.35',
            },
          ],
        },
      ],
    };
    expect(equityRows(equity)).toEqual([
      ['2025/26', '', '', ''],
      ['  Balance at the end of the year', '10,000.00', '4,300.35', '14,300.35'],
    ]);
  });

  it('words how long ago a year ended', () => {
    expect(endedAgo(null)).toBe('In progress');
    expect(endedAgo(0)).toBe('Ended today');
    expect(endedAgo(1)).toBe('Ended 1 day ago');
    expect(endedAgo(75)).toBe('Ended 75 days ago');
  });
});
