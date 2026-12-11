import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { FileCheck2, LoaderCircle } from 'lucide-react';
import { useStateData } from '../../app/workspace';
import { Empty, Overlay, useLookupRow } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text, today } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { purchasingKeys } from '../purchasing/api';
import type { PurchaseOrderDetail } from '../purchasing/api';
import { codeOptions, useTaxCodes } from '../tax/api';
import { PAYABLES, round6, startLine, usePayablesCommand } from './api';
import { TaxPreview } from './shared';

type Entry = { include: boolean; unit: string; quantity: string; price: string; taxCodeId: string };

/**
 * Match a supplier invoice to quality-released receipts of one purchase order (V27): each line is billed in the
 * order's purchase unit or the item's base unit (converted exactly by the server), at a price per that unit, with the
 * purchase tax code resolved by the server unless one is chosen. The due date defaults to the supplier's payment days;
 * the input tax is previewed by the server and posted with the invoice. The order price difference posts as a
 * purchase price variance. Posts through `POST /purchases/orders/{id}/invoices`.
 */
export function MatchInvoiceDialog({
  orderId: initialOrder,
  onClose,
  onSaved,
}: {
  orderId?: string;
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const data = useStateData();
  const [orderId, setOrderId] = useState(initialOrder ?? '');
  const orders = useQuery({
    queryKey: [PAYABLES, 'invoiceable-orders'],
    queryFn: () => request<{ items: Row[] }>('/payables/invoiceable-orders'),
  });
  const detail = useQuery({
    queryKey: purchasingKeys.detail(orderId),
    queryFn: () => request<PurchaseOrderDetail>(`/purchases/orders/${orderId}`),
    enabled: !!orderId,
  });
  const supplier = useLookupRow('partners', text(detail.data?.order.supplier_id), data.partners);
  const list = orders.data?.items ?? [];
  const chosen = list.find((o) => o.id === orderId);
  return (
    <Overlay
      title={
        detail.data ? `Match supplier invoice · ${text(detail.data.order.number)}` : 'Match supplier invoice'
      }
      subtitle="Bill released receipts in the purchase unit or the base unit. Tax is added; the due date follows the supplier's payment days."
      onClose={onClose}
      wide
    >
      <div className="pay-head">
        <label className="field pay-wide">
          <span>Purchase order</span>
          <select value={orderId} disabled={orders.isPending} onChange={(e) => setOrderId(e.target.value)}>
            <option value="">
              {orders.isPending ? 'Loading orders…' : 'Choose an order with released receipts…'}
            </option>
            {initialOrder && !chosen && <option value={initialOrder}>The order you opened</option>}
            {list.map((o) => (
              <option key={o.id} value={o.id}>
                {text(o.number)} · {text(o.supplier)} · {money(o.open_value)} to invoice
              </option>
            ))}
          </select>
          {orders.isError && <em className="pay-overdue">{(orders.error as Error).message}</em>}
          {!orders.isPending && !list.length && !initialOrder && (
            <em>No order has quality-released receipts waiting for an invoice.</em>
          )}
        </label>
      </div>
      {orderId ? (
        <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
          {detail.data && (
            <MatchForm
              key={orderId}
              detail={detail.data}
              registered={supplier ? supplier.tax_registered === true : undefined}
              onClose={onClose}
              onSaved={onSaved}
            />
          )}
        </QueryState>
      ) : (
        <div className="dialog-footer">
          <button type="button" className="button secondary" onClick={onClose}>
            Cancel
          </button>
        </div>
      )}
    </Overlay>
  );
}

function MatchForm({
  detail,
  registered,
  onClose,
  onSaved,
}: {
  detail: PurchaseOrderDetail;
  registered?: boolean;
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const { run, busy } = usePayablesCommand();
  const codes = useTaxCodes();
  const taxOptions = codeOptions(codes.data?.items ?? [], 'PURCHASES');
  const order = detail.order;
  const candidates = detail.receipts.filter((r) => num(r.invoiceable) > 0);
  const lineOf = (r: Row) => detail.lines.find((l) => l.id === r.purchase_order_line_id);
  const [reference, setReference] = useState('');
  const [invoiceDate, setInvoiceDate] = useState(today());
  const [dueDate, setDueDate] = useState('');
  const [notes, setNotes] = useState('');
  const [entries, setEntries] = useState<Record<string, Entry>>(() =>
    Object.fromEntries(
      candidates.map((r) => [text(r.id), { include: true, taxCodeId: '', ...startLine(r, lineOf(r)) }]),
    ),
  );
  const [error, setError] = useState('');
  const key = useRef(crypto.randomUUID());
  const touched = () => {
    key.current = crypto.randomUUID();
  };
  const set = (id: string, patch: Partial<Entry>) => {
    setEntries({ ...entries, [id]: { ...entries[id], ...patch } });
    touched();
  };
  const rows = candidates.map((r) => {
    const e = entries[text(r.id)];
    const line = lineOf(r);
    const inOrderUnit = e.unit !== text(r.uom);
    const factor = inOrderUnit ? num(line?.factor) || 1 : 1;
    const quantity = num(e.quantity);
    const base = round6(quantity * factor);
    const orderPrice = inOrderUnit ? num(line?.unit_cost) : num(r.unit_cost);
    const billed = round6(quantity * num(e.price));
    return {
      r,
      e,
      line,
      quantity,
      base,
      billed,
      atOrder: round6(quantity * orderPrice),
      orderPrice,
      short: num(r.invoiceable) - base,
      priceOff: num(e.price) !== orderPrice,
    };
  });
  const picked = rows.filter((x) => x.e.include && x.quantity > 0);
  const billed = picked.reduce((s, x) => s + x.billed, 0);
  const atOrder = picked.reduce((s, x) => s + x.atOrder, 0);
  const over = picked.filter((x) => x.short < -1e-9);
  const supplierDays = num(order.payment_days);

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (!picked.length) return setError('Include at least one receipt with a quantity.');
    if (over.length) return setError('An invoice line bills more than was received and not yet invoiced.');
    setError('');
    try {
      const result = await run<{ id: string; number: string; status: string; priceVariance: unknown }>(
        `/purchases/orders/${order.id}/invoices`,
        {
          supplierReference: reference.trim(),
          invoiceDate,
          notes: notes.trim() || null,
          lines: picked.map((x) => ({
            receiptId: x.r.id,
            quantity: x.e.quantity,
            unitPrice: x.e.price,
            unit: x.e.unit,
            taxCodeId: x.e.taxCodeId || null,
          })),
          dueDate: dueDate || null,
        },
        key.current,
        'Supplier invoice matched and posted successfully.',
      );
      onSaved(result.id);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <form onSubmit={submit}>
      <div className="pay-head">
        <label className="field">
          <span>Supplier invoice number</span>
          <input
            required
            maxLength={80}
            value={reference}
            placeholder="As printed on the invoice"
            onChange={(e) => {
              setReference(e.target.value);
              touched();
            }}
          />
          <em>{text(order.supplier)}</em>
        </label>
        <label className="field">
          <span>Invoice date</span>
          <input
            required
            type="date"
            value={invoiceDate}
            onChange={(e) => {
              setInvoiceDate(e.target.value);
              touched();
            }}
          />
        </label>
        <label className="field">
          <span>
            Due date<small>Optional</small>
          </span>
          <input
            type="date"
            min={invoiceDate}
            value={dueDate}
            onChange={(e) => {
              setDueDate(e.target.value);
              touched();
            }}
          />
          <em>Blank: {supplierDays} days after the invoice date.</em>
        </label>
        <label className="field">
          <span>
            Notes<small>Optional</small>
          </span>
          <input
            maxLength={2000}
            value={notes}
            onChange={(e) => {
              setNotes(e.target.value);
              touched();
            }}
          />
        </label>
      </div>
      {candidates.length ? (
        <div className="pay-match-list" role="group" aria-label="Released receipts to match">
          <div className="pay-match head" aria-hidden="true">
            <span>Receipt</span>
            <span>Unit</span>
            <span>Billed</span>
            <span>Price per unit</span>
            <span>Tax code</span>
            <span>Amount</span>
          </div>
          {rows.map(({ r, e, line, base, billed: amount, atOrder: expected, short, priceOff }) => {
            const name = `${text(r.item)} lot ${text(r.lot)}`;
            return (
              <div key={r.id} className={`pay-match ${e.include ? '' : 'excluded'}`}>
                <label className="pay-match-pick">
                  <input
                    type="checkbox"
                    checked={e.include}
                    disabled={busy}
                    onChange={(ev) => set(text(r.id), { include: ev.target.checked })}
                  />
                  <span className="cell-stack">
                    <strong>
                      {text(r.item)} · lot {text(r.lot)}
                    </strong>
                    <span>
                      {text(r.number)} · {fmt(r.invoiceable, 3)} {text(r.uom)} to invoice
                      {line && line.unit !== r.uom
                        ? ` (1 ${text(line.unit)} = ${fmt(line.factor, 6)} ${text(r.uom)})`
                        : ''}
                    </span>
                  </span>
                </label>
                <label>
                  <span className="pay-line-label">Unit</span>
                  <select
                    aria-label={`Unit for ${name}`}
                    value={e.unit}
                    disabled={busy || !e.include}
                    onChange={(ev) => {
                      const unit = ev.target.value;
                      set(
                        text(r.id),
                        unit === text(r.uom)
                          ? { unit, quantity: String(num(r.invoiceable)), price: String(num(r.unit_cost)) }
                          : { ...startLine(r, line), unit },
                      );
                    }}
                  >
                    <option value={text(r.uom)}>{text(r.uom)} (base)</option>
                    {line && line.unit && line.unit !== r.uom && (
                      <option value={text(line.unit)}>{text(line.unit)} (purchase)</option>
                    )}
                  </select>
                </label>
                <label>
                  <span className="pay-line-label">Billed ({e.unit})</span>
                  <input
                    type="number"
                    inputMode="decimal"
                    min="0"
                    step="0.000001"
                    aria-label={`Billed quantity of ${name} in ${e.unit}`}
                    value={e.quantity}
                    disabled={busy || !e.include}
                    aria-invalid={short < -1e-9 || undefined}
                    onChange={(ev) => set(text(r.id), { quantity: ev.target.value })}
                  />
                </label>
                <label>
                  <span className="pay-line-label">Price per {e.unit}</span>
                  <input
                    type="number"
                    inputMode="decimal"
                    min="0"
                    step="0.000001"
                    aria-label={`Price per ${e.unit} of ${name}`}
                    value={e.price}
                    disabled={busy || !e.include}
                    onChange={(ev) => set(text(r.id), { price: ev.target.value })}
                  />
                </label>
                <label>
                  <span className="pay-line-label">Tax code</span>
                  <select
                    aria-label={`Tax code of ${name}`}
                    value={e.taxCodeId}
                    disabled={busy || !e.include}
                    onChange={(ev) => set(text(r.id), { taxCodeId: ev.target.value })}
                  >
                    <option value="">Default</option>
                    {taxOptions.map((o) => (
                      <option key={o.value} value={o.value}>
                        {o.label}
                      </option>
                    ))}
                  </select>
                </label>
                <div className="pay-match-result">
                  <strong>{money(amount)}</strong>
                  {e.include && (short > 1e-9 || priceOff || short < -1e-9) ? (
                    <span className="negative">
                      {short < -1e-9
                        ? 'more than received'
                        : [
                            short > 1e-9 ? `${fmt(short, 3)} ${text(r.uom)} not billed` : '',
                            priceOff ? `${amount - expected > 0 ? '+' : ''}${money(amount - expected)}` : '',
                          ]
                            .filter(Boolean)
                            .join(' · ')}
                    </span>
                  ) : (
                    <span className="positive">
                      {e.include
                        ? e.unit !== text(r.uom)
                          ? `= ${fmt(base, 3)} ${text(r.uom)}`
                          : 'matches order'
                        : 'not on this invoice'}
                    </span>
                  )}
                </div>
              </div>
            );
          })}
        </div>
      ) : (
        <Empty
          title="Nothing to invoice"
          body="Receipts can be matched once incoming quality control releases them."
        />
      )}
      <div className="pay-summary" aria-live="polite">
        <span>
          Billed (net) <strong>{money(billed)}</strong>
        </span>
        <span>
          At order price <strong>{money(atOrder)}</strong>
        </span>
        <span className={Math.abs(billed - atOrder) > 0.004 ? 'pay-negative' : ''}>
          Price variance{' '}
          <strong>
            {billed - atOrder > 0 ? '+' : ''}
            {money(billed - atOrder)}
          </strong>
        </span>
        <span className="muted">Ordered {date(order.created_at)}</span>
      </div>
      <div className="pay-tax">
        <TaxPreview
          supplierId={text(order.supplier_id)}
          date={invoiceDate}
          registered={registered}
          lines={picked.map((x, i) => ({
            lineNo: i + 1,
            itemId: text(x.line?.item_id) || null,
            quantity: x.e.quantity,
            unitPrice: x.e.price,
            taxCodeId: x.e.taxCodeId,
          }))}
        />
      </div>
      {error && (
        <div className="form-error" role="alert" style={{ margin: '0 22px 16px' }}>
          {error}
        </div>
      )}
      <div className="dialog-footer">
        <span className="grow" />
        <button type="button" className="button secondary" onClick={onClose} disabled={busy}>
          Cancel
        </button>
        <button className="button primary" disabled={busy || !candidates.length}>
          {busy ? <LoaderCircle className="spin" size={15} /> : <FileCheck2 size={15} />}
          Match & post invoice
        </button>
      </div>
    </form>
  );
}
