import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { HandCoins, Undo2, Wallet } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import { date, money, num, text } from '../../lib/format';
import { ActivityFeed, dateTime, QueryState } from '../inventory/shared';
import { Facts } from '../quality/shared';
import { SnapshotNote } from '../documents/SnapshotNote';
import { withSnapshotParty } from '../documents/snapshot';
import { ALLOCATION_KINDS, METHODS, POSTERS, RECEIVABLES, useReceivablesCommand } from './api';
import type { ReceiptDetail } from './api';
import { ReasonDialog } from './ReasonDialog';
import { ApplyAdvanceDialog } from './ReceiptDialog';
import { RefundDialog } from './RefundDialog';
import { RefundBadge } from './RefundsTab';
import { useReceiptRefunds } from './settlement';
import { Amount, InvoiceBadge, JournalLines, ReceiptBadge, Stats } from './shared';

/**
 * One customer receipt (`GET /receivables/receipts/{id}`): figures, allocations (with the receipt, advances applied
 * later and reversals), the posted entries and activity; finance applies the advance or reverses the receipt (a bounced
 * cheque reopens every invoice it paid).
 */
export function ReceiptDrawer({
  id,
  onClose,
  onOpenInvoice,
  onOpenRefund,
}: {
  id: string;
  onClose: () => void;
  onOpenInvoice: (id: string) => void;
  /** V46: opens a refund of the receipt's advance (finance). */
  onOpenRefund?: (id: string) => void;
}) {
  const { can } = useWorkspace();
  const detail = useQuery({
    queryKey: [RECEIVABLES, 'receipt', id],
    queryFn: () => request<ReceiptDetail>(`/receivables/receipts/${id}`),
  });
  const { run, busy } = useReceivablesCommand();
  const [applying, setApplying] = useState(false);
  const [reversing, setReversing] = useState(false);
  const [refunding, setRefunding] = useState(false);
  const refunds = useReceiptRefunds(id, can(...POSTERS));
  const refundRows = refunds.data?.items ?? [];
  const d = detail.data;
  const r = d && withSnapshotParty(d.receipt, d.snapshot, { name: 'customer' });
  const posted = r?.status === 'POSTED';
  const latest = d?.allocations.reduce(
    (max, a) => (text(a.allocated_on) > max ? text(a.allocated_on) : max),
    text(r?.receipt_date),
  );
  return (
    <Overlay
      title={text(r?.number) || 'Customer receipt'}
      subtitle="Dr the bank or cash account / Cr receivables for what is allocated and customer advances for the rest"
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {d && r && (
          <>
            <div className="drawer-body">
              <div className="detail-product">
                <div>
                  <h2>{text(r.customer)}</h2>
                  <p>
                    Recorded by {text(r.created_by_name)} · {dateTime(r.created_at)}
                  </p>
                </div>
                <ReceiptBadge row={r} />
              </div>
              <SnapshotNote snapshot={d.snapshot} party="Customer" />
              {r.status === 'REVERSED' && (
                <div className="inv-warning">
                  <div>
                    <strong>
                      Reversed on {date(r.reversed_on)} by {text(r.reversed_by_name)}
                    </strong>
                    <p>{text(r.reversal_reason)}</p>
                  </div>
                </div>
              )}
              <Stats
                items={[
                  ['Receipt date', date(r.receipt_date)],
                  ['Amount', money(r.amount)],
                  ['Allocated', money(r.allocated_amount)],
                  ['Advance left', money(posted ? r.unallocated_amount : 0)],
                  ...(num(r.refunded_amount) > 0
                    ? ([['Refunded', money(r.refunded_amount)]] as [string, string][])
                    : []),
                ]}
              />
              <Facts
                items={[
                  ['Method', METHODS[text(r.method)] ?? text(r.method)],
                  ['Reference', text(r.reference)],
                  [
                    'Received into',
                    `${text(r.settlement_account)}${r.settlement_account_name ? ` · ${text(r.settlement_account_name)}` : ''}`,
                  ],
                  ['Notes', text(r.notes)],
                ]}
              />
              <h3>Allocations</h3>
              {d.allocations.length ? (
                <Table
                  rows={d.allocations}
                  compact
                  label="Allocations"
                  pageSize={d.allocations.length}
                  onRow={(a) => onOpenInvoice(text(a.invoice_id))}
                  columns={[
                    {
                      label: 'Invoice',
                      render: (a) => (
                        <div className="cell-stack">
                          <strong>{text(a.invoice_number)}</strong>
                          <span>Due {date(a.due_date)}</span>
                        </div>
                      ),
                    },
                    {
                      label: 'When',
                      render: (a) => (
                        <div className="cell-stack">
                          <span>{date(a.allocated_on)}</span>
                          <span>{ALLOCATION_KINDS[text(a.kind)] ?? text(a.kind)}</span>
                        </div>
                      ),
                    },
                    { label: 'Invoice now', render: (a) => <InvoiceBadge status={a.invoice_status} /> },
                    { label: 'Amount', render: (a) => <Amount value={a.amount} dash={false} /> },
                  ]}
                />
              ) : (
                <p className="muted inv-small">
                  Nothing is allocated; the whole amount {posted ? 'is held' : 'was held'} as an advance.
                </p>
              )}
              {refundRows.length > 0 && (
                <>
                  <h3>Refunds of the advance</h3>
                  <Table
                    rows={refundRows}
                    compact
                    label="Refunds of the advance"
                    pageSize={refundRows.length}
                    onRow={(f) => onOpenRefund?.(f.id)}
                    columns={[
                      {
                        label: 'Refund',
                        render: (f) => (
                          <div className="cell-stack">
                            <strong>{text(f.number)}</strong>
                            <span>
                              {date(f.refund_date)} · {METHODS[text(f.method)] ?? text(f.method)}
                            </span>
                          </div>
                        ),
                      },
                      { label: 'Status', render: (f) => <RefundBadge status={f.status} /> },
                      { label: 'Amount', render: (f) => <Amount value={f.amount} dash={false} /> },
                    ]}
                  />
                </>
              )}
              <h3>Posted entries</h3>
              <JournalLines rows={d.journal} label="Receipt entries" />
              <h3>Activity</h3>
              <ActivityFeed events={d.activity} />
            </div>
            {posted && can(...POSTERS) && (
              <div className="dialog-footer detail-footer">
                <button className="button secondary" disabled={busy} onClick={() => setReversing(true)}>
                  <Undo2 size={15} />
                  Reverse receipt
                </button>
                <span className="grow" />
                {num(r.unallocated_amount) > 0 && (
                  <button className="button secondary" disabled={busy} onClick={() => setRefunding(true)}>
                    <Wallet size={15} />
                    Refund advance
                  </button>
                )}
                {num(r.unallocated_amount) > 0 && (
                  <button className="button primary" disabled={busy} onClick={() => setApplying(true)}>
                    <HandCoins size={15} />
                    Apply advance
                  </button>
                )}
              </div>
            )}
          </>
        )}
      </QueryState>
      <AnimatePresence>
        {applying && r && <ApplyAdvanceDialog key="apply" receipt={r} onClose={() => setApplying(false)} />}
        {refunding && r && <RefundDialog key="refund" receipt={r} onClose={() => setRefunding(false)} />}
        {reversing && r && (
          <ReasonDialog
            key="reverse"
            title={`Reverse ${text(r.number)}`}
            subtitle={`Credits ${money(r.amount)} back to ${text(r.settlement_account)} and reopens every invoice the receipt paid (a bounced cheque, a recalled transfer).`}
            submit="Reverse receipt"
            hint="At least 5 characters. Kept with the receipt and in the audit trail."
            withDate={{
              label: 'Reversal date',
              min: latest || text(r.receipt_date),
              hint: 'On or after the receipt and its allocations, in an open period.',
            }}
            onClose={() => setReversing(false)}
            run={(v, key) =>
              run(
                `/receivables/receipts/${id}/reverse`,
                { date: v.date, reason: v.reason },
                key,
                `${text(r.number)} reversed; its invoices are open again.`,
              )
            }
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}
