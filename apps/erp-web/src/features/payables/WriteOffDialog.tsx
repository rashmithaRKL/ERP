import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { money, num, text, today } from '../../lib/format';
import { toCents } from '../accounting/cents';
import { centsText, decimalCents, usePayablesCommand, useWriteOffPolicy } from './api';

/** What a new write-off clears: an invoice's open remainder or a posted payment's unused advance. */
export type WriteOffTarget = {
  kind: 'INVOICE' | 'ADVANCE';
  id: string;
  number: string;
  supplier: string;
  /** What may be written off (an invoice: open less what draft and submitted payments plan). */
  open: unknown;
  /** The document's own date: a write-off is never dated before it. */
  date?: unknown;
};

/**
 * Creates a supplier write-off (`POST /payables/write-offs`, submitted at once) or edits one returned to draft
 * (`POST /payables/write-offs/{id}`). An invoice remainder posts Dr accounts payable / Cr payables write-off income, an
 * unused advance Dr supplier advance loss / Cr supplier advances; above the SUPPLIER_WRITE_OFF threshold it waits for a
 * second person's approval. Input tax is not changed.
 */
export function WriteOffDialog({
  target,
  editing,
  onClose,
  onSaved,
}: {
  target: WriteOffTarget;
  /** A DRAFT write-off to edit (its id, amount, date and reason). */
  editing?: { id: string; amount: unknown; writeOffDate: unknown; reason: unknown };
  onClose: () => void;
  onSaved?: (id: string) => void;
}) {
  const { notify } = useWorkspace();
  const { run, busy } = usePayablesCommand();
  const policy = useWriteOffPolicy().data;
  const key = useRef(crypto.randomUUID());
  const [amount, setAmount] = useState(editing ? text(editing.amount) : centsText(decimalCents(target.open)));
  const [error, setError] = useState('');
  const limit = decimalCents(target.open);
  const cents = toCents(amount);
  const needsApproval =
    !!policy?.approvalRequired &&
    (policy.amountThreshold === null ||
      policy.amountThreshold === undefined ||
      policy.amountThreshold === '' ||
      (cents !== null && Number(centsText(cents)) > num(policy.amountThreshold)));
  const invoice = target.kind === 'INVOICE';
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const v = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<string, string>;
    if (!cents || cents <= 0n) return setError('Enter the amount to write off in rupees and cents.');
    if (!editing && cents > limit)
      return setError(`At most ${money(centsText(limit))} is open to write off.`);
    setError('');
    try {
      const body = {
        amount: centsText(cents),
        writeOffDate: v.writeOffDate || null,
        reason: v.reason.trim(),
      };
      const result = editing
        ? await run<{ id: string; status: string; number: string }>(
            `/payables/write-offs/${editing.id}`,
            body,
            key.current,
            'Write-off draft saved successfully; submit it again for approval.',
          )
        : await run<{ id: string; status: string; number: string }>(
            '/payables/write-offs',
            {
              kind: target.kind,
              invoiceId: invoice ? target.id : null,
              paymentId: invoice ? null : target.id,
              ...body,
            },
            key.current,
          );
      if (!editing)
        notify(
          result.status === 'POSTED'
            ? `${result.number} posted successfully (within the approval policy).`
            : `${result.number} submitted successfully; a second authorized person must approve it.`,
        );
      onClose();
      onSaved?.(result.id);
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={`${editing ? 'Edit write-off' : 'Write off'} · ${target.number}`}
      subtitle={
        invoice
          ? `Clears what ${target.supplier} will not be paid on this invoice: it posts as payables write-off income and the invoice settles. Input tax is not changed.`
          : `Clears an advance ${target.supplier} will not return or deliver against: it posts as a supplier advance loss.`
      }
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          <label className="field">
            <span>Amount to write off</span>
            <input
              name="amount"
              required
              inputMode="decimal"
              autoComplete="off"
              value={amount}
              onChange={(e) => setAmount(e.target.value)}
            />
            <em>
              {money(centsText(limit))}{' '}
              {invoice ? 'open and not planned on a payment' : 'of the advance is open'}.
            </em>
          </label>
          <label className="field">
            <span>Write-off date</span>
            <input
              name="writeOffDate"
              type="date"
              required
              defaultValue={editing ? text(editing.writeOffDate).substring(0, 10) : today()}
              max={today()}
              min={text(target.date).substring(0, 10) || undefined}
            />
            <em>The posting date, in an open period.</em>
          </label>
          <label className="field pay-wide">
            <span>Reason</span>
            <textarea
              name="reason"
              rows={2}
              required
              maxLength={400}
              defaultValue={editing ? text(editing.reason) : ''}
              placeholder={
                invoice ? 'e.g. Supplier rounded its remittance advice' : 'e.g. Supplier ceased trading'
              }
            />
          </label>
          {policy && (
            <p className="muted inv-small pay-wide" role="status">
              {needsApproval
                ? 'Above the approval threshold: a second person (who did not create or submit it) approves before it posts.'
                : 'Within the approval policy: it posts as soon as it is submitted.'}
            </p>
          )}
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
          <button className="button primary" disabled={busy}>
            {busy && <LoaderCircle className="spin" size={15} />}
            {editing ? 'Save draft' : needsApproval ? 'Submit for approval' : 'Write off'}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
