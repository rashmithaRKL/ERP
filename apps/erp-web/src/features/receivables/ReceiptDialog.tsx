import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle, RotateCcw } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Overlay, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, money, text, today } from '../../lib/format';
import { formatCents } from '../accounting/cents';
import { QueryState } from '../inventory/shared';
import {
  METHODS,
  POSTERS,
  overdueText,
  useOpenItems,
  usePostableAccounts,
  useReceivablesCommand,
} from './api';
import { allocationBody, checkAllocations, decimal, entered, fillOldestFirst, serverCents } from './money';
import type { AllocationCheck } from './money';
import { Amount } from './shared';

/** Open invoices of a customer with an editable amount each (oldest due first). */
function AllocationTable({
  invoices,
  entries,
  check,
  onChange,
}: {
  invoices: Row[];
  entries: Record<string, string>;
  check: AllocationCheck;
  onChange: (id: string, value: string) => void;
}) {
  if (!invoices.length)
    return (
      <p className="muted inv-small">
        This customer has no open invoice; the whole amount is kept as an advance.
      </p>
    );
  return (
    <Table
      rows={invoices}
      compact
      label="Allocation to open invoices"
      pageSize={invoices.length}
      columns={[
        {
          label: 'Invoice',
          render: (r) => (
            <div className="cell-stack">
              <strong>{text(r.number)}</strong>
              <span className={Number(r.days_overdue) > 0 ? 'rcv-overdue' : undefined}>
                {Number(r.days_overdue) > 0 ? overdueText(r.days_overdue) : `Due ${date(r.due_date)}`}
              </span>
            </div>
          ),
        },
        { label: 'Open', render: (r) => <Amount value={r.open_amount} dash={false} /> },
        {
          label: 'Allocate',
          render: (r) => (
            <input
              className="rcv-input"
              inputMode="decimal"
              autoComplete="off"
              placeholder="0.00"
              aria-label={`Amount allocated to ${text(r.number)}`}
              aria-invalid={check.invalid.includes(r.id)}
              value={entries[r.id] ?? ''}
              onChange={(e) => onChange(r.id, e.target.value)}
            />
          ),
        },
      ]}
    />
  );
}

const asOpen = (rows: Row[]) =>
  rows.map((r) => ({ id: r.id, number: text(r.number), open: serverCents(r.open_amount) }));

/**
 * Records a customer receipt (`POST /receivables/receipts`, finance): customer, date, amount, method, the bank or cash
 * account it went into and a reference, allocated to open invoices oldest due first (editable); whatever is not
 * allocated is kept as an advance. Opened from an invoice, it proposes that invoice's open amount.
 */
export function ReceiptDialog({
  customerId: initialCustomer = '',
  invoiceId,
  onClose,
  onSaved,
}: {
  customerId?: string;
  invoiceId?: string;
  onClose: () => void;
  onSaved: (receipt: Row) => void;
}) {
  const data = useStateData();
  const { can } = useWorkspace();
  const { run, busy } = useReceivablesCommand();
  const key = useRef(crypto.randomUUID());
  const [customerId, setCustomerId] = useState(initialCustomer);
  const [receiptDate, setReceiptDate] = useState(today());
  const [amount, setAmount] = useState('');
  const [method, setMethod] = useState('BANK_TRANSFER');
  const [account, setAccount] = useState('BANK');
  const [reference, setReference] = useState('');
  const [notes, setNotes] = useState('');
  const [entries, setEntries] = useState<Record<string, string>>({});
  const [error, setError] = useState('');
  const openItems = useOpenItems(customerId);
  const accounts = usePostableAccounts('ASSET', can(...POSTERS)).filter(
    (a) => a.code !== 'ACCOUNTS_RECEIVABLE',
  );
  const invoices = (openItems.data?.invoices ?? []).filter((i) => text(i.invoice_date) <= receiptDate);
  const customers = data.partners
    .filter((p) => p.type === 'CUSTOMER')
    .sort((a, b) => text(a.name).localeCompare(text(b.name)));
  const cents = entered(amount) ?? 0n;
  const check = checkAllocations(cents, asOpen(invoices), entries);

  // Opened from an invoice: propose its open amount, allocated to it.
  const proposed = useRef(false);
  useEffect(() => {
    if (proposed.current || !invoiceId || !openItems.data) return;
    const target = openItems.data.invoices.find((i) => i.id === invoiceId);
    if (!target) return;
    proposed.current = true;
    const open = decimal(serverCents(target.open_amount));
    setAmount(open);
    setEntries({ [invoiceId]: open });
  }, [invoiceId, openItems.data]);

  function refill(nextAmount = amount) {
    setEntries(fillOldestFirst(entered(nextAmount) ?? 0n, asOpen(invoices)));
  }

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (entered(amount) === null || cents <= 0n) return setError('Enter the amount received, to the cent.');
    if (check.problem) return setError(check.problem);
    setError('');
    try {
      const saved = await run<Row>(
        '/receivables/receipts',
        {
          customerId,
          receiptDate,
          amount: amount.trim().replaceAll(',', ''),
          method,
          settlementAccount: account || null,
          reference: reference.trim() || null,
          notes: notes.trim(),
          allocations: allocationBody(entries, invoices),
        },
        key.current,
      );
      onSaved(saved);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      title="Record a customer receipt"
      subtitle="Posted when recorded. Allocate it to open invoices; whatever is left is kept as the customer's advance."
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={submit}>
        <div className="acc-reason">
          <div className="rcv-form-grid">
            <label className="field">
              <span>Customer</span>
              <select
                required
                value={customerId}
                onChange={(e) => {
                  setCustomerId(e.target.value);
                  setEntries({});
                }}
              >
                <option value="">Choose a customer…</option>
                {customers.map((c) => (
                  <option key={c.id} value={c.id}>
                    {text(c.name)}
                    {c.active === false ? ' (inactive)' : ''}
                  </option>
                ))}
              </select>
              {openItems.data && <em>Open balance {money(openItems.data.customer.open_balance)}</em>}
            </label>
            <label className="field">
              <span>Receipt date</span>
              <input
                type="date"
                required
                max={today()}
                value={receiptDate}
                onChange={(e) => setReceiptDate(e.target.value)}
              />
            </label>
            <label className="field">
              <span>Amount received</span>
              <input
                required
                inputMode="decimal"
                autoComplete="off"
                placeholder="0.00"
                value={amount}
                aria-invalid={!!amount && entered(amount) === null}
                onChange={(e) => {
                  setAmount(e.target.value);
                  refill(e.target.value);
                }}
              />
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
              <span>Received into</span>
              <select value={account} onChange={(e) => setAccount(e.target.value)}>
                {!accounts.some((a) => a.code === account) && <option value={account}>{account}</option>}
                {accounts.map((a) => (
                  <option key={a.id} value={a.code}>
                    {a.code} · {a.name}
                  </option>
                ))}
              </select>
            </label>
            <label className="field">
              <span>Reference</span>
              <input
                maxLength={80}
                placeholder="Cheque or transfer number"
                value={reference}
                onChange={(e) => setReference(e.target.value)}
              />
            </label>
          </div>
          {customerId && (
            <QueryState
              pending={openItems.isPending}
              error={openItems.error}
              retry={() => openItems.refetch()}
            >
              <div className="rcv-allocation-head">
                <h3>Allocation</h3>
                {invoices.length > 0 && (
                  <button type="button" className="button secondary small" onClick={() => refill()}>
                    <RotateCcw size={13} />
                    Oldest first
                  </button>
                )}
              </div>
              <AllocationTable
                invoices={invoices}
                entries={entries}
                check={check}
                onChange={(id, value) => setEntries((prev) => ({ ...prev, [id]: value }))}
              />
              <div className="acc-balance-bar rcv-totals" aria-live="polite">
                <span>
                  Received <strong>{formatCents(cents)}</strong>
                </span>
                <span>
                  Allocated <strong>{formatCents(check.allocated)}</strong>
                </span>
                <span className={check.remainder < 0n ? 'acc-state off' : 'rcv-advance'}>
                  {check.remainder < 0n ? 'Over-allocated by ' : 'Kept as advance '}
                  <strong>{formatCents(check.remainder < 0n ? -check.remainder : check.remainder)}</strong>
                </span>
              </div>
            </QueryState>
          )}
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
          <button className="button primary" disabled={busy || !customerId}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Post receipt
          </button>
        </div>
      </form>
    </Overlay>
  );
}

/**
 * Applies a receipt's unallocated advance to open invoices (`POST /receivables/receipts/{id}/allocate`, finance),
 * oldest due first by default.
 */
export function ApplyAdvanceDialog({ receipt, onClose }: { receipt: Row; onClose: () => void }) {
  const { run, busy } = useReceivablesCommand();
  const key = useRef(crypto.randomUUID());
  const available = serverCents(receipt.unallocated_amount);
  const [applyDate, setApplyDate] = useState(
    today() < text(receipt.receipt_date) ? text(receipt.receipt_date) : today(),
  );
  const openItems = useOpenItems(text(receipt.customer_id));
  const invoices = (openItems.data?.invoices ?? []).filter((i) => text(i.invoice_date) <= applyDate);
  const [entries, setEntries] = useState<Record<string, string> | null>(null);
  const shown = entries ?? fillOldestFirst(available, asOpen(invoices));
  const check = checkAllocations(available, asOpen(invoices), shown);
  const [error, setError] = useState('');

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const allocations = allocationBody(shown, invoices);
    if (check.problem) return setError(check.problem);
    if (!allocations.length) return setError('Enter the amount to apply to at least one invoice.');
    setError('');
    try {
      await run(
        `/receivables/receipts/${receipt.id}/allocate`,
        { date: applyDate, allocations },
        key.current,
        `Advance of ${text(receipt.number)} applied successfully.`,
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      title={`Apply the advance of ${text(receipt.number)}`}
      subtitle={`${text(receipt.customer)} · ${formatCents(available)} unallocated. Posts Dr customer advances / Cr receivables on the date below.`}
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={submit}>
        <div className="acc-reason">
          <label className="field">
            <span>Apply on</span>
            <input
              type="date"
              required
              min={text(receipt.receipt_date)}
              max={today()}
              value={applyDate}
              onChange={(e) => setApplyDate(e.target.value)}
            />
            <em>On or after the receipt and invoice dates, in an open period.</em>
          </label>
          <QueryState pending={openItems.isPending} error={openItems.error} retry={() => openItems.refetch()}>
            <AllocationTable
              invoices={invoices}
              entries={shown}
              check={check}
              onChange={(id, value) => setEntries({ ...shown, [id]: value })}
            />
            <div className="acc-balance-bar rcv-totals" aria-live="polite">
              <span>
                Applying <strong>{formatCents(check.allocated)}</strong>
              </span>
              <span className={check.remainder < 0n ? 'acc-state off' : 'rcv-advance'}>
                {check.remainder < 0n ? 'More than the advance by ' : 'Advance left '}
                <strong>{formatCents(check.remainder < 0n ? -check.remainder : check.remainder)}</strong>
              </span>
            </div>
          </QueryState>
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
          <button className="button primary" disabled={busy || !invoices.length}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Apply advance
          </button>
        </div>
      </form>
    </Overlay>
  );
}
