import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { FileCheck2, Plus } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { date, money, num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { useDebounced } from '../quality/shared';
import { PAYABLES, POST_ROLES, suppliersOf } from './api';
import { ExpenseInvoiceDialog } from './ExpenseInvoiceDialog';
import { MatchInvoiceDialog } from './MatchInvoiceDialog';
import { DueCell, InvoiceBadge, SupplierFilter } from './shared';

const TABS = [
  { value: 'open', label: 'Open' },
  { value: 'due', label: 'Due in 7 days' },
  { value: 'overdue', label: 'Overdue' },
  { value: 'paid', label: 'Paid' },
  { value: 'all', label: 'All' },
];

/**
 * Supplier invoices (`GET /payables/invoices`): settlement tabs, search and supplier filter, server paging; rows open
 * the invoice drawer. Finance users match a purchase-order invoice or record an expense invoice.
 */
export function InvoicesTab({ onOpen }: { onOpen: (id: string) => void }) {
  const { can } = useWorkspace();
  const data = useStateData();
  const [status, setStatus] = useState('open');
  const [search, setSearch] = useState('');
  const [supplierId, setSupplierId] = useState('');
  const [creating, setCreating] = useState<'match' | 'expense'>();
  const q = useDebounced(search);
  const paged = useCursorPage([PAYABLES, 'invoices'], '/payables/invoices', { status, q, supplierId }, 25);
  const counts = (paged.query.data?.counts || {}) as Record<string, number>;
  const finance = can(...POST_ROLES);
  return (
    <>
      <Tabs
        compact
        label="Invoice settlement"
        items={TABS.map((t) => ({
          ...t,
          count: ['open', 'due', 'overdue'].includes(t.value) ? num(counts[t.value]) || undefined : undefined,
        }))}
        value={status}
        onChange={setStatus}
      />
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search invoice, supplier or order…" />
          <SupplierFilter
            suppliers={suppliersOf(data.partners, true)}
            value={supplierId}
            onChange={setSupplierId}
          />
        </div>
        {finance && (
          <div className="inv-actions">
            <button className="button secondary small" onClick={() => setCreating('expense')}>
              <Plus size={14} />
              Expense invoice
            </button>
            <button className="button primary small" onClick={() => setCreating('match')}>
              <FileCheck2 size={14} />
              Match order invoice
            </button>
          </div>
        )}
      </div>
      {counts.open_amount !== undefined && (
        <p className="pay-note">
          Open payables <strong>{money(counts.open_amount)}</strong>
          {num(counts.overdue_amount) > 0 && (
            <>
              {' '}
              · overdue <strong className="pay-overdue">{money(counts.overdue_amount)}</strong>
            </>
          )}
        </p>
      )}
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Supplier invoices"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Invoice',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>Supplier no. {text(r.supplier_reference)}</span>
                  </div>
                ),
              },
              {
                label: 'Supplier',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{text(r.supplier)}</span>
                    <span>
                      {r.kind === 'EXPENSE' ? 'Expense, no order' : `Order ${text(r.purchase_order)}`}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Due',
                render: (r) => (
                  <div className="cell-stack">
                    <DueCell invoice={r} />
                    <span>Invoiced {date(r.invoice_date)}</span>
                  </div>
                ),
              },
              { label: 'Status', render: (r) => <InvoiceBadge invoice={r} /> },
              {
                label: 'Total / open',
                render: (r) => (
                  <div className="cell-stack pay-right">
                    <span className="acc-amount">{money(r.total_amount)}</span>
                    <span className="acc-amount">
                      {num(r.open_amount) > 0 ? `${money(r.open_amount)} open` : 'settled'}
                    </span>
                  </div>
                ),
              },
            ]}
          />
        ) : (
          <Empty
            title={q || supplierId ? 'No invoice matches these filters' : 'No supplier invoices here'}
            body={
              status === 'overdue'
                ? 'Nothing is past its due date.'
                : status === 'due'
                  ? 'Nothing falls due in the next seven days.'
                  : finance
                    ? 'Match a supplier invoice to released receipts, or record an expense invoice.'
                    : ''
            }
          />
        )}
        <PageFooter paged={paged} label="invoices" />
      </PageState>
      <AnimatePresence>
        {creating === 'expense' && (
          <ExpenseInvoiceDialog key="expense" onClose={() => setCreating(undefined)} onSaved={onOpen} />
        )}
        {creating === 'match' && (
          <MatchInvoiceDialog key="match" onClose={() => setCreating(undefined)} onSaved={onOpen} />
        )}
      </AnimatePresence>
    </>
  );
}
