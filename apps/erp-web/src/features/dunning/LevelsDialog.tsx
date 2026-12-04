import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { ArrowDown, ArrowUp, LoaderCircle, Plus, Trash2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { newRequestKey } from '../../lib/idempotency';
import { num } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { DUNNERS, useDunningCommand, useLevels } from './api';
import type { DunningLevel, LevelBody } from './api';
import { levelsProblem } from './levels';

/** Most levels a tenant may keep (the server's limit). */
const MAX_LEVELS = 9;

type Draft = {
  key: string;
  id: string | null;
  name: string;
  days: string;
  min: string;
  subject: string;
  body: string;
  hold: boolean;
};

const draft = (l: DunningLevel): Draft => ({
  key: l.id ?? newRequestKey(),
  id: l.id,
  name: l.name,
  days: String(l.days_overdue),
  min: String(num(l.min_amount)),
  subject: l.subject,
  body: l.body,
  hold: l.place_hold,
});

const blank = (previous?: Draft): Draft => ({
  key: newRequestKey(),
  id: null,
  name: '',
  days: previous ? String(Number(previous.days || 0) + 14) : '7',
  min: previous?.min ?? '0',
  subject: 'Overdue invoices from {{company}}',
  body: 'Dear {{customer}},\n\n{{invoices}}\n\nTotal overdue: {{total}}\n\nKind regards,\n{{company}}',
  hold: false,
});

/** What the placeholders stand for in a letter. */
const PLACEHOLDER_HINTS: Record<string, string> = {
  customer: 'customer name',
  company: 'your company name',
  invoices: 'one line per overdue invoice',
  total: 'overdue total',
  date: 'run date',
  level: 'level name',
  oldest_due: 'oldest due date',
  days_overdue: 'most days overdue',
};

/**
 * The tenant's dunning levels (`GET` and `POST /dunning/levels`), in order: days overdue that reach the level, the
 * minimum overdue amount for a letter, the letter's subject and body with placeholders, and whether the letter places
 * a credit hold. Finance and administrators edit; everyone else reads. Saving replaces the active set; letters already
 * issued keep the texts they were sent with.
 */
export function LevelsDialog({ onClose }: { onClose: () => void }) {
  const { can } = useWorkspace();
  const editable = can(...DUNNERS);
  const levels = useLevels();
  const [drafts, setDrafts] = useState<Draft[] | null>(null);
  const [error, setError] = useState('');
  const key = useRef(newRequestKey());
  const { run, busy } = useDunningCommand();
  const rows = drafts ?? (levels.data?.items ?? []).map(draft);
  const placeholders = levels.data?.placeholders ?? Object.keys(PLACEHOLDER_HINTS);

  const change = (index: number, patch: Partial<Draft>) =>
    setDrafts(rows.map((r, i) => (i === index ? { ...r, ...patch } : r)));
  const move = (index: number, by: number) => {
    const next = [...rows];
    [next[index], next[index + by]] = [next[index + by], next[index]];
    setDrafts(next);
  };

  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const problem = levelsProblem(rows);
    setError(problem);
    if (problem) return;
    const body: LevelBody[] = rows.map((r) => ({
      id: r.id,
      name: r.name.trim(),
      daysOverdue: Number(r.days),
      minAmount: String(Number(r.min)),
      subject: r.subject,
      body: r.body,
      placeHold: r.hold,
    }));
    try {
      await run('/dunning/levels', { levels: body }, key.current, 'Dunning levels saved successfully.');
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      title="Dunning levels"
      subtitle="Letters by days overdue. No interest or fees are charged; a hold level marks the customer on credit hold"
      onClose={() => !busy && onClose()}
      wide
    >
      <form onSubmit={submit}>
        <div className="dun-levels">
          <QueryState pending={levels.isPending} error={levels.error} retry={() => levels.refetch()}>
            <div className="dun-placeholders">
              <span>Placeholders for subjects and bodies:</span>
              <ul className="dun-chips">
                {placeholders.map((p) => (
                  <li key={p}>
                    <code>{`{{${p}}}`}</code> {PLACEHOLDER_HINTS[p] ?? ''}
                  </li>
                ))}
              </ul>
            </div>
            {rows.map((r, i) => (
              <fieldset className="dun-level" key={r.key} disabled={!editable || busy}>
                <legend>
                  Level {i + 1}
                  {r.name ? ` · ${r.name}` : ''}
                </legend>
                {editable && (
                  <div className="dun-level-tools">
                    <button
                      type="button"
                      className="icon-button"
                      aria-label={`Move level ${i + 1} up`}
                      disabled={i === 0}
                      onClick={() => move(i, -1)}
                    >
                      <ArrowUp size={15} />
                    </button>
                    <button
                      type="button"
                      className="icon-button"
                      aria-label={`Move level ${i + 1} down`}
                      disabled={i === rows.length - 1}
                      onClick={() => move(i, 1)}
                    >
                      <ArrowDown size={15} />
                    </button>
                    <button
                      type="button"
                      className="icon-button"
                      aria-label={`Remove level ${i + 1}`}
                      disabled={rows.length === 1}
                      onClick={() => setDrafts(rows.filter((_, j) => j !== i))}
                    >
                      <Trash2 size={15} />
                    </button>
                  </div>
                )}
                <div className="dun-level-grid">
                  <label className="field">
                    <span>Name</span>
                    <input
                      value={r.name}
                      required
                      maxLength={60}
                      onChange={(e) => change(i, { name: e.target.value })}
                    />
                  </label>
                  <label className="field">
                    <span>Days overdue</span>
                    <input
                      type="number"
                      min={1}
                      max={3650}
                      step={1}
                      required
                      value={r.days}
                      onChange={(e) => change(i, { days: e.target.value })}
                    />
                  </label>
                  <label className="field">
                    <span>Minimum overdue (Rs.)</span>
                    <input
                      type="number"
                      min={0}
                      step="0.01"
                      required
                      value={r.min}
                      onChange={(e) => change(i, { min: e.target.value })}
                    />
                  </label>
                  <label className="dun-hold">
                    <input
                      type="checkbox"
                      checked={r.hold}
                      onChange={(e) => change(i, { hold: e.target.checked })}
                    />
                    Place on credit hold
                  </label>
                </div>
                <label className="field">
                  <span>Subject</span>
                  <input
                    value={r.subject}
                    required
                    maxLength={200}
                    onChange={(e) => change(i, { subject: e.target.value })}
                  />
                </label>
                <label className="field">
                  <span>Letter</span>
                  <textarea
                    rows={7}
                    required
                    maxLength={4000}
                    value={r.body}
                    onChange={(e) => change(i, { body: e.target.value })}
                  />
                </label>
              </fieldset>
            ))}
            {editable && (
              <button
                type="button"
                className="button secondary small dun-add"
                disabled={rows.length >= MAX_LEVELS || busy}
                onClick={() => setDrafts([...rows, blank(rows[rows.length - 1])])}
              >
                <Plus size={14} />
                Add level
              </button>
            )}
            {!editable && (
              <p className="muted inv-small">Finance users and administrators change the levels.</p>
            )}
            {error && (
              <div className="form-error" role="alert">
                {error}
              </div>
            )}
          </QueryState>
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            {editable ? 'Cancel' : 'Close'}
          </button>
          {editable && (
            <button className="button primary" disabled={busy || !levels.data}>
              {busy && <LoaderCircle className="spin" size={15} />}
              Save levels
            </button>
          )}
        </div>
      </form>
    </Overlay>
  );
}
