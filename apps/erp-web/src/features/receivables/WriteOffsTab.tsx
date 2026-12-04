import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Download, Eraser, Info, Settings2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, money, num, text, today } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { download } from '../admin/api';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { useDebounced } from '../quality/shared';
import { POSTERS, RECEIVABLES, qs } from './api';
import { CustomerFilter } from './InvoicesTab';
import { policyText, useWriteOffPolicy, WRITE_OFF_KINDS, WRITE_OFF_STATUS, writeOffTone } from './settlement';
import { Amount } from './shared';
import { SmallBalancesDialog } from './SmallBalancesDialog';
import { WriteOffPolicyDialog } from './WriteOffPolicyDialog';

const TABS = [
  { value: 'all', label: 'All' },
  { value: 'mine', label: 'Awaiting my approval' },
  { value: 'submitted', label: 'Awaiting approval' },
  { value: 'draft', label: 'Drafts' },
  { value: 'posted', label: 'Posted' },
  { value: 'reversed', label: 'Reversed' },
  { value: 'cancelled', label: 'Cancelled' },
];

/** Write-off status chip (always readable as text). */
export function WriteOffBadge({ status }: { status: unknown }) {
  return (
    <span className={`badge ${writeOffTone(status)}`}>
      <i />
      {(WRITE_OFF_STATUS[text(status)] ?? text(status)).toLowerCase()}
    </span>
  );
}

/**
 * Invoice write-offs (`GET /receivables/write-offs`, FINANCE and ADMIN): status tabs (with those awaiting the viewer's
 * approval), customer and text filters, CSV export, the CUSTOMER_WRITE_OFF approval policy (administrators change it)
 * and the bulk small-balance write-off; rows open the write-off. Single write-offs start from an invoice.
 */
export function WriteOffsTab({ onOpen }: { onOpen: (id: string) => void }) {
  const { can, notify } = useWorkspace();
  const [status, setStatus] = useState('all');
  const [search, setSearch] = useState('');
  const [customerId, setCustomerId] = useState('');
  const [downloading, setDownloading] = useState(false);
  const [bulk, setBulk] = useState(false);
  const [editingPolicy, setEditingPolicy] = useState(false);
  const q = useDebounced(search);
  const paged = useCursorPage(
    [RECEIVABLES, 'write-offs'],
    '/receivables/write-offs',
    { status, q, customerId },
    25,
  );
  const counts = (paged.query.data?.counts || {}) as Record<string, unknown>;
  const policy = useWriteOffPolicy();
  const p = policy.data;

  async function exportCsv() {
    setDownloading(true);
    try {
      await download(
        `/receivables/write-offs/export${qs({ status, q, customerId })}`,
        `customer-write-offs-${today()}.csv`,
      );
      notify('Customer write-offs downloaded.');
    } catch (e) {
      notify((e as Error).message);
    } finally {
      setDownloading(false);
    }
  }

  return (
    <>
      <Tabs
        compact
        label="Write-off status"
        items={TABS.map((t) => ({
          ...t,
          count: ['mine', 'submitted', 'draft'].includes(t.value)
            ? num(counts[t.value]) || undefined
            : undefined,
        }))}
        value={status}
        onChange={setStatus}
      />
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search write-off, invoice or reason…" />
          <CustomerFilter value={customerId} onChange={setCustomerId} />
        </div>
        <div className="inv-actions">
          {status === 'submitted' && num(counts.submitted_amount) > 0 && (
            <span className="rcv-total">Awaiting {money(counts.submitted_amount)}</span>
          )}
          {status === 'posted' && num(counts.posted_amount) > 0 && (
            <span className="rcv-total">Written off {money(counts.posted_amount)}</span>
          )}
          <button className="button secondary small" disabled={downloading} onClick={exportCsv}>
            <Download size={14} />
            CSV
          </button>
          {can(...POSTERS) && (
            <button className="button primary small" onClick={() => setBulk(true)}>
              <Eraser size={14} />
              Small balances
            </button>
          )}
        </div>
      </div>
      {p && (
        <div className="acc-policy">
          <Info size={16} />
          <div>
            <strong>Approval policy: </strong>
            {policyText(p)} Write-offs do not reverse output tax.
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
            label="Invoice write-offs"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Write-off',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>{text(r.customer)}</span>
                  </div>
                ),
              },
              {
                label: 'Invoice',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <span>{text(r.invoice_number)}</span>
                    <span>
                      {date(r.write_off_date)} · {WRITE_OFF_KINDS[text(r.kind)] ?? text(r.kind)}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Status',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <WriteOffBadge status={r.status} />
                    <span>
                      {r.status === 'POSTED' || r.status === 'REVERSED'
                        ? r.approved_by_name
                          ? `Approved by ${text(r.approved_by_name)}`
                          : 'Within the policy'
                        : r.status === 'SUBMITTED'
                          ? `By ${text(r.submitted_by_name)}`
                          : `By ${text(r.created_by_name)}`}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Reason',
                render: (r: Row) => <span className="rcv-reason">{text(r.reason)}</span>,
              },
              { label: 'Amount', render: (r: Row) => <Amount value={r.amount} dash={false} /> },
            ]}
          />
        ) : (
          <Empty
            title={
              q || customerId
                ? 'No write-off matches these filters'
                : status === 'mine'
                  ? 'Nothing awaits your approval'
                  : 'No write-offs here'
            }
            body="Write off an uncollectable balance from the invoice, or clear small balances in bulk."
          />
        )}
        <PageFooter paged={paged} label="write-offs" />
      </PageState>
      <AnimatePresence>
        {bulk && <SmallBalancesDialog key="bulk" onClose={() => setBulk(false)} />}
        {editingPolicy && p && (
          <WriteOffPolicyDialog key="policy" policy={p} onClose={() => setEditingPolicy(false)} />
        )}
      </AnimatePresence>
    </>
  );
}
