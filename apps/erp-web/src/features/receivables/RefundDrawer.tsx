import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Undo2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { date, money, text } from '../../lib/format';
import { ActivityFeed, dateTime, QueryState } from '../inventory/shared';
import { Facts } from '../quality/shared';
import { METHODS, POSTERS, useReceivablesCommand } from './api';
import { ReasonDialog } from './ReasonDialog';
import { RefundBadge } from './RefundsTab';
import { useRefund } from './settlement';
import { JournalLines, Stats } from './shared';

/**
 * One customer refund (`GET /receivables/refunds/{id}`): what was paid back from which receipt's advance, the posted
 * entries and activity; finance reverses it (a returned transfer), which restores the advance.
 */
export function RefundDrawer({
  id,
  onClose,
  onOpenReceipt,
}: {
  id: string;
  onClose: () => void;
  onOpenReceipt: (id: string) => void;
}) {
  const { can } = useWorkspace();
  const detail = useRefund(id);
  const { run, busy } = useReceivablesCommand();
  const [reversing, setReversing] = useState(false);
  const d = detail.data;
  const f = d?.refund;
  const posted = f?.status === 'POSTED';
  return (
    <Overlay
      title={text(f?.number) || 'Customer refund'}
      subtitle="Dr customer advances / Cr the bank or cash account the advance was paid back from"
      onClose={onClose}
      drawer
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {d && f && (
          <>
            <div className="drawer-body">
              <div className="detail-product">
                <div>
                  <h2>{text(f.customer)}</h2>
                  <p>
                    Recorded by {text(f.created_by_name)} · {dateTime(f.created_at)}
                  </p>
                </div>
                <RefundBadge status={f.status} />
              </div>
              {f.status === 'REVERSED' && (
                <div className="inv-warning">
                  <div>
                    <strong>
                      Reversed on {date(f.reversed_on)} by {text(f.reversed_by_name)}
                    </strong>
                    <p>{text(f.reversal_reason)}</p>
                  </div>
                </div>
              )}
              <Stats
                items={[
                  ['Refund date', date(f.refund_date)],
                  ['Amount', money(f.amount)],
                  ['Receipt', text(f.receipt_number)],
                  ['Advance left', money(f.receipt_status === 'POSTED' ? f.receipt_advance_left : 0)],
                ]}
              />
              <Facts
                items={[
                  ['Method', METHODS[text(f.method)] ?? text(f.method)],
                  ['Reference', text(f.reference)],
                  [
                    'Paid from',
                    `${text(f.settlement_account)}${f.settlement_account_name ? ` · ${text(f.settlement_account_name)}` : ''}`,
                  ],
                  [
                    'From the advance of',
                    <button
                      key="receipt"
                      type="button"
                      className="rcv-link"
                      onClick={() => onOpenReceipt(text(f.receipt_id))}
                    >
                      {text(f.receipt_number)} · {date(f.receipt_date)} · {money(f.receipt_amount)}
                    </button>,
                  ],
                  ['Notes', text(f.notes)],
                ]}
              />
              <h3>Posted entries</h3>
              <JournalLines rows={d.journal} label="Refund entries" />
              <h3>Activity</h3>
              <ActivityFeed events={d.activity} />
            </div>
            {posted && can(...POSTERS) && (
              <div className="dialog-footer detail-footer">
                <button className="button secondary" disabled={busy} onClick={() => setReversing(true)}>
                  <Undo2 size={15} />
                  Reverse refund
                </button>
              </div>
            )}
          </>
        )}
      </QueryState>
      <AnimatePresence>
        {reversing && f && (
          <ReasonDialog
            key="reverse"
            title={`Reverse ${text(f.number)}`}
            subtitle={`Debits ${money(f.amount)} back to ${text(f.settlement_account)} and restores the advance on ${text(f.receipt_number)} (a returned transfer, a refund recorded by mistake).`}
            submit="Reverse refund"
            hint="At least 5 characters. Kept with the refund and in the audit trail."
            withDate={{
              label: 'Reversal date',
              min: text(f.refund_date),
              hint: 'On or after the refund, in an open period.',
            }}
            onClose={() => setReversing(false)}
            run={(v, key) =>
              run(
                `/receivables/refunds/${id}/reverse`,
                { date: v.date, reason: v.reason },
                key,
                `${text(f.number)} reversed; the advance is restored.`,
              )
            }
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}
