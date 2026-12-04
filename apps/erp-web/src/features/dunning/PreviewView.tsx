import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { History, LoaderCircle, Send } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { date, fmt, money, num, text, today } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { Facts } from '../quality/shared';
import { overdueText } from '../receivables/api';
import { Amount } from '../receivables/shared';
import { DUNNING, HELD_BACK, levelLabel, useDunningCommand } from './api';
import type { Preview, Proposal } from './api';

/** Badge tone of a proposed level: a hold level red, later levels amber, the first blue. */
const levelTone = (p: Pick<Proposal, 'place_hold' | 'level_no'>) =>
  p.place_hold ? 'red' : p.level_no > 1 ? 'amber' : 'blue';

/** Invoices listed in a preview cell before "+N more". */
const SHOWN = 3;

/**
 * Due now (FINANCE and ADMIN): the dunning proposal as of a date (`GET /dunning/preview`), one row per customer with
 * the highest level reached that has not been sent and every overdue invoice the letter will list. Untick customers,
 * then issue the run; customers held back (blocked, below the level's minimum, already sent) and disputed invoices are
 * listed below with the reason.
 */
export function PreviewView({
  onRun,
  onHistory,
}: {
  onRun: (id: string) => void;
  onHistory: (customerId: string) => void;
}) {
  const [asOf, setAsOf] = useState(today());
  const [unticked, setUnticked] = useState<Set<string>>(() => new Set());
  const [issuing, setIssuing] = useState(false);
  const valid = !!asOf && asOf <= today();
  const preview = useQuery({
    queryKey: [...DUNNING, 'preview', asOf],
    queryFn: () => request<Preview>(`/dunning/preview?asOf=${encodeURIComponent(asOf)}`),
    enabled: valid,
    placeholderData: keepPreviousData,
  });
  const p = preview.data;
  const current = !!p && p.asOf === asOf && !preview.isFetching;
  const customers = p?.customers ?? [];
  const byId = new Map(customers.map((c) => [c.customer_id, c]));
  const chosen = customers.filter((c) => !unticked.has(c.customer_id));
  const chosenTotal = chosen.reduce((sum, c) => sum + num(c.total), 0);
  const toggle = (id: string) =>
    setUnticked((previous) => {
      const next = new Set(previous);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  const rows: Row[] = customers.map((c) => ({
    id: c.customer_id,
    customer: c.customer,
    total: c.total,
    level_no: c.level_no,
  }));
  const heldBack: Row[] = (p?.held_back ?? []).map((h) => ({ ...h, id: text(h.customer_id) }));
  const disputed: Row[] = (p?.disputed ?? []).map((x) => ({ ...x, id: text(x.invoice_id) }));

  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <label className="inv-date">
            As of
            <input
              type="date"
              required
              value={asOf}
              max={today()}
              onChange={(e) => setAsOf(e.target.value)}
            />
          </label>
          {customers.length > 0 && (
            <>
              <button
                className="button secondary small"
                disabled={chosen.length === customers.length}
                onClick={() => setUnticked(new Set())}
              >
                Select all
              </button>
              <button
                className="button secondary small"
                disabled={!chosen.length}
                onClick={() => setUnticked(new Set(customers.map((c) => c.customer_id)))}
              >
                Clear
              </button>
            </>
          )}
          {!valid && (
            <span className="rcv-overdue inv-small" role="alert">
              Choose today or an earlier date.
            </span>
          )}
        </div>
        <div className="inv-actions">
          {customers.length > 0 && (
            <span className="rcv-total" aria-live="polite">
              {fmt(chosen.length)} of {fmt(customers.length)} · {money(chosenTotal)}
            </span>
          )}
          <button
            className="button primary small"
            disabled={!current || !chosen.length}
            onClick={() => setIssuing(true)}
          >
            <Send size={14} />
            Issue {chosen.length === 1 ? 'letter' : 'letters'}
          </button>
        </div>
      </div>
      <QueryState pending={preview.isPending && valid} error={preview.error} retry={() => preview.refetch()}>
        {p && (
          <>
            {rows.length ? (
              <Table
                rows={rows}
                compact
                label={`Customers due for a dunning letter as of ${date(p.asOf)}`}
                pageSize={rows.length}
                columns={[
                  {
                    label: 'Customer',
                    render: (r) => {
                      const c = byId.get(r.id)!;
                      return (
                        <label className="dun-pick">
                          <input
                            type="checkbox"
                            checked={!unticked.has(c.customer_id)}
                            onChange={() => toggle(c.customer_id)}
                          />
                          <span className="cell-stack">
                            <strong>{c.customer}</strong>
                            <span>{c.email ? text(c.email) : 'No email address'}</span>
                          </span>
                        </label>
                      );
                    },
                  },
                  {
                    label: 'Level',
                    render: (r) => {
                      const c = byId.get(r.id)!;
                      return (
                        <div className="cell-stack">
                          <span className={`badge ${levelTone(c)}`}>
                            <i />
                            {levelLabel(c.level_no, c.level_name)}
                          </span>
                          <span>
                            {c.previous_level_no ? `Last sent L${c.previous_level_no}` : 'First letter'}
                          </span>
                        </div>
                      );
                    },
                  },
                  {
                    label: 'Overdue invoices',
                    render: (r) => {
                      const c = byId.get(r.id)!;
                      return (
                        <div className="dun-invoices">
                          {c.invoices.slice(0, SHOWN).map((i) => (
                            <span key={text(i.invoice_id)}>
                              {text(i.number)} · {overdueText(i.days_overdue)} · {money(i.open_amount)}
                            </span>
                          ))}
                          {c.invoices.length > SHOWN && (
                            <span className="muted">+{fmt(c.invoices.length - SHOWN)} more</span>
                          )}
                        </div>
                      );
                    },
                  },
                  {
                    label: 'Overdue',
                    render: (r) => {
                      const c = byId.get(r.id)!;
                      return (
                        <div className="cell-stack rcv-right">
                          <Amount value={c.total} dash={false} strong />
                          <span>Oldest due {date(c.oldest_due_date)}</span>
                        </div>
                      );
                    },
                  },
                  {
                    label: 'Credit hold',
                    render: (r) => {
                      const c = byId.get(r.id)!;
                      return c.on_hold ? (
                        <span className="badge red">
                          <i />
                          on hold
                        </span>
                      ) : c.place_hold ? (
                        <span className="badge amber">
                          <i />
                          will be placed
                        </span>
                      ) : (
                        <span className="muted">—</span>
                      );
                    },
                  },
                  {
                    label: '',
                    render: (r) => (
                      <button
                        className="icon-button"
                        title="Dunning history"
                        aria-label={`Dunning history of ${text(r.customer)}`}
                        onClick={() => onHistory(r.id)}
                      >
                        <History size={15} />
                      </button>
                    ),
                  },
                ]}
              />
            ) : (
              <Empty
                title="No customer is due for a dunning letter"
                body={
                  p.levels.length
                    ? `As of ${date(p.asOf)} every overdue customer has had the letter for the level reached, is below the level's minimum, is blocked or only has disputed invoices.`
                    : 'There is no active dunning level. Add levels under Dunning levels first.'
                }
              />
            )}
            {heldBack.length > 0 && (
              <section className="dun-section" aria-label="Customers not proposed">
                <h3>Not proposed ({fmt(heldBack.length)})</h3>
                <Table
                  rows={heldBack}
                  compact
                  label="Customers with overdue invoices and no letter now"
                  pageSize={heldBack.length}
                  onRow={(r) => onHistory(r.id)}
                  columns={[
                    { label: 'Customer', render: (r) => <strong>{text(r.customer)}</strong> },
                    {
                      label: 'Reason',
                      render: (r) => (
                        <span className={`badge ${r.reason === 'BLOCKED' ? 'violet' : 'gray'}`}>
                          <i />
                          {(HELD_BACK[text(r.reason)] ?? text(r.reason)).toLowerCase()}
                        </span>
                      ),
                    },
                    { label: 'Detail', render: (r) => <span className="notes-cell">{text(r.detail)}</span> },
                    { label: 'Overdue', render: (r) => <Amount value={r.amount} dash={false} /> },
                  ]}
                />
              </section>
            )}
            {disputed.length > 0 && (
              <section className="dun-section" aria-label="Disputed invoices">
                <h3>Disputed invoices left out ({fmt(disputed.length)})</h3>
                <Table
                  rows={disputed}
                  compact
                  label="Overdue invoices with an open dispute"
                  pageSize={disputed.length}
                  onRow={(r) => onHistory(text(r.customer_id))}
                  columns={[
                    {
                      label: 'Invoice',
                      render: (r) => (
                        <div className="cell-stack">
                          <strong>{text(r.number)}</strong>
                          <span>{text(r.customer)}</span>
                        </div>
                      ),
                    },
                    {
                      label: 'Due',
                      render: (r) => (
                        <div className="cell-stack">
                          <span>{date(r.due_date)}</span>
                          <span className="rcv-overdue">{overdueText(r.days_overdue)}</span>
                        </div>
                      ),
                    },
                    { label: 'Open', render: (r) => <Amount value={r.open_amount} dash={false} /> },
                    { label: 'Dispute', render: (r) => <span className="notes-cell">{text(r.note)}</span> },
                  ]}
                />
              </section>
            )}
          </>
        )}
      </QueryState>
      <AnimatePresence>
        {issuing && p && (
          <IssueDialog
            key="issue"
            asOf={p.asOf}
            chosen={chosen}
            onClose={() => setIssuing(false)}
            onIssued={(id) => {
              setUnticked(new Set());
              onRun(id);
            }}
          />
        )}
      </AnimatePresence>
    </>
  );
}

/** Confirms a run: the letters, their total and the holds it places, with optional notes. */
function IssueDialog({
  asOf,
  chosen,
  onClose,
  onIssued,
}: {
  asOf: string;
  chosen: Proposal[];
  onClose: () => void;
  onIssued: (runId: string) => void;
}) {
  const key = useRef(newRequestKey());
  const { run, busy } = useDunningCommand();
  const { notify } = useWorkspace();
  const [error, setError] = useState('');
  const total = chosen.reduce((sum, c) => sum + num(c.total), 0);
  const holds = chosen.filter((c) => c.place_hold && !c.on_hold);
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const notes = text(new FormData(e.currentTarget).get('notes')).trim();
    setError('');
    try {
      const result = await run<Row>(
        '/dunning/runs',
        { asOf, customerIds: chosen.map((c) => c.customer_id), notes: notes || null },
        key.current,
      );
      notify(
        `${text(result.number)} issued successfully: ${fmt(result.letter_count)} ${num(result.letter_count) === 1 ? 'letter' : 'letters'}.`,
      );
      onClose();
      onIssued(text(result.id));
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title="Issue dunning run"
      subtitle={`As of ${date(asOf)}: the letters and each invoice's level are recorded and cannot be changed`}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="acc-reason">
          <Facts
            items={[
              ['Letters', fmt(chosen.length)],
              ['Overdue total', money(total)],
              ['Credit holds placed', holds.length ? holds.map((c) => c.customer).join(', ') : 'None'],
            ]}
          />
          <ul className="dun-list">
            {chosen.map((c) => (
              <li key={c.customer_id}>
                <strong>{c.customer}</strong> · {levelLabel(c.level_no, c.level_name)} · {money(c.total)}
              </li>
            ))}
          </ul>
          <label className="field">
            <span>
              Notes<small>Optional</small>
            </span>
            <textarea name="notes" rows={2} maxLength={400} />
            <em>
              Nothing is emailed. Print the letters or open an email draft from the run once it is issued.
            </em>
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
          <button className="button primary" disabled={busy || !chosen.length}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Issue {fmt(chosen.length)} {chosen.length === 1 ? 'letter' : 'letters'}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
