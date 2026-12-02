import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { CircleAlert, Info, LoaderCircle } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { date, money, text, today } from '../../lib/format';
import { formatCents, toCents } from '../accounting/cents';
import {
  centsText,
  decimalCents,
  METHOD_LABELS,
  PAYABLES,
  qs,
  suppliersOf,
  usePayablesAccounts,
  usePayablesCommand,
} from './api';
import type { Proposal } from './api';

/** `yyyy-mm-dd` of `iso` plus `days`. */
const addDays = (iso: string, days: number) => {
  const d = new Date(`${iso}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().substring(0, 10);
};

/**
 * Payment run: the proposal (`GET /payables/payment-runs/proposal`: open invoices due by a date that no other payment
 * plans, per supplier, optionally one supplier and an invoice amount range) is reviewed (untick invoices, pay part of
 * one) and becomes one draft payment per supplier (`POST /payables/payment-runs`). Each payment is then submitted and
 * approved like any other.
 */
export function PaymentRunDialog({
  onClose,
  onSaved,
}: {
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const data = useStateData();
  const { notify } = useWorkspace();
  const suppliers = suppliersOf(data.partners);
  const accounts = usePayablesAccounts();
  const { run, busy } = usePayablesCommand();
  const key = useRef(crypto.randomUUID());
  const [dueBy, setDueBy] = useState(addDays(today(), 7));
  const [supplierId, setSupplierId] = useState('');
  const [minAmount, setMinAmount] = useState('');
  const [maxAmount, setMaxAmount] = useState('');
  const [paymentDate, setPaymentDate] = useState(today());
  const [method, setMethod] = useState('BANK_TRANSFER');
  const [account, setAccount] = useState('BANK');
  const [notes, setNotes] = useState('');
  const filters = { dueBy, supplierId, minAmount: minAmount.trim(), maxAmount: maxAmount.trim() };
  const signature = JSON.stringify(filters);
  // Amounts typed for the current proposal; reset whenever its filters change.
  const [edits, setEdits] = useState<{ signature: string; values: Record<string, string> }>({
    signature,
    values: {},
  });
  const proposal = useQuery({
    queryKey: [PAYABLES, 'proposal', filters],
    queryFn: () => request<Proposal>(`/payables/payment-runs/proposal${qs(filters)}`),
    enabled: !!dueBy,
    placeholderData: keepPreviousData,
  });
  const [error, setError] = useState('');
  const touched = () => {
    key.current = crypto.randomUUID();
  };
  const groups = proposal.data?.suppliers ?? [];
  const values = edits.signature === signature ? edits.values : {};
  const amountOf = (inv: { id: string; available?: unknown }) =>
    values[inv.id] ?? centsText(decimalCents(inv.available));
  const setAmount = (id: string, value: string) => {
    setEdits({ signature, values: { ...values, [id]: value } });
    touched();
  };
  const invalid = groups.flatMap((g) =>
    g.invoices.filter((inv) => {
      const v = amountOf(inv);
      if (!v) return false;
      const c = toCents(v);
      return c === null || c > decimalCents(inv.available);
    }),
  );
  const supplierTotal = (g: Proposal['suppliers'][number]) =>
    g.invoices.reduce((s, inv) => s + (toCents(amountOf(inv)) ?? 0n), 0n);
  const total = groups.reduce((s, g) => s + supplierTotal(g), 0n);
  const payments = groups
    .map((g) => ({
      supplierId: g.supplierId,
      allocations: g.invoices
        .filter((inv) => (toCents(amountOf(inv)) ?? 0n) > 0n)
        .map((inv) => ({ invoiceId: inv.id, amount: amountOf(inv).replaceAll(',', '') })),
    }))
    .filter((p) => p.allocations.length);

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (invalid.length)
      return setError(`Check the amount for ${text(invalid[0].number)}: it is more than is open to pay.`);
    if (!payments.length) return setError('Choose at least one invoice to pay.');
    setError('');
    try {
      const result = await run<{ id: string; number: string; payments: unknown[] }>(
        '/payables/payment-runs',
        {
          dueBy,
          paymentDate,
          method,
          settlementAccount: account,
          supplierId: supplierId || null,
          minAmount: filters.minAmount || null,
          maxAmount: filters.maxAmount || null,
          notes: notes.trim() || null,
          payments,
        },
        key.current,
      );
      notify(
        `${result.number} created successfully: ${result.payments.length} draft ${
          result.payments.length === 1 ? 'payment' : 'payments'
        } to submit for approval.`,
      );
      onSaved(result.id);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      title="New payment run"
      subtitle="Choose what falls due, review it, and create one draft payment per supplier. Each payment is then submitted and approved."
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={submit}>
        <div className="pay-head">
          <label className="field">
            <span>Invoices due by</span>
            <input
              required
              type="date"
              value={dueBy}
              onChange={(e) => {
                setDueBy(e.target.value);
                touched();
              }}
            />
          </label>
          <label className="field">
            <span>
              Supplier<small>Optional</small>
            </span>
            <select
              value={supplierId}
              onChange={(e) => {
                setSupplierId(e.target.value);
                touched();
              }}
            >
              <option value="">All suppliers</option>
              {suppliers.map((s) => (
                <option key={s.id} value={s.id}>
                  {text(s.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>
              Invoice amount from<small>Optional</small>
            </span>
            <input
              inputMode="decimal"
              placeholder="0.00"
              value={minAmount}
              aria-invalid={!!minAmount && toCents(minAmount) === null}
              onChange={(e) => {
                setMinAmount(e.target.value);
                touched();
              }}
            />
          </label>
          <label className="field">
            <span>
              Invoice amount up to<small>Optional</small>
            </span>
            <input
              inputMode="decimal"
              placeholder="No limit"
              value={maxAmount}
              aria-invalid={!!maxAmount && toCents(maxAmount) === null}
              onChange={(e) => {
                setMaxAmount(e.target.value);
                touched();
              }}
            />
          </label>
          <label className="field">
            <span>Payment date</span>
            <input
              required
              type="date"
              value={paymentDate}
              onChange={(e) => {
                setPaymentDate(e.target.value);
                touched();
              }}
            />
          </label>
          <label className="field">
            <span>Method</span>
            <select
              value={method}
              onChange={(e) => {
                setMethod(e.target.value);
                touched();
              }}
            >
              {Object.entries(METHOD_LABELS).map(([value, label]) => (
                <option key={value} value={value}>
                  {label}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>Paid from</span>
            <select
              value={account}
              onChange={(e) => {
                setAccount(e.target.value);
                touched();
              }}
            >
              {(accounts.data?.settlement ?? [{ id: 'BANK', code: 'BANK', name: 'Bank' }]).map((a) => (
                <option key={text(a.code)} value={text(a.code)}>
                  {text(a.code)} · {text(a.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>
              Notes<small>Optional</small>
            </span>
            <input
              maxLength={400}
              value={notes}
              onChange={(e) => {
                setNotes(e.target.value);
                touched();
              }}
            />
          </label>
        </div>
        <div className="pay-alloc-toolbar">
          <h3>Proposal</h3>
          {proposal.isFetching && <LoaderCircle className="spin" size={14} aria-label="Updating proposal" />}
        </div>
        {proposal.isPending ? (
          <p className="pay-alloc-empty pay-run-empty" role="status">
            <LoaderCircle className="spin" size={14} /> Finding invoices due by {date(dueBy)}…
          </p>
        ) : proposal.isError ? (
          <p className="pay-alloc-empty pay-run-empty form-error" role="alert">
            {(proposal.error as Error).message}
          </p>
        ) : !groups.length ? (
          <p className="pay-alloc-empty pay-run-empty">
            <Info size={14} /> No open invoice is due by {date(dueBy)} that another payment does not already
            cover.
          </p>
        ) : (
          groups.map((g) => {
            const all = g.invoices.every((inv) => (toCents(amountOf(inv)) ?? 0n) > 0n);
            return (
              <section className="pay-run-group" key={g.supplierId} aria-label={`Invoices of ${g.supplier}`}>
                <header>
                  <label className="inv-check">
                    <input
                      type="checkbox"
                      checked={all}
                      onChange={(e) => {
                        const next = { ...values };
                        for (const inv of g.invoices)
                          next[inv.id] = e.target.checked ? centsText(decimalCents(inv.available)) : '';
                        setEdits({ signature, values: next });
                        touched();
                      }}
                    />
                    <strong>{g.supplier}</strong>
                  </label>
                  <span className="muted">
                    {g.invoices.length} {g.invoices.length === 1 ? 'invoice' : 'invoices'}
                  </span>
                  <span className="acc-amount">{formatCents(supplierTotal(g))}</span>
                </header>
                {g.invoices.map((inv) => {
                  const value = amountOf(inv);
                  const bad = invalid.includes(inv);
                  return (
                    <div className="pay-alloc-row" key={inv.id}>
                      <input
                        type="checkbox"
                        aria-label={`Pay ${text(inv.number)}`}
                        checked={(toCents(value) ?? 0n) > 0n}
                        onChange={(e) =>
                          setAmount(inv.id, e.target.checked ? centsText(decimalCents(inv.available)) : '')
                        }
                      />
                      <span className="cell-stack">
                        <strong>{text(inv.number)}</strong>
                        <span>
                          {text(inv.supplier_reference)} · {money(inv.total_amount)}
                        </span>
                      </span>
                      <span className={`pay-hide-phone ${inv.overdue ? 'pay-overdue' : ''}`}>
                        {date(inv.due_date)}
                        {inv.overdue ? ` · ${text(inv.days_past_due)} d late` : ''}
                      </span>
                      <span className="acc-amount pay-hide-phone">{money(inv.available)}</span>
                      <input
                        inputMode="decimal"
                        autoComplete="off"
                        placeholder="0.00"
                        aria-label={`Amount to pay on ${text(inv.number)}`}
                        aria-invalid={bad || undefined}
                        value={value}
                        onChange={(e) => setAmount(inv.id, e.target.value)}
                      />
                    </div>
                  );
                })}
              </section>
            );
          })
        )}
        <div className="pay-summary" aria-live="polite">
          <span>
            Payments <strong>{payments.length}</strong>
          </span>
          <span>
            Total <strong>{formatCents(total)}</strong>
          </span>
          {invalid.length > 0 && (
            <span className="pay-state off">
              <CircleAlert size={16} />
              {invalid.length === 1 ? 'One amount is' : `${invalid.length} amounts are`} more than is open
            </span>
          )}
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
          <button className="button primary" disabled={busy || !payments.length}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Create {payments.length === 1 ? 'draft payment' : `${payments.length} draft payments`}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
