import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Info, LoaderCircle, Search } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, text, today } from '../../lib/format';
import { formatCents } from '../accounting/cents';
import { QueryState } from '../inventory/shared';
import { RECEIVABLES, qs, useReceivablesCommand } from './api';
import { CustomerFilter } from './InvoicesTab';
import { entered } from './money';
import { NO_TAX_RELIEF, policyText, selectedTotal } from './settlement';
import type { SmallBalancePreview } from './settlement';
import { Amount } from './shared';

/** The largest limit the server accepts (`SettlementCommands.SMALL_BALANCE_CEILING`). */
const CEILING = 1_000_000n;

/**
 * The bulk small-balance write-off: every open invoice whose open amount (less write-offs already waiting) is at most a
 * limit, previewed by `GET /receivables/write-offs/small-balances` and written off by
 * `POST /receivables/write-offs/small-balances`, one write-off per invoice, each under the CUSTOMER_WRITE_OFF policy
 * (those above its threshold wait for a second person's approval).
 */
export function SmallBalancesDialog({ onClose }: { onClose: () => void }) {
  const { notify } = useWorkspace();
  const { run, busy } = useReceivablesCommand();
  const key = useRef(crypto.randomUUID());
  const [limit, setLimit] = useState('100');
  const [customerId, setCustomerId] = useState('');
  const [writeOffDate, setWriteOffDate] = useState(today());
  const [reason, setReason] = useState('Small balances left after customer payments');
  const [search, setSearch] = useState<{ maxAmount: string; customerId: string; date: string }>();
  // Every invoice found is written off unless unticked.
  const [excluded, setExcluded] = useState<Set<string>>(new Set());
  const [error, setError] = useState('');
  const cents = entered(limit);
  const limitProblem =
    cents === null || cents <= 0n
      ? 'Enter a limit above zero, to the cent.'
      : cents > CEILING
        ? `At most ${formatCents(CEILING)}.`
        : '';
  const preview = useQuery({
    queryKey: [RECEIVABLES, 'small-balances', search],
    queryFn: () => request<SmallBalancePreview>(`/receivables/write-offs/small-balances${qs(search ?? {})}`),
    enabled: !!search,
    staleTime: Infinity,
  });
  const p = preview.data;
  const items = p?.items ?? [];
  const chosen = items.filter((r) => !excluded.has(text(r.id)));
  const selected = new Set(chosen.map((r) => text(r.id)));
  const awaiting = chosen.filter((r) => r.approval_required).length;

  function find(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    if (limitProblem) return setError(limitProblem);
    setError('');
    setExcluded(new Set());
    setSearch({ maxAmount: limit.trim().replaceAll(',', ''), customerId, date: writeOffDate });
  }

  function toggle(id: string) {
    setExcluded((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  }

  async function writeOff() {
    if (!search || !chosen.length) return;
    if (reason.trim().length < 5) return setError('Give a reason of at least 5 characters.');
    setError('');
    try {
      const result = await run<Row>(
        '/receivables/write-offs/small-balances',
        {
          maxAmount: search.maxAmount,
          writeOffDate: search.date,
          reason: reason.trim(),
          customerId: search.customerId || null,
          invoiceIds: chosen.map((r) => text(r.id)),
        },
        key.current,
      );
      notify(
        `${text(result.batch)}: ${fmt(result.count)} invoices written off successfully${
          Number(result.awaitingApproval) ? ` (${fmt(result.awaitingApproval)} await approval)` : ''
        }.`,
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      title="Write off small balances"
      subtitle="One write-off per invoice, each under the write-off approval policy."
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={find}>
        <div className="acc-reason">
          <div className="rcv-form-grid rcv-bulk-grid">
            <label className="field">
              <span>Open amount at most (LKR)</span>
              <input
                required
                inputMode="decimal"
                autoComplete="off"
                value={limit}
                aria-invalid={!!limitProblem}
                onChange={(e) => setLimit(e.target.value)}
              />
            </label>
            <label className="field">
              <span>Write-off date</span>
              <input
                type="date"
                required
                max={today()}
                value={writeOffDate}
                onChange={(e) => setWriteOffDate(e.target.value)}
              />
            </label>
            <label className="field">
              <span>Customer</span>
              <CustomerFilter value={customerId} onChange={setCustomerId} />
            </label>
            <div className="field rcv-bulk-find">
              <button className="button secondary" disabled={busy || preview.isFetching}>
                {preview.isFetching ? <LoaderCircle className="spin" size={15} /> : <Search size={15} />}
                Find invoices
              </button>
            </div>
          </div>
          {search && (
            <QueryState pending={preview.isPending} error={preview.error} retry={() => preview.refetch()}>
              {p && items.length ? (
                <>
                  <Table
                    rows={items}
                    compact
                    label="Invoices with a small open balance"
                    pageSize={items.length}
                    columns={[
                      {
                        label: 'Write off',
                        render: (r: Row) => (
                          <input
                            type="checkbox"
                            aria-label={`Write off ${text(r.number)}`}
                            checked={selected.has(text(r.id))}
                            onChange={() => toggle(text(r.id))}
                          />
                        ),
                      },
                      {
                        label: 'Invoice',
                        render: (r: Row) => (
                          <div className="cell-stack">
                            <strong>{text(r.number)}</strong>
                            <span>{text(r.customer)}</span>
                          </div>
                        ),
                      },
                      {
                        label: 'Due',
                        render: (r: Row) => (
                          <div className="cell-stack">
                            <span>{date(r.due_date)}</span>
                            <span>{r.approval_required ? 'Needs approval' : 'Posts at once'}</span>
                          </div>
                        ),
                      },
                      { label: 'Amount', render: (r: Row) => <Amount value={r.amount} dash={false} /> },
                    ]}
                  />
                  <div className="acc-balance-bar rcv-totals" aria-live="polite">
                    <span>
                      Selected <strong>{fmt(chosen.length)}</strong> of {fmt(items.length)}
                    </span>
                    <span>
                      Total <strong>{formatCents(selectedTotal(items, selected))}</strong>
                    </span>
                    {awaiting > 0 && (
                      <span>
                        Awaiting approval <strong>{fmt(awaiting)}</strong>
                      </span>
                    )}
                  </div>
                  {p.more && (
                    <p className="muted inv-small">
                      Only the first 200 invoices are listed; write these off, then find the next ones.
                    </p>
                  )}
                </>
              ) : (
                <Empty
                  title="No small balances"
                  body="No open invoice has a balance at most this amount that can be written off on this date."
                />
              )}
            </QueryState>
          )}
          <label className="field">
            <span>Reason</span>
            <textarea
              rows={2}
              required
              minLength={5}
              maxLength={400}
              value={reason}
              onChange={(e) => setReason(e.target.value)}
            />
            <em>Given to every write-off of the batch.</em>
          </label>
          <div className="acc-policy rcv-policy">
            <Info size={16} />
            <div>
              <p>{NO_TAX_RELIEF}</p>
              {p && (
                <p>
                  <strong>Approval policy: </strong>
                  {policyText(p.policy)}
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
          <button
            type="button"
            className="button primary"
            disabled={busy || !chosen.length || preview.isFetching}
            onClick={() => void writeOff()}
          >
            {busy && <LoaderCircle className="spin" size={15} />}
            Write off {chosen.length ? fmt(chosen.length) : ''} {chosen.length === 1 ? 'invoice' : 'invoices'}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
