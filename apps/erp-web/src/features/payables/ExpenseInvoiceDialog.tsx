import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle, Plus, Trash2 } from 'lucide-react';
import { useStateData } from '../../app/workspace';
import { Overlay } from '../../components';
import { text, today } from '../../lib/format';
import { formatCents, sumCents, toCents } from '../accounting/cents';
import { codeOptions, useTaxCodes } from '../tax/api';
import { suppliersOf, usePayablesAccounts, usePayablesCommand } from './api';
import { TaxPreview } from './shared';

type Line = { key: string; description: string; account: string; amount: string; taxCodeId: string };
const blank = (account = ''): Line => ({
  key: crypto.randomUUID(),
  description: '',
  account,
  amount: '',
  taxCodeId: '',
});

/**
 * A supplier invoice without a purchase order (services, utilities): lines net of tax to expense accounts, the input
 * tax calculated by the server (line code, else the supplier's or the workspace default) and a due date that defaults
 * to the supplier's payment days. Posts on save.
 */
export function ExpenseInvoiceDialog({
  onClose,
  onSaved,
}: {
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const data = useStateData();
  const suppliers = suppliersOf(data.partners);
  const accounts = usePayablesAccounts();
  const codes = useTaxCodes();
  const { run, busy } = usePayablesCommand();
  const key = useRef(crypto.randomUUID());
  const [supplierId, setSupplierId] = useState('');
  const [reference, setReference] = useState('');
  const [invoiceDate, setInvoiceDate] = useState(today());
  const [dueDate, setDueDate] = useState('');
  const [notes, setNotes] = useState('');
  const [lines, setLines] = useState<Line[]>([blank()]);
  const [error, setError] = useState('');
  const supplier = suppliers.find((s) => s.id === supplierId);
  const expense = accounts.data?.expense ?? [];
  const taxOptions = codeOptions(codes.data?.items ?? [], 'PURCHASES');
  const net = sumCents(lines.map((l) => l.amount));
  const touched = () => {
    key.current = crypto.randomUUID();
  };
  const update = (index: number, patch: Partial<Line>) => {
    setLines(lines.map((l, i) => (i === index ? { ...l, ...patch } : l)));
    touched();
  };

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (lines.some((l) => toCents(l.amount) === null || toCents(l.amount) === 0n))
      return setError('Enter every line amount in rupees and cents (for example 1250.00).');
    setError('');
    try {
      const result = await run<{ id: string; number: string; totalAmount: unknown }>(
        '/payables/invoices',
        {
          supplierId,
          supplierReference: reference.trim(),
          invoiceDate,
          dueDate: dueDate || null,
          notes: notes.trim() || null,
          lines: lines.map((l) => ({
            description: l.description.trim(),
            account: l.account,
            amount: l.amount.trim().replaceAll(',', ''),
            taxCodeId: l.taxCodeId || null,
          })),
        },
        key.current,
        'Supplier invoice posted successfully.',
      );
      onSaved(result.id);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      title="Record supplier invoice"
      subtitle="Services, utilities and other costs without a purchase order. Amounts exclude tax; the tax is added."
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={submit}>
        <div className="pay-head">
          <label className="field">
            <span>Supplier</span>
            <select
              required
              value={supplierId}
              onChange={(e) => {
                setSupplierId(e.target.value);
                touched();
              }}
            >
              <option value="">Choose a supplier…</option>
              {suppliers.map((s) => (
                <option key={s.id} value={s.id}>
                  {text(s.name)}
                </option>
              ))}
            </select>
            {supplier && (
              <em>
                {supplier.tax_registered ? 'Tax-registered' : 'Not tax-registered'} · pays in{' '}
                {text(supplier.payment_days)} days
              </em>
            )}
          </label>
          <label className="field">
            <span>Supplier invoice number</span>
            <input
              required
              maxLength={80}
              placeholder="As printed on the invoice"
              value={reference}
              onChange={(e) => {
                setReference(e.target.value);
                touched();
              }}
            />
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
            <em>Blank: the supplier’s payment days.</em>
          </label>
          <label className="field pay-wide">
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
        <div className="pay-lines" role="group" aria-label="Invoice lines">
          <div className="pay-line head" aria-hidden="true">
            <span />
            <span>Description</span>
            <span>Expense account</span>
            <span>Amount (net)</span>
            <span>Tax code</span>
            <span />
          </div>
          {lines.map((line, index) => {
            const n = index + 1;
            return (
              <div className="pay-line" key={line.key}>
                <span className="pay-line-no">
                  <span className="pay-line-label">Line</span>
                  {n}
                </span>
                <label className="pay-line-wide">
                  <span className="pay-line-label">Description</span>
                  <input
                    required
                    maxLength={200}
                    aria-label={`Line ${n} description`}
                    placeholder="e.g. Electricity, November"
                    value={line.description}
                    onChange={(e) => update(index, { description: e.target.value })}
                  />
                </label>
                <label className="pay-line-wide">
                  <span className="pay-line-label">Expense account</span>
                  <select
                    required
                    aria-label={`Line ${n} expense account`}
                    value={line.account}
                    onChange={(e) => update(index, { account: e.target.value })}
                  >
                    <option value="">Choose an account…</option>
                    {expense.map((a) => (
                      <option key={text(a.code)} value={text(a.code)}>
                        {text(a.code)} · {text(a.name)}
                      </option>
                    ))}
                  </select>
                </label>
                <label>
                  <span className="pay-line-label">Amount (net)</span>
                  <input
                    required
                    inputMode="decimal"
                    autoComplete="off"
                    aria-label={`Line ${n} amount`}
                    placeholder="0.00"
                    value={line.amount}
                    aria-invalid={!!line.amount && toCents(line.amount) === null}
                    onChange={(e) => update(index, { amount: e.target.value })}
                  />
                </label>
                <label>
                  <span className="pay-line-label">Tax code</span>
                  <select
                    aria-label={`Line ${n} tax code`}
                    value={line.taxCodeId}
                    onChange={(e) => update(index, { taxCodeId: e.target.value })}
                  >
                    <option value="">Default</option>
                    {taxOptions.map((o) => (
                      <option key={o.value} value={o.value}>
                        {o.label}
                      </option>
                    ))}
                  </select>
                </label>
                <button
                  type="button"
                  className="icon-button pay-line-remove"
                  aria-label={`Remove line ${n}`}
                  disabled={lines.length === 1}
                  onClick={() => {
                    setLines(lines.filter((_, i) => i !== index));
                    touched();
                  }}
                >
                  <Trash2 size={16} />
                </button>
              </div>
            );
          })}
        </div>
        <div className="pay-actions">
          <button
            className="button secondary small"
            type="button"
            onClick={() => {
              setLines([...lines, blank(lines[lines.length - 1]?.account)]);
              touched();
            }}
          >
            <Plus size={14} />
            Add line
          </button>
          <span className="muted inv-small">Net {formatCents(net)}</span>
        </div>
        <div className="pay-tax">
          <TaxPreview
            supplierId={supplierId}
            date={invoiceDate}
            registered={supplier ? !!supplier.tax_registered : undefined}
            lines={lines.map((l, i) => ({
              lineNo: i + 1,
              quantity: '1',
              unitPrice: toCents(l.amount) === null ? '' : l.amount.replaceAll(',', ''),
              taxCodeId: l.taxCodeId,
            }))}
          />
        </div>
        {error && (
          <div className="form-error" role="alert" style={{ margin: '0 22px 16px' }}>
            {error}
          </div>
        )}
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy || !supplierId}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Post invoice
          </button>
        </div>
      </form>
    </Overlay>
  );
}
