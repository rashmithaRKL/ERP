import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Info, LoaderCircle, TriangleAlert } from 'lucide-react';
import { useOptionalWorkspace } from '../../app/workspace';
import { LookupPicker, Overlay } from '../../components';
import { request } from '../../lib/api';
import { date, money, num, text, today } from '../../lib/format';
import { KIND_LABELS, pct } from '../tax/api';
import type { TaxResult } from '../tax/api';
import '../tax/tax.css';
import {
  INVOICE_STATE_LABELS,
  invoiceState,
  invoiceTone,
  PAYMENT_STATUS_LABELS,
  PAYABLES,
  paymentTone,
} from './api';
import type { Row } from '../../lib/api';

export function PaymentBadge({ status }: { status: unknown }) {
  return (
    <span className={`badge ${paymentTone(status)}`}>
      <i />
      {(PAYMENT_STATUS_LABELS[text(status)] ?? text(status)).toLowerCase()}
    </span>
  );
}

/** Open / part paid / paid / overdue, always readable as text. */
export function InvoiceBadge({ invoice }: { invoice: Row }) {
  const state = invoiceState(invoice);
  return (
    <span className={`badge ${invoiceTone(state)}`}>
      <i />
      {INVOICE_STATE_LABELS[state].toLowerCase()}
    </span>
  );
}

export type TaxPreviewLine = {
  lineNo: number;
  itemId?: string | null;
  quantity: string;
  unitPrice: string;
  taxCodeId?: string | null;
};

/**
 * Live input-tax breakdown of a supplier document (`POST /tax/calculate`, read-only): per code, totals and warnings,
 * calculated by the server with the rates effective on `date`. Prices are entered net of tax. `registered` false warns
 * that the tax is added to the cost (not recoverable).
 */
export function TaxPreview({
  supplierId,
  date,
  lines,
  registered,
}: {
  supplierId: string;
  date: string;
  lines: TaxPreviewLine[];
  registered?: boolean;
}) {
  const valid = lines.filter(
    (l) => l.quantity && l.unitPrice && Number(l.quantity) !== 0 && !Number.isNaN(Number(l.unitPrice)),
  );
  const body = {
    direction: 'INPUT',
    date,
    partnerId: supplierId || null,
    pricesIncludeTax: false,
    lines: valid.map((l) => ({
      lineNo: l.lineNo,
      itemId: l.itemId || null,
      quantity: l.quantity,
      unitPrice: l.unitPrice,
      taxCodeId: l.taxCodeId || null,
    })),
  };
  const query = useQuery({
    queryKey: [PAYABLES, 'tax-preview', body],
    queryFn: () => request<TaxResult>('/tax/calculate', body),
    enabled: !!date && valid.length > 0,
    staleTime: 30_000,
  });
  const e = query.data;
  return (
    <section className="tax-estimate" aria-label="Input tax">
      <h3>
        <span>Input tax</span>
        <small>Calculated on {date || 'the invoice date'} · prices exclude tax</small>
      </h3>
      {!valid.length ? (
        <p className="tax-estimate-note">
          <Info size={14} />
          Enter quantities and prices to see the tax.
        </p>
      ) : query.isPending ? (
        <div className="tax-estimate-state" role="status">
          <LoaderCircle className="spin" size={16} />
          <span>Calculating…</span>
        </div>
      ) : query.isError ? (
        <p className="tax-estimate-note warn" role="alert">
          <TriangleAlert size={14} />
          {(query.error as Error).message}
        </p>
      ) : e ? (
        <>
          <div className="tax-estimate-grid">
            <table className="tax-estimate-table">
              <caption className="sr-only">Input tax per code</caption>
              <thead>
                <tr>
                  <th scope="col">Tax code</th>
                  <th scope="col">Taxable base</th>
                  <th scope="col">Tax</th>
                </tr>
              </thead>
              <tbody>
                {e.codes.map((c) => (
                  <tr key={c.taxCodeId}>
                    <th scope="row">
                      <strong>{c.code}</strong>
                      <span>
                        {c.kind === 'STANDARD'
                          ? c.components.map((k) => `${k.name} ${pct(k.rate)}`).join(' + ')
                          : KIND_LABELS[c.kind]}
                      </span>
                    </th>
                    <td>{money(c.base)}</td>
                    <td>{money(c.tax)}</td>
                  </tr>
                ))}
                {!e.codes.length && (
                  <tr>
                    <th scope="row">
                      <strong>Untaxed</strong>
                      <span>No tax code applies</span>
                    </th>
                    <td>{money(e.net)}</td>
                    <td>{money(0)}</td>
                  </tr>
                )}
              </tbody>
            </table>
            <dl className="tax-estimate-totals">
              <div>
                <dt>Net</dt>
                <dd>{money(e.net)}</dd>
              </div>
              <div>
                <dt>Input tax</dt>
                <dd>{money(e.tax)}</dd>
              </div>
              <div className="strong">
                <dt>Total owed</dt>
                <dd>{money(e.gross)}</dd>
              </div>
            </dl>
          </div>
          {registered === false && Number(e.tax) > 0 && (
            <p className="tax-estimate-note warn">
              <TriangleAlert size={14} />
              The supplier is not tax-registered: this tax cannot be claimed and is added to the cost.
            </p>
          )}
          {e.warnings
            .filter((w) => registered !== false || !w.includes('not recorded as tax-registered'))
            .map((w) => (
              <p className="tax-estimate-note warn" key={w}>
                <TriangleAlert size={14} />
                {w}
              </p>
            ))}
        </>
      ) : null}
    </section>
  );
}

/** A reason for returning a payment to draft, cancelling or reversing it (one idempotency key per opening). */
export function ReasonDialog({
  title,
  subtitle,
  submit,
  hint,
  onClose,
  run,
}: {
  title: string;
  subtitle: string;
  submit: string;
  hint: string;
  onClose: () => void;
  run: (reason: string, key: string) => Promise<unknown>;
}) {
  const key = useRef(crypto.randomUUID());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  async function onSubmit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setPending(true);
    setError('');
    try {
      await run(text(new FormData(e.currentTarget).get('reason')).trim(), key.current);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setPending(false);
    }
  }
  return (
    <Overlay title={title} subtitle={subtitle} onClose={() => !pending && onClose()}>
      <form onSubmit={onSubmit}>
        <div className="acc-reason">
          <label className="field">
            <span>Reason</span>
            <textarea name="reason" rows={3} required minLength={5} maxLength={400} />
            <em>{hint}</em>
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={pending}>
            {pending && <LoaderCircle className="spin" size={15} />}
            {submit}
          </button>
        </div>
      </form>
    </Overlay>
  );
}

/** `PAY-… · Rs. 1,000` lines of journal entries posted for a document. */
export function EntryList({ entries }: { entries: Row[] }) {
  if (!entries.length) return <p className="muted inv-small">Nothing posted yet.</p>;
  return (
    <ul className="pay-entries">
      {entries.map((e) => (
        <li key={e.id}>
          <div>
            <strong>{text(e.description)}</strong>
            <span>
              {text(e.posting_date).substring(0, 10)} · {money(e.amount)}
            </span>
          </div>
          <code>{text(e.lines)}</code>
        </li>
      ))}
    </ul>
  );
}

/** Due date of an open invoice: red with the days late when overdue, amber when due within seven days. */
export function DueCell({ invoice }: { invoice: Row }) {
  const open = num(invoice.open_amount) > 0;
  const days = open ? daysUntil(text(invoice.due_date)) : null;
  if (invoice.overdue)
    return (
      <span className="pay-overdue">
        {date(invoice.due_date)} · {text(invoice.days_past_due)} d late
      </span>
    );
  return (
    <span className={days !== null && days <= 7 ? 'pay-due-soon' : undefined}>
      Due {date(invoice.due_date)}
      {days === 0 ? ' · today' : ''}
    </span>
  );
}

/** Whole days from today (Asia/Colombo business date of the browser) to `iso`; null for an empty date. */
function daysUntil(iso: string) {
  if (!iso) return null;
  const due = Date.parse(`${iso.substring(0, 10)}T00:00:00Z`);
  const now = Date.parse(`${today()}T00:00:00Z`);
  return Math.round((due - now) / 86_400_000);
}

/** Supplier picker of a list toolbar ("All suppliers" first; EP-1e: searched on the server, inactive ones marked). */
export function SupplierFilter({ value, onChange }: { value: string; onChange: (id: string) => void }) {
  const workspace = useOptionalWorkspace();
  return (
    <LookupPicker
      kind="partners"
      label="Supplier"
      noun="suppliers"
      filter={{ type: 'SUPPLIER' }}
      known={workspace?.data?.partners}
      emptyLabel="All suppliers"
      value={value}
      onChange={(id) => onChange(id)}
    />
  );
}
