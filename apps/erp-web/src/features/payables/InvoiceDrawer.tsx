import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Banknote, Eraser, FileMinus2, UserRound } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import { date, fmt, money, num, text } from '../../lib/format';
import { ActivityFeed, dateTime, QueryState } from '../inventory/shared';
import { Facts } from '../quality/shared';
import { SnapshotNote } from '../documents/SnapshotNote';
import { withSnapshotLines, withSnapshotParty } from '../documents/snapshot';
import { centsText, DEBIT_NOTE_KIND_LABELS, decimalCents, POST_ROLES, useInvoiceDetail } from './api';
import { ApplyCreditDialog } from './ApplyCreditDialog';
import { DebitNoteDialog } from './DebitNoteDialog';
import { PaymentDialog } from './PaymentDialog';
import { DueCell, EntryList, InvoiceBadge, PaymentBadge } from './shared';
import { WriteOffDialog } from './WriteOffDialog';

/**
 * One supplier invoice (`GET /payables/invoices/{id}`): amounts with tax and what is still open, the due date, its
 * lines (purchase-order lines as entered, in purchase or base units, or expense lines), tax lines, debit notes, what
 * settled it, payments still planned on it, postings and activity. Finance users pay it or post a debit note, or
 * (V48) write off its open remainder.
 */
export function InvoiceDrawer({
  id,
  onClose,
  onOpenPayment,
  onOpenSupplier,
  onOpenWriteOff,
}: {
  id: string;
  onClose: () => void;
  onOpenPayment: (id: string) => void;
  onOpenSupplier: (id: string) => void;
  onOpenWriteOff?: (id: string) => void;
}) {
  const { can } = useWorkspace();
  const detail = useInvoiceDetail(id);
  const [action, setAction] = useState<'pay' | 'note' | 'apply' | 'write-off'>();
  const [credit, setCredit] = useState<{ id: string; number: string; open: unknown }>();
  const d = detail.data;
  // V100: the supplier and tax codes as recorded.
  const inv = d && withSnapshotParty(d.invoice, d.snapshot, { name: 'supplier' });
  const finance = can(...POST_ROLES);
  const open = num(inv?.open_amount);
  const pending = (d?.pendingPayments ?? []).reduce((s, p) => s + num(p.amount), 0);
  // What a new payment may still take: open less what draft and submitted payments already plan, in whole cents.
  const payable = (d?.pendingPayments ?? []).reduce(
    (s, p) => s - decimalCents(p.amount),
    decimalCents(inv?.open_amount),
  );
  const expense = inv?.kind === 'EXPENSE';
  const pendingWriteOff = (d?.writeOffs ?? []).find((w) => w.status === 'DRAFT' || w.status === 'SUBMITTED');
  return (
    <Overlay
      title={text(inv?.number) || 'Supplier invoice'}
      subtitle="Posted to accounts payable on its invoice date; settled by payments, advances and debit notes"
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {d && inv && (
          <>
            <div className="drawer-body">
              <div className="detail-product">
                <div>
                  <h2>{text(inv.supplier)}</h2>
                  <p>
                    Supplier invoice {text(inv.supplier_reference)} ·{' '}
                    {expense ? 'expense, no purchase order' : `order ${text(inv.purchase_order)}`} · recorded
                    by {text(inv.created_by_name)} {dateTime(inv.created_at)}
                  </p>
                </div>
                <InvoiceBadge invoice={inv} />
              </div>
              <SnapshotNote snapshot={d.snapshot} party="Supplier" />
              <div className="detail-stats">
                <div>
                  <span>Total with tax</span>
                  <strong>{money(inv.total_amount)}</strong>
                </div>
                <div>
                  <span>Open</span>
                  <strong className={inv.overdue ? 'pay-overdue' : undefined}>
                    {money(inv.open_amount)}
                  </strong>
                </div>
                <div>
                  <span>Invoice date</span>
                  <strong>{date(inv.invoice_date)}</strong>
                </div>
                <div>
                  <span>Due</span>
                  <strong>
                    <DueCell invoice={inv} />
                  </strong>
                </div>
              </div>
              <Facts
                items={[
                  ['Net amount', money(inv.amount)],
                  [
                    'Input tax',
                    num(inv.tax_amount)
                      ? `${money(inv.tax_amount)}${num(inv.non_recoverable_tax) ? ` (${money(inv.non_recoverable_tax)} not recoverable, added to cost)` : ''}`
                      : 'None',
                  ],
                  ['Price variance', !expense && num(inv.price_variance) ? money(inv.price_variance) : ''],
                  [
                    'Match',
                    expense
                      ? ''
                      : inv.status === 'VARIANCE'
                        ? 'Matched with variances'
                        : 'Matched to the order',
                  ],
                  ['Planned on payments', pending ? `${money(pending)} on draft or submitted payments` : ''],
                  ['Notes', text(inv.notes)],
                ]}
              />
              <h3>Lines</h3>
              <Table
                rows={withSnapshotLines(d.lines, d.snapshot, d.invoice.id)}
                compact
                label="Invoice lines"
                pageSize={Math.max(d.lines.length, 1)}
                columns={
                  expense
                    ? [
                        {
                          label: 'Description',
                          render: (r) => (
                            <div className="cell-stack">
                              <strong>{text(r.description)}</strong>
                              <span>
                                {text(r.account)} · {text(r.account_name)}
                              </span>
                            </div>
                          ),
                        },
                        { label: 'Tax code', render: (r) => text(r.tax_code) || 'Default' },
                        {
                          label: 'Net',
                          render: (r) => <span className="acc-amount">{money(r.amount)}</span>,
                        },
                      ]
                    : [
                        {
                          label: 'Item',
                          render: (r) => (
                            <div className="cell-stack">
                              <strong>{text(r.item)}</strong>
                              <span>
                                {text(r.receipt)} · lot {text(r.lot)}
                              </span>
                            </div>
                          ),
                        },
                        {
                          label: 'Billed',
                          render: (r) => (
                            <div className="cell-stack">
                              <span>
                                {r.entered_unit
                                  ? `${fmt(r.entered_quantity, 3)} ${text(r.entered_unit)} at ${money(r.entered_unit_price)}`
                                  : `${fmt(r.quantity, 3)} ${text(r.uom)} at ${money(r.unit_price)}`}
                              </span>
                              <span>
                                {r.entered_unit ? `= ${fmt(r.quantity, 3)} ${text(r.uom)} · ` : ''}
                                {text(r.tax_code) || 'default tax'}
                              </span>
                            </div>
                          ),
                        },
                        {
                          label: 'Amount',
                          render: (r) => (
                            <div className="cell-stack pay-right">
                              <span className="acc-amount">{money(r.amount)}</span>
                              {num(r.price_variance) !== 0 && (
                                <span className="acc-amount">variance {money(r.price_variance)}</span>
                              )}
                            </div>
                          ),
                        },
                      ]
                }
              />
              {d.taxLines.length > 0 && (
                <>
                  <h3>Input tax</h3>
                  <Table
                    rows={d.taxLines.map((t, i) => ({ ...t, id: `${i}` }))}
                    compact
                    label="Tax lines"
                    pageSize={Math.max(d.taxLines.length, 1)}
                    columns={[
                      {
                        label: 'Code',
                        render: (r) => (
                          <div className="cell-stack">
                            <strong>{text(r.code)}</strong>
                            <span>
                              {text(r.component) || text(r.code_name)} · line {text(r.line_no)}
                            </span>
                          </div>
                        ),
                      },
                      { label: 'Base', render: (r) => <span className="acc-amount">{money(r.base)}</span> },
                      { label: 'Tax', render: (r) => <span className="acc-amount">{money(r.tax)}</span> },
                    ]}
                  />
                </>
              )}
              <h3>Settled by</h3>
              {d.settlements.length || d.debitNotes.length ? (
                <ul className="pay-entries">
                  {d.debitNotes.map((n) => (
                    <li key={`note-${n.id}`}>
                      <div>
                        <strong>
                          {text(n.number)} · {DEBIT_NOTE_KIND_LABELS[text(n.kind)] ?? text(n.kind)}
                        </strong>
                        <span>
                          {date(n.note_date)} · {money(n.total_amount)}
                          {num(n.open_amount) > 0 ? ` · ${money(n.open_amount)} not yet applied` : ''}
                        </span>
                      </div>
                      <code>{text(n.reason)}</code>
                      {finance && num(n.open_amount) > 0 && open > 0 && (
                        <button
                          className="button secondary small pay-inline-action"
                          onClick={() => {
                            setCredit({ id: n.id, number: text(n.number), open: n.open_amount });
                            setAction('apply');
                          }}
                        >
                          Apply to invoices
                        </button>
                      )}
                    </li>
                  ))}
                  {d.settlements.map((x) => (
                    <li key={x.id}>
                      <div>
                        <strong>
                          {x.source_type === 'DEBIT_NOTE'
                            ? `Debit note ${text(x.note_number)}`
                            : x.source_type === 'ADVANCE'
                              ? `Advance from ${text(x.payment_number)}`
                              : x.source_type === 'WRITE_OFF'
                                ? `Write-off ${text(x.write_off_number)}`
                                : `Payment ${text(x.payment_number)}`}
                          {num(x.amount) < 0 ? ' (reversed)' : ''}
                        </strong>
                        <span>
                          {date(x.allocation_date)} · {money(x.amount)}
                        </span>
                      </div>
                      {x.payment_id && (
                        <button className="text-button" onClick={() => onOpenPayment(text(x.payment_id))}>
                          Open payment
                        </button>
                      )}
                      {x.write_off_id && onOpenWriteOff && (
                        <button className="text-button" onClick={() => onOpenWriteOff(text(x.write_off_id))}>
                          Open write-off
                        </button>
                      )}
                    </li>
                  ))}
                </ul>
              ) : (
                <p className="muted inv-small">Nothing has settled this invoice yet.</p>
              )}
              {d.pendingPayments.length > 0 && (
                <>
                  <h3>Planned payments</h3>
                  <ul className="pay-entries">
                    {d.pendingPayments.map((p) => (
                      <li key={p.id}>
                        <div>
                          <strong>
                            {text(p.number)} · {money(p.amount)}
                          </strong>
                          <PaymentBadge status={p.status} />
                        </div>
                        <button className="text-button" onClick={() => onOpenPayment(p.id)}>
                          Open payment
                        </button>
                      </li>
                    ))}
                  </ul>
                </>
              )}
              {pendingWriteOff && (
                <>
                  <h3>Write-off in progress</h3>
                  <ul className="pay-entries">
                    <li>
                      <div>
                        <strong>
                          {text(pendingWriteOff.number)} · {money(pendingWriteOff.amount)}
                        </strong>
                        <PaymentBadge status={pendingWriteOff.status} />
                      </div>
                      <code>{text(pendingWriteOff.reason)}</code>
                      {onOpenWriteOff && (
                        <button
                          className="text-button"
                          onClick={() => onOpenWriteOff(text(pendingWriteOff.id))}
                        >
                          Open write-off
                        </button>
                      )}
                    </li>
                  </ul>
                </>
              )}
              <h3>Postings</h3>
              <EntryList entries={d.entries} />
              <h3>Activity</h3>
              <ActivityFeed events={d.activity} />
            </div>
            <div className="dialog-footer detail-footer">
              <button className="button secondary" onClick={() => onOpenSupplier(text(inv.supplier_id))}>
                <UserRound size={15} />
                Supplier statement
              </button>
              <span className="grow" />
              {finance && open > 0 && (
                <>
                  <button className="button secondary" onClick={() => setAction('note')}>
                    <FileMinus2 size={15} />
                    Debit note
                  </button>
                  <button
                    className="button secondary"
                    disabled={payable <= 0n || !!pendingWriteOff}
                    title={
                      pendingWriteOff
                        ? `Write-off ${text(pendingWriteOff.number)} is already in progress`
                        : payable <= 0n
                          ? 'Already planned in full on other payments'
                          : undefined
                    }
                    onClick={() => setAction('write-off')}
                  >
                    <Eraser size={15} />
                    Write off
                  </button>
                  <button
                    className="button primary"
                    disabled={payable <= 0n}
                    title={payable <= 0n ? 'Already planned in full on other payments' : undefined}
                    onClick={() => setAction('pay')}
                  >
                    <Banknote size={15} />
                    Pay
                  </button>
                </>
              )}
            </div>
          </>
        )}
      </QueryState>
      <AnimatePresence>
        {action === 'note' && inv && (
          <DebitNoteDialog key="note" invoice={inv} onClose={() => setAction(undefined)} />
        )}
        {action === 'pay' && inv && (
          <PaymentDialog
            key="pay"
            start={{
              supplierId: text(inv.supplier_id),
              amount: centsText(payable),
              allocations: { [inv.id]: centsText(payable) },
            }}
            onClose={() => setAction(undefined)}
            onSaved={onOpenPayment}
          />
        )}
        {action === 'write-off' && inv && (
          <WriteOffDialog
            key="write-off"
            target={{
              kind: 'INVOICE',
              id: inv.id,
              number: text(inv.number),
              supplier: text(inv.supplier),
              open: centsText(payable),
              date: inv.invoice_date,
            }}
            onClose={() => setAction(undefined)}
            onSaved={onOpenWriteOff}
          />
        )}
        {action === 'apply' && inv && credit && (
          <ApplyCreditDialog
            key="apply"
            credit={{
              kind: 'note',
              id: credit.id,
              number: credit.number,
              supplierId: text(inv.supplier_id),
              supplier: text(inv.supplier),
              open: credit.open,
            }}
            onClose={() => setAction(undefined)}
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}
