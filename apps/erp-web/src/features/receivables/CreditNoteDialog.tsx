import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay, Table } from '../../components';
import type { Row } from '../../lib/api';
import { fmt, money, text, today } from '../../lib/format';
import { formatCents } from '../accounting/cents';
import { useReceivablesCommand } from './api';
import type { InvoiceDetail } from './api';
import { decimal, entered, serverCents } from './money';
import { Amount } from './shared';

/**
 * Issues a credit note against a posted invoice (`POST /receivables/credit-notes`, finance): an allowance (a net amount
 * per invoice line, never more than is left on the line) or the credit of a customer return posted after the invoice
 * (the server works out the amounts from the returned quantity at the invoiced price). Tax follows each line's code;
 * the credit note never exceeds the invoice's open amount.
 */
export function CreditNoteDialog({
  invoice,
  onClose,
  onSaved,
}: {
  invoice: InvoiceDetail;
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const inv = invoice.invoice;
  const { run, busy } = useReceivablesCommand();
  const key = useRef(crypto.randomUUID());
  const [kind, setKind] = useState<'ALLOWANCE' | 'RETURN'>('ALLOWANCE');
  const [returnId, setReturnId] = useState(text(invoice.returns[0]?.id));
  const [amounts, setAmounts] = useState<Record<string, string>>({});
  const [creditDate, setCreditDate] = useState(today());
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const left = (l: Row) => serverCents(l.net_amount) - serverCents(l.credited_net);
  const lines = invoice.lines.filter((l) => left(l) > 0n);
  let total = 0n;
  let problem = '';
  for (const l of lines) {
    const value = (amounts[l.id] ?? '').trim();
    if (!value) continue;
    const cents = entered(value);
    if (cents === null) problem ||= `Line ${text(l.line_no)}: enter an amount with at most two decimals.`;
    else if (cents > left(l))
      problem ||= `Line ${text(l.line_no)}: at most ${formatCents(left(l))} is left to credit.`;
    else total += cents;
  }

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const allowance = kind === 'ALLOWANCE';
    const body = {
      invoiceId: inv.id,
      kind,
      returnId: allowance ? null : returnId,
      creditDate,
      reason: reason.trim(),
      lines: allowance
        ? lines
            .map((l) => ({ l, cents: entered((amounts[l.id] ?? '').trim()) }))
            .filter((x) => x.cents !== null && x.cents > 0n)
            .map((x) => ({ invoiceLineId: x.l.id, netAmount: decimal(x.cents!), description: null }))
        : [],
    };
    if (allowance && problem) return setError(problem);
    if (allowance && !body.lines.length)
      return setError('Enter the net amount to credit on at least one line.');
    if (!allowance && !returnId) return setError('Choose the customer return to credit.');
    setError('');
    try {
      const saved = await run<Row>(
        '/receivables/credit-notes',
        body,
        key.current,
        `Credit note posted successfully on ${text(inv.number)}.`,
      );
      onSaved(saved.id);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      title={`Credit note on ${text(inv.number)}`}
      subtitle={`${text(inv.customer)} · open ${money(inv.open_amount)}. A credit note is posted when issued and cannot be more than the open amount.`}
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={submit}>
        <div className="acc-reason">
          {invoice.returns.length > 0 && (
            <div className="inv-segmented" role="group" aria-label="Credit note kind">
              {(
                [
                  ['ALLOWANCE', 'Price or quantity allowance'],
                  ['RETURN', 'Customer return'],
                ] as const
              ).map(([value, label]) => (
                <button
                  key={value}
                  type="button"
                  className={kind === value ? 'active' : ''}
                  aria-pressed={kind === value}
                  onClick={() => setKind(value)}
                >
                  {label}
                </button>
              ))}
            </div>
          )}
          {kind === 'ALLOWANCE' ? (
            lines.length ? (
              <>
                <Table
                  rows={lines}
                  compact
                  label="Invoice lines to credit"
                  pageSize={lines.length}
                  columns={[
                    {
                      label: 'Line',
                      render: (l) => (
                        <div className="cell-stack">
                          <strong>{text(l.description)}</strong>
                          <span>
                            Line {text(l.line_no)} · {text(l.tax_code) || 'untaxed'}
                          </span>
                        </div>
                      ),
                    },
                    { label: 'Net invoiced', render: (l) => <Amount value={l.net_amount} dash={false} /> },
                    {
                      label: 'Left to credit',
                      render: (l) => <span className="acc-amount">{formatCents(left(l))}</span>,
                    },
                    {
                      label: 'Credit (net)',
                      render: (l) => (
                        <input
                          className="rcv-input"
                          inputMode="decimal"
                          autoComplete="off"
                          placeholder="0.00"
                          aria-label={`Net amount to credit on line ${text(l.line_no)}`}
                          value={amounts[l.id] ?? ''}
                          aria-invalid={
                            !!amounts[l.id]?.trim() &&
                            (entered(amounts[l.id].trim()) === null ||
                              entered(amounts[l.id].trim())! > left(l))
                          }
                          onChange={(e) => setAmounts((prev) => ({ ...prev, [l.id]: e.target.value }))}
                        />
                      ),
                    },
                  ]}
                />
                <div className="acc-balance-bar rcv-totals">
                  <span>
                    Net to credit <strong>{formatCents(total)}</strong>
                  </span>
                  <span className="muted">
                    Tax is added with each line’s tax code (rate of the invoice date).
                  </span>
                </div>
              </>
            ) : (
              <p className="muted inv-small">Every line of this invoice is fully credited.</p>
            )
          ) : (
            <fieldset className="rcv-returns">
              <legend>Return to credit</legend>
              {invoice.returns.map((r) => (
                <label key={r.id} className="rcv-return">
                  <input
                    type="radio"
                    name="return"
                    value={r.id}
                    checked={returnId === r.id}
                    onChange={() => setReturnId(r.id)}
                  />
                  <span>
                    <strong>{text(r.number)}</strong> · {fmt(r.quantity, 3)} {text(r.uom)} of line{' '}
                    {text(r.line_no)} ({text(r.description)}) · net {money(r.credit_amount)} already reversed
                  </span>
                </label>
              ))}
              <em className="muted inv-small">
                The credit note credits the returned quantity at the invoiced price with its tax; only the tax
                and any price difference are posted, because the return already reversed the net.
              </em>
            </fieldset>
          )}
          <div className="rcv-form-row">
            <label className="field">
              <span>Credit note date</span>
              <input
                type="date"
                required
                min={text(inv.invoice_date)}
                max={today()}
                value={creditDate}
                onChange={(e) => setCreditDate(e.target.value)}
              />
              <em>On or after the invoice date, in an open period.</em>
            </label>
            <label className="field">
              <span>Reason</span>
              <textarea
                rows={2}
                required
                minLength={5}
                maxLength={400}
                value={reason}
                onChange={(e) => setReason(e.target.value)}
                placeholder="e.g. Price allowance agreed for scuffed cartons"
              />
            </label>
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
          <button className="button primary" disabled={busy || (kind === 'ALLOWANCE' && !lines.length)}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Post credit note
          </button>
        </div>
      </form>
    </Overlay>
  );
}
