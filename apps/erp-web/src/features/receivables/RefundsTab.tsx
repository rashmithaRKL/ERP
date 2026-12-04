import { useState } from 'react';
import { Download } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, money, num, text, today } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { download } from '../admin/api';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { SearchBox } from '../inventory/shared';
import { useDebounced } from '../quality/shared';
import { METHODS, RECEIVABLES, qs } from './api';
import { CustomerFilter } from './InvoicesTab';
import { Amount } from './shared';

const TABS = [
  { value: 'all', label: 'All' },
  { value: 'posted', label: 'Posted' },
  { value: 'reversed', label: 'Reversed' },
];

/** Refund status chip: posted or reversed (a bounced transfer). */
export function RefundBadge({ status }: { status: unknown }) {
  const reversed = status === 'REVERSED';
  return (
    <span className={`badge ${reversed ? 'red' : 'teal'}`}>
      <i />
      {reversed ? 'reversed' : 'refunded'}
    </span>
  );
}

/**
 * Customer refunds (`GET /receivables/refunds`, FINANCE and ADMIN): all, posted or reversed; customer and text
 * filters; CSV export; rows open the refund. Refunds are recorded from a receipt with an advance or from a customer's
 * statement.
 */
export function RefundsTab({ onOpen }: { onOpen: (id: string) => void }) {
  const { notify } = useWorkspace();
  const [status, setStatus] = useState('all');
  const [search, setSearch] = useState('');
  const [customerId, setCustomerId] = useState('');
  const [downloading, setDownloading] = useState(false);
  const q = useDebounced(search);
  const paged = useCursorPage(
    [RECEIVABLES, 'refunds'],
    '/receivables/refunds',
    { status, q, customerId },
    25,
  );
  const counts = (paged.query.data?.counts || {}) as Record<string, unknown>;

  async function exportCsv() {
    setDownloading(true);
    try {
      await download(
        `/receivables/refunds/export${qs({ status, q, customerId })}`,
        `customer-refunds-${today()}.csv`,
      );
      notify('Customer refunds downloaded.');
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
        label="Refund status"
        items={TABS.map((t) => ({
          ...t,
          count: t.value === 'reversed' ? num(counts.reversed) || undefined : undefined,
        }))}
        value={status}
        onChange={setStatus}
      />
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search refund, receipt or reference…" />
          <CustomerFilter value={customerId} onChange={setCustomerId} />
        </div>
        <div className="inv-actions">
          {num(counts.posted_amount) > 0 && (
            <span className="rcv-total">Refunded {money(counts.posted_amount)}</span>
          )}
          <button className="button secondary small" disabled={downloading} onClick={exportCsv}>
            <Download size={14} />
            CSV
          </button>
        </div>
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Customer refunds"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Refund',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>{text(r.customer)}</span>
                  </div>
                ),
              },
              {
                label: 'Date',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <span>{date(r.refund_date)}</span>
                    <span>
                      {METHODS[text(r.method)] ?? text(r.method)}
                      {r.reference ? ` · ${text(r.reference)}` : ''}
                    </span>
                  </div>
                ),
              },
              {
                label: 'From',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <span>{text(r.receipt_number)}</span>
                    <span>{text(r.settlement_account)}</span>
                  </div>
                ),
              },
              {
                label: 'Status',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <RefundBadge status={r.status} />
                    {r.reversed_on ? <span>Reversed {date(r.reversed_on)}</span> : null}
                  </div>
                ),
              },
              { label: 'Amount', render: (r: Row) => <Amount value={r.amount} dash={false} /> },
            ]}
          />
        ) : (
          <Empty
            title={q || customerId ? 'No refund matches these filters' : 'No refunds here'}
            body="Refund an advance from a receipt that has one, or from the customer's statement."
          />
        )}
        <PageFooter paged={paged} label="refunds" />
      </PageState>
    </>
  );
}
