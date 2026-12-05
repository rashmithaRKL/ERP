import { useRef, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Check, LoaderCircle, Pencil, Send, Undo2, X } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, money, text } from '../../lib/format';
import { ActivityFeed, dateTime, Lifecycle, QueryState } from '../inventory/shared';
import { ActionError, Facts } from '../quality/shared';
import { POSTERS, useReceivablesCommand } from './api';
import { serverCents, decimal } from './money';
import { ReasonDialog } from './ReasonDialog';
import { NO_TAX_RELIEF, policyText, useWriteOff, WRITE_OFF_KINDS, WRITE_OFF_STEP } from './settlement';
import { Amount, InvoiceBadge, JournalLines, Stats } from './shared';
import { WriteOffDialog } from './WriteOffDialog';
import { WriteOffBadge } from './WriteOffsTab';

type Reasoned = 'return' | 'cancel' | 'reverse';

/**
 * One invoice write-off (`GET /receivables/write-offs/{id}`): lifecycle, the invoice's figures, the approval policy,
 * the posted entries, other write-offs of the invoice and activity; edit, submit, approve, return, cancel and reverse
 * as the role and the CUSTOMER_WRITE_OFF policy allow (the server decides `mayApprove`: an approver role who neither
 * created, edited nor submitted it).
 */
export function WriteOffDrawer({
  id,
  onClose,
  onOpenInvoice,
  onOpenWriteOff,
}: {
  id: string;
  onClose: () => void;
  onOpenInvoice: (id: string) => void;
  onOpenWriteOff: (id: string) => void;
}) {
  const { can, notify } = useWorkspace();
  const detail = useWriteOff(id);
  const { run, busy } = useReceivablesCommand();
  const submitKey = useRef(crypto.randomUUID());
  const approveKey = useRef(crypto.randomUUID());
  const [editing, setEditing] = useState(false);
  const [reasoned, setReasoned] = useState<Reasoned>();
  const [error, setError] = useState('');
  const d = detail.data;
  const w = d?.writeOff;
  const status = text(w?.status);
  const finance = can(...POSTERS);
  const number = text(w?.number);

  async function act(kind: 'submit' | 'approve') {
    setError('');
    try {
      const ref = kind === 'submit' ? submitKey : approveKey;
      const result = await run<Row>(`/receivables/write-offs/${id}/${kind}`, {}, ref.current);
      ref.current = crypto.randomUUID();
      notify(
        kind === 'approve'
          ? `${number} approved and posted successfully.`
          : result.status === 'POSTED'
            ? `${number} posted successfully (within the approval policy).`
            : `${number} submitted successfully; a second authorized person must approve it.`,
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
  // What the invoice has open to write off for this draft: its open amount less the other write-offs waiting on it.
  const pendingOthers = (d?.others ?? [])
    .filter((o) => o.status === 'DRAFT' || o.status === 'SUBMITTED')
    .reduce((sum, o) => sum + serverCents(o.amount), 0n);
  const available = decimal(serverCents(w?.invoice_open_amount) - pendingOthers);

  return (
    <Overlay
      title={number || 'Invoice write-off'}
      subtitle="Dr bad-debt expense / Cr receivables when posted; output tax is not reversed"
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {d && w && (
          <>
            <div className="drawer-body">
              <div className="detail-product">
                <div>
                  <h2>{text(w.customer)}</h2>
                  <p>
                    {WRITE_OFF_KINDS[text(w.kind)] ?? text(w.kind)} · created by {text(w.created_by_name)} ·{' '}
                    {dateTime(w.created_at)}
                  </p>
                </div>
                <WriteOffBadge status={w.status} />
              </div>
              {status === 'CANCELLED' ? (
                <div className="inv-warning">
                  <div>
                    <strong>
                      Cancelled by {text(w.cancelled_by_name)} · {dateTime(w.cancelled_at)}
                    </strong>
                    <p>{text(w.cancel_reason)}</p>
                  </div>
                </div>
              ) : (
                <Lifecycle
                  steps={['Draft', 'Awaiting approval', 'Posted', 'Reversed']}
                  index={WRITE_OFF_STEP[status] ?? 0}
                />
              )}
              {status === 'REVERSED' && (
                <div className="inv-warning">
                  <div>
                    <strong>
                      Reversed on {date(w.reversed_on)} by {text(w.reversed_by_name)}
                    </strong>
                    <p>{text(w.reversal_reason)}</p>
                  </div>
                </div>
              )}
              {status === 'DRAFT' && w.return_reason ? (
                <div className="inv-warning">
                  <div>
                    <strong>
                      Returned to draft by {text(w.returned_by_name)} · {dateTime(w.returned_at)}
                    </strong>
                    <p>{text(w.return_reason)}</p>
                  </div>
                </div>
              ) : null}
              {status === 'SUBMITTED' && !d.mayApprove && (
                <p className="muted inv-small">
                  Awaiting approval by an administrator
                  {d.policy.approverRoles.includes('FINANCE') ? ' or a finance user' : ''} who neither
                  created, edited nor submitted it.
                </p>
              )}
              <Stats
                items={[
                  ['Write-off date', date(w.write_off_date)],
                  ['Amount', money(w.amount)],
                  ['Invoice total', money(w.invoice_gross_amount)],
                  ['Invoice open now', money(w.invoice_open_amount)],
                ]}
              />
              <Facts
                items={[
                  [
                    'Invoice',
                    <button
                      key="invoice"
                      type="button"
                      className="rcv-link"
                      onClick={() => onOpenInvoice(text(w.invoice_id))}
                    >
                      {text(w.invoice_number)} · {date(w.invoice_date)} · due {date(w.due_date)}
                    </button>,
                  ],
                  ['Invoice status', <InvoiceBadge key="status" status={w.invoice_status} />],
                  [
                    'Settled so far',
                    `paid ${money(w.invoice_paid_amount)} · credited ${money(w.invoice_credited_amount)} · written off ${money(w.invoice_written_off_amount)}`,
                  ],
                  ['Tax on the invoice', `${money(w.invoice_tax_amount)} (not reversed)`],
                  ['Reason', text(w.reason)],
                  ['Batch', text(w.batch_id)],
                  [
                    'Submitted',
                    w.submitted_at ? `${dateTime(w.submitted_at)} by ${text(w.submitted_by_name)}` : '',
                  ],
                  [
                    'Approval',
                    status === 'POSTED' || status === 'REVERSED'
                      ? w.approved_by
                        ? `${dateTime(w.approved_at)} by ${text(w.approved_by_name)}`
                        : `Within the policy (threshold ${w.approval_threshold != null ? money(w.approval_threshold) : 'none'})`
                      : w.approval_required
                        ? `Needed above ${w.approval_threshold != null ? money(w.approval_threshold) : 'any amount'}`
                        : '',
                  ],
                  ['Last edited by', status === 'DRAFT' ? text(w.updated_by_name) : ''],
                ]}
              />
              <div className="acc-policy rcv-policy">
                <div>
                  <p>{NO_TAX_RELIEF}</p>
                  <p>
                    <strong>Approval policy: </strong>
                    {policyText(d.policy)}
                  </p>
                </div>
              </div>
              {d.others.length > 0 && (
                <>
                  <h3>Other write-offs of this invoice</h3>
                  <Table
                    rows={d.others}
                    compact
                    label="Other write-offs of this invoice"
                    pageSize={d.others.length}
                    onRow={(o) => onOpenWriteOff(o.id)}
                    columns={[
                      {
                        label: 'Write-off',
                        render: (o: Row) => (
                          <div className="cell-stack">
                            <strong>{text(o.number)}</strong>
                            <span>{date(o.write_off_date)}</span>
                          </div>
                        ),
                      },
                      { label: 'Status', render: (o: Row) => <WriteOffBadge status={o.status} /> },
                      { label: 'Amount', render: (o: Row) => <Amount value={o.amount} dash={false} /> },
                    ]}
                  />
                </>
              )}
              {(status === 'POSTED' || status === 'REVERSED') && (
                <>
                  <h3>Posted entries</h3>
                  <JournalLines rows={d.journal} label="Write-off entries" />
                </>
              )}
              <h3>Activity</h3>
              <ActivityFeed events={d.activity} />
              <ActionError message={error} />
            </div>
            {Object.values(can_).some(Boolean) && (
              <div className="dialog-footer detail-footer">
                {can_.cancel && (
                  <button className="button secondary" disabled={busy} onClick={() => setReasoned('cancel')}>
                    <X size={15} />
                    Cancel
                  </button>
                )}
                {can_.reverse && (
                  <button className="button secondary" disabled={busy} onClick={() => setReasoned('reverse')}>
                    <Undo2 size={15} />
                    Reverse
                  </button>
                )}
                <span className="grow" />
                {can_.edit && (
                  <button className="button secondary" disabled={busy} onClick={() => setEditing(true)}>
                    <Pencil size={15} />
                    Edit
                  </button>
                )}
                {can_.return && (
                  <button className="button secondary" disabled={busy} onClick={() => setReasoned('return')}>
                    <Undo2 size={15} />
                    Return to draft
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
        {editing && w && (
          <WriteOffDialog key="edit" writeOff={w} available={available} onClose={() => setEditing(false)} />
        )}
        {reasoned === 'return' && w && (
          <ReasonDialog
            key="return"
            title={`Return ${number} to draft`}
            subtitle="The creator can edit and resubmit it; nothing is posted."
            submit="Return to draft"
            hint="At least 5 characters. Shown on the write-off and in the audit trail."
            onClose={() => setReasoned(undefined)}
            run={(v, key) =>
              run(
                `/receivables/write-offs/${id}/return`,
                { reason: v.reason },
                key,
                `${number} returned to draft.`,
              )
            }
          />
        )}
        {reasoned === 'cancel' && w && (
          <ReasonDialog
            key="cancel"
            title={`Cancel ${number}`}
            subtitle="Nothing was posted; the invoice stays open and the write-off stays on record."
            submit="Cancel write-off"
            hint="At least 5 characters. Kept with the write-off and in the audit trail."
            onClose={() => setReasoned(undefined)}
            run={(v, key) =>
              run(`/receivables/write-offs/${id}/cancel`, { reason: v.reason }, key, `${number} cancelled.`)
            }
          />
        )}
        {reasoned === 'reverse' && w && (
          <ReasonDialog
            key="reverse"
            title={`Reverse ${number}`}
            subtitle={`Debits ${money(w.amount)} back to receivables and credits bad-debt expense: ${text(w.invoice_number)} is open again (the debt was recovered, or written off by mistake).`}
            submit="Reverse write-off"
            hint="At least 5 characters. Kept with the write-off, on the statement and in the audit trail."
            withDate={{
              label: 'Reversal date',
              min: text(w.write_off_date),
              hint: 'On or after the write-off, in an open period.',
            }}
            onClose={() => setReasoned(undefined)}
            run={(v, key) =>
              run(
                `/receivables/write-offs/${id}/reverse`,
                { date: v.date, reason: v.reason },
                key,
                `${number} reversed; the invoice is open again.`,
              )
            }
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}
