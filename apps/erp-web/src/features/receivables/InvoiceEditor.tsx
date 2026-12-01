import { useEffect, useMemo, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { AnimatePresence, motion } from 'motion/react';
import { CircleAlert, LoaderCircle, Plus, Trash2 } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text, today } from '../../lib/format';
import { useMotionPreferences } from '../../motion/motion';
import { QueryState } from '../inventory/shared';
import { codeOptions, useTaxCodes } from '../tax/api';
import { POSTERS, RECEIVABLES, qs, usePostableAccounts, useReceivablesCommand } from './api';
import type { InvoiceBody, InvoiceDetail, InvoicePreview, Uninvoiced } from './api';
import { Amount, TaxTable } from './shared';

type Picked = { price: string; taxCodeId: string };
type Charge = {
  key: string;
  description: string;
  quantity: string;
  unit: string;
  price: string;
  account: string;
  taxCodeId: string;
};

const blankCharge = (): Charge => ({
  key: crypto.randomUUID(),
  description: '',
  quantity: '1',
  unit: 'ea',
  price: '',
  account: 'SALES_REVENUE',
  taxCodeId: '',
});

/** A price or quantity as the API takes it: up to 12 digits and 6 decimals, no sign. */
const PRICE = /^\d{1,12}(\.\d{0,6})?$/;
const clean = (value: string) => value.trim().replaceAll(',', '');

/** The value as typed, or the debounced value once it stopped changing for `delay` ms. */
function useDebouncedValue<T>(value: T, delay: number) {
  const [debounced, setDebounced] = useState(value);
  useEffect(() => {
    const timeout = setTimeout(() => setDebounced(value), delay);
    return () => clearTimeout(timeout);
  }, [value, delay]);
  return debounced;
}

/**
 * Customer invoice editor (`POST /receivables/invoices`, `/receivables/invoices/{id}`): choose a customer, tick the
 * delivered lines not yet invoiced (`GET /receivables/uninvoiced`; price override per line), add charge lines such as
 * freight (income account, optional tax code), and see the tax worked out by the server as you go
 * (`POST /receivables/invoices/preview`). Saves a draft; finance posts it from the invoice.
 */
export function InvoiceEditor({
  invoice,
  onClose,
  onSaved,
}: {
  invoice?: InvoiceDetail;
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const data = useStateData();
  const { can } = useWorkspace();
  const { reduced } = useMotionPreferences();
  const { run, busy } = useReceivablesCommand();
  const saveKey = useRef(crypto.randomUUID());
  const inv = invoice?.invoice;
  const [customerId, setCustomerId] = useState(text(inv?.customer_id));
  const [invoiceDate, setInvoiceDate] = useState(text(inv?.invoice_date) || today());
  const [dueDate, setDueDate] = useState(inv ? text(inv.due_date) : '');
  const [reference, setReference] = useState(text(inv?.customer_reference));
  const [notes, setNotes] = useState(text(inv?.notes));
  const [picked, setPicked] = useState<Record<string, Picked>>(() =>
    Object.fromEntries(
      (invoice?.lines ?? [])
        .filter((l) => l.kind === 'DELIVERY')
        .map((l) => [text(l.delivery_id), { price: text(l.unit_price), taxCodeId: text(l.tax_code_id) }]),
    ),
  );
  const [charges, setCharges] = useState<Charge[]>(() =>
    (invoice?.lines ?? [])
      .filter((l) => l.kind === 'CHARGE')
      .map((l) => ({
        key: crypto.randomUUID(),
        description: text(l.description),
        quantity: text(l.quantity),
        unit: text(l.unit),
        price: text(l.unit_price),
        account: text(l.income_account),
        taxCodeId: text(l.tax_code_id),
      })),
  );
  const [error, setError] = useState('');

  const uninvoiced = useQuery({
    queryKey: [RECEIVABLES, 'uninvoiced', customerId, text(inv?.id)],
    queryFn: () => request<Uninvoiced>(`/receivables/uninvoiced${qs({ customerId, invoiceId: inv?.id })}`),
    placeholderData: keepPreviousData,
  });
  const taxCodes = useTaxCodes();
  const finance = can(...POSTERS);
  const incomeAccounts = usePostableAccounts('INCOME', finance);
  const codes = codeOptions(taxCodes.data?.items ?? [], 'SALES');

  const ready = uninvoiced.data?.customers ?? [];
  const items = customerId ? (uninvoiced.data?.items ?? []) : [];
  const customers = data.partners
    .filter((p) => p.type === 'CUSTOMER' && (p.active !== false || p.id === customerId))
    .sort((a, b) => text(a.name).localeCompare(text(b.name)));
  const customer = customers.find((c) => c.id === customerId);

  function chooseCustomer(id: string) {
    setCustomerId(id);
    if (id !== customerId) setPicked({});
  }

  const problems = useMemo(() => {
    const out: string[] = [];
    for (const [id, p] of Object.entries(picked))
      if (p.price && !PRICE.test(clean(p.price))) {
        const row = items.find((i) => i.id === id);
        out.push(
          `${text(row?.reference) || 'A delivery'}: enter the price as a number with up to six decimals.`,
        );
      }
    charges.forEach((c, i) => {
      if (!c.description.trim()) out.push(`Charge ${i + 1}: describe the charge.`);
      if (!PRICE.test(clean(c.price))) out.push(`Charge ${i + 1}: enter its price.`);
      if (!PRICE.test(clean(c.quantity)) || num(clean(c.quantity)) <= 0)
        out.push(`Charge ${i + 1}: enter a quantity above zero.`);
    });
    return out;
  }, [picked, charges, items]);

  const body: InvoiceBody | null =
    customerId && invoiceDate && (Object.keys(picked).length || charges.length)
      ? {
          customerId,
          invoiceDate,
          dueDate: dueDate || null,
          customerReference: reference.trim() || null,
          notes: notes.trim(),
          lines: [
            // Deliveries in delivery order, then the charges.
            ...items
              .filter((i) => picked[i.id])
              .map((i) => ({
                deliveryId: i.id,
                description: null,
                quantity: null,
                unit: null,
                unitPrice: picked[i.id].price ? clean(picked[i.id].price) : null,
                discountPct: null,
                taxCodeId: picked[i.id].taxCodeId || null,
                incomeAccount: null,
              })),
            ...charges.map((c) => ({
              deliveryId: null,
              description: c.description.trim(),
              quantity: clean(c.quantity),
              unit: c.unit.trim() || 'ea',
              unitPrice: clean(c.price),
              discountPct: null,
              taxCodeId: c.taxCodeId || null,
              incomeAccount: c.account || null,
            })),
          ],
        }
      : null;
  // Deliveries of a draft being edited may still be loading; preview only what is resolved.
  const resolved = !!body && body.lines.length > 0 && !problems.length && !uninvoiced.isFetching;
  const signature = useDebouncedValue(resolved ? JSON.stringify(body) : '', 450);
  const preview = useQuery({
    queryKey: [RECEIVABLES, 'preview', text(inv?.id), signature],
    queryFn: () =>
      request<InvoicePreview>(
        `/receivables/invoices/preview${qs({ invoiceId: inv?.id })}`,
        JSON.parse(signature),
      ),
    enabled: !!signature,
    placeholderData: keepPreviousData,
    retry: false,
  });
  const p = signature ? preview.data : undefined;

  async function save(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    // The lines are built from the loaded deliveries; saving while they load would drop the ticked ones.
    if (customerId && uninvoiced.isFetching) {
      setError('The deliveries are still loading; save again in a moment.');
      return;
    }
    if (!body || !body.lines.length) {
      setError('Tick at least one delivery or add a charge line.');
      return;
    }
    if (problems.length) {
      setError(problems[0]);
      return;
    }
    setError('');
    try {
      const saved = await run<Row>(
        inv ? `/receivables/invoices/${text(inv.id)}` : '/receivables/invoices',
        body,
        saveKey.current,
        `${text(inv?.number) || 'Invoice draft'} saved successfully.`,
      );
      onSaved(saved.id);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const updateCharge = (key: string, patch: Partial<Charge>) =>
    setCharges((prev) => prev.map((c) => (c.key === key ? { ...c, ...patch } : c)));

  return (
    <Overlay
      title={inv ? `Edit ${text(inv.number)}` : 'New customer invoice'}
      subtitle="Delivered quantities less returns, at the order price unless you change it. Tax is worked out on the invoice date."
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={save} className="rcv-editor">
        <div className="rcv-editor-head">
          <label className="field">
            <span>Customer</span>
            <select required value={customerId} onChange={(e) => chooseCustomer(e.target.value)}>
              <option value="">Choose a customer…</option>
              {customers.map((c) => {
                const r = ready.find((x) => x.customer_id === c.id);
                return (
                  <option key={c.id} value={c.id}>
                    {text(c.name)}
                    {r
                      ? ` · ${fmt(r.deliveries)} ${num(r.deliveries) === 1 ? 'delivery' : 'deliveries'} to invoice`
                      : ''}
                  </option>
                );
              })}
            </select>
            {customer && <em>Net {text(customer.payment_days)} days</em>}
          </label>
          <label className="field">
            <span>Invoice date</span>
            <input
              type="date"
              required
              value={invoiceDate}
              onChange={(e) => setInvoiceDate(e.target.value)}
            />
            <em>Posting needs a date up to today in an open period.</em>
          </label>
          <label className="field">
            <span>Due date</span>
            <input
              type="date"
              value={dueDate}
              min={invoiceDate || undefined}
              onChange={(e) => setDueDate(e.target.value)}
            />
            <em>{dueDate ? 'Set by hand' : 'Blank: from the customer’s payment days'}</em>
          </label>
          <label className="field">
            <span>Customer reference</span>
            <input
              maxLength={80}
              value={reference}
              onChange={(e) => setReference(e.target.value)}
              placeholder="Their PO number"
            />
          </label>
        </div>

        <div className="rcv-section">
          <h3>Delivered, not yet invoiced</h3>
          {!customerId ? (
            <p className="muted inv-small">
              {ready.length
                ? `${fmt(ready.length)} ${ready.length === 1 ? 'customer has' : 'customers have'} deliveries ready to invoice.`
                : 'No delivery is waiting to be invoiced.'}{' '}
              Choose a customer to pick its deliveries.
            </p>
          ) : (
            <QueryState
              pending={uninvoiced.isPending}
              error={uninvoiced.error}
              retry={() => uninvoiced.refetch()}
            >
              {items.length ? (
                <Table
                  rows={items}
                  compact
                  label="Deliveries ready to invoice"
                  pageSize={items.length}
                  columns={[
                    {
                      label: 'Invoice',
                      render: (r) => (
                        <input
                          type="checkbox"
                          aria-label={`Invoice delivery ${text(r.reference)}`}
                          checked={!!picked[r.id]}
                          onChange={(e) =>
                            setPicked((prev) => {
                              const next = { ...prev };
                              if (e.target.checked) next[r.id] = { price: '', taxCodeId: '' };
                              else delete next[r.id];
                              return next;
                            })
                          }
                        />
                      ),
                    },
                    {
                      label: 'Delivery',
                      render: (r) => (
                        <div className="cell-stack">
                          <strong>{text(r.reference)}</strong>
                          <span>
                            {text(r.sales_order_number)} line {text(r.order_line_no)} · {date(r.delivered_on)}
                          </span>
                        </div>
                      ),
                    },
                    {
                      label: 'Product',
                      render: (r) => (
                        <div className="cell-stack">
                          <span>
                            {text(r.sku)} {text(r.product)}
                          </span>
                          <span>
                            {fmt(r.quantity, 3)} {text(r.uom)}
                            {num(r.returned) > 0 ? ` (${fmt(r.returned, 3)} returned)` : ''}
                          </span>
                        </div>
                      ),
                    },
                    {
                      label: 'Order price',
                      render: (r) => (
                        <div className="cell-stack rcv-right">
                          <span className="acc-amount">
                            {money(r.unit_price)} / {text(r.unit) || text(r.uom)}
                          </span>
                          <span>
                            {num(r.discount_pct) > 0 ? `less ${fmt(r.discount_pct, 2)} % · ` : ''}net{' '}
                            {money(r.delivered_net)}
                          </span>
                        </div>
                      ),
                    },
                    {
                      label: 'Invoice price',
                      render: (r) =>
                        picked[r.id] ? (
                          <input
                            className="rcv-input"
                            inputMode="decimal"
                            autoComplete="off"
                            aria-label={`Invoice price of ${text(r.reference)}`}
                            placeholder={text(r.unit_price)}
                            value={picked[r.id].price}
                            aria-invalid={!!picked[r.id].price && !PRICE.test(clean(picked[r.id].price))}
                            onChange={(e) =>
                              setPicked((prev) => ({
                                ...prev,
                                [r.id]: { ...prev[r.id], price: e.target.value },
                              }))
                            }
                          />
                        ) : (
                          <span className="muted">—</span>
                        ),
                    },
                    {
                      label: 'Tax code',
                      render: (r) =>
                        picked[r.id] ? (
                          <select
                            className="rcv-input"
                            aria-label={`Tax code of ${text(r.reference)}`}
                            value={picked[r.id].taxCodeId}
                            onChange={(e) =>
                              setPicked((prev) => ({
                                ...prev,
                                [r.id]: { ...prev[r.id], taxCodeId: e.target.value },
                              }))
                            }
                          >
                            <option value="">Automatic</option>
                            {codes.map((c) => (
                              <option key={c.value} value={c.value}>
                                {c.label}
                              </option>
                            ))}
                          </select>
                        ) : (
                          <span className="muted">—</span>
                        ),
                    },
                  ]}
                />
              ) : (
                <p className="muted inv-small">
                  Nothing delivered to {text(customer?.name) || 'this customer'} is waiting to be invoiced.
                  You can still invoice charges.
                </p>
              )}
            </QueryState>
          )}
        </div>

        <div className="rcv-section">
          <h3>Charges</h3>
          <div className="rcv-charges" role="group" aria-label="Charge lines">
            <AnimatePresence initial={false}>
              {charges.map((c, index) => {
                const n = index + 1;
                return (
                  <motion.div
                    key={c.key}
                    className="rcv-charge"
                    initial={reduced ? false : { opacity: 0, y: -4 }}
                    animate={{ opacity: 1, y: 0 }}
                    exit={reduced ? { opacity: 0 } : { opacity: 0, height: 0 }}
                  >
                    <label className="rcv-charge-description">
                      <span>Description</span>
                      <input
                        aria-label={`Charge ${n} description`}
                        maxLength={200}
                        placeholder="e.g. Freight to the customer's store"
                        value={c.description}
                        onChange={(e) => updateCharge(c.key, { description: e.target.value })}
                      />
                    </label>
                    <label>
                      <span>Quantity</span>
                      <input
                        aria-label={`Charge ${n} quantity`}
                        inputMode="decimal"
                        value={c.quantity}
                        onChange={(e) => updateCharge(c.key, { quantity: e.target.value })}
                      />
                    </label>
                    <label>
                      <span>Unit</span>
                      <input
                        aria-label={`Charge ${n} unit`}
                        maxLength={20}
                        value={c.unit}
                        onChange={(e) => updateCharge(c.key, { unit: e.target.value })}
                      />
                    </label>
                    <label>
                      <span>Price</span>
                      <input
                        aria-label={`Charge ${n} price`}
                        inputMode="decimal"
                        placeholder="0.00"
                        value={c.price}
                        aria-invalid={!!c.price && !PRICE.test(clean(c.price))}
                        onChange={(e) => updateCharge(c.key, { price: e.target.value })}
                      />
                    </label>
                    <label>
                      <span>Income account</span>
                      <select
                        aria-label={`Charge ${n} income account`}
                        value={c.account}
                        disabled={!finance}
                        onChange={(e) => updateCharge(c.key, { account: e.target.value })}
                      >
                        {!incomeAccounts.some((a) => a.code === c.account) && (
                          <option value={c.account}>
                            {c.account === 'SALES_REVENUE' ? 'SALES_REVENUE · Sales revenue' : c.account}
                          </option>
                        )}
                        {incomeAccounts.map((a) => (
                          <option key={a.id} value={a.code}>
                            {a.code} · {a.name}
                          </option>
                        ))}
                      </select>
                    </label>
                    <label>
                      <span>Tax code</span>
                      <select
                        aria-label={`Charge ${n} tax code`}
                        value={c.taxCodeId}
                        onChange={(e) => updateCharge(c.key, { taxCodeId: e.target.value })}
                      >
                        <option value="">Automatic</option>
                        {codes.map((o) => (
                          <option key={o.value} value={o.value}>
                            {o.label}
                          </option>
                        ))}
                      </select>
                    </label>
                    <button
                      type="button"
                      className="icon-button rcv-charge-remove"
                      aria-label={`Remove charge ${n}`}
                      onClick={() => setCharges((prev) => prev.filter((x) => x.key !== c.key))}
                    >
                      <Trash2 size={16} />
                    </button>
                  </motion.div>
                );
              })}
            </AnimatePresence>
            <div>
              <button
                type="button"
                className="button secondary small"
                onClick={() => setCharges((prev) => [...prev, blankCharge()])}
              >
                <Plus size={14} />
                Add charge
              </button>
              {!finance && (
                <span className="muted inv-small rcv-note">
                  {' '}
                  Charges go to sales revenue; finance can change the account.
                </span>
              )}
            </div>
          </div>
        </div>

        <div className="rcv-section">
          <label className="field">
            <span>Notes</span>
            <textarea rows={2} maxLength={1000} value={notes} onChange={(e) => setNotes(e.target.value)} />
          </label>
        </div>

        <div className="rcv-section" aria-live="polite">
          <h3>Tax and totals {preview.isFetching && <LoaderCircle className="spin" size={14} />}</h3>
          {!signature ? (
            <p className="muted inv-small">
              {problems.length ? problems[0] : 'Choose deliveries or add a charge to see the tax and totals.'}
            </p>
          ) : preview.isError ? (
            <div className="form-error" role="alert">
              <CircleAlert size={14} /> {(preview.error as Error).message}
            </div>
          ) : p ? (
            <>
              <Table
                rows={p.lines.map((l) => ({ ...l, id: `p-${text(l.line_no)}` }))}
                compact
                label="Calculated lines"
                pageSize={Math.max(p.lines.length, 1)}
                columns={[
                  {
                    label: 'Line',
                    render: (l) => (
                      <div className="cell-stack">
                        <strong>{text(l.description)}</strong>
                        <span>{l.kind === 'DELIVERY' ? text(l.delivery_reference) : 'Charge'}</span>
                      </div>
                    ),
                  },
                  { label: 'Net', render: (l) => <Amount value={l.net_amount} dash={false} /> },
                  {
                    label: 'Tax',
                    render: (l) => (
                      <div className="cell-stack rcv-right">
                        <Amount value={l.tax_amount} />
                        <span>{text(l.tax_code) || 'untaxed'}</span>
                      </div>
                    ),
                  },
                  { label: 'Total', render: (l) => <Amount value={l.gross_amount} dash={false} strong /> },
                ]}
              />
              <TaxTable rows={p.taxes} label="Tax by code" />
              <div className="acc-balance-bar rcv-totals">
                <span>
                  Net <strong>{money(p.net_amount)}</strong>
                </span>
                <span>
                  Tax <strong>{money(p.tax_amount)}</strong>
                </span>
                <span>
                  Total <strong>{money(p.gross_amount)}</strong>
                </span>
                {num(p.revenue_adjustment) !== 0 && (
                  <span>
                    Price difference <strong>{money(p.revenue_adjustment)}</strong>
                  </span>
                )}
                <span className="rcv-due">Due {date(p.due_date)}</span>
              </div>
              {p.warnings.map((w) => (
                <p key={w} className="muted inv-small">
                  {w}
                </p>
              ))}
            </>
          ) : null}
        </div>

        {error && (
          <div className="form-error rcv-error" role="alert">
            {error}
          </div>
        )}
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Save draft
          </button>
        </div>
      </form>
    </Overlay>
  );
}
