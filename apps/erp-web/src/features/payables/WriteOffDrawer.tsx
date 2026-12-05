import { useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { Check, LoaderCircle, Pencil, Send, Undo2, X } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { date, money, num, text } from '../../lib/format';
import { ActivityFeed, dateTime, Lifecycle, QueryState } from '../inventory/shared';
import { ActionError, Facts } from '../quality/shared';
import { PAYABLES, POST_ROLES, usePayablesCommand, WRITE_OFF_KIND_LABELS } from './api';
import type { WriteOffDetail } from './api';
import { EntryList, PaymentBadge, ReasonDialog } from './shared';
import { WriteOffDialog } from './WriteOffDialog';

type Reasoned = 'return' | 'cancel' | 'reverse';

/**
 * One supplier write-off (`GET /payables/write-offs/{id}`, V48): lifecycle, what it clears (with what is open there
 * now), approval, postings and activity; edit, submit, approve, return, cancel and reverse as the role and the
 * SUPPLIER_WRITE_OFF policy allow (the server decides `mayApprove`: an approver role who neither created, edited nor
 * submitted it).
 */
export function WriteOffDrawer({
  id,
  onClose,
  onOpenInvoice,
  onOpenPayment,
}: {
  id: string;
  onClose: () => void;
  onOpenInvoice: (id: string) => void;
  onOpenPayment: (id: string) => void;
}) {
  const { can, notify } = useWorkspace();
  const detail = useQuery({
    queryKey: [PAYABLES, 'write-off', id],
    queryFn: () => request<WriteOffDetail>(`/payables/write-offs/${id}`),
  });
  const { run, busy } = usePayablesCommand();
  const submitKey = useRef(crypto.randomUUID());
  const approveKey = useRef(crypto.randomUUID());
  const [editing, setEditing] = useState(false);
  const [reasoned, setReasoned] = useState<Reasoned>();
  const [error, setError] = useState('');
  const d = detail.data;
  const w = d?.writeOff;
  const t = d?.target;
  const status = text(w?.status);
  const invoice = w?.kind === 'INVOICE';
  const finance = can(...POST_ROLES);
  const step = { DRAFT: 0, SUBMITTED: 1, POSTED: 2, REVERSED: 3 }[status] ?? 0;

  async function act(kind: 'submit' | 'approve') {
    setError('');
    try {
      const ref = kind === 'submit' ? submitKey : approveKey;
      const result = await run<{ status: string }>(`/payables/write-offs/${id}/${kind}`, {}, ref.current);
      ref.current = crypto.randomUUID();
      notify(
        kind === 'approve'
          ? `${text(w?.number)} approved and posted successfully.`
          : result.status === 'POSTED'
            ? `${text(w?.number)} posted successfully (within the approval policy).`
            : `${text(w?.number)} submitted successfully; a second authorized person must approve it.`,
      );
    } catch (e) {
      setError((e as Error).message);
    }
  }

  const can_ = {
    edit: finance && status === 'DRAFT',
    submit: finance && status === 'DRAFT',
    approve: !!d?.mayApprove,
    return: finance && status === 'SUBMITTED',
    cancel: finance && (status === 'DRAFT' || status === 'SUBMITTED'),
    reverse: finance && status === 'POSTED',
  };
  const openTarget = () =>
    invoice ? onOpenInvoice(text(w?.invoice_id)) : onOpenPayment(text(w?.payment_id));

  return (
    <Overlay
      title={text(w?.number) || 'Supplier write-off'}
      subtitle="Clears what will not be paid or recovered; posts on its write-off date once approved"
      onClose={onClose}
      drawer
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {d && w && t && (
          <>
            <div className="drawer-body">
              <div className="detail-product">
                <div>
                  <h2>{text(w.supplier)}</h2>
                  <p>
                    {WRITE_OFF_KIND_LABELS[text(w.kind)] ?? text(w.kind)} · created by{' '}
                    {text(w.created_by_name)} {dateTime(w.created_at)}
                    {w.bulk_limit ? ` · bulk write-off up to ${money(w.bulk_limit)}` : ''}
                  </p>
                </div>
                <PaymentBadge status={w.status} />
              </div>
              {status === 'CANCELLED' ? (
                <div className="inv-warning">
                  <div>
                    <strong>Cancelled</strong>
                    <p>{text(w.cancel_reason)}</p>
                  </div>
                </div>
              ) : (
                <Lifecycle steps={['Draft', 'Awaiting approval', 'Posted', 'Reversed']} index={step} />
              )}
              <div className="detail-stats">
                <div>
                  <span>Amount</span>
                  <strong>{money(w.amount)}</strong>
                </div>
                <div>
                  <span>Write-off date</span>
                  <strong>{date(w.write_off_date)}</strong>
                </div>
                <div>
                  <span>{invoice ? 'Invoice' : 'Advance of'}</span>
                  <strong>
                    <button className="text-button pay-doc-link" onClick={openTarget}>
                      {text(t.number)}
                    </button>
                  </strong>
                </div>
                <div>
                  <span>Open there now</span>
                  <strong>{money(t.open_amount)}</strong>
                </div>
              </div>
              <Facts
                items={[
                  ['Reason', text(w.reason)],
                  [
                    invoice ? 'Supplier invoice' : 'Payment',
                    `${text(t.reference)}${t.reference ? ' · ' : ''}${date(t.date)} · ${money(t.amount)}`,
                  ],
                  [
                    'Posts',
                    invoice
                      ? 'Dr accounts payable / Cr payables write-off income (input tax unchanged)'
                      : 'Dr supplier advance loss / Cr supplier advances',
                  ],
                  [
                    'Submitted',
                    w.submitted_at ? `${dateTime(w.submitted_at)} by ${text(w.submitted_by_name)}` : '',
                  ],
                  [
                    'Approved',
                    w.posted_at
                      ? w.approved_by
                        ? `${dateTime(w.approved_at)} by ${text(w.approved_by_name)}`
                        : 'Within the policy, no second approval needed'
                      : '',
                  ],
                  [
                    'Reversed',
                    w.reversed_at
                      ? `${date(w.reversal_date)} by ${text(w.reversed_by_name)}: ${text(w.reversal_reason)}`
                      : '',
                  ],
                  [
                    'Returned to draft',
                    status === 'DRAFT' && w.returned_at
                      ? `${dateTime(w.returned_at)}: ${text(w.return_reason)}`
                      : '',
                  ],
                ]}
              />
              {status === 'SUBMITTED' && !d.mayApprove && (
                <p className="muted inv-small">
                  Waiting for an administrator
                  {d.approverRoles.includes('FINANCE') ? ' or a finance user' : ''} who neither created,
                  edited nor submitted it.
                </p>
              )}
              <h3>Postings</h3>
              <EntryList entries={d.entries} />
              <h3>Activity</h3>
              <ActivityFeed events={d.activity} />
              <ActionError message={error} />
            </div>
            {Object.values(can_).some(Boolean) && (
              <div className="dialog-footer detail-footer">
                {can_.cancel && (
                  <button className="button secondary" disabled={busy} onClick={() => setReasoned('cancel')}>
                    <X size={15} />
                    Cancel write-off
                  </button>
                )}
                {can_.return && (
                  <button className="button secondary" disabled={busy} onClick={() => setReasoned('return')}>
                    <Undo2 size={15} />
                    Return to draft
                  </button>
                )}
                <span className="grow" />
                {can_.edit && (
                  <button className="button secondary" disabled={busy} onClick={() => setEditing(true)}>
                    <Pencil size={15} />
                    Edit
                  </button>
                )}
                {can_.reverse && (
                  <button className="button secondary" disabled={busy} onClick={() => setReasoned('reverse')}>
                    <Undo2 size={15} />
                    Reverse
                  </button>
                )}
                {can_.submit && (
                  <button className="button primary" disabled={busy} onClick={() => act('submit')}>
                    {busy ? <LoaderCircle className="spin" size={15} /> : <Send size={15} />}
                    Submit
                  </button>
                )}
                {can_.approve && (
                  <button className="button primary" disabled={busy} onClick={() => act('approve')}>
                    {busy ? <LoaderCircle className="spin" size={15} /> : <Check size={15} />}
                    Approve & post
                  </button>
                )}
              </div>
            )}
          </>
        )}
      </QueryState>
      <AnimatePresence>
        {editing && w && t && (
          <WriteOffDialog
            key="edit"
            target={{
              kind: invoice ? 'INVOICE' : 'ADVANCE',
              id: text(t.id),
              number: text(t.number),
              supplier: text(w.supplier),
              open: num(t.open_amount),
              date: t.date,
            }}
            editing={{ id, amount: w.amount, writeOffDate: w.write_off_date, reason: w.reason }}
            onClose={() => setEditing(false)}
          />
        )}
        {reasoned === 'cancel' && w && (
          <ReasonDialog
            key="cancel"
            title={`Cancel ${text(w.number)}`}
            subtitle="Nothing was posted, so nothing is reversed. A cancelled write-off stays on record."
            submit="Cancel write-off"
            hint="At least 5 characters. Kept with the write-off and in the audit trail."
            onClose={() => setReasoned(undefined)}
            run={(reason, key) =>
              run(`/payables/write-offs/${id}/cancel`, { reason }, key, `${text(w.number)} cancelled.`)
            }
          />
        )}
        {reasoned === 'return' && w && (
          <ReasonDialog
            key="return"
            title={`Return ${text(w.number)} to draft`}
            subtitle="The write-off becomes editable again and must be submitted once more."
            submit="Return to draft"
            hint="At least 5 characters. Kept with the write-off and in the audit trail."
            onClose={() => setReasoned(undefined)}
            run={(reason, key) =>
              run(
                `/payables/write-offs/${id}/return`,
                { reason },
                key,
                `${text(w.number)} returned to draft.`,
              )
            }
          />
        )}
        {reasoned === 'reverse' && w && (
          <ReasonDialog
            key="reverse"
            title={`Reverse ${text(w.number)}`}
            subtitle={`The opposite entry posts today and ${money(w.amount)} is open again on ${text(t?.number)}.`}
            submit="Reverse write-off"
            hint="At least 5 characters, e.g. “Supplier now asks for the remainder”."
            onClose={() => setReasoned(undefined)}
            run={(reason, key) =>
              run(
                `/payables/write-offs/${id}/reverse`,
                { reason },
                key,
                `${text(w.number)} reversed; the amount is open again.`,
              )
            }
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}
