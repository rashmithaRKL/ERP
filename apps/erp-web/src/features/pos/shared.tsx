import { useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { newRequestKey } from '../../lib/idempotency';
import { num, text } from '../../lib/format';
import { posAmount, posMoney } from './money';
import { SALE_STATUS, SESSION_STATUS } from './api';
import { useLocale } from '../i18n/LocaleProvider';

/** A money cell, right-aligned. */
export function Money({ value, dash = true }: { value: unknown; dash?: boolean }) {
  if (dash && (value === null || value === undefined || value === ''))
    return <span className="pos-amount">—</span>;
  return <span className="pos-amount">{posMoney(value)}</span>;
}

/** Over/short: negative (short) in red, over in amber. */
export function Variance({ value }: { value: unknown }) {
  if (value === null || value === undefined || value === '') return <span className="pos-amount">—</span>;
  const n = num(value);
  const cls = n < 0 ? 'pos-variance-short' : n > 0 ? 'pos-variance-over' : '';
  return (
    <span className={`pos-amount ${cls}`}>
      {n > 0 ? '+' : ''}
      {posAmount(n)}
    </span>
  );
}

export function StatusBadge({ value, kind }: { value: unknown; kind: 'session' | 'sale' }) {
  const map = kind === 'session' ? SESSION_STATUS : SALE_STATUS;
  const s = map[text(value)] ?? { label: text(value).toLowerCase(), tone: 'gray' };
  return (
    <span className={`badge ${s.tone}`}>
      <i />
      {s.label}
    </span>
  );
}

/**
 * A POS dialog with a form: `run` receives the form and the dialog's idempotency key (the same for every retry of this
 * opening). Errors stay in the dialog.
 */
export function PosDialog({
  title,
  subtitle,
  submit,
  wide,
  disabled,
  embedded,
  closeOnSuccess = true,
  onClose,
  run,
  children,
}: {
  title: string;
  subtitle?: string;
  submit: string;
  wide?: boolean;
  disabled?: boolean;
  embedded?: boolean;
  closeOnSuccess?: boolean;
  onClose: () => void;
  run: (form: FormData, key: string) => Promise<unknown>;
  children: ReactNode;
}) {
  const { t } = useLocale();
  const key = useRef(newRequestKey());
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  async function onSubmit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setPending(true);
    setError('');
    try {
      await run(new FormData(e.currentTarget), key.current);
      if (closeOnSuccess) onClose();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setPending(false);
    }
  }
  const form = (
    <form onSubmit={onSubmit}>
      <div className="pos-form">
        {children}
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
          {t('Cancel')}
        </button>
        <button className="button primary" disabled={pending || disabled}>
          {pending && <LoaderCircle className="spin" size={15} />}
          {submit}
        </button>
      </div>
    </form>
  );
  if (embedded) return <div aria-label={title}>{form}</div>;
  return (
    <Overlay title={title} subtitle={subtitle} wide={wide} onClose={() => !pending && onClose()}>
      {form}
    </Overlay>
  );
}

/** A reason prompt (3 to 200 characters), for voids, cancellations and reprints. */
export function ReasonDialog({
  title,
  subtitle,
  submit,
  label,
  optional,
  onClose,
  run,
}: {
  title: string;
  subtitle?: string;
  submit: string;
  label?: string;
  optional?: boolean;
  onClose: () => void;
  run: (reason: string, key: string) => Promise<unknown>;
}) {
  const { t } = useLocale();
  return (
    <PosDialog
      title={title}
      subtitle={subtitle}
      submit={submit}
      onClose={onClose}
      run={(f, k) => run(text(f.get('reason')).trim(), k)}
    >
      <label>
        {label ?? t('Reason')}
        <input
          name="reason"
          required={!optional}
          minLength={optional ? 0 : 3}
          maxLength={200}
          autoComplete="off"
        />
      </label>
    </PosDialog>
  );
}

export const str = (form: FormData, name: string) => text(form.get(name)).trim();
export const opt = (form: FormData, name: string) => str(form, name) || null;
export const flag = (form: FormData, name: string) => form.get(name) === 'on';
