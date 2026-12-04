import { useState } from 'react';
import { ArrowDownToLine, LoaderCircle } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { date, money, num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { download } from '../admin/api';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { ActionError, useDebounced } from '../quality/shared';
import { METHOD_LABELS, PAYABLES, qs, REFUND_SOURCE_LABELS, suppliersOf } from './api';
import { PaymentBadge, SupplierFilter } from './shared';

const TABS = [
  { value: 'all', label: 'All' },
  { value: 'POSTED', label: 'Posted' },
  { value: 'REVERSED', label: 'Reversed' },
];

/**
 * Supplier refunds received (`GET /payables/refunds`, V48): status tabs, source (advance or debit note), search and
 * supplier filters, server paging and CSV; rows open the refund drawer. Refunds are recorded from a payment's advance
 * or a supplier's open credits.
 */
export function RefundsTab({ onOpen }: { onOpen: (id: string) => void }) {
  const data = useStateData();
  const { notify } = useWorkspace();
  const [status, setStatus] = useState('all');
  const [source, setSource] = useState('all');
  const [search, setSearch] = useState('');
  const [supplierId, setSupplierId] = useState('');
  const [exporting, setExporting] = useState(false);
  const [error, setError] = useState('');
  const q = useDebounced(search);
  const filters = { status, source, q, supplierId };
  const paged = useCursorPage([PAYABLES, 'refunds'], '/payables/refunds', filters, 25);
  const counts = (paged.query.data?.counts || {}) as Record<string, number>;
  async function exportCsv() {
    setExporting(true);
    setError('');
    try {
      await download(`/payables/refunds/export${qs(filters)}`, 'supplier-refunds.csv');
      notify('Supplier refunds downloaded successfully.');
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setExporting(false);
    }
  }
  return (
    <>
      <Tabs
        compact
        label="Refund status"
        items={TABS.map((t) => ({
          ...t,
          count: t.value === 'REVERSED' ? num(counts.reversed) || undefined : undefined,
        }))}
        value={status}
        onChange={setStatus}
      />
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox
            value={search}
            onChange={setSearch}
            placeholder="Search refund, reference or document…"
          />
          <select aria-label="Refund of" value={source} onChange={(e) => setSource(e.target.value)}>
            <option value="all">Advances and debit notes</option>
            <option value="ADVANCE">Advances</option>
            <option value="DEBIT_NOTE">Debit notes</option>
          </select>
          <SupplierFilter
            suppliers={suppliersOf(data.partners, true)}
            value={supplierId}
            onChange={setSupplierId}
          />
        </div>
        <div className="inv-actions">
          <button className="button secondary small" disabled={exporting} onClick={exportCsv}>
            {exporting ? <LoaderCircle className="spin" size={14} /> : <ArrowDownToLine size={14} />}
            CSV
          </button>
        </div>
      </div>
      <ActionError message={error} />
      {paged.query.data && (
        <p className="muted inv-small">
          {money(paged.query.data.counts?.posted_amount)} refunded and not reversed ({num(counts.posted)}{' '}
          {num(counts.posted) === 1 ? 'refund' : 'refunds'}).
        </p>
      )}
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Supplier refunds"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Refund',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>
                      {METHOD_LABELS[text(r.method)] ?? text(r.method)}
                      {r.reference ? ` · ${text(r.reference)}` : ''}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Supplier',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{text(r.supplier)}</span>
                    <span>
                      {REFUND_SOURCE_LABELS[text(r.source_type)] ?? text(r.source_type)}{' '}
                      {text(r.source_type === 'ADVANCE' ? r.payment_number : r.debit_note_number)}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Received',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{date(r.refund_date)}</span>
                    <span>Into {text(r.settlement_account)}</span>
                  </div>
                ),
              },
              { label: 'Status', render: (r) => <PaymentBadge status={r.status} /> },
              { label: 'Amount', render: (r) => <span className="acc-amount">{money(r.amount)}</span> },
            ]}
          />
        ) : (
          <Empty
            title={
              q || supplierId || source !== 'all'
                ? 'No refund matches these filters'
                : 'No supplier refunds yet'
            }
            body="Record money a supplier pays back from a payment with an open advance, or from a supplier's open credits."
          />
        )}
        <PageFooter paged={paged} label="refunds" />
      </PageState>
    </>
  );
}
