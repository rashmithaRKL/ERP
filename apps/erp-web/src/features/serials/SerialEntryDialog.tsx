import { useRef, useState } from 'react';
import type { FormEvent, KeyboardEvent } from 'react';
import { CheckCircle2, LoaderCircle, ScanBarcode, Trash2, TriangleAlert } from 'lucide-react';
import { Overlay } from '../../components';
import { addSerials, expectedCount, serialFeedback, serialListProblem, splitSerials } from './serials';
import type { SerialFormat } from './serials';
import './serials.css';

type Feedback = { tone: 'valid' | 'invalid' | 'warn'; text: string };

/** What the entry box says about the serials just added (pure, for tests). */
export function entryFeedback(
  added: string[],
  duplicates: string[],
  format: SerialFormat,
  serverProblems: Record<string, string> = {},
): Feedback | null {
  if (duplicates.length) return { tone: 'warn', text: `Already entered: ${duplicates.join(', ')}.` };
  const last = added[added.length - 1];
  if (!last) return null;
  const check = serialFeedback(last, format);
  const server = serverProblems[last];
  if (check.problem) return { tone: 'invalid', text: `${last}: ${check.problem}` };
  if (server) return { tone: 'invalid', text: `${last}: ${server}` };
  if (check.warning) return { tone: 'warn', text: `${last}: ${check.warning}` };
  if (check.imeiValid) return { tone: 'valid', text: `${last}: IMEI check digit is correct.` };
  return { tone: 'valid', text: `${last} added.` };
}

/**
 * V112 (MB-6b) serial entry for one line of a serial-tracked item: scan (a wedge scanner types the serial and Enter) or
 * type serials, paste several at once, and confirm when the count matches the quantity. Each serial gets format and
 * IMEI check-digit feedback as it is entered. `check` (optional) asks the server about one serial (e.g. "in stock at
 * this warehouse") and resolves to a problem in words or ''.
 */
export function SerialEntryDialog({
  title,
  item,
  quantity,
  initial = [],
  format = 'ANY',
  check,
  confirmLabel = 'Use these serials',
  pending = false,
  error: outerError = '',
  onConfirm,
  onClose,
}: {
  title?: string;
  /** The item's SKU and name, shown in the subtitle. */
  item: string;
  quantity: string | number;
  initial?: string[];
  format?: SerialFormat;
  check?: (serial: string) => Promise<string>;
  confirmLabel?: string;
  /** The caller is saving the confirmed serials. */
  pending?: boolean;
  /** The caller's save failed (shown under the list). */
  error?: string;
  onConfirm: (serials: string[]) => void;
  onClose: () => void;
}) {
  const [serials, setSerials] = useState<string[]>(initial);
  const [draft, setDraft] = useState('');
  const [feedback, setFeedback] = useState<Feedback | null>(null);
  const [problems, setProblems] = useState<Record<string, string>>({});
  const [checking, setChecking] = useState(0);
  const [error, setError] = useState('');
  const input = useRef<HTMLInputElement>(null);
  const expected = expectedCount(quantity);

  async function add(raw: string) {
    const incoming = splitSerials(raw);
    setDraft('');
    if (!incoming.length) return;
    const { list, duplicates } = addSerials(serials, incoming);
    const added = list.slice(serials.length);
    setSerials(list);
    setError('');
    setFeedback(entryFeedback(added, duplicates, format));
    input.current?.focus();
    const toCheck = check ? added.filter((s) => !serialFeedback(s, format).problem) : [];
    if (!check || !toCheck.length) return;
    setChecking((n) => n + 1);
    try {
      const results = await Promise.all(
        toCheck.map(async (s) => [s, await check(s).catch((e: Error) => e.message)] as const),
      );
      const found = Object.fromEntries(results.filter(([, p]) => p));
      setProblems((prev) => ({ ...prev, ...Object.fromEntries(results) }));
      if (Object.keys(found).length) setFeedback(entryFeedback(added, [], format, found));
    } finally {
      setChecking((n) => n - 1);
    }
  }

  function remove(serial: string) {
    setSerials((list) => list.filter((s) => s !== serial));
    setFeedback(null);
    setError('');
  }

  function onKey(event: KeyboardEvent<HTMLInputElement>) {
    if (event.key === 'Enter') {
      event.preventDefault();
      void add(draft);
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (draft.trim()) {
      void add(draft);
      return;
    }
    const problem = serialListProblem(serials, quantity, format);
    if (problem) return setError(problem);
    const server = serials.find((s) => problems[s]);
    if (server) return setError(`${server}: ${problems[server]}`);
    onConfirm(serials);
  }

  const countClass =
    expected !== null && serials.length === expected
      ? 'complete'
      : expected !== null && serials.length > expected
        ? 'over'
        : '';
  const shownError = error || outerError;
  return (
    <Overlay
      title={title || 'Serial numbers'}
      subtitle={`${item} · one serial per unit`}
      onClose={() => !pending && onClose()}
    >
      <form onSubmit={submit}>
        <div className="serial-entry">
          <div className="serial-entry-head">
            <span className={`serial-count ${countClass}`} aria-live="polite">
              {expected === null
                ? 'Enter a whole quantity first'
                : `${serials.length} of ${expected} serial${expected === 1 ? '' : 's'}`}
            </span>
            {format === 'IMEI' && <span className="chip">IMEI (15 digits)</span>}
            {checking > 0 && <LoaderCircle className="spin" size={14} aria-label="Checking serials" />}
          </div>
          <div className="serial-scan">
            <label className="field">
              <span>Scan or type a serial{format === 'IMEI' ? ' / IMEI' : ''}</span>
              <input
                ref={input}
                value={draft}
                autoComplete="off"
                spellCheck={false}
                maxLength={20000}
                disabled={pending}
                placeholder="Scan, or paste several separated by new lines or commas"
                onChange={(e) => setDraft(e.target.value)}
                onKeyDown={onKey}
                onPaste={(e) => {
                  const pasted = e.clipboardData.getData('text');
                  if (splitSerials(pasted).length > 1) {
                    e.preventDefault();
                    void add(pasted);
                  }
                }}
              />
            </label>
            <button
              type="button"
              className="button secondary"
              disabled={pending}
              onClick={() => void add(draft)}
            >
              <ScanBarcode size={15} />
              Add
            </button>
          </div>
          {feedback && (
            <p className={`serial-feedback ${feedback.tone}`} role="status">
              {feedback.text}
            </p>
          )}
          {serials.length > 0 && (
            <ol className="serial-list" aria-label="Entered serials">
              {serials.map((serial) => {
                const check = serialFeedback(serial, format);
                const problem = check.problem || problems[serial] || '';
                return (
                  <li key={serial} className={problem ? 'invalid' : undefined}>
                    <code>{serial}</code>
                    {problem || check.warning ? (
                      <span className={`serial-flag ${problem ? 'invalid' : 'warn'}`}>
                        <TriangleAlert size={13} aria-hidden="true" /> {problem || check.warning}
                      </span>
                    ) : (
                      check.imeiValid && (
                        <span className="serial-flag valid">
                          <CheckCircle2 size={13} aria-hidden="true" /> IMEI
                        </span>
                      )
                    )}
                    <button
                      type="button"
                      className="icon-button"
                      aria-label={`Remove ${serial}`}
                      disabled={pending}
                      onClick={() => remove(serial)}
                    >
                      <Trash2 size={14} />
                    </button>
                  </li>
                );
              })}
            </ol>
          )}
          {shownError && (
            <div className="form-error" role="alert">
              {shownError}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          {serials.length > 0 && (
            <button
              type="button"
              className="button danger-ghost"
              disabled={pending}
              onClick={() => setSerials([])}
            >
              Clear
            </button>
          )}
          <span className="grow" />
          <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={pending || checking > 0}>
            {pending && <LoaderCircle className="spin" size={15} />}
            {confirmLabel}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
