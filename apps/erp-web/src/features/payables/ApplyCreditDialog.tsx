import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import type { Row } from '../../lib/api';
import { date, money, text } from '../../lib/format';
import { formatCents, toCents } from '../accounting/cents';
import { allocateOldestFirst, centsText, decimalCents, useOpenInvoices, usePayablesCommand } from './api';

export type Credit = {
  kind: 'advance' | 'note';
  id: string;
  number: string;
  supplierId: string;
  supplier: string;
  open: unknown;
};

/**
 * Applies an open supplier credit to open invoices of the same supplier: a posted payment's advance (posts Dr accounts
 * payable / Cr supplier advances) or the rest of a debit note (no posting: both sides are in payables).
 */
export function ApplyCreditDialog({ credit, onClose }: { credit: Credit; onClose: () => void }) {
  const { run, busy } = usePayablesCommand();
  const key = useRef(crypto.randomUUID());
  const open = useOpenInvoices(credit.supplierId);
  const invoices: Row[] = (open.data?.items ?? []).map((i) => ({ ...i, available: i.open_amount }));
  const [values, setValues] = useState<Record<string, string>>();
  const [error, setError] = useState('');
  const allocations =
    values ?? (open.data ? allocateOldestFirst(centsText(decimalCents(credit.open)), invoices) : {});
  const total = Object.values(allocations).reduce((s, v) => s + (toCents(v) ?? 0n), 0n);
  const available = decimalCents(credit.open);
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const lines = Object.entries(allocations).filter(([, v]) => (toCents(v) ?? 0n) > 0n);
    if (!lines.length) return setError('Enter an amount for at least one invoice.');
    if (total > available) return setError('The amounts are more than the credit that is open.');
    setError('');
    try {
      await run(
        credit.kind === 'advance'
          ? `/payables/payments/${credit.id}/apply`
          : `/payables/debit-notes/${credit.id}/apply`,
        {
          allocations: lines.map(([invoiceId, amount]) => ({
            invoiceId,
            amount: amount.replaceAll(',', ''),
          })),
        },
        key.current,
        `${formatCents(total)} of ${credit.number} applied successfully.`,
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={`Apply ${credit.kind === 'advance' ? 'advance' : 'debit note'} ${credit.number}`}
      subtitle={`${money(credit.open)} of ${credit.supplier}'s credit is open. ${
        credit.kind === 'advance'
          ? 'Applying it moves the amount from supplier advances to payables.'
          : 'Applying it settles invoices; nothing new is posted.'
      }`}
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={submit}>
        <div className="pay-alloc" role="group" aria-label="Invoices to settle" style={{ marginTop: 18 }}>
          <div className="pay-alloc-row head" aria-hidden="true">
            <span />
            <span>Invoice</span>
            <span>Due</span>
            <span>Open</span>
            <span>Apply</span>
          </div>
          {open.isPending ? (
            <p className="pay-alloc-empty" role="status">
              <LoaderCircle className="spin" size={14} /> Loading open invoices…
            </p>
          ) : !invoices.length ? (
            <p className="pay-alloc-empty">This supplier has no open invoices to apply the credit to.</p>
          ) : (
            invoices.map((inv) => {
              const value = allocations[inv.id] ?? '';
              const bad =
                !!value && (toCents(value) === null || toCents(value)! > decimalCents(inv.open_amount));
              return (
                <div className="pay-alloc-row" key={inv.id}>
                  <span />
                  <span className="cell-stack">
                    <strong>{text(inv.number)}</strong>
                    <span>{text(inv.supplier_reference)}</span>
                  </span>
                  <span className={`pay-hide-phone ${inv.overdue ? 'pay-overdue' : ''}`}>
                    {date(inv.due_date)}
                  </span>
                  <span className="acc-amount pay-hide-phone">{money(inv.open_amount)}</span>
                  <input
                    inputMode="decimal"
                    autoComplete="off"
                    placeholder="0.00"
                    aria-label={`Amount to apply to ${text(inv.number)}`}
                    aria-invalid={bad || undefined}
                    value={value}
                    onChange={(e) => {
                      setValues({ ...allocations, [inv.id]: e.target.value });
                      key.current = crypto.randomUUID();
                    }}
                  />
                </div>
              );
            })
          )}
        </div>
        <div className="pay-summary" aria-live="polite">
          <span>
            Applying <strong>{formatCents(total)}</strong>
          </span>
          <span>
            Left open <strong>{formatCents(available - total)}</strong>
          </span>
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
          <button className="button primary" disabled={busy || !invoices.length}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Apply
          </button>
        </div>
      </form>
    </Overlay>
  );
}
