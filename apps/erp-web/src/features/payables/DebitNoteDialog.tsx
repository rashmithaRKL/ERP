import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import type { Row } from '../../lib/api';
import { money, text, today } from '../../lib/format';
import { toCents } from '../accounting/cents';
import { codeOptions, useTaxCodes } from '../tax/api';
import { usePayablesCommand } from './api';

/**
 * A price allowance (debit note) against a posted invoice: the net amount, the tax follows the invoice's tax code (or a
 * chosen purchase code), and the total can never be more than the invoice's open amount.
 */
export function DebitNoteDialog({ invoice, onClose }: { invoice: Row; onClose: () => void }) {
  const { run, busy } = usePayablesCommand();
  const codes = useTaxCodes();
  const key = useRef(crypto.randomUUID());
  const [error, setError] = useState('');
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const v = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<string, string>;
    if (!toCents(v.amount)) return setError('Enter the allowance in rupees and cents (for example 250.00).');
    setError('');
    try {
      await run(
        `/payables/invoices/${invoice.id}/debit-notes`,
        {
          amount: v.amount.replaceAll(',', ''),
          reason: v.reason.trim(),
          supplierReference: v.supplierReference.trim() || null,
          noteDate: v.noteDate || null,
          taxCodeId: v.taxCodeId || null,
        },
        key.current,
        'Debit note posted successfully.',
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={`Debit note · ${text(invoice.number)}`}
      subtitle={`A price allowance from ${text(invoice.supplier)}. ${money(invoice.open_amount)} is still open on supplier invoice ${text(invoice.supplier_reference)}.`}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          <label className="field">
            <span>Allowance (net of tax)</span>
            <input name="amount" required inputMode="decimal" autoComplete="off" placeholder="0.00" />
            <em>Tax is credited on top at the invoice’s rate.</em>
          </label>
          <label className="field">
            <span>Debit note date</span>
            <input name="noteDate" type="date" defaultValue={today()} min={text(invoice.invoice_date)} />
          </label>
          <label className="field">
            <span>
              Supplier credit note number<small>Optional</small>
            </span>
            <input name="supplierReference" maxLength={80} />
          </label>
          <label className="field">
            <span>
              Tax code<small>Optional</small>
            </span>
            <select name="taxCodeId" defaultValue="">
              <option value="">The invoice’s code</option>
              {codeOptions(codes.data?.items ?? [], 'PURCHASES').map((o) => (
                <option key={o.value} value={o.value}>
                  {o.label}
                </option>
              ))}
            </select>
          </label>
          <label className="field purchase-wide-field">
            <span>Reason</span>
            <textarea
              name="reason"
              rows={2}
              required
              maxLength={400}
              placeholder="e.g. Late delivery allowance"
            />
          </label>
          {error && (
            <div className="form-error purchase-wide-field" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Post debit note
          </button>
        </div>
      </form>
    </Overlay>
  );
}
