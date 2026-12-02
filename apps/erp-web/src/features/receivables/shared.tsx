import { Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, money, num, text } from '../../lib/format';
import { INVOICE_STATUS, invoiceTone } from './api';

/** Invoice status chip (always readable as text). */
export function InvoiceBadge({ status }: { status: unknown }) {
  return (
    <span className={`badge ${invoiceTone(status)}`}>
      <i />
      {(INVOICE_STATUS[text(status)] ?? text(status)).toLowerCase()}
    </span>
  );
}

/** Receipt status: posted (with or without an advance left) or reversed. */
export function ReceiptBadge({ row }: { row: Row }) {
  const reversed = row.status === 'REVERSED';
  const advance = !reversed && num(row.unallocated_amount) > 0;
  return (
    <span className={`badge ${reversed ? 'red' : advance ? 'amber' : 'green'}`}>
      <i />
      {reversed ? 'reversed' : advance ? 'advance left' : 'allocated'}
    </span>
  );
}

export function CreditKindBadge({ kind }: { kind: unknown }) {
  return (
    <span className={`badge ${kind === 'RETURN' ? 'violet' : 'blue'}`}>
      <i />
      {kind === 'RETURN' ? 'return' : 'allowance'}
    </span>
  );
}

/** A right-aligned amount, or an em dash for zero. */
export function Amount({ value, strong, dash = true }: { value: unknown; strong?: boolean; dash?: boolean }) {
  const shown = dash && !num(value) ? '—' : money(value);
  return <span className="acc-amount">{strong ? <strong>{shown}</strong> : shown}</span>;
}

/** The posted journal entry (or entries) of a document: account, debit and credit per line. */
export function JournalLines({ rows, label }: { rows: Row[]; label: string }) {
  if (!rows.length) return <p className="muted inv-small">Nothing was posted to the general ledger.</p>;
  return (
    <Table
      rows={rows.map((r, i) => ({ ...r, id: `${text(r.entry_id)}:${i}` }))}
      compact
      label={label}
      pageSize={rows.length}
      columns={[
        {
          label: 'Account',
          render: (l) => (
            <div className="cell-stack">
              <strong>{text(l.account_name) || text(l.account)}</strong>
              <span>
                {text(l.account)} · {date(l.posting_date)}
              </span>
            </div>
          ),
        },
        { label: 'Debit', render: (l) => <Amount value={l.debit} /> },
        { label: 'Credit', render: (l) => <Amount value={l.credit} /> },
      ]}
    />
  );
}

/**
 * Tax per code (and component, for recorded tax): base and tax. `rows` come from the tax register (posted documents)
 * or from a preview's code totals (drafts).
 */
export function TaxTable({ rows, label }: { rows: Row[]; label: string }) {
  if (!rows.length) return <p className="muted inv-small">No tax code applies to these lines.</p>;
  return (
    <Table
      rows={rows.map((r, i) => ({ ...r, id: `${text(r.tax_code_id)}:${text(r.component_seq)}:${i}` }))}
      compact
      label={label}
      pageSize={rows.length}
      columns={[
        {
          label: 'Tax code',
          render: (r) => (
            <div className="cell-stack">
              <strong>
                {text(r.code)}
                {r.component ? ` · ${text(r.component)}` : ''}
              </strong>
              <span>
                {text(r.name)}
                {r.rate != null && num(r.rate) ? ` · ${num(r.rate)} %` : ''}
                {r.kind && r.kind !== 'STANDARD' ? ` · ${text(r.kind).toLowerCase().replace('_', '-')}` : ''}
              </span>
            </div>
          ),
        },
        { label: 'Account', render: (r) => text(r.account_code || r.account) || '—' },
        { label: 'Base', render: (r) => <Amount value={r.base} dash={false} /> },
        { label: 'Tax', render: (r) => <Amount value={r.tax} dash={false} /> },
      ]}
    />
  );
}

/** Label/value tiles in the drawer header (the shared `.detail-stats` grid). */
export function Stats({ items }: { items: [string, string, string?][] }) {
  return (
    <div className="detail-stats">
      {items.map(([label, value, tone]) => (
        <div key={label}>
          <span>{label}</span>
          <strong className={tone}>{value}</strong>
        </div>
      ))}
    </div>
  );
}
