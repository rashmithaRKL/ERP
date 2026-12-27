import { useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { request } from '../../lib/api';
import { PASSWORD_MAX, PASSWORD_MIN, refreshToken } from './api';
import { englishText } from '../i18n/catalog';
import { useLocale } from '../i18n/LocaleProvider';
import type { Translate } from '../i18n/LocaleProvider';

/** The first local rule a new password breaks (the server applies the same policy), or an empty string. */
export function newPasswordProblem(
  password: string,
  confirmation: string,
  email: string,
  t: Translate = englishText,
): string {
  if (password.length < PASSWORD_MIN)
    return t('Use at least {count} characters. A short sentence is easy to remember.', {
      count: PASSWORD_MIN,
    });
  if (password !== confirmation) return t('The new passwords do not match.');
  if (password.trim().toLowerCase() === email.trim().toLowerCase())
    return t('Your password cannot be your email address.');
  return '';
}

/**
 * Current / new / confirm password fields and the `POST /auth/password` call, shared by the profile dialog and the
 * forced change screen. `render` lays out the fields, the error and the pending state.
 */
export function usePasswordChange(email: string, onChanged: () => void) {
  const { t } = useLocale();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const key = useRef(crypto.randomUUID());
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const values = Object.fromEntries(new FormData(e.currentTarget).entries()) as Record<string, string>;
    const problem = newPasswordProblem(values.newPassword, values.confirmPassword, email, t);
    setError(problem);
    if (problem) return;
    setPending(true);
    try {
      await request(
        '/auth/password',
        { currentPassword: values.currentPassword, newPassword: values.newPassword },
        key.current,
      );
      key.current = crypto.randomUUID();
      await refreshToken();
      onChanged();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setPending(false);
    }
  }
  return { pending, error, submit };
}

/** Without `currentLabel` (V97 activation) only the new and confirmation fields are shown. */
export function PasswordFields({ currentLabel, children }: { currentLabel?: string; children?: ReactNode }) {
  const { t } = useLocale();
  return (
    <>
      {currentLabel && (
        <label className="field">
          <span>{currentLabel}</span>
          <input
            name="currentPassword"
            type="password"
            autoComplete="current-password"
            required
            maxLength={PASSWORD_MAX}
          />
        </label>
      )}
      <label className="field">
        <span>
          {t('New password')}
          <small>{t('{count}+ characters', { count: PASSWORD_MIN })}</small>
        </span>
        <input
          name="newPassword"
          type="password"
          autoComplete="new-password"
          required
          minLength={PASSWORD_MIN}
          maxLength={PASSWORD_MAX}
        />
      </label>
      <label className="field">
        <span>{t('Confirm new password')}</span>
        <input
          name="confirmPassword"
          type="password"
          autoComplete="new-password"
          required
          minLength={PASSWORD_MIN}
          maxLength={PASSWORD_MAX}
        />
      </label>
      {children}
    </>
  );
}
