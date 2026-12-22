import { useRef, useState } from 'react';
import type { FormEvent, KeyboardEvent } from 'react';
import { CheckCircle2, LoaderCircle, ScanBarcode, Trash2, TriangleAlert } from 'lucide-react';
import { Overlay } from '../../components';
import {
  addSerials,
  expectedCount,
  imeiCheck,
  imeiProblem,
  serialListProblem,
  splitSerials,
} from './serials';
import './serials.css';

/**
 * V112 (MB-6b) serial entry for one line of a serial-tracked item: scan (a wedge scanner types the serial and Enter) or
 * type serials, paste several at once, and confirm when the count matches the quantity. 15-digit numbers get IMEI
 * check-digit feedback as they are entered. `check` (optional) asks the server about one serial (e.g. "in stock at this
 * warehouse") and returns a problem in words or ''.
 */
export function SerialEntryDialog({
  title,
  item,
  quantity,
  initial = [],
  imeiRequired = false,
  check,
  confirmLabel = 'Use these serials',
  onConfirm,
  onClose,
}: {
  title?: string;
  /** The item's SKU and name, shown in the subtitle. */
  item: string;
  quantity: string | number;
  initial?: string[];
  imeiRequired?: boolean;
  check?: (serial: string) => Promise<string>;
  confirmLabel?: string;
  onConfirm: (serials: string[]) => void;
  onClose: () => void;
}) {
  const [serials, setSerials] = useState<string[]>(initial);
  const [draft, setDraft] = useState('');
  const [feedback, setFeedback] = useState<{ tone: 'valid' | 'invalid' | 'warn'; text: string } | null>(null);
  const [problems, setProblems] = useState<Record<string, string>>({});
  const [checking, setChecking] = useState(false);
  const [error, setError] = useState('');
  const input = useRef<HTMLInputElement>(null);
  const expected = expectedCount(quantity);

  async function add(raw: string) {
    const incoming = splitSerials(raw);
    if (!incoming.length) return;
    const { list, duplicates } = addSerials(serials, incoming);
    const added = list.slice(serials.length);
    setSerials(list);
    setDraft('');
    setError('');
    const last = added[added.length - 1];
    if (duplicates.length) setFeedback({ tone: 'warn', text: `Already entered: ${duplicates.join(', ')}.` });
    else if (last) {
      const imei = imeiCheck(last);
      const problem = imeiProblem(last, imeiRequired);
      setFeedback(
        problem
          ? { tone: 'invalid', text: `${last}: ${problem}` }
          : imei.kind === 'valid'
            ? { tone: 'valid', text: `${last}: ${imei.message}` }
            : { tone: 'valid', text: `${last} added.` },
      );
    }
    if (check && added.length) {
      setChecking(true);
      try {
        const results = await Promise.all(
          added.map(async (s) => [s, await check(s).catch((e: Error) => e.message)] as const),
        );
        const found = results.filter(([, p]) => p);
        setProblems((prev) => ({ ...prev, ...Object.fromEntries(results) }));
        if (found.length) setFeedback({ tone: 'invalid', text: `${found[0][0]}: ${found[0][1]}` });
      } finally {
        setChecking(false);
      }
    }
    input.current?.focus();
  }

  function remove(serial: string) {
    setSerials(serials.filter((s) => s !== serial));
    setProblems(({ [serial]: _removed, ...rest }) => rest);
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
    const problem = serialListProblem(serials, quantity, imeiRequired);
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
  return (
    <Overlay title={title || 'Serial numbers'} subtitle={`${item} · one serial per unit`} onClose={onClose}>
      <form onSubmit={submit}>
        <div className="serial-entry">
          <div className="serial-entry-head">
            <span className={`serial-count ${countClass}`} aria-live="polite">
              {expected === null
                ? 'Enter a whole quantity first'
                : `${serials.length} of ${expected} serial${expected === 1 ? '' : 's'}`}
            </span>
            {imeiRequired && <span className="chip">IMEI required</span>}
            {checking && <LoaderCircle className="spin" size={14} aria-label="Checking" />}
          </div>
          <div className="serial-scan">
            <label className="field">
              <span>Scan or type a serial / IMEI</span>
              <input
                ref={input}
                value={draft}
                autoComplete="off"
                spellCheck={false}
                maxLength={4000}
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
            <button type="button" className="button secondary" onClick={() => void add(draft)}>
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
                const imei = imeiCheck(serial);
                const problem = imeiProblem(serial, imeiRequired) || problems[serial] || '';
                return (
                  <li key={serial} className={problem ? 'invalid' : undefined}>
                    <code>{serial}</code>
                    {problem ? (
                      <span className="serial-flag invalid" title={problem}>
                        <TriangleAlert size={13} aria-hidden="true" /> {problem}
                      </span>
                    ) : (
                      imei.kind === 'valid' && (
                        <span className="serial-flag valid">
                          <CheckCircle2 size={13} aria-hidden="true" /> IMEI
                        </span>
                      )
                    )}
                    <button
                      type="button"
                      className="icon-button"
                      aria-label={`Remove ${serial}`}
                      onClick={() => remove(serial)}
                    >
                      <Trash2 size={14} />
                    </button>
                  </li>
                );
              })}
            </ol>
          )}
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          {serials.length > 0 && (
            <button type="button" className="button danger-ghost" onClick={() => setSerials([])}>
              Clear
            </button>
          )}
          <span className="grow" />
          <button type="button" className="button secondary" onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={checking}>
            {confirmLabel}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
