import { useRef, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Banknote, Check, Eraser, FileMinus, LoaderCircle, Pencil, Printer, X } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text } from '../../lib/format';
import { ActivityFeed, dateTime, Lifecycle, QueryState } from '../inventory/shared';
import { ActionError, Facts } from '../quality/shared';
import { SnapshotNote } from '../documents/SnapshotNote';
import { withSnapshotLines, withSnapshotParty } from '../documents/snapshot';
import {
  ALLOCATION_KINDS,
  METHODS,
  POSTERS,
  READERS,
  overdueText,
  useInvoice,
  useReceivablesCommand,
} from './api';
import type { InvoicePreview } from './api';
import { CreditNoteDialog } from './CreditNoteDialog';
import { InvoiceEditor } from './InvoiceEditor';
import { canPrintInvoice, invoiceHtml, lineQuantity } from './invoiceDocument';
import { ReasonDialog } from './ReasonDialog';
import { ReceiptDialog } from './ReceiptDialog';
import { decimal, serverCents } from './money';
import { useInvoiceWriteOffs } from './settlement';
import { printHtml } from './statement';
import { Amount, CreditKindBadge, InvoiceBadge, JournalLines, Stats, TaxTable } from './shared';
import { WriteOffDialog } from './WriteOffDialog';
import { WriteOffBadge } from './WriteOffsTab';
import { PaymentLinkButton } from '../payments/shared';

const CUSTOMER_KEYS = {
  name: 'customer',
  address: 'billing_address',
  taxId: 'customer_tax_id',
  email: 'customer_email',
};

const STEP: Record<string, number> = { DRAFT: 0, POSTED: 1, PARTLY_PAID: 2, PAID: 3, CREDITED: 3 };

/**
 * One customer invoice (`GET /receivables/invoices/{id}`): lifecycle, figures, lines with their tax, the tax breakdown
 * (recorded once posted, a live preview while a draft), credit notes, payments, returns that can still be credited,
 * the posted entry and activity. Drafts: edit, cancel (sales and finance) and post (finance); posted invoices: credit
 * note and receipt (finance).
 */
export function InvoiceDrawer({
  id,
  onClose,
  onOpenCredit,
  onOpenReceipt,
  onOpenWriteOff,
}: {
  id: string;
  onClose: () => void;
  onOpenCredit: (id: string) => void;
  onOpenReceipt: (id: string) => void;
  /** V46: opens a write-off of the invoice (finance). */
  onOpenWriteOff?: (id: string) => void;
}) {
  const { can, data: workspace, notify, user } = useWorkspace();
  const detail = useInvoice(id);
  const { run, busy } = useReceivablesCommand();
  const postKey = useRef(crypto.randomUUID());
  const [editing, setEditing] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [crediting, setCrediting] = useState(false);
  const [receiving, setReceiving] = useState(false);
  const [writingOff, setWritingOff] = useState(false);
  const [error, setError] = useState('');
  const d = detail.data;
  // V100: a posted invoice shows its customer as posted; a draft (no snapshot) the live customer.
  const inv = d && withSnapshotParty(d.invoice, d.snapshot, CUSTOMER_KEYS);
  const status = text(inv?.status);
  const draft = status === 'DRAFT';
  const printable = canPrintInvoice(status) && can(...READERS);
  const open = ['POSTED', 'PARTLY_PAID'].includes(status) && num(inv?.open_amount) > 0;
  const preview = d?.preview && !('error' in d.preview) ? (d.preview as InvoicePreview) : undefined;
  const previewError = d?.preview && 'error' in d.preview ? text(d.preview.error) : '';
  // A draft shows the live figures (tax on today's rates); a posted invoice its recorded ones.
  const figures: Row | undefined =
    draft && preview && inv
      ? {
          ...inv,
          net_amount: preview.net_amount,
          tax_amount: preview.tax_amount,
          gross_amount: preview.gross_amount,
          delivered_net: preview.delivered_net,
          revenue_adjustment: preview.revenue_adjustment,
          charges_net: preview.charges_net,
          prices_include_tax: preview.prices_include_tax,
        }
      : inv;
  const poster = can(...POSTERS);
  // V46 write-offs of the invoice (finance only): what other write-offs wait on it limits a new one.
  const writeOffs = useInvoiceWriteOffs(id, poster && !!inv && status !== 'DRAFT' && status !== 'CANCELLED');
  const writeOffRows = writeOffs.data?.items.filter((w) => w.status !== 'CANCELLED') ?? [];
  const writeOffAvailable = decimal(
    serverCents(inv?.open_amount) -
      writeOffRows
        .filter((w) => w.status === 'DRAFT' || w.status === 'SUBMITTED')
        .reduce((sum, w) => sum + serverCents(w.amount), 0n),
  );

  async function post() {
    setError('');
    try {
      await run(
        `/receivables/invoices/${id}/post`,
        {},
        postKey.current,
        `${text(inv?.number)} posted successfully.`,
      );
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <Overlay
      title={text(inv?.number) || 'Customer invoice'}
      subtitle="Dispatch already recognized the delivered net; posting adds the tax, charges and price differences"
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
        {d && inv && figures && (
          <>
            <div className="drawer-body">
              <div className="detail-product">
                <div>
                  <h2>{text(inv.customer)}</h2>
                  <p>
                    Created by {text(inv.created_by_name)} · {dateTime(inv.created_at)}
                  </p>
                </div>
                <InvoiceBadge status={status} />
              </div>
              <SnapshotNote snapshot={d.snapshot} party="Customer" />
              {status === 'CANCELLED' ? (
                <div className="inv-warning">
                  <div>
                    <strong>Cancelled by {text(inv.cancelled_by_name)}</strong>
                    <p>{text(inv.cancel_reason)}</p>
                  </div>
                </div>
              ) : (
                <Lifecycle
                  steps={['Draft', 'Posted', 'Partly paid', status === 'CREDITED' ? 'Credited' : 'Paid']}
                  index={STEP[status] ?? 0}
                />
              )}
              <Stats
                items={[
                  ['Invoice date', date(inv.invoice_date)],
                  [
                    'Due',
                    num(inv.days_overdue) > 0 ? overdueText(inv.days_overdue) : date(inv.due_date),
                    num(inv.days_overdue) > 0 ? 'rcv-overdue' : undefined,
                  ],
                  ['Total', money(figures.gross_amount)],
                  ['Open', draft || status === 'CANCELLED' ? '—' : money(inv.open_amount)],
                ]}
              />
              <Facts
                items={[
                  ['Customer reference', text(inv.customer_reference)],
                  ['Customer tax ID', text(inv.customer_tax_id)],
                  ['Billing address', text(inv.billing_address)],
                  ['Terms', `Net ${text(inv.payment_days)} days · due ${date(inv.due_date)}`],
                  ['Net', money(figures.net_amount)],
                  [
                    'Tax',
                    `${money(figures.tax_amount)}${figures.prices_include_tax ? ' (prices include tax)' : ''}`,
                  ],
                  ['Recognized on dispatch', num(figures.delivered_net) ? money(figures.delivered_net) : ''],
                  [
                    'Price difference',
                    num(figures.revenue_adjustment)
                      ? `${money(figures.revenue_adjustment)} to sales revenue`
                      : '',
                  ],
                  ['Charges', num(figures.charges_net) ? money(figures.charges_net) : ''],
                  ['Credited', num(inv.credited_amount) ? money(inv.credited_amount) : ''],
                  ['Paid', num(inv.paid_amount) ? money(inv.paid_amount) : ''],
                  ['Written off', num(inv.written_off_amount) ? money(inv.written_off_amount) : ''],
                  [
                    'Posted',
                    inv.posted_at ? `${dateTime(inv.posted_at)} by ${text(inv.posted_by_name)}` : '',
                  ],
                  ['Last edited by', draft ? text(inv.updated_by_name) : ''],
                  ['Notes', text(inv.notes)],
                ]}
              />
              {draft && previewError && (
                <div className="inv-warning">
                  <div>
                    <strong>This draft cannot be posted as it stands</strong>
                    <p>{previewError}</p>
                  </div>
                </div>
              )}
              {draft && preview && preview.warnings.length > 0 && (
                <div className="inv-warning">
                  <div>
                    <strong>Tax notes</strong>
                    {preview.warnings.map((w) => (
                      <p key={w}>{w}</p>
                    ))}
                  </div>
                </div>
              )}
              <h3>Lines</h3>
              <InvoiceLines
                lines={
                  draft && preview
                    ? mergePreview(d.lines, preview)
                    : withSnapshotLines(d.lines, d.snapshot, d.invoice.id)
                }
              />
              <h3>{draft ? 'Tax (calculated now)' : 'Tax recorded'}</h3>
              <TaxTable rows={draft ? (preview?.taxes ?? []) : d.taxes} label="Tax by code" />
              {d.creditNotes.length > 0 && (
                <>
                  <h3>Credit notes</h3>
                  <Table
                    rows={d.creditNotes}
                    compact
                    label="Credit notes"
                    pageSize={d.creditNotes.length}
                    onRow={(r) => onOpenCredit(r.id)}
                    columns={[
                      {
                        label: 'Credit note',
                        render: (r) => (
                          <div className="cell-stack">
                            <strong>{text(r.number)}</strong>
                            <span>
                              {date(r.credit_date)} · {text(r.reason)}
                            </span>
                          </div>
                        ),
                      },
                      { label: 'Kind', render: (r) => <CreditKindBadge kind={r.kind} /> },
                      { label: 'Total', render: (r) => <Amount value={r.gross_amount} dash={false} /> },
                    ]}
                  />
                </>
              )}
              {d.allocations.length > 0 && (
                <>
                  <h3>Payments</h3>
                  <Table
                    rows={d.allocations}
                    compact
                    label="Payments"
                    pageSize={d.allocations.length}
                    onRow={(r) => onOpenReceipt(text(r.receipt_id))}
                    columns={[
                      {
                        label: 'Receipt',
                        render: (r) => (
                          <div className="cell-stack">
                            <strong>{text(r.receipt_number)}</strong>
                            <span>
                              {date(r.allocated_on)} · {METHODS[text(r.method)] ?? text(r.method)}
                            </span>
                          </div>
                        ),
                      },
                      { label: 'How', render: (r) => ALLOCATION_KINDS[text(r.kind)] ?? text(r.kind) },
                      { label: 'Amount', render: (r) => <Amount value={r.amount} dash={false} /> },
                    ]}
                  />
                </>
              )}
              {writeOffRows.length > 0 && (
                <>
                  <h3>Write-offs</h3>
                  <Table
                    rows={writeOffRows}
                    compact
                    label="Write-offs"
                    pageSize={writeOffRows.length}
                    onRow={(w) => onOpenWriteOff?.(w.id)}
                    columns={[
                      {
                        label: 'Write-off',
                        render: (w) => (
                          <div className="cell-stack">
                            <strong>{text(w.number)}</strong>
                            <span>
                              {date(w.write_off_date)} · {text(w.reason)}
                            </span>
                          </div>
                        ),
                      },
                      { label: 'Status', render: (w) => <WriteOffBadge status={w.status} /> },
                      { label: 'Amount', render: (w) => <Amount value={w.amount} dash={false} /> },
                    ]}
                  />
                </>
              )}
              {d.returns.length > 0 && (
                <>
                  <h3>Returns awaiting a credit note</h3>
                  <p className="muted inv-small">
                    The return already reversed the net on dispatch terms; a return credit note credits its
                    tax and any price difference.
                  </p>
                  <Table
                    rows={d.returns}
                    compact
                    label="Returns awaiting a credit note"
                    pageSize={d.returns.length}
                    columns={[
                      {
                        label: 'Return',
                        render: (r) => (
                          <div className="cell-stack">
                            <strong>{text(r.number)}</strong>
                            <span>
                              Line {text(r.line_no)} · {text(r.description)}
                            </span>
                          </div>
                        ),
                      },
                      { label: 'Quantity', render: (r) => `${fmt(r.quantity, 3)} ${text(r.uom)}` },
                      { label: 'Net reversed', render: (r) => <Amount value={r.credit_amount} /> },
                    ]}
                  />
                </>
              )}
              {!draft && status !== 'CANCELLED' && (
                <>
                  <h3>Posted entry</h3>
                  <JournalLines rows={d.journal} label="Invoice entry" />
                </>
              )}
              <h3>Activity</h3>
              <ActivityFeed events={d.activity} />
              <ActionError message={error} />
            </div>
            {(printable || (draft && can(...READERS)) || (open && poster)) && (
              <div className="dialog-footer detail-footer rcv-invoice-actions">
                {printable && (
                  <button
                    className="button secondary"
                    onClick={() =>
                      printHtml(
                        invoiceHtml(d, {
                          name: text(workspace?.company.name || user.tenant.name),
                          currency: text(workspace?.company.currency || user.tenant.currency) || 'LKR',
                        }),
                      )
                    }
                  >
                    <Printer size={15} />
                    Print / Save PDF
                  </button>
                )}
                {draft && (
                  <button className="button secondary" disabled={busy} onClick={() => setCancelling(true)}>
                    <X size={15} />
                    Cancel draft
                  </button>
                )}
                <span className="grow" />
                {draft && (
                  <button className="button secondary" disabled={busy} onClick={() => setEditing(true)}>
                    <Pencil size={15} />
                    Edit
                  </button>
                )}
                {draft && poster && (
                  <button className="button primary" disabled={busy || !!previewError} onClick={post}>
                    {busy ? <LoaderCircle className="spin" size={15} /> : <Check size={15} />}
                    Post invoice
                  </button>
                )}
                {open && poster && serverCents(writeOffAvailable) > 0n && (
                  <button className="button secondary" disabled={busy} onClick={() => setWritingOff(true)}>
                    <Eraser size={15} />
                    Write off
                  </button>
                )}
                {/* V127: a PayHere link the customer pays the open amount with. */}
                {open && d && <PaymentLinkButton kind="invoice" id={text(d.invoice.id)} disabled={busy} />}
                {open && poster && (
                  <button className="button secondary" disabled={busy} onClick={() => setCrediting(true)}>
                    <FileMinus size={15} />
                    Credit note
                  </button>
                )}
                {open && poster && (
                  <button className="button primary" disabled={busy} onClick={() => setReceiving(true)}>
                    <Banknote size={15} />
                    Record receipt
                  </button>
                )}
              </div>
            )}
          </>
        )}
      </QueryState>
      <AnimatePresence>
        {editing && d && (
          <InvoiceEditor key="edit" invoice={d} onClose={() => setEditing(false)} onSaved={() => {}} />
        )}
        {cancelling && inv && (
          <ReasonDialog
            key="cancel"
            title={`Cancel ${text(inv.number)}`}
            subtitle="Nothing was posted. The deliveries become available for another invoice; the draft stays on record."
            submit="Cancel draft"
            hint="At least 5 characters. Kept with the invoice and in the audit trail."
            onClose={() => setCancelling(false)}
            run={(v, key) =>
              run(
                `/receivables/invoices/${id}/cancel`,
                { reason: v.reason },
                key,
                `${text(inv.number)} cancelled.`,
              )
            }
          />
        )}
        {crediting && d && (
          <CreditNoteDialog
            key="credit"
            invoice={d}
            onClose={() => setCrediting(false)}
            onSaved={onOpenCredit}
          />
        )}
        {writingOff && inv && (
          <WriteOffDialog
            key="write-off"
            invoice={inv}
            available={writeOffAvailable}
            onClose={() => setWritingOff(false)}
          />
        )}
        {receiving && inv && (
          <ReceiptDialog
            key="receipt"
            customerId={text(inv.customer_id)}
            invoiceId={id}
            onClose={() => setReceiving(false)}
            onSaved={(receipt) => notify(`${text(receipt.number)} recorded successfully.`)}
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}

/** A draft's stored lines with the figures of the live preview (same line numbers). */
function mergePreview(lines: Row[], preview: InvoicePreview): Row[] {
  const byNo = new Map(preview.lines.map((l) => [text(l.line_no), l]));
  return lines.map((l) => {
    const p = byNo.get(text(l.line_no));
    return p
      ? {
          ...l,
          quantity: p.quantity,
          net_amount: p.net_amount,
          tax_amount: p.tax_amount,
          gross_amount: p.gross_amount,
          tax_code: p.tax_code ?? l.tax_code,
          delivered_net: p.delivered_net,
        }
      : l;
  });
}

/** Invoice lines: what, quantity, price, net, tax (with its code) and total. */
export function InvoiceLines({ lines }: { lines: Row[] }) {
  return (
    <Table
      rows={lines.map((l) => ({ ...l, id: text(l.id) || `line-${text(l.line_no)}` }))}
      compact
      label="Invoice lines"
      pageSize={Math.max(lines.length, 1)}
      columns={[
        {
          label: 'Line',
          render: (l) => (
            <div className="cell-stack">
              <strong>{text(l.description)}</strong>
              <span>
                {l.kind === 'DELIVERY'
                  ? `${text(l.delivery_reference)} · ${text(l.sales_order_number)} line ${text(l.order_line_no)} · delivered ${date(l.delivered_on)}`
                  : `Charge · ${text(l.income_account_name) || text(l.income_account)}`}
              </span>
            </div>
          ),
        },
        { label: 'Quantity', render: (l) => lineQuantity(l) },
        {
          label: 'Price',
          render: (l) => (
            <div className="cell-stack rcv-right">
              <span className="acc-amount">{money(l.unit_price)}</span>
              {num(l.discount_pct) > 0 && <span>less {fmt(l.discount_pct, 2)} %</span>}
            </div>
          ),
        },
        { label: 'Net', render: (l) => <Amount value={l.net_amount} dash={false} /> },
        {
          label: 'Tax',
          render: (l) => (
            <div className="cell-stack rcv-right">
              <Amount value={l.tax_amount} />
              <span>{`${text(l.tax_code) || 'untaxed'}${l.tax_code && l.tax_rate != null ? ` · ${fmt(l.tax_rate, 4)} %` : ''}`}</span>
            </div>
          ),
        },
        { label: 'Total', render: (l) => <Amount value={l.gross_amount} dash={false} strong /> },
      ]}
    />
  );
}
