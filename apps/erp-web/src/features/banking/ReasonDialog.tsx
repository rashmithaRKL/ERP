import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { useBankingCommand } from './api';

/** A banking command that needs a reason (5–400 characters), kept in the audit trail. */
export function ReasonDialog({
  title,
  subtitle,
  action,
  url,
  success,
  onClose,
  onDone,
}: {
  title: string;
  subtitle?: string;
  action: string;
  url: string;
  success: string;
  onClose: () => void;
  onDone?: () => void;
}) {
  const { run, busy } = useBankingCommand();
  const key = useRef(crypto.randomUUID());
  const [error, setError] = useState('');
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const reason = String(new FormData(e.currentTarget).get('reason') ?? '').trim();
    setError('');
    try {
      await run(url, { reason }, key.current, success);
      onClose();
      onDone?.();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay title={title} subtitle={subtitle} onClose={() => !busy && onClose()}>
      <form onSubmit={submit}>
        <div className="form-fields">
          <label className="field" style={{ gridColumn: '1 / -1' }}>
            <span>Reason</span>
            <textarea name="reason" required minLength={5} maxLength={400} rows={3} />
          </label>
          {error && (
            <div className="form-error" role="alert" style={{ gridColumn: '1 / -1' }}>
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy}>
            {busy && <LoaderCircle className="spin" size={15} />}
            {action}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
