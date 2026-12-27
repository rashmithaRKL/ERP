import { useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { LoaderCircle } from 'lucide-react';
import { newRequestKey } from '../lib/idempotency';
import { LookupPicker } from './LookupPicker';
import type { LookupFilter, LookupKind } from './lookup';
import { Overlay } from './Overlay';
import { useLocale } from '../features/i18n/LocaleProvider';

export type Field = {
  name: string;
  label: string;
  type?: string;
  options?: { value: string; label: string }[];
  defaultValue?: string;
  min?: string;
  step?: string;
  hint?: string;
  optional?: boolean;
  /** EP-1e: pick a partner or item through the server-side search instead of `options`. */
  lookup?: { kind: LookupKind; filter?: LookupFilter; noun?: string };
  /** MB-6g: a custom control that submits its own value under `name` (the product photo picker). */
  control?: ReactNode;
};
export type FormSpec = {
  title: string;
  description?: string;
  fields: Field[];
  submit?: string;
  run: (values: Record<string, string>, key: string) => Promise<unknown>;
  /**
   * A dialog of its own in place of the generic field list (the shop's one-screen "Add product" form). It saves through
   * its own requests; `run` is then not called.
   */
  render?: (props: { onClose: () => void; onSuccess: () => void; blocked?: string }) => ReactNode;
};
export const FORM_QUEUED = Symbol('form-queued');
/**
 * Generic transaction form. `spec.run` receives the submitted values and a stable idempotency key
 * (one per dialog instance, so retries after an error reuse the same key).
 */
export function FormDialog({
  spec,
  onClose,
  onSuccess,
  blocked,
}: {
  spec: FormSpec;
  onClose: () => void;
  onSuccess: () => void;
  /** V36: why saving is not possible right now (read-only licence); shown in the form, submit disabled. */
  blocked?: string;
}) {
  const { t } = useLocale();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const requestKey = useRef(newRequestKey());
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const values = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<string, string>;
    setPending(true);
    setError('');
    try {
      const result = await spec.run(values, requestKey.current);
      if (result !== FORM_QUEUED) onSuccess();
      onClose();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setPending(false);
    }
  }
  if (spec.render) return spec.render({ onClose, onSuccess, blocked });
  return (
    <Overlay
      title={spec.title}
      subtitle={spec.description}
      onClose={() => {
        if (!pending) onClose();
      }}
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          {spec.fields.map((f) => (
            <label className="field" key={f.name}>
              <span>
                {f.label}
                {f.optional && <small>{t('Optional')}</small>}
              </span>
              {f.control ? (
                f.control
              ) : f.lookup ? (
                <LookupPicker
                  kind={f.lookup.kind}
                  filter={f.lookup.filter}
                  noun={f.lookup.noun}
                  name={f.name}
                  label={f.label}
                  required={!f.optional}
                  defaultValue={f.defaultValue}
                  emptyLabel={f.optional ? t('No selection') : undefined}
                />
              ) : f.options ? (
                <select name={f.name} required={!f.optional} defaultValue={f.defaultValue || ''}>
                  <option value="" disabled={!f.optional}>
                    {t('Select {what}', { what: f.label.toLowerCase() })}
                  </option>
                  {f.options.map((o) => (
                    <option key={o.value} value={o.value}>
                      {o.label}
                    </option>
                  ))}
                </select>
              ) : f.type === 'textarea' ? (
                <textarea
                  name={f.name}
                  rows={3}
                  required={!f.optional}
                  maxLength={2000}
                  defaultValue={f.defaultValue}
                />
              ) : (
                <input
                  name={f.name}
                  type={f.type || 'text'}
                  required={!f.optional}
                  defaultValue={f.defaultValue}
                  min={f.min}
                  step={f.step || (f.type === 'number' ? '0.000001' : undefined)}
                  maxLength={f.type === 'text' || !f.type ? 160 : undefined}
                />
              )}
              {f.hint && <em>{f.hint}</em>}
            </label>
          ))}
          {blocked && (
            <div role="note" className="readonly-note">
              {blocked}
            </div>
          )}
          {error && (
            <div role="alert" className="form-error">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" onClick={onClose} disabled={pending}>
            {t('Cancel')}
          </button>
          <button className="button primary" disabled={pending || !!blocked} title={blocked}>
            {pending && <LoaderCircle className="spin" size={16} />}
            {spec.submit || t('Save changes')}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
