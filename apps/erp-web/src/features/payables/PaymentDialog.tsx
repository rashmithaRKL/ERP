import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { CircleAlert, CircleCheck, Info, ListOrdered, LoaderCircle } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { date, money, text, today } from '../../lib/format';
import { formatCents, toCents } from '../accounting/cents';
import { useDebounced } from '../admin/api';
import { WithholdingAmounts } from '../tax/WithholdingCertificate';
import type { PaymentWithholding } from '../tax/WithholdingCertificate';
import {
  allocateOldestFirst,
  centsText,
  decimalCents,
  METHOD_LABELS,
  PAYABLES,
  suppliersOf,
  useOpenInvoices,
  usePayablesAccounts,
  usePayablesCommand,
} from './api';
import type { PaymentDetail } from './api';

export type PaymentStart = { supplierId: string; amount?: string; allocations?: Record<string, string> };

/**
 * New or draft supplier payment: supplier, date, amount, method, the bank or cash account it is paid from, and its
 * allocation to the supplier's open invoices (oldest due first by default, editable; partial amounts allowed). What is
 * not allocated is held as a supplier advance. Saved as a draft, or saved and submitted for approval.
 */
export function PaymentDialog({
  payment,
  start,
  onClose,
  onSaved,
}: {
  payment?: PaymentDetail;
  start?: PaymentStart;
  onClose: () => void;
  onSaved: (id: string) => void;
}) {
  const data = useStateData();
  const { notify } = useWorkspace();
  const p = payment?.payment;
  const suppliers = suppliersOf(data.partners);
  const accounts = usePayablesAccounts();
  const { run, busy } = usePayablesCommand();
  const key = useRef(crypto.randomUUID());
  const submitKey = useRef(crypto.randomUUID());
  const formRef = useRef<HTMLFormElement>(null);
  const [supplierId, setSupplierId] = useState(text(p?.supplier_id) || start?.supplierId || '');
  const [paymentDate, setPaymentDate] = useState(text(p?.payment_date).substring(0, 10) || today());
  const [amount, setAmount] = useState(
    p ? centsString(p.amount) : start?.amount ? centsString(start.amount) : '',
  );
  const [method, setMethod] = useState(text(p?.method) || 'BANK_TRANSFER');
  const [account, setAccount] = useState(text(p?.settlement_account) || 'BANK');
  const [reference, setReference] = useState(text(p?.reference));
  const [notes, setNotes] = useState(text(p?.notes));
  const [allocations, setAllocations] = useState<Record<string, string>>(() =>
    payment
      ? Object.fromEntries(payment.lines.map((l) => [text(l.invoice_id), centsString(l.amount)]))
      : (start?.allocations ?? {}),
  );
  const [manual, setManual] = useState(!!payment || !!start?.allocations);
  const [error, setError] = useState('');
  const open = useOpenInvoices(supplierId, p?.id);
  const invoices = open.data?.items ?? [];
  const touched = () => {
    key.current = crypto.randomUUID();
    submitKey.current = crypto.randomUUID();
  };

  // Oldest due first until the user edits an allocation.
  useEffect(() => {
    if (!manual && open.data) setAllocations(allocateOldestFirst(amount, open.data.items));
  }, [amount, open.data, manual]);

  const total = toCents(amount);
  const allocated = Object.values(allocations).reduce((s, v) => s + (toCents(v) ?? 0n), 0n);
  const over = total !== null && allocated > total;
  const invalid = invoices.filter((inv) => {
    const v = allocations[inv.id];
    if (!v) return false;
    const c = toCents(v);
    return c === null || c > decimalCents(inv.available);
  });
  const advance = total !== null && !over ? total - allocated : 0n;
  const paymentAllocations = invoices
    .filter((inv) => (toCents(allocations[inv.id] ?? '') ?? 0n) > 0n)
    .map((inv) => ({ invoiceId: inv.id, amount: allocations[inv.id].replaceAll(',', '') }));
  const previewBody =
    supplierId &&
    paymentDate &&
    total !== null &&
    total > 0n &&
    !over &&
    !invalid.length &&
    open.isSuccess &&
    paymentAllocations.length
      ? JSON.stringify({
          supplierId,
          paymentDate,
          amount: amount.replaceAll(',', ''),
          allocations: paymentAllocations,
        })
      : '';
  const debouncedPreview = useDebounced(previewBody);
  const withholding = useQuery({
    queryKey: [PAYABLES, 'withholding-preview', debouncedPreview],
    queryFn: () => request<PaymentWithholding>('/tax/withholding/preview', JSON.parse(debouncedPreview)),
    enabled: !!previewBody && previewBody === debouncedPreview,
    retry: false,
  });
  const currentPreview = !!previewBody && previewBody === debouncedPreview;

  async function save(submit: boolean) {
    if (total === null || total === 0n) return setError('Enter the payment amount in rupees and cents.');
    if (over) return setError('The allocations are more than the payment amount.');
    if (invalid.length)
      return setError(`Check the allocation to ${text(invalid[0].number)}: it is more than is open to pay.`);
    setError('');
    const body = {
      supplierId,
      paymentDate,
      amount: amount.replaceAll(',', ''),
      method,
      settlementAccount: account,
      reference: reference.trim() || null,
      notes: notes.trim() || null,
      allocations: paymentAllocations,
    };
    try {
      const saved = await run<{ id: string; number: string }>(
        p ? `/payables/payments/${p.id}` : '/payables/payments',
        body,
        key.current,
        submit ? undefined : `${p ? text(p.number) : 'Payment'} saved as a draft.`,
      );
      if (submit) {
        const result = await run<{ status: string; number: string }>(
          `/payables/payments/${saved.id}/submit`,
          {},
          submitKey.current,
          undefined,
        );
        notify(
          result.status === 'POSTED'
            ? `${text(result.number)} posted successfully (no second approval needed by policy).`
            : `${text(result.number)} submitted successfully; a second authorized person must approve it.`,
        );
        onSaved(saved.id);
        onClose();
        return;
      }
      onSaved(saved.id);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  async function onSubmit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    await save(true);
  }

  return (
    <Overlay
      title={p ? `Edit ${text(p.number)}` : 'New supplier payment'}
      subtitle="Paid from a bank or cash account. A second authorized person approves it under the payment policy."
      onClose={() => !busy && onClose()}
      wide
    >
      <form ref={formRef} onSubmit={onSubmit}>
        <div className="pay-head">
          <label className="field">
            <span>Supplier</span>
            <select
              required
              value={supplierId}
              onChange={(e) => {
                setSupplierId(e.target.value);
                setAllocations({});
                setManual(false);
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
            <em>Posted on this date; it must fall in an open period.</em>
          </label>
          <label className="field">
            <span>Amount (LKR)</span>
            <input
              required
              inputMode="decimal"
              autoComplete="off"
              placeholder="0.00"
              value={amount}
              aria-invalid={!!amount && total === null}
              onChange={(e) => {
                setAmount(e.target.value);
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
              Reference<small>Optional</small>
            </span>
            <input
              maxLength={80}
              placeholder="Cheque or transfer number"
              value={reference}
              onChange={(e) => {
                setReference(e.target.value);
                touched();
              }}
            />
          </label>
          <label className="field pay-wide">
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
          <h3>Allocate to open invoices</h3>
          <button
            type="button"
            className="button secondary small"
            disabled={!invoices.length}
            onClick={() => {
              setAllocations(allocateOldestFirst(amount, invoices));
              setManual(false);
              touched();
            }}
          >
            <ListOrdered size={14} />
            Oldest due first
          </button>
          <button
            type="button"
            className="button secondary small"
            disabled={!Object.keys(allocations).length}
            onClick={() => {
              setAllocations({});
              setManual(true);
              touched();
            }}
          >
            Clear
          </button>
        </div>
        <div className="pay-alloc" role="group" aria-label="Allocation to open invoices">
          <div className="pay-alloc-row head" aria-hidden="true">
            <span />
            <span>Invoice</span>
            <span>Due</span>
            <span>Open to pay</span>
            <span>Pay now</span>
          </div>
          {!supplierId ? (
            <p className="pay-alloc-empty">Choose a supplier to see their open invoices.</p>
          ) : open.isPending ? (
            <p className="pay-alloc-empty" role="status">
              <LoaderCircle className="spin" size={14} /> Loading open invoices…
            </p>
          ) : open.isError ? (
            <p className="pay-alloc-empty form-error" role="alert">
              {(open.error as Error).message}
            </p>
          ) : !invoices.length ? (
            <p className="pay-alloc-empty">
              <Info size={14} /> No open invoices: the whole payment is held as an advance.
            </p>
          ) : (
            invoices.map((inv) => {
              const value = allocations[inv.id] ?? '';
              const bad = invalid.includes(inv);
              const pending = Number(inv.pending_amount) > 0;
              return (
                <div className="pay-alloc-row" key={inv.id}>
                  <input
                    type="checkbox"
                    aria-label={`Pay ${text(inv.number)}`}
                    checked={!!value && (toCents(value) ?? 0n) > 0n}
                    onChange={(e) => {
                      setAllocations({
                        ...allocations,
                        [inv.id]: e.target.checked ? centsString(inv.available) : '',
                      });
                      setManual(true);
                      touched();
                    }}
                  />
                  <span className="cell-stack">
                    <strong>{text(inv.number)}</strong>
                    <span>
                      {text(inv.supplier_reference)} · {money(inv.total_amount)}
                      {pending ? ` · ${money(inv.pending_amount)} on other payments` : ''}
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
                    onChange={(e) => {
                      setAllocations({ ...allocations, [inv.id]: e.target.value });
                      setManual(true);
                      touched();
                    }}
                  />
                </div>
              );
            })
          )}
        </div>
        <div className="pay-summary" aria-live="polite">
          <span>
            Payment <strong>{formatCents(total ?? 0n)}</strong>
          </span>
          <span>
            Allocated <strong>{formatCents(allocated)}</strong>
          </span>
          {over ? (
            <span className="pay-state off">
              <CircleAlert size={16} />
              Allocated {formatCents(allocated - (total ?? 0n))} more than the payment
            </span>
          ) : advance > 0n ? (
            <span className="pay-state warn">
              <Info size={16} />
              {formatCents(advance)} held as a supplier advance
            </span>
          ) : total ? (
            <span className="pay-state ok">
              <CircleCheck size={16} />
              Fully allocated
            </span>
          ) : null}
        </div>
        {previewBody && (
          <div className="pay-summary" aria-live="polite">
            {!currentPreview || withholding.isPending ? (
              <span>Calculating withholding…</span>
            ) : withholding.error ? (
              <span className="form-error" role="alert">
                {withholding.error.message}
              </span>
            ) : (
              withholding.data && <WithholdingAmounts value={withholding.data} />
            )}
          </div>
        )}
        {error && (
          <div className="form-error" role="alert" style={{ margin: '0 22px 16px' }}>
            {error}
          </div>
        )}
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button
            type="button"
            className="button secondary"
            disabled={busy || !supplierId}
            onClick={() => {
              if (formRef.current?.reportValidity()) void save(false);
            }}
          >
            Save draft
          </button>
          <button className="button primary" disabled={busy || !supplierId}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Save & submit
          </button>
        </div>
      </form>
    </Overlay>
  );
}

/** A server decimal as an editable `1234.50` string (cents, rounded down). */
const centsString = (value: unknown) => centsText(decimalCents(value));
