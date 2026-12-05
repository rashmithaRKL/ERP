import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { Undo2, UserRound } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { date, money, text } from '../../lib/format';
import { ActivityFeed, dateTime, QueryState } from '../inventory/shared';
import { Facts } from '../quality/shared';
import { METHOD_LABELS, PAYABLES, POST_ROLES, REFUND_SOURCE_LABELS, usePayablesCommand } from './api';
import type { RefundDetail } from './api';
import { EntryList, PaymentBadge, ReasonDialog } from './shared';

/**
 * One supplier refund received (`GET /payables/refunds/{id}`, V48): amount, date, method and account, the advance or
 * debit note it refunded with what is open on it now, the postings and activity. Finance users reverse it (a bank
 * recall or a bounced cheque): the opposite entry posts today and the credit is open again.
 */
export function RefundDrawer({
  id,
  onClose,
  onOpenPayment,
  onOpenSupplier,
}: {
  id: string;
  onClose: () => void;
  onOpenPayment: (id: string) => void;
  onOpenSupplier: (id: string) => void;
}) {
  const { can } = useWorkspace();
  const detail = useQuery({
    queryKey: [PAYABLES, 'refund', id],
    queryFn: () => request<RefundDetail>(`/payables/refunds/${id}`),
  });
  const { run, busy } = usePayablesCommand();
  const [reversing, setReversing] = useState(false);
  const d = detail.data;
  const r = d?.refund;
  const advance = r?.source_type === 'ADVANCE';
  const finance = can(...POST_ROLES);
  return (
    <Overlay
      title={text(r?.number) || 'Supplier refund'}
      subtitle="Money a supplier paid back, posted on the date it was received"
      onClose={onClose}
      drawer
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {d && r && (
          <>
            <div className="drawer-body">
              <div className="detail-product">
                <div>
                  <h2>{text(r.supplier)}</h2>
                  <p>
                    Recorded by {text(r.created_by_name)} · {dateTime(r.created_at)}
                  </p>
                </div>
                <PaymentBadge status={r.status} />
              </div>
              <div className="detail-stats">
                <div>
                  <span>Amount</span>
                  <strong>{money(r.amount)}</strong>
                </div>
                <div>
                  <span>Received</span>
                  <strong>{date(r.refund_date)}</strong>
                </div>
                <div>
                  <span>Refund of</span>
                  <strong>
                    {REFUND_SOURCE_LABELS[text(r.source_type)] ?? text(r.source_type)} {text(d.source.number)}
                  </strong>
                </div>
                <div>
                  <span>Still open on it</span>
                  <strong>{money(d.source.open_amount)}</strong>
                </div>
              </div>
              <Facts
                items={[
                  ['Method', METHOD_LABELS[text(r.method)] ?? text(r.method)],
                  ['Received into', text(r.settlement_account)],
                  ['Reference', text(r.reference)],
                  ['Notes', text(r.notes)],
                  [
                    advance ? 'Advance' : 'Debit note',
                    `${text(d.source.number)} · ${date(d.source.date)} · ${money(d.source.credit)}`,
                  ],
                  [
                    'Reversed',
                    r.reversed_at
                      ? `${date(r.reversal_date)} by ${text(r.reversed_by_name)}: ${text(r.reversal_reason)}`
                      : '',
                  ],
                ]}
              />
              <p className="muted inv-small">
                {advance
                  ? 'Posted Dr the receiving account / Cr supplier advances: the advance still to apply is smaller by this amount.'
                  : 'Posted Dr the receiving account / Cr accounts payable: it closes the debit balance the supplier owed us.'}
              </p>
              <h3>Postings</h3>
              <EntryList entries={d.entries} />
              <h3>Activity</h3>
              <ActivityFeed events={d.activity} />
            </div>
            <div className="dialog-footer detail-footer">
              <button className="button secondary" onClick={() => onOpenSupplier(text(r.supplier_id))}>
                <UserRound size={15} />
                Supplier
              </button>
              {advance && (
                <button className="button secondary" onClick={() => onOpenPayment(text(r.payment_id))}>
                  Open payment
                </button>
              )}
              <span className="grow" />
              {finance && r.status === 'POSTED' && (
                <button className="button secondary" disabled={busy} onClick={() => setReversing(true)}>
                  <Undo2 size={15} />
                  Reverse
                </button>
              )}
            </div>
          </>
        )}
      </QueryState>
      <AnimatePresence>
        {reversing && r && (
          <ReasonDialog
            key="reverse"
            title={`Reverse ${text(r.number)}`}
            subtitle={`For a recalled transfer or a bounced cheque: ${money(r.amount)} leaves ${text(r.settlement_account)} today and the ${
              advance ? 'advance' : 'debit note'
            } is open again.`}
            submit="Reverse refund"
            hint="At least 5 characters, e.g. “Cheque returned unpaid by the bank”."
            onClose={() => setReversing(false)}
            run={(reason, key) =>
              run(`/payables/refunds/${id}/reverse`, { reason }, key, `${text(r.number)} reversed.`)
            }
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}
