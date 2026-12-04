import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Info, LoaderCircle } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import type { Row, Value } from '../../lib/api';
import { date, money, text, today } from '../../lib/format';
import { useReceivablesCommand } from './api';
import { decimal, serverCents } from './money';
import { amountProblem, needsApproval, NO_TAX_RELIEF, policyText, useWriteOffPolicy } from './settlement';

/**
 * Writes off (part of) the open amount of a posted invoice (`POST /receivables/write-offs`, then `/submit`), or edits a
 * draft write-off (`POST /receivables/write-offs/{id}`). `available` is what the invoice has open to write off, less
 * the other write-offs waiting on it. Below the CUSTOMER_WRITE_OFF threshold a submitted write-off posts at once; above
 * it a second person approves it.
 */
export function WriteOffDialog({
  invoice,
  writeOff,
  available,
  onClose,
  onSaved,
}: {
  /** Create: the invoice (`id`, `number`, `customer`, `invoice_date`). */
  invoice?: Row;
  /** Edit: the draft write-off (with `invoice_id`, `invoice_number`, `invoice_date`). */
  writeOff?: Row;
  available: Value;
  onClose: () => void;
  onSaved?: (writeOff: Row) => void;
}) {
  const { notify } = useWorkspace();
  const { run, busy } = useReceivablesCommand();
  const policy = useWriteOffPolicy().data;
  const createKey = useRef(crypto.randomUUID());
  const submitKey = useRef(crypto.randomUUID());
  const [amount, setAmount] = useState(
    writeOff ? decimal(serverCents(writeOff.amount)) : decimal(serverCents(available)),
  );
  const [writeOffDate, setWriteOffDate] = useState(writeOff ? text(writeOff.write_off_date) : today());
  const [reason, setReason] = useState(text(writeOff?.reason));
  const [error, setError] = useState('');
  // Once saved, a retry (say after a refused submit) edits the same draft rather than creating another.
  const [draftId, setDraftId] = useState(text(writeOff?.id));
  const invoiceId = text(writeOff ? writeOff.invoice_id : invoice?.id);
  const number = text(writeOff ? writeOff.invoice_number : invoice?.number);
  const invoiceDate = text(writeOff ? writeOff.invoice_date : invoice?.invoice_date);
  const problem = amountProblem(amount, available, `is open to write off on ${number}`);
  const approval = !problem && needsApproval(policy, amount.trim().replaceAll(',', ''));

  async function save(submit: boolean) {
    if (problem) return setError(problem);
    if (reason.trim().length < 5) return setError('Give a reason of at least 5 characters.');
    setError('');
    const body = {
      invoiceId,
      writeOffDate,
      amount: amount.trim().replaceAll(',', ''),
      reason: reason.trim(),
    };
    try {
      const saved = await run<Row>(
        draftId ? `/receivables/write-offs/${draftId}` : '/receivables/write-offs',
        body,
        createKey.current,
      );
      createKey.current = crypto.randomUUID();
      setDraftId(text(saved.id));
      if (!submit) {
        notify(`${text(saved.number)} ${writeOff ? 'saved' : 'saved as a draft'} successfully.`);
      } else {
        const result = await run<Row>(
          `/receivables/write-offs/${text(saved.id)}/submit`,
          {},
          submitKey.current,
        );
        notify(
          result.status === 'POSTED'
            ? `${text(saved.number)} posted successfully (within the approval policy).`
            : `${text(saved.number)} submitted successfully; a second authorized person must approve it.`,
        );
      }
      onSaved?.(saved);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  function onSubmit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    void save(!writeOff);
  }

  return (
    <Overlay
      title={writeOff ? `Edit ${text(writeOff.number)}` : `Write off ${number}`}
      subtitle={`${text(writeOff ? writeOff.customer : invoice?.customer)} · ${money(available)} open to write off`}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={onSubmit}>
        <div className="acc-reason">
          <div className="rcv-form-grid">
            <label className="field">
              <span>Write-off date</span>
              <input
                type="date"
                required
                min={invoiceDate || undefined}
                max={today()}
                value={writeOffDate}
                onChange={(e) => setWriteOffDate(e.target.value)}
              />
              <em>On or after the invoice ({date(invoiceDate)}) and its latest payment or credit.</em>
            </label>
            <label className="field">
              <span>Amount written off</span>
              <input
                required
                inputMode="decimal"
                autoComplete="off"
                placeholder="0.00"
                value={amount}
                aria-invalid={!!amount && !!problem}
                onChange={(e) => setAmount(e.target.value)}
              />
              {amount && problem ? (
                <em className="rcv-overdue">{problem}</em>
              ) : (
                <em>
                  {approval
                    ? 'Above the approval threshold: a second person approves it before it posts.'
                    : 'Within the approval policy: it posts when submitted.'}
                </em>
              )}
            </label>
          </div>
          <label className="field">
            <span>Reason</span>
            <textarea
              rows={3}
              required
              minLength={5}
              maxLength={400}
              value={reason}
              placeholder="Why the amount cannot be collected"
              onChange={(e) => setReason(e.target.value)}
            />
            <em>
              At least 5 characters. Kept with the write-off, on the customer statement and in the audit
              trail.
            </em>
          </label>
          <div className="acc-policy rcv-policy">
            <Info size={16} />
            <div>
              <p>{NO_TAX_RELIEF}</p>
              {policy && (
                <p>
                  <strong>Approval policy: </strong>
                  {policyText(policy)}
                </p>
              )}
            </div>
          </div>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <span className="grow" />
          {!writeOff && (
            <button
              type="button"
              className="button secondary"
              disabled={busy}
              onClick={() => void save(false)}
            >
              Save draft
            </button>
          )}
          <button className="button primary" disabled={busy}>
            {busy && <LoaderCircle className="spin" size={15} />}
            {writeOff ? 'Save changes' : approval ? 'Submit for approval' : 'Write off'}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
