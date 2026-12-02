import { useState } from 'react';
import { Plus } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { date, money, num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { useDebounced } from '../quality/shared';
import { READERS, RECEIVABLES, overdueText } from './api';
import { Amount, InvoiceBadge } from './shared';

export const INVOICE_TABS = [
  { value: 'open', label: 'Open' },
  { value: 'overdue', label: 'Overdue' },
  { value: 'draft', label: 'Drafts' },
  { value: 'paid', label: 'Paid' },
  { value: 'cancelled', label: 'Cancelled' },
  { value: 'all', label: 'All' },
];

/** Customer filter over the customers of the shared state (active ones first). */
export function CustomerFilter({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  const data = useStateData();
  const customers = data.partners
    .filter((p) => p.type === 'CUSTOMER')
    .sort(
      (a, b) =>
        Number(b.active !== false) - Number(a.active !== false) || text(a.name).localeCompare(text(b.name)),
    );
  return (
    <select aria-label="Customer" value={value} onChange={(e) => onChange(e.target.value)}>
      <option value="">All customers</option>
      {customers.map((c) => (
        <option key={c.id} value={c.id}>
          {text(c.name)}
          {c.active === false ? ' (inactive)' : ''}
        </option>
      ))}
    </select>
  );
}

/**
 * Customer invoices (`GET /receivables/invoices`): status tabs (the tab follows `?status=`), customer and text filters,
 * server paging; rows open the invoice drawer.
 */
export function InvoicesTab({
  status,
  onStatus,
  onOpen,
  onNew,
}: {
  status: string;
  onStatus: (status: string) => void;
  onOpen: (id: string) => void;
  onNew: () => void;
}) {
  const { can } = useWorkspace();
  const [search, setSearch] = useState('');
  const [customerId, setCustomerId] = useState('');
  const q = useDebounced(search);
  const paged = useCursorPage(
    [RECEIVABLES, 'invoices'],
    '/receivables/invoices',
    { status, q, customerId },
    25,
  );
  const counts = (paged.query.data?.counts || {}) as Record<string, unknown>;
  return (
    <>
      <Tabs
        compact
        label="Invoice status"
        items={INVOICE_TABS.map((t) => ({
          ...t,
          count: ['open', 'overdue', 'draft'].includes(t.value)
            ? num(counts[t.value]) || undefined
            : undefined,
        }))}
        value={status}
        onChange={onStatus}
      />
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox
            value={search}
            onChange={setSearch}
            placeholder="Search number, customer or reference…"
          />
          <CustomerFilter value={customerId} onChange={setCustomerId} />
        </div>
        <div className="inv-actions">
          {status === 'overdue' && num(counts.overdue_amount) > 0 && (
            <span className="rcv-total">Overdue {money(counts.overdue_amount)}</span>
          )}
          {status === 'open' && num(counts.open_amount) > 0 && (
            <span className="rcv-total">Open {money(counts.open_amount)}</span>
          )}
          {can(...READERS) && (
            <button className="button primary small" onClick={onNew}>
              <Plus size={14} />
              New invoice
            </button>
          )}
        </div>
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Customer invoices"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Invoice',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>{text(r.customer)}</span>
                  </div>
                ),
              },
              {
                label: 'Dates',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{date(r.invoice_date)}</span>
                    <span className={num(r.days_overdue) > 0 ? 'rcv-overdue' : undefined}>
                      {num(r.days_overdue) > 0 ? overdueText(r.days_overdue) : `Due ${date(r.due_date)}`}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Status',
                render: (r) => (
                  <div className="cell-stack">
                    <InvoiceBadge status={r.status} />
                    <span>{text(r.customer_reference)}</span>
                  </div>
                ),
              },
              { label: 'Total', render: (r) => <Amount value={r.gross_amount} dash={false} /> },
              {
                label: 'Open',
                render: (r) =>
                  r.status === 'DRAFT' || r.status === 'CANCELLED' ? (
                    <span className="acc-amount muted">—</span>
                  ) : (
                    <Amount value={r.open_amount} />
                  ),
              },
            ]}
          />
        ) : (
          <Empty
            title={q || customerId ? 'No invoice matches these filters' : 'No invoices here'}
            body={
              status === 'overdue'
                ? 'No posted invoice is past its due date.'
                : status === 'draft'
                  ? 'Drafts appear here until finance posts them.'
                  : 'Create an invoice from the deliveries that are ready to invoice.'
            }
          />
        )}
        <PageFooter paged={paged} label="invoices" />
      </PageState>
    </>
  );
}
