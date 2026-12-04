import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { money, text, today } from '../../lib/format';
import { toCents } from '../accounting/cents';
import { centsText, decimalCents, METHOD_LABELS, usePayablesAccounts, usePayablesCommand } from './api';

/** The credit a refund gives back: a posted payment's open advance or the open rest of a debit note. */
export type RefundSource = {
  kind: 'advance' | 'note';
  id: string;
  number: string;
  supplier: string;
  /** What is open on the credit. */
  open: unknown;
  /** For a debit note: what the supplier owes us overall (open credits less open invoices), when known. */
  owesUs?: unknown;
  /** The credit's own date: a refund is never dated before it. */
  date?: unknown;
};

/**
 * Records money a supplier paid back (`POST /payables/refunds`, V48): of an advance (posts Dr the bank or cash account
 * / Cr supplier advances) or of a debit note's rest while the supplier owes us (Dr bank / Cr accounts payable). Never
 * more than what is open; the server re-checks it.
 */
export function RefundDialog({
  source,
  onClose,
  onSaved,
}: {
  source: RefundSource;
  onClose: () => void;
  onSaved?: (id: string) => void;
}) {
  const { run, busy } = usePayablesCommand();
  const accounts = usePayablesAccounts();
  const key = useRef(crypto.randomUUID());
  const [error, setError] = useState('');
  const open = decimalCents(source.open);
  const limit =
    source.kind === 'note' && source.owesUs !== undefined
      ? (() => {
          const owes = decimalCents(source.owesUs);
          return owes < open ? (owes > 0n ? owes : 0n) : open;
        })()
      : open;
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const v = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<string, string>;
    const cents = toCents(v.amount);
    if (!cents || cents <= 0n)
      return setError('Enter the amount received in rupees and cents (for example 2500.00).');
    if (cents > limit) return setError(`At most ${money(centsText(limit))} can be refunded.`);
    setError('');
    try {
      const result = await run<{ id: string; number: string }>(
        '/payables/refunds',
        {
          paymentId: source.kind === 'advance' ? source.id : null,
          debitNoteId: source.kind === 'note' ? source.id : null,
          refundDate: v.refundDate,
          amount: v.amount.replaceAll(',', ''),
          method: v.method,
          settlementAccount: v.settlementAccount,
          reference: v.reference.trim() || null,
          notes: v.notes.trim() || null,
        },
        key.current,
        `Refund of ${money(v.amount.replaceAll(',', ''))} from ${source.supplier} recorded successfully.`,
      );
      onClose();
      onSaved?.(result.id);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  const advance = source.kind === 'advance';
  return (
    <Overlay
      title={`Refund received · ${source.number}`}
      subtitle={`${source.supplier} pays back ${advance ? 'part of an advance' : 'the rest of a debit note'}. ${money(
        centsText(limit),
      )} can be refunded; it posts to the account it was received into and ${
        advance ? 'reduces the supplier advance' : 'closes the supplier’s debit balance'
      }.`}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          <label className="field">
            <span>Amount received</span>
            <input
              name="amount"
              required
              inputMode="decimal"
              autoComplete="off"
              placeholder="0.00"
              defaultValue={limit > 0n ? centsText(limit) : ''}
            />
            <em>At most {money(centsText(limit))}.</em>
          </label>
          <label className="field">
            <span>Date received</span>
            <input
              name="refundDate"
              type="date"
              required
              defaultValue={today()}
              max={today()}
              min={text(source.date).substring(0, 10) || undefined}
            />
          </label>
          <label className="field">
            <span>Method</span>
            <select name="method" defaultValue="BANK_TRANSFER">
              {Object.entries(METHOD_LABELS).map(([value, label]) => (
                <option key={value} value={value}>
                  {label}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>Received into</span>
            <select name="settlementAccount" defaultValue="BANK">
              {(accounts.data?.settlement ?? [{ id: 'BANK', code: 'BANK', name: 'Bank' }]).map((a) => (
                <option key={text(a.code)} value={text(a.code)}>
                  {text(a.code)} · {text(a.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>
              Reference<small>Optional</small>
            </span>
            <input name="reference" maxLength={80} placeholder="Bank reference or cheque number" />
          </label>
          <label className="field pay-wide">
            <span>
              Notes<small>Optional</small>
            </span>
            <textarea name="notes" rows={2} maxLength={400} />
          </label>
          {error && (
            <div className="form-error pay-wide" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy || limit <= 0n}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Record refund
          </button>
        </div>
      </form>
    </Overlay>
  );
}
