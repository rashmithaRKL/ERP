import { useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { ArrowDownToLine } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import type { Column } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { csv, date, money, num, text, today } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { AGEING_BUCKETS, PAYABLES } from './api';
import type { Ageing } from './api';

const amount = (x: unknown) => (
  <span className={`acc-amount ${num(x) ? '' : 'muted'}`}>{num(x) ? money(x) : '—'}</span>
);

/**
 * Supplier balances and ageing as of a date (`GET /payables/ageing`): open invoices by days past due, open credits
 * (debit notes and advances), the net balance and goods received not yet invoiced; totals and CSV export. Rows open
 * the supplier's open items and statement.
 */
export function BalancesTab({ onOpenSupplier }: { onOpenSupplier: (id: string) => void }) {
  const { notify } = useWorkspace();
  const [asOf, setAsOf] = useState(today());
  const ageing = useQuery({
    queryKey: [PAYABLES, 'ageing', asOf],
    queryFn: () => request<Ageing>(`/payables/ageing${asOf ? `?asOf=${asOf}` : ''}`),
    placeholderData: keepPreviousData,
  });
  const data = ageing.data;
  const t = data?.totals ?? {};

  function exportCsv() {
    if (!data?.items.length) return;
    csv(
      `supplier-ageing-${data.asOf}`,
      data.items.map((r) => ({
        id: text(r.supplier_id),
        supplier: r.supplier,
        ...Object.fromEntries(AGEING_BUCKETS.map(([k]) => [k, r[k]])),
        invoices_open: r.invoices,
        debit_notes_open: r.debit_notes,
        advances_open: r.advances,
        balance: r.balance,
        received_not_invoiced: r.grni,
      })),
    );
    notify('Supplier ageing downloaded successfully.');
  }

  const columns: Column[] = [
    {
      label: 'Supplier',
      render: (r) => (
        <div className="cell-stack">
          <strong>{text(r.supplier)}</strong>
          <span>
            {num(r.open_count)} open {num(r.open_count) === 1 ? 'invoice' : 'invoices'}
            {r.oldest_due ? ` · oldest due ${date(r.oldest_due)}` : ''}
          </span>
        </div>
      ),
    },
    ...AGEING_BUCKETS.map(([key, label]) => ({
      label,
      render: (r: Row) =>
        key === 'current' ? (
          amount(r[key])
        ) : (
          <span className={num(r[key]) ? 'pay-overdue' : ''}>{amount(r[key])}</span>
        ),
    })),
    { label: 'Credits', render: (r) => amount(num(r.debit_notes) + num(r.advances)) },
    { label: 'Balance', render: (r) => <strong className="acc-amount">{money(r.balance)}</strong> },
    { label: 'Not invoiced', render: (r) => amount(r.grni) },
  ];

  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <label className="inv-date">
            As of
            <input
              type="date"
              required
              value={asOf}
              max={today()}
              onChange={(e) => setAsOf(e.target.value)}
            />
          </label>
        </div>
        <div className="inv-actions">
          <button className="button secondary small" disabled={!data?.items.length} onClick={exportCsv}>
            <ArrowDownToLine size={14} />
            CSV
          </button>
        </div>
      </div>
      <p className="pay-note">
        Days past the due date. Credits are debit notes and advances not yet applied; the balance is what is
        owed after them. Goods received but not yet invoiced are shown apart.
      </p>
      <QueryState pending={ageing.isPending} error={ageing.error} retry={() => ageing.refetch()}>
        {data && data.items.length ? (
          <>
            <Table
              rows={data.items.map((r) => ({ ...r, id: text(r.supplier_id) }))}
              compact
              label="Supplier ageing"
              pageSize={Math.max(data.items.length, 1)}
              onRow={(r) => onOpenSupplier(r.id)}
              columns={columns}
            />
            <div className="acc-tb-totals" aria-label="Ageing totals">
              {AGEING_BUCKETS.map(([key, label]) => (
                <div key={key}>
                  <span>{label}</span>
                  <strong className={key !== 'current' && num(t[key]) ? 'pay-overdue' : undefined}>
                    {money(t[key])}
                  </strong>
                </div>
              ))}
              <div>
                <span>Credits</span>
                <strong>{money(num(t.debit_notes) + num(t.advances))}</strong>
              </div>
              <div>
                <span>Balance owed</span>
                <strong>{money(t.balance)}</strong>
              </div>
              <div>
                <span>Received, not invoiced</span>
                <strong>{money(t.grni)}</strong>
              </div>
            </div>
          </>
        ) : (
          <Empty title="Nothing owed" body={`No supplier has anything open on ${date(asOf)}.`} />
        )}
      </QueryState>
    </>
  );
}
