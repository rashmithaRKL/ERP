import { useState } from 'react';
import { Plus } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { date, money, num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { useDebounced } from '../quality/shared';
import { METHODS, POSTERS, RECEIVABLES } from './api';
import { CustomerFilter } from './InvoicesTab';
import { Amount, ReceiptBadge } from './shared';

const TABS = [
  { value: 'all', label: 'All' },
  { value: 'unallocated', label: 'With advance' },
  { value: 'posted', label: 'Posted' },
  { value: 'reversed', label: 'Reversed' },
];

/**
 * Cash receipts (`GET /receivables/receipts`): all, with an unapplied advance, posted or reversed; customer and text
 * filters; rows open the receipt. Finance records new receipts here.
 */
export function ReceiptsTab({ onOpen, onNew }: { onOpen: (id: string) => void; onNew: () => void }) {
  const { can } = useWorkspace();
  const [status, setStatus] = useState('all');
  const [search, setSearch] = useState('');
  const [customerId, setCustomerId] = useState('');
  const q = useDebounced(search);
  const paged = useCursorPage(
    [RECEIVABLES, 'receipts'],
    '/receivables/receipts',
    { status, q, customerId },
    25,
  );
  const counts = (paged.query.data?.counts || {}) as Record<string, unknown>;
  return (
    <>
      <Tabs
        compact
        label="Receipt status"
        items={TABS.map((t) => ({
          ...t,
          count: t.value === 'unallocated' ? num(counts.unallocated) || undefined : undefined,
        }))}
        value={status}
        onChange={setStatus}
      />
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox
            value={search}
            onChange={setSearch}
            placeholder="Search receipt, reference or customer…"
          />
          <CustomerFilter value={customerId} onChange={setCustomerId} />
        </div>
        <div className="inv-actions">
          {num(counts.unallocated_amount) > 0 && (
            <span className="rcv-total">Unapplied {money(counts.unallocated_amount)}</span>
          )}
          {can(...POSTERS) && (
            <button className="button primary small" onClick={onNew}>
              <Plus size={14} />
              Record receipt
            </button>
          )}
        </div>
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Customer receipts"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Receipt',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>{text(r.customer)}</span>
                  </div>
                ),
              },
              {
                label: 'Date',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{date(r.receipt_date)}</span>
                    <span>
                      {METHODS[text(r.method)] ?? text(r.method)}
                      {r.reference ? ` · ${text(r.reference)}` : ''}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Status',
                render: (r) => (
                  <div className="cell-stack">
                    <ReceiptBadge row={r} />
                    <span>
                      {r.reversed_on ? `Reversed ${date(r.reversed_on)}` : text(r.settlement_account)}
                    </span>
                  </div>
                ),
              },
              { label: 'Amount', render: (r) => <Amount value={r.amount} dash={false} /> },
              {
                label: 'Advance left',
                render: (r) => <Amount value={r.status === 'REVERSED' ? 0 : r.unallocated_amount} />,
              },
            ]}
          />
        ) : (
          <Empty
            title={q || customerId ? 'No receipt matches these filters' : 'No receipts here'}
            body={can(...POSTERS) ? 'Record a customer payment and allocate it to the open invoices.' : ''}
          />
        )}
        <PageFooter paged={paged} label="receipts" />
      </PageState>
    </>
  );
}
