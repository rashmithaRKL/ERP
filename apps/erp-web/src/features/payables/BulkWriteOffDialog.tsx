import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { LoaderCircle } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { date, money, num, text, today } from '../../lib/format';
import { toCents } from '../accounting/cents';
import { useDebounced } from '../quality/shared';
import { centsText, PAYABLES, qs, suppliersOf, usePayablesCommand } from './api';
import type { Remainders } from './api';
import { SupplierFilter } from './shared';

/**
 * Bulk "write off remainders up to a limit" (`GET /payables/write-offs/remainders`, then
 * `POST /payables/write-offs/bulk`): lists the part-paid invoices whose open remainder is at most the limit (not
 * planned on a payment, no write-off in progress), the user reviews and unticks, and one write-off per invoice is
 * submitted under the SUPPLIER_WRITE_OFF policy. All or nothing: if one invoice changed meanwhile the batch is refused.
 */
export function BulkWriteOffDialog({ onClose }: { onClose: () => void }) {
  const data = useStateData();
  const { notify } = useWorkspace();
  const { run, busy } = usePayablesCommand();
  const key = useRef(crypto.randomUUID());
  const [limit, setLimit] = useState('100.00');
  const [supplierId, setSupplierId] = useState('');
  const [excluded, setExcluded] = useState<Set<string>>(new Set());
  const [error, setError] = useState('');
  const max = useDebounced(limit);
  const maxCents = toCents(max);
  const valid = maxCents !== null && maxCents > 0n;
  const candidates = useQuery({
    queryKey: [PAYABLES, 'remainders', max, supplierId],
    queryFn: () =>
      request<Remainders>(
        `/payables/write-offs/remainders${qs({ maxAmount: max.replaceAll(',', ''), supplierId })}`,
      ),
    enabled: valid,
    placeholderData: keepPreviousData,
  });
  const items = valid ? (candidates.data?.items ?? []) : [];
  const chosen = items.filter((r) => !excluded.has(text(r.id)));
  const total = chosen.reduce((s, r) => s + num(r.open_amount), 0);
  function toggle(id: string) {
    setExcluded((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const v = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<string, string>;
    if (!valid) return setError('Enter a limit above zero.');
    if (!chosen.length) return setError('Choose at least one invoice.');
    setError('');
    try {
      const result = await run<{ count: number; posted: number; awaitingApproval: number }>(
        '/payables/write-offs/bulk',
        {
          maxAmount: centsText(maxCents!),
          supplierId: supplierId || null,
          writeOffDate: v.writeOffDate || null,
          reason: v.reason.trim(),
          invoiceIds: chosen.map((r) => text(r.id)),
        },
        key.current,
      );
      notify(
        `${result.count} remainder${result.count === 1 ? '' : 's'} written off: ${result.posted} posted${
          result.awaitingApproval ? `, ${result.awaitingApproval} awaiting approval` : ''
        }.`,
      );
      onClose();
    } catch (err) {
      key.current = crypto.randomUUID();
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title="Write off small remainders"
      subtitle="Part-paid supplier invoices whose open remainder is at most the limit. Each becomes its own write-off under the approval policy; input tax is not changed."
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          <label className="field">
            <span>Remainders up to (LKR)</span>
            <input
              inputMode="decimal"
              autoComplete="off"
              required
              value={limit}
              onChange={(e) => {
                setLimit(e.target.value);
                setExcluded(new Set());
              }}
            />
          </label>
          <label className="field">
            <span>Supplier</span>
            <SupplierFilter
              suppliers={suppliersOf(data.partners, true)}
              value={supplierId}
              onChange={(id) => {
                setSupplierId(id);
                setExcluded(new Set());
              }}
            />
          </label>
          <label className="field">
            <span>Write-off date</span>
            <input name="writeOffDate" type="date" required defaultValue={today()} max={today()} />
          </label>
          <label className="field pay-wide">
            <span>Reason</span>
            <textarea
              name="reason"
              rows={2}
              required
              maxLength={300}
              placeholder="e.g. Month-end clean-up of rounding remainders"
            />
          </label>
        </div>
        <div className="pay-alloc" role="group" aria-label="Invoices to write off">
          <div className="pay-alloc-row head" aria-hidden="true">
            <span />
            <span>Invoice</span>
            <span>Due</span>
            <span>Total</span>
            <span>Remainder</span>
          </div>
          {!valid ? (
            <p className="pay-alloc-empty">Enter a limit above zero.</p>
          ) : candidates.isPending ? (
            <p className="pay-alloc-empty" role="status">
              <LoaderCircle className="spin" size={15} /> Finding remainders…
            </p>
          ) : candidates.isError ? (
            <div className="form-error" role="alert">
              {(candidates.error as Error).message}
              <div>
                <button type="button" className="button secondary small" onClick={() => candidates.refetch()}>
                  Retry
                </button>
              </div>
            </div>
          ) : !items.length ? (
            <p className="pay-alloc-empty">No part-paid invoice has a remainder this small.</p>
          ) : (
            items.map((r) => (
              <label className="pay-alloc-row" key={text(r.id)}>
                <input
                  type="checkbox"
                  checked={!excluded.has(text(r.id))}
                  onChange={() => toggle(text(r.id))}
                  aria-label={`Write off ${text(r.number)}`}
                />
                <span className="cell-stack">
                  <strong>{text(r.number)}</strong>
                  <span>
                    {text(r.supplier)} · {text(r.supplier_reference)}
                  </span>
                </span>
                <span className="pay-hide-phone">{date(r.due_date)}</span>
                <span className="acc-amount pay-hide-phone">{money(r.total_amount)}</span>
                <span className="acc-amount">{money(r.open_amount)}</span>
              </label>
            ))
          )}
        </div>
        <p className="muted inv-small" role="status" style={{ margin: '0 22px 12px' }}>
          {chosen.length} of {items.length} chosen · {money(total)} in total
          {num(candidates.data?.needApproval) > 0 && valid
            ? ` · ${num(candidates.data?.needApproval)} above the approval threshold will wait for a second person`
            : ''}
        </p>
        {error && (
          <div className="form-error" role="alert" style={{ margin: '0 22px 16px' }}>
            {error}
          </div>
        )}
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy || !chosen.length}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Write off {chosen.length || ''}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
