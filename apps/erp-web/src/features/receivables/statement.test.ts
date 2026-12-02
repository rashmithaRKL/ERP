import { describe, expect, it } from 'vitest';
import type { Statement } from './api';
import { escapeHtml, shiftDate, statementHtml, statementTarget } from './statement';

const statement = (overrides: Partial<Statement> = {}): Statement => ({
  customer: {
    id: 'c1',
    name: 'Ceylon <Beverages> & Co',
    billing_address: '12 Galle Rd, Colombo',
    tax_id: '',
  },
  from: '2026-09-02',
  to: '2026-12-01',
  opening: 1000,
  lines: [
    {
      id: 'i1',
      date: '2026-11-03',
      type: 'INVOICE',
      number: 'INV-2026-0001',
      reference: 'PO "77"',
      description: 'Invoice due 2026-12-03',
      debit: 59000,
      credit: 0,
      balance: 60000,
    },
    {
      id: 'r1',
      date: '2026-11-20',
      type: 'RECEIPT',
      number: 'RCT-2026-0001',
      reference: '',
      description: 'Payment received (bank transfer)',
      debit: 0,
      credit: 20000,
      balance: 40000,
    },
  ],
  debits: 59000,
  credits: 20000,
  closing: 40000,
  ageing: {
    id: 'c1',
    not_due: 39000,
    days_1_30: 1000,
    days_31_60: 0,
    days_61_90: 0,
    days_over_90: 0,
    unapplied: 0,
    balance: 40000,
  },
  reconciliation: {
    statement_balance: 40000,
    uninvoiced: 5000,
    returns_awaiting_credit: 0,
    ledger_balance: 45000,
  },
  ...overrides,
});

describe('customer statements (V26)', () => {
  it('moves plain dates across month and year ends', () => {
    expect(shiftDate('2026-12-01', -90)).toBe('2026-09-02');
    expect(shiftDate('2026-03-01', -1)).toBe('2026-02-28');
    expect(shiftDate('2024-03-01', -1)).toBe('2024-02-29');
    expect(shiftDate('2026-12-31', 1)).toBe('2027-01-01');
  });

  it('opens the document behind each statement line', () => {
    expect(statementTarget('INVOICE')).toBe('invoice');
    expect(statementTarget('CREDIT_NOTE')).toBe('credit');
    expect(statementTarget('RECEIPT')).toBe('receipt');
    expect(statementTarget('RECEIPT_REVERSAL')).toBe('receipt');
  });

  it('prints an escaped statement with opening, running and closing balances and the ageing', () => {
    expect(escapeHtml(`<a href="x">'&'</a>`)).toBe('&lt;a href=&quot;x&quot;&gt;&#39;&amp;&#39;&lt;/a&gt;');
    const html = statementHtml(statement(), 'DexLanka <Demo>');
    expect(html).toContain('Ceylon &lt;Beverages&gt; &amp; Co');
    expect(html).toContain('DexLanka &lt;Demo&gt;');
    expect(html).not.toContain('<Beverages>');
    expect(html).toContain('PO &quot;77&quot;');
    expect(html).toContain('Opening balance');
    expect(html).toContain('Rs. 1,000');
    expect(html).toContain('INV-2026-0001');
    expect(html).toContain('Rs. 60,000');
    expect(html).toContain('Closing balance');
    expect(html).toContain('Rs. 40,000');
    expect(html).toContain('Ageing at');
    expect(html).toContain('1–30 days');
    expect(statementHtml(statement({ ageing: null }), 'X')).not.toContain('Ageing at');
  });
});
