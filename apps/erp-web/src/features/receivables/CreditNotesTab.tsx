import { useState } from 'react';
import { Empty, Table } from '../../components';
import { date, num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { useDebounced } from '../quality/shared';
import { RECEIVABLES } from './api';
import { CustomerFilter } from './InvoicesTab';
import { Amount, CreditKindBadge } from './shared';

const KINDS = [
  { value: 'all', label: 'All' },
  { value: 'allowance', label: 'Allowances' },
  { value: 'return', label: 'Returns' },
];

/**
 * Credit notes (`GET /receivables/credit-notes`): allowances and return credits, newest first, with a customer and
 * text filter; rows open the credit note. Credit notes are issued from a posted invoice.
 */
export function CreditNotesTab({ onOpen }: { onOpen: (id: string) => void }) {
  const [kind, setKind] = useState('all');
  const [search, setSearch] = useState('');
  const [customerId, setCustomerId] = useState('');
  const q = useDebounced(search);
  const paged = useCursorPage(
    [RECEIVABLES, 'credit-notes'],
    '/receivables/credit-notes',
    { kind, q, customerId },
    25,
  );
  const counts = (paged.query.data?.counts || {}) as Record<string, unknown>;
  return (
    <>
      <Tabs
        compact
        label="Credit note kind"
        items={KINDS.map((t) => ({ ...t, count: num(counts[t.value]) || undefined }))}
        value={kind}
        onChange={setKind}
      />
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox
            value={search}
            onChange={setSearch}
            placeholder="Search credit note, invoice or customer…"
          />
          <CustomerFilter value={customerId} onChange={setCustomerId} />
        </div>
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Credit notes"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Credit note',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>{text(r.customer)}</span>
                  </div>
                ),
              },
              {
                label: 'Invoice',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{text(r.invoice_number)}</span>
                    <span>{date(r.credit_date)}</span>
                  </div>
                ),
              },
              {
                label: 'Kind',
                render: (r) => (
                  <div className="cell-stack">
                    <CreditKindBadge kind={r.kind} />
                    <span>{r.return_number ? `Return ${text(r.return_number)}` : text(r.reason)}</span>
                  </div>
                ),
              },
              { label: 'Tax', render: (r) => <Amount value={r.tax_amount} /> },
              { label: 'Total', render: (r) => <Amount value={r.gross_amount} dash={false} /> },
            ]}
          />
        ) : (
          <Empty
            title={q || customerId ? 'No credit note matches these filters' : 'No credit notes yet'}
            body="Issue a credit note from a posted invoice: an allowance, or the tax of a customer return."
          />
        )}
        <PageFooter paged={paged} label="credit notes" />
      </PageState>
    </>
  );
}
