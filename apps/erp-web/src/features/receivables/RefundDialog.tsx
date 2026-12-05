import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay } from '../../components';
import type { Row } from '../../lib/api';
import { date, money, text, today } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { METHODS, POSTERS, useOpenItems, usePostableAccounts, useReceivablesCommand } from './api';
import { decimal, serverCents } from './money';
import { amountProblem } from './settlement';

/**
 * Pays back (part of) a receipt's unapplied advance (`POST /receivables/refunds`): Dr customer advances / Cr the bank or
 * cash account it is paid from, never more than the advance left, dated on or after the receipt. Opened from a receipt
 * (`receipt`) or from a customer's statement (`customerId`: choose one of its receipts with an advance).
 */
export function RefundDialog({
  receipt,
  customerId,
  onClose,
  onSaved,
}: {
  receipt?: Row;
  customerId?: string;
  onClose: () => void;
  onSaved?: (refund: Row) => void;
}) {
  const { can } = useWorkspace();
  const { run, busy } = useReceivablesCommand();
  const key = useRef(crypto.randomUUID());
  const openItems = useOpenItems(receipt ? '' : (customerId ?? ''));
  const choices = receipt ? [receipt] : (openItems.data?.receipts ?? []);
  const [receiptId, setReceiptId] = useState(text(receipt?.id));
  const chosen = choices.find((r) => r.id === receiptId) ?? (choices.length === 1 ? choices[0] : undefined);
  const advance = chosen?.unallocated_amount;
  const [amount, setAmount] = useState(receipt ? decimal(serverCents(receipt.unallocated_amount)) : '');
  const [refundDate, setRefundDate] = useState(today());
  const [method, setMethod] = useState('BANK_TRANSFER');
  const [account, setAccount] = useState(text(receipt?.settlement_account) || 'BANK');
  const [reference, setReference] = useState('');
  const [notes, setNotes] = useState('');
  const [error, setError] = useState('');
  const accounts = usePostableAccounts('ASSET', can(...POSTERS)).filter(
    (a) => a.code !== 'ACCOUNTS_RECEIVABLE',
  );
  const problem = chosen ? amountProblem(amount, advance, 'is left as an advance on this receipt') : '';

  // Opened from a statement: propose the whole advance of the (first) receipt chosen.
  const proposed = useRef(!!receipt);
  useEffect(() => {
    if (proposed.current || !chosen) return;
    proposed.current = true;
    setAmount(decimal(serverCents(chosen.unallocated_amount)));
    setAccount(text(chosen.settlement_account) || 'BANK');
  }, [chosen]);

  function choose(id: string) {
    setReceiptId(id);
    const next = choices.find((r) => r.id === id);
    if (next) {
      setAmount(decimal(serverCents(next.unallocated_amount)));
      setAccount(text(next.settlement_account) || 'BANK');
    }
  }

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (!chosen) return setError('Choose the receipt whose advance is paid back.');
    if (problem) return setError(problem);
    setError('');
    try {
      const saved = await run<Row>(
        '/receivables/refunds',
        {
          receiptId: chosen.id,
          refundDate,
          amount: amount.trim().replaceAll(',', ''),
          method,
          settlementAccount: account || null,
          reference: reference.trim() || null,
          notes: notes.trim() || null,
        },
        key.current,
        `${text(chosen.number)}: refund recorded successfully.`,
      );
      onSaved?.(saved);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const minDate = text(chosen?.receipt_date);
  return (
    <Overlay
      title="Refund a customer advance"
      subtitle="Posted when recorded: Dr customer advances / Cr the account it is paid from. The customer owes the refunded amount back to its balance."
      onClose={() => !busy && onClose()}
    >
      <QueryState
        pending={!receipt && openItems.isPending}
        error={receipt ? null : openItems.error}
        retry={() => openItems.refetch()}
      >
        {!choices.length ? (
          <Empty
            title="No advance to refund"
            body="This customer has no posted receipt with an unapplied amount left."
          />
        ) : (
          <form onSubmit={submit}>
            <div className="acc-reason">
              <div className="rcv-form-grid">
                <label className="field" style={{ gridColumn: '1 / -1' }}>
                  <span>From the advance of</span>
                  {receipt ? (
                    <input readOnly value={`${text(receipt.number)} · ${date(receipt.receipt_date)}`} />
                  ) : (
                    <select required value={chosen?.id ?? ''} onChange={(e) => choose(e.target.value)}>
                      {choices.length > 1 && <option value="">Choose a receipt…</option>}
                      {choices.map((r) => (
                        <option key={r.id} value={r.id}>
                          {text(r.number)} · {date(r.receipt_date)} · {money(r.unallocated_amount)} left
                        </option>
                      ))}
                    </select>
                  )}
                  {chosen && <em>Advance left {money(advance)}</em>}
                </label>
                <label className="field">
                  <span>Refund date</span>
                  <input
                    type="date"
                    required
                    min={minDate || undefined}
                    max={today()}
                    value={refundDate}
                    onChange={(e) => setRefundDate(e.target.value)}
                  />
                  <em>On or after the receipt, in an open period.</em>
                </label>
                <label className="field">
                  <span>Amount refunded</span>
                  <input
                    required
                    inputMode="decimal"
                    autoComplete="off"
                    placeholder="0.00"
                    value={amount}
                    aria-invalid={!!amount && !!problem}
                    onChange={(e) => setAmount(e.target.value)}
                  />
                  {amount && problem && <em className="rcv-overdue">{problem}</em>}
                </label>
                <label className="field">
                  <span>Method</span>
                  <select value={method} onChange={(e) => setMethod(e.target.value)}>
                    {Object.entries(METHODS).map(([value, label]) => (
                      <option key={value} value={value}>
                        {label}
                      </option>
                    ))}
                  </select>
                </label>
                <label className="field">
                  <span>Paid from</span>
                  <select value={account} onChange={(e) => setAccount(e.target.value)}>
                    {!accounts.some((a) => a.code === account) && <option value={account}>{account}</option>}
                    {accounts.map((a) => (
                      <option key={a.id} value={a.code}>
                        {a.code} · {a.name}
                      </option>
                    ))}
                  </select>
                </label>
                <label className="field" style={{ gridColumn: '1 / -1' }}>
                  <span>Reference</span>
                  <input
                    maxLength={80}
                    placeholder="Transfer or cheque number"
                    value={reference}
                    onChange={(e) => setReference(e.target.value)}
                  />
                </label>
              </div>
              <label className="field">
                <span>Notes</span>
                <textarea rows={2} maxLength={400} value={notes} onChange={(e) => setNotes(e.target.value)} />
              </label>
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
              <button className="button primary" disabled={busy || !chosen}>
                {busy && <LoaderCircle className="spin" size={15} />}
                Record refund
              </button>
            </div>
          </form>
        )}
      </QueryState>
    </Overlay>
  );
}
