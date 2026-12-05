import { useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { Check, Link2, LoaderCircle, Receipt, Unlink } from 'lucide-react';
import { Empty } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { LineJournalDialog } from './LineJournalDialog';
import { BANKING, RULE_LABELS, useBankingCommand } from './api';

type Picked = Record<string, number>;
const cents = (picked: Picked) => Math.round(Object.values(picked).reduce((s, v) => s + v * 100, 0));
const STATUS = [
  { value: 'unmatched', label: 'Unmatched' },
  { value: 'matched', label: 'Matched' },
  { value: 'all', label: 'All' },
];

/**
 * The matching workspace (V50): auto-match suggestions with score and explanation (confirmed only by the user), the
 * statement lines (left) and the account's ledger lines (right), multi-select matching when the selected sums are
 * equal (one line on one side), unmatching while not finalised, and a journal for an unmatched statement line (bank
 * charges, interest or another account) through the manual-journal approval policy.
 */
export function MatchingWorkspace({ accountId, writable }: { accountId: string; writable: boolean }) {
  const base = `/banking/accounts/${encodeURIComponent(accountId)}`;
  const [days, setDays] = useState(5);
  const [status, setStatus] = useState('unmatched');
  const [q, setQ] = useState('');
  const [statements, setStatements] = useState<Picked>({});
  const [ledger, setLedger] = useState<Picked>({});
  const [confirmed, setConfirmed] = useState<Record<string, boolean>>({});
  const [journalFor, setJournalFor] = useState<Row>();
  const [error, setError] = useState('');
  const { run, busy } = useBankingCommand();
  const keys = useRef<Record<string, string>>({});
  const keyFor = (action: string) => (keys.current[action] ??= crypto.randomUUID());
  const done = (action: string) => delete keys.current[action];

  const suggestions = useQuery({
    queryKey: [BANKING, 'suggestions', accountId, days],
    queryFn: () =>
      request<{ items: Row[]; unmatchedStatementLines: number }>(`${base}/suggestions?days=${days}`),
  });
  const filters = { status, q: q.trim() };
  const lines = useCursorPage(
    [BANKING, 'statement-lines', accountId],
    `${base}/statement-lines`,
    filters,
    50,
  );
  const candidates = useCursorPage(
    [BANKING, 'candidates', accountId],
    `${base}/candidates`,
    { status: status === 'all' ? 'all' : status, q: q.trim() },
    50,
  );
  const sugg = suggestions.data?.items ?? [];
  const chosen = sugg.filter((s) => confirmed[text(s.statementLineId)]);
  const statementCount = Object.keys(statements).length;
  const ledgerCount = Object.keys(ledger).length;
  const balanced = statementCount > 0 && ledgerCount > 0 && cents(statements) === cents(ledger);
  const shape = (statementCount === 1 || ledgerCount === 1) && statementCount + ledgerCount >= 2;

  async function confirm() {
    setError('');
    try {
      await run(
        `${base}/matches`,
        {
          groups: chosen.slice(0, 200).map((s) => ({
            statementLineIds: [s.statementLineId],
            ledgerLineIds: [s.ledgerLineId],
            kind: 'SUGGESTED',
            rule: text(s.explanation).slice(0, 300),
            score: s.score,
          })),
        },
        keyFor('confirm'),
        `${fmt(chosen.length)} suggested ${chosen.length === 1 ? 'match' : 'matches'} confirmed.`,
      );
      done('confirm');
      setConfirmed({});
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function matchSelected() {
    setError('');
    try {
      await run(
        `${base}/matches`,
        {
          groups: [
            {
              statementLineIds: Object.keys(statements),
              ledgerLineIds: Object.keys(ledger),
              kind: 'MANUAL',
            },
          ],
        },
        keyFor('match'),
        'Lines matched.',
      );
      done('match');
      setStatements({});
      setLedger({});
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function unmatch(matchId: string) {
    setError('');
    try {
      await run(
        `/banking/matches/${encodeURIComponent(matchId)}/unmatch`,
        {},
        keyFor(`unmatch:${matchId}`),
        'Match undone.',
      );
      done(`unmatch:${matchId}`);
    } catch (e) {
      setError((e as Error).message);
    }
  }

  const toggle = (set: typeof setStatements, row: Row) =>
    set((picked) => {
      const next = { ...picked };
      if (next[row.id] !== undefined) delete next[row.id];
      else next[row.id] = num(row.amount);
      return next;
    });

  return (
    <div className="bank-match">
      <section className="bank-suggestions" aria-label="Suggested matches">
        <div className="inv-toolbar">
          <div className="inv-filters">
            <strong>Suggestions</strong>
            <label className="inv-date">
              Date window
              <select value={days} onChange={(e) => setDays(Number(e.target.value))}>
                {[0, 2, 5, 10, 30].map((d) => (
                  <option key={d} value={d}>
                    {d === 0 ? 'Same day' : `±${d} days`}
                  </option>
                ))}
              </select>
            </label>
          </div>
          <div className="inv-actions">
            <button
              type="button"
              className="button secondary small"
              disabled={!writable || sugg.length === 0}
              onClick={() =>
                setConfirmed(
                  chosen.length === sugg.length
                    ? {}
                    : Object.fromEntries(sugg.map((s) => [text(s.statementLineId), true])),
                )
              }
            >
              {chosen.length === sugg.length && sugg.length ? 'Clear' : 'Select all'}
            </button>
            <button
              type="button"
              className="button primary small"
              disabled={!writable || busy || chosen.length === 0}
              onClick={confirm}
            >
              {busy ? <LoaderCircle className="spin" size={14} /> : <Check size={14} />} Confirm{' '}
              {chosen.length ? fmt(chosen.length) : ''}
            </button>
          </div>
        </div>
        <QueryState
          pending={suggestions.isPending}
          error={suggestions.error}
          retry={() => suggestions.refetch()}
        >
          {sugg.length === 0 ? (
            <p className="bank-hint">
              No suggestions: no unmatched statement line has a ledger line of the same amount.
            </p>
          ) : (
            <ul className="bank-suggestion-list">
              {sugg.map((s) => {
                const id = text(s.statementLineId);
                return (
                  <li key={id}>
                    <label>
                      <input
                        type="checkbox"
                        disabled={!writable}
                        checked={!!confirmed[id]}
                        onChange={(e) => setConfirmed((c) => ({ ...c, [id]: e.target.checked }))}
                      />
                      <span
                        className={`badge ${num(s.score) >= 90 ? 'green' : num(s.score) >= 60 ? 'blue' : 'amber'}`}
                      >
                        <i />
                        {fmt(s.score)}
                      </span>
                      <span className="bank-suggestion-body">
                        <strong>
                          {money(s.amount)} · {date(s.statementDate)} {text(s.statementDescription)}
                        </strong>
                        <span>
                          ↔ {text(s.ledgerDocument)} · {date(s.ledgerDate)}{' '}
                          {text(s.ledgerParty || s.ledgerDescription)}
                        </span>
                        <em>
                          {RULE_LABELS[text(s.rule)] ?? text(s.rule)}: {text(s.explanation)}
                        </em>
                      </span>
                    </label>
                  </li>
                );
              })}
            </ul>
          )}
        </QueryState>
      </section>

      <div className="inv-toolbar">
        <div className="inv-filters">
          <label className="inv-date">
            Show
            <select value={status} onChange={(e) => setStatus(e.target.value)}>
              {STATUS.map((s) => (
                <option key={s.value} value={s.value}>
                  {s.label}
                </option>
              ))}
            </select>
          </label>
          <label className="inv-date">
            Search
            <input
              type="search"
              value={q}
              placeholder="Text, reference or amount"
              onChange={(e) => setQ(e.target.value)}
            />
          </label>
        </div>
        <div className="inv-actions bank-selection" aria-live="polite">
          <span>
            Statement {fmt(statementCount)} · {money(cents(statements) / 100)} — Ledger {fmt(ledgerCount)} ·{' '}
            {money(cents(ledger) / 100)}
          </span>
          <button
            type="button"
            className="button primary small"
            disabled={!writable || busy || !balanced || !shape}
            title={
              statementCount + ledgerCount < 2
                ? 'Select lines on both sides'
                : !shape
                  ? 'Select one line on one side'
                  : !balanced
                    ? 'The selected amounts are not equal'
                    : undefined
            }
            onClick={matchSelected}
          >
            <Link2 size={14} /> Match selected
          </button>
        </div>
      </div>
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      <div className="bank-columns">
        <section aria-label="Bank statement lines">
          <h4>Bank statement</h4>
          <PageState paged={lines}>
            {lines.rows.length === 0 ? (
              <Empty title="No statement lines" body="Import a statement to start matching." />
            ) : (
              <ul className="bank-lines">
                {lines.rows.map((row) => (
                  <li key={row.id} className={statements[row.id] !== undefined ? 'picked' : undefined}>
                    <label>
                      <input
                        type="checkbox"
                        disabled={!writable || !!row.match_id || !!row.before_opening}
                        checked={statements[row.id] !== undefined}
                        onChange={() => toggle(setStatements, row)}
                        aria-label={`Select statement line of ${date(row.txn_date)} ${money(row.amount)}`}
                      />
                      <span className="bank-line-body">
                        <strong>
                          {date(row.txn_date)} · <span className="acc-amount">{money(row.amount)}</span>
                        </strong>
                        <span>{[row.description, row.reference].map(text).filter(Boolean).join(' · ')}</span>
                        {row.match_id ? (
                          <em>
                            Matched to {text(row.matched_to) || 'ledger lines'} (
                            {text(row.match_kind).toLowerCase()})
                            {row.locked_by ? ` · locked by ${text(row.locked_by)}` : ''}
                          </em>
                        ) : row.journal_id ? (
                          <em>
                            Journal {text(row.journal_number)} · {text(row.journal_status).toLowerCase()}
                          </em>
                        ) : null}
                      </span>
                    </label>
                    {row.match_id && !row.locked_by && (
                      <button
                        type="button"
                        className="button secondary small"
                        disabled={!writable || busy}
                        onClick={() => unmatch(text(row.match_id))}
                      >
                        <Unlink size={13} /> Unmatch
                      </button>
                    )}
                    {!row.match_id && !row.journal_id && !row.before_opening && (
                      <button
                        type="button"
                        className="button secondary small"
                        disabled={!writable}
                        onClick={() => setJournalFor(row)}
                      >
                        <Receipt size={13} /> Journal
                      </button>
                    )}
                  </li>
                ))}
              </ul>
            )}
            <PageFooter paged={lines} label="lines" />
          </PageState>
        </section>
        <section aria-label="Ledger lines of the bank account">
          <h4>Books</h4>
          <PageState paged={candidates}>
            {candidates.rows.length === 0 ? (
              <Empty
                title="No ledger lines"
                body="Receipts, payments and journals on this account appear here."
              />
            ) : (
              <ul className="bank-lines">
                {candidates.rows.map((row) => (
                  <li key={row.id} className={ledger[row.id] !== undefined ? 'picked' : undefined}>
                    <label>
                      <input
                        type="checkbox"
                        disabled={!writable || !!row.match_id}
                        checked={ledger[row.id] !== undefined}
                        onChange={() => toggle(setLedger, row)}
                        aria-label={`Select ledger line ${text(row.document ?? row.reference)} ${money(row.amount)}`}
                      />
                      <span className="bank-line-body">
                        <strong>
                          {date(row.posting_date)} · <span className="acc-amount">{money(row.amount)}</span>
                        </strong>
                        <span>
                          {[row.document ?? row.reference, row.document_reference, row.party]
                            .map(text)
                            .filter(Boolean)
                            .join(' · ')}
                        </span>
                        {row.match_id ? (
                          <em>
                            Matched ({text(row.match_kind).toLowerCase()})
                            {row.locked_by ? ` · locked by ${text(row.locked_by)}` : ''}
                          </em>
                        ) : (
                          <em>{text(row.description)}</em>
                        )}
                      </span>
                    </label>
                  </li>
                ))}
              </ul>
            )}
            <PageFooter paged={candidates} label="lines" />
          </PageState>
        </section>
      </div>
      <AnimatePresence>
        {journalFor && <LineJournalDialog line={journalFor} onClose={() => setJournalFor(undefined)} />}
      </AnimatePresence>
    </div>
  );
}
