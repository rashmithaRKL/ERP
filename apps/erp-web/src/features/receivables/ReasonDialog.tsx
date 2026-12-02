import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { text, today } from '../../lib/format';

/**
 * A reason (and optionally a date) for cancelling a draft invoice or reversing a receipt. `run` receives the values and
 * the dialog's idempotency key, which stays the same for every retry of this opening.
 */
export function ReasonDialog({
  title,
  subtitle,
  submit,
  hint,
  withDate,
  onClose,
  run,
}: {
  title: string;
  subtitle: string;
  submit: string;
  hint: string;
  withDate?: { label: string; min: string; hint: string };
  onClose: () => void;
  run: (values: { reason: string; date: string }, key: string) => Promise<unknown>;
}) {
  const key = useRef(crypto.randomUUID());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  async function onSubmit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    setPending(true);
    setError('');
    try {
      await run({ reason: text(form.get('reason')).trim(), date: text(form.get('date')) }, key.current);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setPending(false);
    }
  }
  const now = today();
  return (
    <Overlay title={title} subtitle={subtitle} onClose={() => !pending && onClose()}>
      <form onSubmit={onSubmit}>
        <div className="acc-reason">
          {withDate && (
            <label className="field">
              <span>{withDate.label}</span>
              <input
                type="date"
                name="date"
                required
                min={withDate.min}
                max={now}
                defaultValue={withDate.min > now ? withDate.min : now}
              />
              <em>{withDate.hint}</em>
            </label>
          )}
          <label className="field">
            <span>Reason</span>
            <textarea name="reason" rows={3} required minLength={5} maxLength={400} />
            <em>{hint}</em>
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={pending}>
            {pending && <LoaderCircle className="spin" size={15} />}
            {submit}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
