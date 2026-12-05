import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { useStateData } from '../../app/workspace';
import { Overlay } from '../../components';
import { newRequestKey } from '../../lib/idempotency';
import { date, money, text, today } from '../../lib/format';
import { overdueText } from '../receivables/api';
import { shiftDate } from '../receivables/statement';
import { useCustomerDunning, useDunningCommand } from './api';

/** The active customers of the shared state, by name. */
function useCustomers() {
  const data = useStateData();
  return data.partners
    .filter((p) => p.type === 'CUSTOMER' && p.active !== false)
    .sort((a, b) => text(a.name).localeCompare(text(b.name)));
}

function DialogFooter({ busy, submit, onClose }: { busy: boolean; submit: string; onClose: () => void }) {
  return (
    <div className="dialog-footer">
      <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
        Cancel
      </button>
      <button className="button primary" disabled={busy}>
        {busy && <LoaderCircle className="spin" size={15} />}
        {submit}
      </button>
    </div>
  );
}

/**
 * Blocks dunning for a customer until a date (`POST /dunning/blocks`): the customer gets no letter and no hold from a
 * run while the block lasts. One active block per customer.
 */
export function BlockDialog({ customerId, onClose }: { customerId?: string; onClose: () => void }) {
  const customers = useCustomers();
  const key = useRef(newRequestKey());
  const { run, busy } = useDunningCommand();
  const [error, setError] = useState('');
  const fixed = customerId ? customers.find((c) => c.id === customerId) : undefined;
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    setError('');
    try {
      await run(
        '/dunning/blocks',
        {
          customerId: customerId || text(form.get('customerId')),
          reason: text(form.get('reason')).trim(),
          untilDate: text(form.get('untilDate')),
        },
        key.current,
        'Dunning block added successfully.',
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title="Block dunning"
      subtitle={fixed ? text(fixed.name) : 'Leave a customer out of dunning runs until a date'}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          {!customerId && (
            <label className="field">
              <span>Customer</span>
              <select name="customerId" required defaultValue="">
                <option value="" disabled>
                  Select customer
                </option>
                {customers.map((c) => (
                  <option key={c.id} value={c.id}>
                    {text(c.name)}
                  </option>
                ))}
              </select>
            </label>
          )}
          <label className="field">
            <span>Blocked until</span>
            <input
              type="date"
              name="untilDate"
              required
              min={today()}
              defaultValue={shiftDate(today(), 30)}
            />
            <em>The customer is dunned again from the day after.</em>
          </label>
          <label className="field">
            <span>Reason</span>
            <textarea name="reason" rows={3} required minLength={5} maxLength={400} />
            <em>For example: payment plan agreed, key account handled by the sales director.</em>
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <DialogFooter busy={busy} submit="Block dunning" onClose={onClose} />
      </form>
    </Overlay>
  );
}

/**
 * Opens a dispute on one overdue invoice (`POST /dunning/disputes`): the invoice is left out of dunning runs until the
 * dispute is resolved. Without `invoice`, the user picks the customer and then one of its open invoices.
 */
export function DisputeDialog({
  invoice,
  onClose,
}: {
  invoice?: { id: string; number: string; customer: string };
  onClose: () => void;
}) {
  const customers = useCustomers();
  const key = useRef(newRequestKey());
  const { run, busy } = useDunningCommand();
  const [error, setError] = useState('');
  const [customerId, setCustomerId] = useState('');
  const history = useCustomerDunning(invoice ? '' : customerId);
  const open = (history.data?.invoices ?? []).filter((i) => !i.dispute_id);
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    setError('');
    try {
      await run(
        '/dunning/disputes',
        { invoiceId: invoice?.id ?? text(form.get('invoiceId')), note: text(form.get('note')).trim() },
        key.current,
        'Invoice dispute opened successfully.',
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={invoice ? `Dispute ${invoice.number}` : 'Open an invoice dispute'}
      subtitle={invoice ? invoice.customer : 'A disputed invoice is left out of dunning until it is resolved'}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          {!invoice && (
            <>
              <label className="field">
                <span>Customer</span>
                <select
                  name="customerId"
                  required
                  value={customerId}
                  onChange={(e) => setCustomerId(e.target.value)}
                >
                  <option value="" disabled>
                    Select customer
                  </option>
                  {customers.map((c) => (
                    <option key={c.id} value={c.id}>
                      {text(c.name)}
                    </option>
                  ))}
                </select>
              </label>
              <label className="field">
                <span>Invoice</span>
                <select name="invoiceId" required defaultValue="" key={customerId} disabled={!customerId}>
                  <option value="" disabled>
                    {!customerId
                      ? 'Select a customer first'
                      : history.isPending
                        ? 'Loading invoices…'
                        : open.length
                          ? 'Select invoice'
                          : 'No open invoice without a dispute'}
                  </option>
                  {open.map((i) => (
                    <option key={i.id} value={i.id}>
                      {text(i.number)} · due {date(i.due_date)} · {money(i.open_amount)}
                      {Number(i.days_overdue) > 0 ? ` · ${overdueText(i.days_overdue)}` : ''}
                    </option>
                  ))}
                </select>
              </label>
            </>
          )}
          <label className="field">
            <span>What is disputed</span>
            <textarea name="note" rows={3} required minLength={5} maxLength={400} />
            <em>For example: the freight charge, a short delivery or a price difference.</em>
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <DialogFooter busy={busy} submit="Open dispute" onClose={onClose} />
      </form>
    </Overlay>
  );
}
