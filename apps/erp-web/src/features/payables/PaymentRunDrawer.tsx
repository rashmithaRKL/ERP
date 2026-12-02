import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ArrowDownToLine, LoaderCircle } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import { date, money, num, text } from '../../lib/format';
import { download } from '../admin/api';
import { dateTime, QueryState } from '../inventory/shared';
import { ActionError, Facts } from '../quality/shared';
import { METHOD_LABELS, PAYABLES } from './api';
import type { RunDetail } from './api';
import { PaymentBadge } from './shared';

/**
 * One payment run (`GET /payables/payment-runs/{id}`): its filters, the draft payments it created (one per supplier,
 * each opening the payment drawer to submit and approve) and the invoices they pay; CSV export of the run.
 */
export function PaymentRunDrawer({
  id,
  onClose,
  onOpenPayment,
}: {
  id: string;
  onClose: () => void;
  onOpenPayment: (id: string) => void;
}) {
  const { notify } = useWorkspace();
  const detail = useQuery({
    queryKey: [PAYABLES, 'run', id],
    queryFn: () => request<RunDetail>(`/payables/payment-runs/${id}`),
  });
  const [exporting, setExporting] = useState(false);
  const [error, setError] = useState('');
  const d = detail.data;
  const r = d?.run;
  async function exportCsv() {
    setExporting(true);
    setError('');
    try {
      await download(`/payables/payment-runs/${id}/export`, `payment-run-${text(r?.number)}.csv`);
      notify('Payment run downloaded successfully.');
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setExporting(false);
    }
  }
  return (
    <Overlay
      title={text(r?.number) || 'Payment run'}
      subtitle="One draft payment per supplier; each is submitted and approved on its own"
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {d && r && (
          <>
            <div className="drawer-body">
              <div className="detail-stats">
                <div>
                  <span>Total</span>
                  <strong>{money(r.total)}</strong>
                </div>
                <div>
                  <span>Payments</span>
                  <strong>{text(r.payment_count)}</strong>
                </div>
                <div>
                  <span>Due by</span>
                  <strong>{date(r.due_by)}</strong>
                </div>
                <div>
                  <span>Payment date</span>
                  <strong>{date(r.payment_date)}</strong>
                </div>
              </div>
              <Facts
                items={[
                  ['Method', METHOD_LABELS[text(r.method)] ?? text(r.method)],
                  ['Paid from', `${text(r.settlement_account)} · ${text(r.settlement_account_name)}`],
                  ['Supplier', r.supplier ? text(r.supplier) : 'All suppliers'],
                  [
                    'Invoice amounts',
                    r.min_amount !== null || r.max_amount !== null
                      ? `${r.min_amount !== null ? `from ${money(r.min_amount)}` : ''}${r.max_amount !== null ? ` up to ${money(r.max_amount)}` : ''}`
                      : '',
                  ],
                  ['Notes', text(r.notes)],
                  ['Created', `${dateTime(r.created_at)} by ${text(r.created_by_name)}`],
                ]}
              />
              <h3>Payments</h3>
              <Table
                rows={d.payments}
                compact
                label="Payments of the run"
                pageSize={Math.max(d.payments.length, 1)}
                onRow={(p) => onOpenPayment(p.id)}
                columns={[
                  {
                    label: 'Payment',
                    render: (p) => (
                      <div className="cell-stack">
                        <strong>{text(p.number)}</strong>
                        <span>{text(p.supplier)}</span>
                      </div>
                    ),
                  },
                  {
                    label: 'Invoices',
                    render: (p) => (
                      <div className="cell-stack">
                        {d.lines
                          .filter((l) => l.payment_id === p.id)
                          .map((l) => (
                            <span key={text(l.number)}>
                              {text(l.number)} · {money(l.amount)}
                            </span>
                          ))}
                      </div>
                    ),
                  },
                  { label: 'Status', render: (p) => <PaymentBadge status={p.status} /> },
                  { label: 'Amount', render: (p) => <span className="acc-amount">{money(p.amount)}</span> },
                ]}
              />
              {d.payments.some((p) => p.status === 'DRAFT') && (
                <p className="muted inv-small">
                  Open each draft payment to submit it; a second authorized person then approves it under the
                  payment policy.
                </p>
              )}
              {num(d.payments.filter((p) => p.status === 'CANCELLED').length) > 0 && (
                <p className="muted inv-small">
                  Cancelled payments keep their invoices open for a later run.
                </p>
              )}
              <ActionError message={error} />
            </div>
            <div className="dialog-footer detail-footer">
              <span className="grow" />
              <button className="button secondary" disabled={exporting} onClick={exportCsv}>
                {exporting ? <LoaderCircle className="spin" size={15} /> : <ArrowDownToLine size={15} />}
                CSV
              </button>
            </div>
          </>
        )}
      </QueryState>
    </Overlay>
  );
}
