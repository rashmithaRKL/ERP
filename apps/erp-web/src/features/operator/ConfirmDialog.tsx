import { useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { LoaderCircle, TriangleAlert } from 'lucide-react';
import { Overlay } from '../../components';
import { newRequestKey } from '../../lib/idempotency';

export type ConfirmSpec<T = unknown> = {
  title: string;
  /** Names the client (and the administrator) the action applies to. */
  subject: string;
  message: ReactNode;
  confirmLabel: string;
  destructive?: boolean;
  /** Ask for an audited reason (5–400 characters). */
  reason?: boolean;
  run: (reason: string, key: string) => Promise<T>;
  onDone?: (result: T) => void;
};

/**
 * Confirmation for an operator command. The subject line names the client and the administrator, destructive actions
 * are styled as such, and one idempotency key is kept per opening so a retry after an error cannot repeat the change.
 */
export function ConfirmDialog<T>({ spec, onClose }: { spec: ConfirmSpec<T>; onClose: () => void }) {
  const key = useRef(newRequestKey());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const reason = String(new FormData(event.currentTarget).get('reason') ?? '').trim();
    setPending(true);
    setError('');
    try {
      const result = await spec.run(reason, key.current);
      onClose();
      spec.onDone?.(result);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setPending(false);
    }
  }
  return (
    <Overlay
      title={spec.title}
      subtitle={spec.subject}
      onClose={() => !pending && onClose()}
      focusFirstField={!!spec.reason}
      className={spec.destructive ? 'op-confirm destructive' : 'op-confirm'}
    >
      <form onSubmit={(event) => void submit(event)}>
        <div className="form-fields">
          <div className={spec.destructive ? 'platform-warning op-danger' : 'op-confirm-message'}>
            {spec.destructive && <TriangleAlert size={16} aria-hidden="true" />}
            <div>{spec.message}</div>
          </div>
          {spec.reason && (
            <label className="field">
              <span>Reason</span>
              <textarea name="reason" required minLength={5} maxLength={400} />
              <em>Recorded in the activity log. Enter 5–400 characters.</em>
            </label>
          )}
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
          <button className={`button ${spec.destructive ? 'danger' : 'primary'}`} disabled={pending}>
            {pending && <LoaderCircle size={16} className="spin" />}
            {spec.confirmLabel}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
