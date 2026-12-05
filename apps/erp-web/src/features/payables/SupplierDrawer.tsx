import { useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { ArrowDownToLine, Banknote, LoaderCircle } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text, today } from '../../lib/format';
import { download } from '../admin/api';
import { QueryState } from '../inventory/shared';
import { ActionError } from '../quality/shared';
import { monthStart, PAYABLES, POST_ROLES, STATEMENT_KIND_LABELS } from './api';
import type { OpenItems, Statement } from './api';
import { ApplyCreditDialog } from './ApplyCreditDialog';
import type { Credit } from './ApplyCreditDialog';
import { PaymentDialog } from './PaymentDialog';
import { RefundDialog } from './RefundDialog';
import type { RefundSource } from './RefundDialog';
import { WriteOffDialog } from './WriteOffDialog';
import type { WriteOffTarget } from './WriteOffDialog';

const amount = (x: unknown) => <span className="acc-amount">{num(x) ? money(x) : '—'}</span>;

/**
 * One supplier's payables: open items as of a date (invoices, debit notes and advances still to apply, receipts not
 * yet invoiced; `GET /payables/suppliers/{id}/open-items`) and the statement for a period (opening balance, every
 * movement with a running balance, closing balance; CSV; `…/statement`). Finance users pay the supplier or apply an
 * open credit from here, and (V48) record a refund received of an advance or of a debit note while the supplier owes
 * us, or write off an unused advance.
 */
export function SupplierDrawer({
  id,
  onClose,
  onOpenInvoice,
  onOpenPayment,
  onOpenRefund,
  onOpenWriteOff,
}: {
  id: string;
  onClose: () => void;
  onOpenInvoice: (id: string) => void;
  onOpenPayment: (id: string) => void;
  onOpenRefund?: (id: string) => void;
  onOpenWriteOff?: (id: string) => void;
}) {
  const { can } = useWorkspace();
  const finance = can(...POST_ROLES);
  const [view, setView] = useState<'open' | 'statement'>('open');
  const [asOf, setAsOf] = useState(today());
  const [from, setFrom] = useState(monthStart(today()));
  const [to, setTo] = useState(today());
  const [paying, setPaying] = useState(false);
  const [credit, setCredit] = useState<Credit>();
  const [refund, setRefund] = useState<RefundSource>();
  const [writeOff, setWriteOff] = useState<WriteOffTarget>();
  const items = useQuery({
    queryKey: [PAYABLES, 'open-items', id, asOf],
    queryFn: () => request<OpenItems>(`/payables/suppliers/${id}/open-items?asOf=${asOf || today()}`),
    placeholderData: keepPreviousData,
  });
  const supplier = items.data?.supplier;
  const name = text(supplier?.name) || 'Supplier';
  return (
    <Overlay
      title={name}
      subtitle="What is open with this supplier, and every movement of their account for a period"
      onClose={onClose}
      drawer
      wide
    >
      <div className="drawer-body">
        <div className="inv-toolbar pay-drawer-toolbar">
          <div className="inv-filters">
            <div className="inv-segmented" role="group" aria-label="Supplier view">
              {(
                [
                  ['open', 'Open items'],
                  ['statement', 'Statement'],
                ] as const
              ).map(([value, label]) => (
                <button
                  key={value}
                  type="button"
                  className={view === value ? 'active' : ''}
                  aria-pressed={view === value}
                  onClick={() => setView(value)}
                >
                  {label}
                </button>
              ))}
            </div>
            {view === 'open' ? (
              <label className="inv-date">
                As of
                <input type="date" value={asOf} max={today()} onChange={(e) => setAsOf(e.target.value)} />
              </label>
            ) : (
              <>
                <label className="inv-date">
                  From
                  <input
                    type="date"
                    value={from}
                    max={to || undefined}
                    onChange={(e) => setFrom(e.target.value)}
                  />
                </label>
                <label className="inv-date">
                  To
                  <input
                    type="date"
                    value={to}
                    min={from || undefined}
                    onChange={(e) => setTo(e.target.value)}
                  />
                </label>
              </>
            )}
          </div>
        </div>
        {view === 'open' ? (
          <QueryState pending={items.isPending} error={items.error} retry={() => items.refetch()}>
            {items.data && (
              <OpenItemsView
                data={items.data}
                finance={finance}
                onOpenInvoice={onOpenInvoice}
                onOpenPayment={onOpenPayment}
                onApply={setCredit}
                onRefund={setRefund}
                onWriteOff={setWriteOff}
              />
            )}
          </QueryState>
        ) : (
          <StatementView id={id} from={from} to={to} onOpenInvoice={onOpenInvoice} />
        )}
      </div>
      {finance && supplier && (
        <div className="dialog-footer detail-footer">
          <span className="grow" />
          <button className="button primary" onClick={() => setPaying(true)}>
            <Banknote size={15} />
            Pay {name}
          </button>
        </div>
      )}
      <AnimatePresence>
        {paying && (
          <PaymentDialog
            key="pay"
            start={{ supplierId: id }}
            onClose={() => setPaying(false)}
            onSaved={onOpenPayment}
          />
        )}
        {credit && <ApplyCreditDialog key="apply" credit={credit} onClose={() => setCredit(undefined)} />}
        {refund && (
          <RefundDialog
            key="refund"
            source={refund}
            onClose={() => setRefund(undefined)}
            onSaved={onOpenRefund}
          />
        )}
        {writeOff && (
          <WriteOffDialog
            key="write-off"
            target={writeOff}
            onClose={() => setWriteOff(undefined)}
            onSaved={onOpenWriteOff}
          />
        )}
      </AnimatePresence>
    </Overlay>
  );
}

function OpenItemsView({
  data,
  finance,
  onOpenInvoice,
  onOpenPayment,
  onApply,
  onRefund,
  onWriteOff,
}: {
  data: OpenItems;
  finance: boolean;
  onOpenInvoice: (id: string) => void;
  onOpenPayment: (id: string) => void;
  onApply: (credit: Credit) => void;
  onRefund: (source: RefundSource) => void;
  onWriteOff: (target: WriteOffTarget) => void;
}) {
  const s = data.supplier;
  // The supplier owes us when its open credits exceed its open invoices: only then can a debit note be refunded.
  const owesUs = -num(data.balance);
  const credits: Row[] = [
    ...data.debitNotes.map((n) => ({ ...n, credit_kind: 'note', date: n.note_date, label: text(n.reason) })),
    ...data.advances.map((p) => ({
      ...p,
      credit_kind: 'advance',
      date: p.payment_date,
      label: `Advance${p.reference ? ` · ${text(p.reference)}` : ''}`,
    })),
  ];
  return (
    <>
      <div className="detail-stats">
        <div>
          <span>Invoices open</span>
          <strong>{money(data.owed)}</strong>
        </div>
        <div>
          <span>Credits to apply</span>
          <strong>{money(data.credits)}</strong>
        </div>
        <div>
          <span>Balance owed</span>
          <strong>{money(data.balance)}</strong>
        </div>
        <div>
          <span>Received, not invoiced</span>
          <strong>{money(data.grni)}</strong>
        </div>
      </div>
      <p className="muted inv-small">
        Pays in {text(s.payment_days)} days · {s.tax_registered ? 'tax-registered' : 'not tax-registered'}
        {s.email ? ` · ${text(s.email)}` : ''} · as of {date(data.asOf)}
      </p>
      <h3>Open invoices</h3>
      {data.invoices.length ? (
        <Table
          rows={data.invoices}
          compact
          label="Open invoices"
          pageSize={Math.max(data.invoices.length, 1)}
          onRow={(r) => onOpenInvoice(r.id)}
          columns={[
            {
              label: 'Invoice',
              render: (r) => (
                <div className="cell-stack">
                  <strong>{text(r.number)}</strong>
                  <span>
                    {text(r.supplier_reference)} · {date(r.invoice_date)}
                  </span>
                </div>
              ),
            },
            {
              label: 'Due',
              render: (r) => (
                <span className={num(r.days_past_due) > 0 ? 'pay-overdue' : undefined}>
                  {date(r.due_date)}
                  {num(r.days_past_due) > 0 ? ` · ${text(r.days_past_due)} d late` : ''}
                </span>
              ),
            },
            { label: 'Total', render: (r) => amount(r.total_amount) },
            { label: 'Open', render: (r) => amount(r.open_amount) },
          ]}
        />
      ) : (
        <p className="muted inv-small">No open invoices.</p>
      )}
      <h3>Credits to apply</h3>
      {credits.length ? (
        <ul className="pay-entries">
          {credits.map((c) => (
            <li key={`${c.credit_kind}-${c.id}`}>
              <div>
                <strong>
                  {text(c.number)} · {c.credit_kind === 'note' ? 'debit note' : 'advance'}
                </strong>
                <span>
                  {date(c.date)} · {money(c.open_amount)} open
                </span>
              </div>
              <code>{text(c.label)}</code>
              <div className="pay-inline-actions">
                {c.credit_kind === 'advance' && (
                  <button className="text-button" onClick={() => onOpenPayment(c.id)}>
                    Open payment
                  </button>
                )}
                {finance && data.invoices.length > 0 && (
                  <button
                    className="button secondary small"
                    onClick={() =>
                      onApply({
                        kind: c.credit_kind === 'note' ? 'note' : 'advance',
                        id: c.id,
                        number: text(c.number),
                        supplierId: text(s.id),
                        supplier: text(s.name),
                        open: c.open_amount,
                      })
                    }
                  >
                    Apply to invoices
                  </button>
                )}
                {finance && (c.credit_kind === 'advance' || owesUs > 0) && (
                  <button
                    className="button secondary small"
                    onClick={() =>
                      onRefund({
                        kind: c.credit_kind === 'note' ? 'note' : 'advance',
                        id: c.id,
                        number: text(c.number),
                        supplier: text(s.name),
                        open: c.open_amount,
                        owesUs: c.credit_kind === 'note' ? String(owesUs) : undefined,
                        date: c.date,
                      })
                    }
                  >
                    Refund received
                  </button>
                )}
                {finance && c.credit_kind === 'advance' && (
                  <button
                    className="button secondary small"
                    onClick={() =>
                      onWriteOff({
                        kind: 'ADVANCE',
                        id: c.id,
                        number: text(c.number),
                        supplier: text(s.name),
                        open: c.open_amount,
                        date: c.date,
                      })
                    }
                  >
                    Write off
                  </button>
                )}
              </div>
            </li>
          ))}
        </ul>
      ) : (
        <p className="muted inv-small">No open debit notes or advances.</p>
      )}
      {data.receipts.length > 0 && (
        <>
          <h3>Received, not yet invoiced</h3>
          <Table
            rows={data.receipts}
            compact
            label="Receipts not yet invoiced"
            pageSize={Math.max(data.receipts.length, 1)}
            columns={[
              {
                label: 'Receipt',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>
                      {text(r.purchase_order)} · {date(r.received_on)}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Item',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{text(r.item)}</span>
                    <span>
                      {fmt(r.quantity, 3)} {text(r.uom)} · lot {text(r.lot)}
                      {r.lot_status === 'QUARANTINE' ? ' · awaiting quality' : ''}
                    </span>
                  </div>
                ),
              },
              { label: 'Value', render: (r) => amount(r.open_value) },
            ]}
          />
        </>
      )}
    </>
  );
}

function StatementView({
  id,
  from,
  to,
  onOpenInvoice,
}: {
  id: string;
  from: string;
  to: string;
  onOpenInvoice: (id: string) => void;
}) {
  const { notify } = useWorkspace();
  const [exporting, setExporting] = useState(false);
  const [error, setError] = useState('');
  const valid = !!from && !!to && from <= to;
  const statement = useQuery({
    queryKey: [PAYABLES, 'statement', id, from, to],
    queryFn: () => request<Statement>(`/payables/suppliers/${id}/statement?from=${from}&to=${to}`),
    enabled: valid,
    placeholderData: keepPreviousData,
  });
  const st = statement.data;
  async function exportCsv() {
    setExporting(true);
    setError('');
    try {
      await download(
        `/payables/suppliers/${id}/statement/export?from=${from}&to=${to}`,
        `supplier-statement-${from}-to-${to}.csv`,
      );
      notify('Supplier statement downloaded successfully.');
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setExporting(false);
    }
  }
  if (!valid) return <p className="muted inv-small">Choose a period whose end is on or after its start.</p>;
  return (
    <QueryState pending={statement.isPending} error={statement.error} retry={() => statement.refetch()}>
      {st && (
        <>
          <div className="pay-statement-head">
            <div>
              <h3>Statement of account</h3>
              <p>
                {text(st.company?.name)} · {text(st.supplier.name)} · {date(st.from)} to {date(st.to)}
              </p>
            </div>
            <button className="button secondary small" disabled={exporting} onClick={exportCsv}>
              {exporting ? <LoaderCircle className="spin" size={14} /> : <ArrowDownToLine size={14} />}
              CSV
            </button>
          </div>
          <Table
            rows={[
              {
                id: 'opening',
                date: st.from,
                kind: 'OPENING',
                description: 'Opening balance',
                balance: st.opening,
              },
              ...st.lines.map((l, i) => ({ ...l, document_id: l.id, id: `line-${i}` })),
              {
                id: 'closing',
                date: st.to,
                kind: 'CLOSING',
                description: 'Closing balance',
                debit: st.debits,
                credit: st.credits,
                balance: st.closing,
              },
            ]}
            compact
            label="Supplier statement"
            pageSize={st.lines.length + 2}
            columns={[
              { label: 'Date', render: (r) => date(r.date) },
              {
                label: 'Document',
                render: (r) =>
                  r.kind === 'OPENING' || r.kind === 'CLOSING' ? (
                    <strong>{text(r.description)}</strong>
                  ) : (
                    <div className="cell-stack">
                      <strong>
                        {r.kind === 'INVOICE' ? (
                          <button
                            className="text-button pay-doc-link"
                            onClick={() => onOpenInvoice(text(r.document_id))}
                          >
                            {text(r.document)}
                          </button>
                        ) : (
                          text(r.document)
                        )}
                      </strong>
                      <span>
                        {STATEMENT_KIND_LABELS[text(r.kind)] ?? text(r.kind)}
                        {r.reference ? ` · ${text(r.reference)}` : ''}
                      </span>
                    </div>
                  ),
              },
              {
                label: 'Description',
                render: (r) => (r.kind === 'OPENING' || r.kind === 'CLOSING' ? '' : text(r.description)),
              },
              { label: 'Debit', render: (r) => amount(r.debit) },
              { label: 'Credit', render: (r) => amount(r.credit) },
              ...(st.lines.some((l) => num(l.advance) !== 0)
                ? [{ label: 'Advance', render: (r: Row) => amount(r.advance) }]
                : []),
              {
                label: 'Balance',
                render: (r) => <strong className="acc-amount">{money(r.balance)}</strong>,
              },
            ]}
          />
          <p className="muted inv-small">
            Credits are what the supplier billed; debits are debit notes and what payments settled. The
            balance is owed to the supplier. Refunds received of a debit balance are credits; the Advance
            column shows advances paid (+), refunded or written off (−).
            {num(st.advanceBalance) > 0
              ? ` Besides it, ${money(st.advanceBalance)} is held as an advance (not yet applied) on ${date(st.to)}.`
              : ''}
          </p>
          <ActionError message={error} />
        </>
      )}
    </QueryState>
  );
}
