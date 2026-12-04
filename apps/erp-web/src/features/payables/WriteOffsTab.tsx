import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ArrowDownToLine, Eraser, Info, LoaderCircle, Settings2 } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { date, money, num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { download } from '../admin/api';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { ActionError, useDebounced } from '../quality/shared';
import { PAYABLES, POST_ROLES, qs, suppliersOf, useWriteOffPolicy, WRITE_OFF_KIND_LABELS } from './api';
import { BulkWriteOffDialog } from './BulkWriteOffDialog';
import { PaymentPolicyDialog } from './PaymentPolicyDialog';
import { PaymentBadge, SupplierFilter } from './shared';

const TABS = [
  { value: 'MINE', label: 'Awaiting you' },
  { value: 'SUBMITTED', label: 'Awaiting approval' },
  { value: 'DRAFT', label: 'Drafts' },
  { value: 'POSTED', label: 'Posted' },
  { value: 'REVERSED', label: 'Reversed' },
  { value: 'CANCELLED', label: 'Cancelled' },
  { value: 'all', label: 'All' },
];

/**
 * Supplier write-offs (`GET /payables/write-offs`, V48): invoice remainders and unused advances, with status tabs
 * (those awaiting the viewer's approval first), kind, search and supplier filters, server paging and CSV; rows open the
 * write-off drawer. Shows the SUPPLIER_WRITE_OFF approval policy (administrators change it); finance users write off
 * small remainders in bulk.
 */
export function WriteOffsTab({ onOpen }: { onOpen: (id: string) => void }) {
  const { can, notify } = useWorkspace();
  const data = useStateData();
  const finance = can(...POST_ROLES);
  const [status, setStatus] = useState(
    finance && num(data.payables_settlement?.awaiting_my_approval) ? 'MINE' : 'all',
  );
  const [kind, setKind] = useState('all');
  const [search, setSearch] = useState('');
  const [supplierId, setSupplierId] = useState('');
  const [bulk, setBulk] = useState(false);
  const [editingPolicy, setEditingPolicy] = useState(false);
  const [exporting, setExporting] = useState(false);
  const [error, setError] = useState('');
  const q = useDebounced(search);
  const filters = { status, kind, q, supplierId };
  const paged = useCursorPage([PAYABLES, 'write-offs'], '/payables/write-offs', filters, 25);
  const counts = (paged.query.data?.counts || {}) as Record<string, number>;
  const p = useWriteOffPolicy().data;
  const tabs = finance ? TABS : TABS.filter((t) => t.value !== 'MINE');
  async function exportCsv() {
    setExporting(true);
    setError('');
    try {
      await download(`/payables/write-offs/export${qs(filters)}`, 'supplier-write-offs.csv');
      notify('Supplier write-offs downloaded successfully.');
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
        label="Write-off status"
        items={tabs.map((t) => ({
          ...t,
          count:
            t.value === 'MINE'
              ? num(counts.mine) || undefined
              : t.value === 'SUBMITTED'
                ? num(counts.submitted) || undefined
                : t.value === 'DRAFT'
                  ? num(counts.draft) || undefined
                  : undefined,
        }))}
        value={status}
        onChange={setStatus}
      />
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox
            value={search}
            onChange={setSearch}
            placeholder="Search write-off, document or reason…"
          />
          <select aria-label="Write-off kind" value={kind} onChange={(e) => setKind(e.target.value)}>
            <option value="all">Remainders and advances</option>
            <option value="INVOICE">Invoice remainders</option>
            <option value="ADVANCE">Unused advances</option>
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
          {finance && (
            <button className="button primary small" onClick={() => setBulk(true)}>
              <Eraser size={14} />
              Write off small remainders
            </button>
          )}
        </div>
      </div>
      <ActionError message={error} />
      {p && (
        <div className="acc-policy">
          <Info size={16} />
          <div>
            <strong>Approval policy: </strong>
            {!p.approvalRequired
              ? 'supplier write-offs post when they are submitted (no second approval).'
              : p.amountThreshold === null || p.amountThreshold === undefined || p.amountThreshold === ''
                ? 'every supplier write-off needs a second person’s approval'
                : `write-offs above ${money(p.amountThreshold)} need a second person’s approval; smaller ones post when submitted`}
            {p.approvalRequired &&
              ` (${['an administrator', ...(p.approverRoles.includes('FINANCE') ? ['a finance user'] : [])].join(' or ')}, never the person who created, edited or submitted it).`}{' '}
            Input tax on a written-off invoice is not changed.
          </div>
          {can() && (
            <button className="button secondary small" onClick={() => setEditingPolicy(true)}>
              <Settings2 size={14} />
              Change
            </button>
          )}
        </div>
      )}
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Supplier write-offs"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Write-off',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>{WRITE_OFF_KIND_LABELS[text(r.kind)] ?? text(r.kind)}</span>
                  </div>
                ),
              },
              {
                label: 'Supplier',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{text(r.supplier)}</span>
                    <span>
                      {r.kind === 'INVOICE'
                        ? `${text(r.invoice_number)}${r.invoice_reference ? ` · ${text(r.invoice_reference)}` : ''}`
                        : `Advance of ${text(r.payment_number)}`}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Date',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{date(r.write_off_date)}</span>
                    <span title={text(r.reason)}>{text(r.reason)}</span>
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
              q || supplierId || kind !== 'all'
                ? 'No write-off matches these filters'
                : 'No supplier write-offs here'
            }
            body={
              status === 'MINE' || status === 'SUBMITTED'
                ? 'Nothing is waiting for approval.'
                : finance
                  ? 'Write off an invoice remainder from the invoice, an unused advance from its payment, or small remainders in bulk.'
                  : ''
            }
          />
        )}
        <PageFooter paged={paged} label="write-offs" />
      </PageState>
      <AnimatePresence>
        {bulk && <BulkWriteOffDialog key="bulk" onClose={() => setBulk(false)} />}
        {editingPolicy && p && (
          <PaymentPolicyDialog
            key="policy"
            policy={p}
            documentType="SUPPLIER_WRITE_OFF"
            onClose={() => setEditingPolicy(false)}
          />
        )}
      </AnimatePresence>
    </>
  );
}
