import { useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { Check, Eraser, HandCoins, LoaderCircle, Pencil, Send, Undo2, Wallet, X } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import { date, money, num, text } from '../../lib/format';
import { ActivityFeed, dateTime, Lifecycle, QueryState } from '../inventory/shared';
import { ActionError, Facts } from '../quality/shared';
import { WithholdingAmounts } from '../tax/WithholdingCertificate';
import type { PaymentWithholding } from '../tax/WithholdingCertificate';
import { METHOD_LABELS, PAYABLES, POST_ROLES, usePayablesCommand } from './api';
import type { PaymentDetail } from './api';
import { ApplyCreditDialog } from './ApplyCreditDialog';
import { PaymentDialog } from './PaymentDialog';
import { RefundDialog } from './RefundDialog';
import { EntryList, PaymentBadge, ReasonDialog } from './shared';
import { WriteOffDialog } from './WriteOffDialog';

type Reasoned = 'return' | 'cancel' | 'reverse';

/**
 * One supplier payment (`GET /payables/payments/{id}`): lifecycle, facts, planned allocation or what it settled, the
 * journal entries and activity; edit, submit, approve, return, cancel, reverse and apply the advance as the role and
 * the payment policy allow (the server decides `mayApprove`: an approver role who neither created, edited nor
 * submitted it). V48: a refund received or a write-off of the open advance, and the refunds and write-offs made of it.
 */
export function PaymentDrawer({
  id,
  onClose,
  onOpenInvoice,
  onOpenRefund,
  onOpenWriteOff,
}: {
  id: string;
  onClose: () => void;
  onOpenInvoice: (id: string) => void;
  onOpenRefund?: (id: string) => void;
  onOpenWriteOff?: (id: string) => void;
}) {
  const { can, notify } = useWorkspace();
  const detail = useQuery({
    queryKey: [PAYABLES, 'payment', id],
    queryFn: () => request<PaymentDetail>(`/payables/payments/${id}`),
  });
  const withheld = useQuery({
    queryKey: [PAYABLES, 'payment-withholding', id],
    queryFn: () => request<PaymentWithholding>(`/tax/withholding/payments/${encodeURIComponent(id)}`),
    enabled: !!detail.data,
  });
  const { run, busy } = usePayablesCommand();
  const submitKey = useRef(crypto.randomUUID());
  const approveKey = useRef(crypto.randomUUID());
  const [editing, setEditing] = useState(false);
  const [applying, setApplying] = useState(false);
  const [settling, setSettling] = useState<'refund' | 'write-off'>();
  const [reasoned, setReasoned] = useState<Reasoned>();
  const [error, setError] = useState('');
  const d = detail.data;
  const p = d?.payment;
  const status = text(p?.status);
  const finance = can(...POST_ROLES);
  const step = { DRAFT: 0, SUBMITTED: 1, POSTED: 2, REVERSED: 3 }[status] ?? 0;

  async function act(kind: 'submit' | 'approve') {
    setError('');
    try {
      const ref = kind === 'submit' ? submitKey : approveKey;
      const result = await run<{ status: string }>(`/payables/payments/${id}/${kind}`, {}, ref.current);
      ref.current = crypto.randomUUID();
      notify(
        kind === 'approve'
          ? `${text(p?.number)} approved and posted successfully.`
          : result.status === 'POSTED'
            ? `${text(p?.number)} posted successfully (no second approval needed by policy).`
            : `${text(p?.number)} submitted successfully; a second authorized person must approve it.`,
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
    apply: finance && status === 'POSTED' && num(p?.advance_open) > 0,
    refund: finance && status === 'POSTED' && num(p?.advance_open) > 0,
    writeOff:
      finance &&
      status === 'POSTED' &&
      num(p?.advance_open) > 0 &&
      !(d?.writeOffs ?? []).some((w) => w.status === 'DRAFT' || w.status === 'SUBMITTED'),
  };
  const settled = status === 'POSTED' || status === 'REVERSED';

  return (
    <Overlay
      title={text(p?.number) || 'Supplier payment'}
      subtitle="A payment posts on its payment date once approved; what it does not allocate is a supplier advance"
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {d && p && (
          <>
            <div className="drawer-body">
              <div className="detail-product">
                <div>
                  <h2>{text(p.supplier)}</h2>
                  <p>
                    Created by {text(p.created_by_name)} · {dateTime(p.created_at)}
                    {p.run_number ? ` · payment run ${text(p.run_number)}` : ''}
                  </p>
                </div>
                <PaymentBadge status={p.status} />
              </div>
              {status === 'CANCELLED' ? (
                <div className="inv-warning">
                  <div>
                    <strong>Cancelled</strong>
                    <p>{text(p.cancel_reason)}</p>
                  </div>
                </div>
              ) : (
                <Lifecycle steps={['Draft', 'Awaiting approval', 'Posted', 'Reversed']} index={step} />
              )}
              <div className="detail-stats">
                <div>
                  <span>Amount</span>
                  <strong>{money(p.amount)}</strong>
                </div>
                <div>
                  <span>Payment date</span>
                  <strong>{date(p.payment_date)}</strong>
                </div>
                <div>
                  <span>{settled ? 'Settled invoices' : 'Planned allocation'}</span>
                  <strong>{money(settled ? p.applied_amount : p.planned_amount)}</strong>
                </div>
                <div>
                  <span>Advance open</span>
                  <strong>{money(p.advance_open)}</strong>
                </div>
              </div>
              {withheld.isError && <ActionError message={withheld.error.message} />}
              {withheld.data &&
                (withheld.data.applies ||
                  withheld.data.status === 'CODE_INACTIVE' ||
                  withheld.data.status === 'NO_RATE') && (
                  <div className="pay-summary">
                    <WithholdingAmounts value={withheld.data} />
                    {finance && withheld.data.certificate && (
                      <Link
                        className="text-button"
                        to={`/accounting?tab=taxes&taxSection=withholding&whtCertificate=${encodeURIComponent(withheld.data.certificate.id)}`}
                      >
                        {withheld.data.certificate.number}
                      </Link>
                    )}
                  </div>
                )}
              <Facts
                items={[
                  ['Method', METHOD_LABELS[text(p.method)] ?? text(p.method)],
                  ['Paid from', text(p.settlement_account)],
                  ['Reference', text(p.reference)],
                  ['Notes', text(p.notes)],
                  [
                    'Submitted',
                    p.submitted_at ? `${dateTime(p.submitted_at)} by ${text(p.submitted_by_name)}` : '',
                  ],
                  [
                    'Approved',
                    p.posted_at
                      ? p.approved_by
                        ? `${dateTime(p.approved_at)} by ${text(p.approved_by_name)}`
                        : 'By policy, no second approval needed'
                      : '',
                  ],
                  ['Held as an advance', settled && num(p.advance_amount) ? money(p.advance_amount) : ''],
                  [
                    'Reversed',
                    p.reversed_at
                      ? `${date(p.reversal_date)} by ${text(p.reversed_by_name)}: ${text(p.reversal_reason)}`
                      : '',
                  ],
                  [
                    'Returned to draft',
                    status === 'DRAFT' && p.returned_at
                      ? `${dateTime(p.returned_at)}: ${text(p.return_reason)}`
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
              <h3>{settled ? 'Invoices settled' : 'Allocation'}</h3>
              {(settled ? d.allocations : d.lines).length ? (
                <Table
                  rows={settled ? d.allocations : d.lines}
                  compact
                  label={settled ? 'Invoices settled' : 'Planned allocation'}
                  pageSize={Math.max((settled ? d.allocations : d.lines).length, 1)}
                  onRow={(r) => onOpenInvoice(text(r.invoice_id))}
                  columns={[
                    {
                      label: 'Invoice',
                      render: (r) => (
                        <div className="cell-stack">
                          <strong>{text(r.number)}</strong>
                          <span>{text(r.supplier_reference)}</span>
                        </div>
                      ),
                    },
                    settled
                      ? {
                          label: 'Kind',
                          render: (r) =>
                            num(r.amount) < 0
                              ? 'Reversed'
                              : r.source_type === 'ADVANCE'
                                ? `Advance applied ${date(r.allocation_date)}`
                                : `Payment ${date(r.allocation_date)}`,
                        }
                      : {
                          label: 'Due',
                          render: (r) => `${date(r.due_date)} · ${money(r.open_amount)} open`,
                        },
                    {
                      label: 'Amount',
                      render: (r) => <span className="acc-amount">{money(r.amount)}</span>,
                    },
                  ]}
                />
              ) : (
                <p className="muted inv-small">
                  No invoice allocation: the whole amount {settled ? 'was' : 'will be'} held as an advance.
                </p>
              )}
              {(d.refunds.length > 0 || d.writeOffs.length > 0) && (
                <>
                  <h3>Refunds and write-offs of the advance</h3>
                  <ul className="pay-entries">
                    {d.refunds.map((r) => (
                      <li key={`refund-${r.id}`}>
                        <div>
                          <strong>
                            Refund {text(r.number)}
                            {r.status === 'REVERSED' ? ' (reversed)' : ''}
                          </strong>
                          <span>
                            {date(r.refund_date)} · {money(r.amount)}
                          </span>
                        </div>
                        {onOpenRefund && (
                          <button className="text-button" onClick={() => onOpenRefund(text(r.id))}>
                            Open refund
                          </button>
                        )}
                      </li>
                    ))}
                    {d.writeOffs.map((w) => (
                      <li key={`write-off-${w.id}`}>
                        <div>
                          <strong>Write-off {text(w.number)}</strong>
                          <span>
                            {date(w.write_off_date)} · {money(w.amount)} · <PaymentBadge status={w.status} />
                          </span>
                        </div>
                        {onOpenWriteOff && (
                          <button className="text-button" onClick={() => onOpenWriteOff(text(w.id))}>
                            Open write-off
                          </button>
                        )}
                      </li>
                    ))}
                  </ul>
                </>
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
                    Cancel payment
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
                {can_.apply && (
                  <button className="button secondary" disabled={busy} onClick={() => setApplying(true)}>
                    <HandCoins size={15} />
                    Apply advance
                  </button>
                )}
                {can_.refund && (
                  <button className="button secondary" disabled={busy} onClick={() => setSettling('refund')}>
                    <Wallet size={15} />
                    Refund received
                  </button>
                )}
                {can_.writeOff && (
                  <button
                    className="button secondary"
                    disabled={busy}
                    onClick={() => setSettling('write-off')}
                  >
                    <Eraser size={15} />
                    Write off advance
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
        {editing && d && (
          <PaymentDialog key="edit" payment={d} onClose={() => setEditing(false)} onSaved={() => {}} />
        )}
        {applying && p && (
          <ApplyCreditDialog
            key="apply"
            credit={{
              kind: 'advance',
              id,
              number: text(p.number),
              supplierId: text(p.supplier_id),
              supplier: text(p.supplier),
              open: p.advance_open,
            }}
            onClose={() => setApplying(false)}
          />
        )}
        {settling === 'refund' && p && (
          <RefundDialog
            key="refund"
            source={{
              kind: 'advance',
              id,
              number: text(p.number),
              supplier: text(p.supplier),
              open: p.advance_open,
              date: p.payment_date,
            }}
            onClose={() => setSettling(undefined)}
            onSaved={onOpenRefund}
          />
        )}
        {settling === 'write-off' && p && (
          <WriteOffDialog
            key="write-off"
            target={{
              kind: 'ADVANCE',
              id,
              number: text(p.number),
              supplier: text(p.supplier),
              open: p.advance_open,
              date: p.payment_date,
            }}
            onClose={() => setSettling(undefined)}
            onSaved={onOpenWriteOff}
          />
        )}
        {reasoned === 'cancel' && p && (
          <ReasonDialog
            key="cancel"
            title={`Cancel ${text(p.number)}`}
            subtitle="Nothing was posted, so nothing is reversed. A cancelled payment stays on record."
            submit="Cancel payment"
            hint="At least 5 characters. Kept with the payment and in the audit trail."
            onClose={() => setReasoned(undefined)}
            run={(reason, key) =>
              run(`/payables/payments/${id}/cancel`, { reason }, key, `${text(p.number)} cancelled.`)
            }
          />
        )}
        {reasoned === 'return' && p && (
          <ReasonDialog
            key="return"
            title={`Return ${text(p.number)} to draft`}
            subtitle="The payment becomes editable again and must be submitted once more."
            submit="Return to draft"
            hint="At least 5 characters. Kept with the payment and in the audit trail."
            onClose={() => setReasoned(undefined)}
            run={(reason, key) =>
              run(`/payables/payments/${id}/return`, { reason }, key, `${text(p.number)} returned to draft.`)
            }
          />
        )}
        {reasoned === 'reverse' && p && (
          <ReasonDialog
            key="reverse"
            title={`Reverse ${text(p.number)}`}
            subtitle={`For a returned or void cheque: ${money(p.amount)} goes back to ${text(p.settlement_account)} today and every invoice it settled opens again.`}
            submit="Reverse payment"
            hint="At least 5 characters, e.g. “Cheque returned unpaid by the bank”."
            onClose={() => setReasoned(undefined)}
            run={(reason, key) =>
              run(
                `/payables/payments/${id}/reverse`,
                { reason },
                key,
                `${text(p.number)} reversed; its invoices are open again.`,
              )
            }
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}
