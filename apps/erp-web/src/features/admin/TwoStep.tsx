import { useEffect, useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { ArrowRight, Check, Copy, LoaderCircle, LogOut, ShieldAlert, ShieldCheck } from 'lucide-react';
import { Overlay } from '../../components';
import { request, token } from '../../lib/api';
import type { Session, User } from '../../lib/api';
import { endBrowserSession } from '../../lib/browserStorage';
import { dateTime, PASSWORD_MAX } from './api';
import { brandOf } from '../branding/brand';
import type { Brand } from '../branding/brand';
import { SignInBrand, SignInFoot } from '../branding/WorkspaceBrand';
import './admin.css';
import { useLocale } from '../i18n/LocaleProvider';

/**
 * V17 two-step sign-in screens: the code step of a password sign-in, the set-up an administrator must finish before
 * using the workspace, and the profile dialog to set it up, replace recovery codes or turn it off.
 */

type Setup = { secret: string; uri: string; issuer: string; account: string };

function CodeField({ recovery = false }: { recovery?: boolean }) {
  const { t } = useLocale();
  return (
    <label className="field">
      <span>{recovery ? t('Recovery code') : t('Code from your authenticator app')}</span>
      <input
        name="code"
        required
        autoFocus
        maxLength={recovery ? 16 : 6}
        inputMode={recovery ? 'text' : 'numeric'}
        pattern={recovery ? undefined : '[0-9]{6}'}
        autoComplete="one-time-code"
        placeholder={recovery ? 'abcde-fghij' : '123456'}
      />
    </label>
  );
}

function PasswordField() {
  const { t } = useLocale();
  return (
    <label className="field">
      <span>{t('Current password')}</span>
      <input
        name="currentPassword"
        type="password"
        autoComplete="current-password"
        required
        maxLength={PASSWORD_MAX}
      />
    </label>
  );
}

function ErrorLine({ error }: { error: string }) {
  return error ? (
    <div className="form-error" role="alert">
      {error}
    </div>
  ) : null;
}

/** Posts the form's fields once per idempotency key; a retry after a network error reuses the key. */
function useCommand<T>(url: string, onDone: (result: T) => void) {
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const key = useRef(crypto.randomUUID());
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const values = Object.fromEntries(new FormData(e.currentTarget).entries());
    setPending(true);
    setError('');
    try {
      const result = await request<T>(url, values, key.current);
      key.current = crypto.randomUUID();
      await token();
      onDone(result);
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setPending(false);
    }
  }
  return { pending, error, submit };
}

/** The ten one-time codes, shown once after set-up or replacement. */
export function RecoveryCodes({ codes, children }: { codes: string[] | null; children?: ReactNode }) {
  const { t } = useLocale();
  const [copied, setCopied] = useState(false);
  if (!codes)
    return (
      <div className="adm-note">
        <ShieldAlert size={16} />
        <span>
          {t('These codes were already shown and cannot be shown again. Replace them to get new ones.')}
        </span>
      </div>
    );
  return (
    <div className="mfa-codes" role="status">
      <div className="adm-note warning">
        <ShieldAlert size={16} />
        <span>
          <strong>{t('Shown once.')}</strong>{' '}
          {t(
            'Keep these recovery codes somewhere safe, away from your phone. Each one signs you in once if you lose your phone.',
          )}
        </span>
      </div>
      <ol aria-label={t('Recovery codes')}>
        {codes.map((c) => (
          <li key={c}>
            <code>{c}</code>
          </li>
        ))}
      </ol>
      <div className="adm-buttons">
        <button
          type="button"
          className="button secondary small"
          onClick={async () => {
            try {
              await navigator.clipboard.writeText(codes.join('\n'));
              setCopied(true);
            } catch {
              setCopied(false);
            }
          }}
        >
          {copied ? <Check size={13} /> : <Copy size={13} />}
          {copied ? t('Copied') : t('Copy codes')}
        </button>
        {children}
      </div>
    </div>
  );
}

/** Set-up: a new secret for the authenticator app, confirmed with the current password and a code. */
export function SetupForm({ onDone, onCancel }: { onDone: () => void; onCancel?: () => void }) {
  const { t } = useLocale();
  const [setup, setSetup] = useState<Setup>();
  const [loadError, setLoadError] = useState('');
  const [codes, setCodes] = useState<string[] | null>();
  const started = useRef(false);
  useEffect(() => {
    if (started.current) return;
    started.current = true;
    request<Setup>('/auth/mfa/setup', {})
      .then(setSetup)
      .catch((e) => setLoadError((e as Error).message));
  }, []);
  const { pending, error, submit } = useCommand<{ recoveryCodes: string[] | null }>('/auth/mfa/enable', (r) =>
    setCodes(r.recoveryCodes),
  );
  if (codes !== undefined)
    return (
      <RecoveryCodes codes={codes}>
        <button type="button" className="button primary small" onClick={onDone}>
          {t('I saved my codes')}
          <ArrowRight size={13} />
        </button>
      </RecoveryCodes>
    );
  if (loadError) return <ErrorLine error={loadError} />;
  if (!setup) return <LoaderCircle className="spin" />;
  return (
    <form onSubmit={submit} className="mfa-setup">
      <ol className="mfa-steps">
        <li>
          {t(
            'Open an authenticator app on your phone (for example Google Authenticator, Microsoft Authenticator or 1Password) and add an account with this setup key:',
          )}
          <div className="adm-secret">
            <code aria-label={t('Setup key')}>{setup.secret.match(/.{1,4}/g)?.join(' ')}</code>
          </div>
          <small className="adm-muted">
            {t('Account: {account} · time-based · 6 digits.', { account: setup.account })}{' '}
            <a href={setup.uri}>{t('Open in an authenticator app on this device')}</a>
          </small>
        </li>
        <li>{t('Enter the 6-digit code the app shows, and your password.')}</li>
      </ol>
      <div className="form-fields">
        <CodeField />
        <PasswordField />
        <ErrorLine error={error} />
      </div>
      <div className="dialog-footer">
        {onCancel && (
          <button type="button" className="button secondary" onClick={onCancel} disabled={pending}>
            {t('Cancel')}
          </button>
        )}
        <button className="button primary" disabled={pending}>
          {pending && <LoaderCircle className="spin" size={16} />}
          {t('Turn on two-step sign-in')}
        </button>
      </div>
    </form>
  );
}

function SignOutButton({ user }: { user: Session }) {
  const { t } = useLocale();
  const qc = useQueryClient();
  return (
    <button
      className="text-button"
      onClick={async () => {
        await request('/auth/logout', {});
        endBrowserSession(user);
        await token();
        qc.clear();
        window.location.reload();
      }}
    >
      <LogOut size={13} />
      {user.tenant.demo ? t('Restart demo session') : t('Sign out')}
    </button>
  );
}

function FullPage({
  brand,
  eyebrow,
  title,
  lead,
  children,
}: {
  brand: Brand;
  eyebrow: string;
  title: ReactNode;
  lead: ReactNode;
  children: ReactNode;
}) {
  return (
    <div className="login-page">
      <div className="login-story">
        <SignInBrand brand={brand} />
        <div>
          <span className="eyebrow">{eyebrow}</span>
          <h1>{title}</h1>
          <p>{lead}</p>
        </div>
        <SignInFoot brand={brand} />
      </div>
      <div className="login-form">{children}</div>
    </div>
  );
}

/** Shown while `user.mfaPending`: the password was right, the code is still due. */
export function MfaChallenge({ user, onDone }: { user: Session; onDone: () => void }) {
  const { t } = useLocale();
  const [recovery, setRecovery] = useState(false);
  const { pending, error, submit } = useCommand('/auth/mfa/verify', onDone);
  return (
    <FullPage
      brand={brandOf(user)}
      eyebrow={t('TWO-STEP SIGN-IN')}
      title={t('One more step.')}
      lead={t('Your account is protected with an authenticator app.')}
    >
      <ShieldCheck size={30} />
      <h2>{t('Enter your code')}</h2>
      <p>
        {t('Signed in as {email}.', { email: user.email })}{' '}
        {recovery
          ? t('Each recovery code works once.')
          : t('Open your authenticator app for the current code.')}
      </p>
      <form onSubmit={submit} key={recovery ? 'recovery' : 'app'}>
        <CodeField recovery={recovery} />
        <ErrorLine error={error} />
        <button className="button primary" disabled={pending}>
          {pending && <LoaderCircle className="spin" size={16} />}
          {t('Verify and continue')}
          <ArrowRight size={16} />
        </button>
      </form>
      <button className="text-button" onClick={() => setRecovery((x) => !x)}>
        {recovery ? t('Use the authenticator app instead') : t('Lost your phone? Use a recovery code')}
      </button>
      <SignOutButton user={user} />
    </FullPage>
  );
}

/** Shown while `user.mfaSetupRequired`: administrators must turn on two-step sign-in before working. */
export function MfaSetupRequired({ user, onDone }: { user: Session; onDone: () => void }) {
  const { t } = useLocale();
  return (
    <FullPage
      brand={brandOf(user)}
      eyebrow={t('PROTECT YOUR ACCOUNT')}
      title={t('Set up two-step sign-in.')}
      lead={
        user.kind === 'OPERATOR'
          ? t('Platform operators sign in with a password and a code from their phone.')
          : t('Administrators of {workspace} sign in with a password and a code from their phone.', {
              workspace: String(user.tenant.name ?? t('this workspace')),
            })
      }
    >
      <ShieldCheck size={30} />
      <h2>{t('Two-step sign-in')}</h2>
      <p>{t('Signed in as {email}. This takes about a minute.', { email: user.email })}</p>
      <SetupForm onDone={onDone} />
      <SignOutButton user={user} />
    </FullPage>
  );
}

type Mode = 'setup' | 'codes' | 'disable';

/** Profile menu → Two-step sign-in. */
export function TwoStepDialog({
  user,
  notify,
  onClose,
}: {
  user: User;
  notify: (message: string) => void;
  onClose: () => void;
}) {
  const { t } = useLocale();
  const qc = useQueryClient();
  const [mode, setMode] = useState<Mode>();
  const [codes, setCodes] = useState<string[] | null>();
  const refresh = () => qc.invalidateQueries({ queryKey: ['user'] });
  const regenerate = useCommand<{ recoveryCodes: string[] | null }>('/auth/mfa/recovery-codes', (r) => {
    setCodes(r.recoveryCodes);
    setMode(undefined);
    void refresh();
  });
  const disable = useCommand('/auth/mfa/disable', () => {
    notify(t('Two-step sign-in was turned off. Your other sessions were signed out.'));
    void refresh();
    onClose();
  });
  const confirm = mode === 'codes' ? regenerate : disable;
  return (
    <Overlay
      title={t('Two-step sign-in')}
      subtitle={
        user.mfaEnabled
          ? t('On since {date} · {count} recovery codes left', {
              date: dateTime(user.mfaEnabledAt),
              count: user.recoveryCodesLeft ?? 0,
            })
          : t('Sign in with your password and a code from an authenticator app on your phone.')
      }
      onClose={onClose}
    >
      <div className="adm-dialog-body">
        {mode === 'setup' ? (
          <SetupForm
            onCancel={() => setMode(undefined)}
            onDone={() => {
              notify('Two-step sign-in is on. Your other sessions were signed out.');
              void refresh();
              onClose();
            }}
          />
        ) : codes !== undefined ? (
          <RecoveryCodes codes={codes}>
            <button type="button" className="button primary small" onClick={() => setCodes(undefined)}>
              {t('Done')}
            </button>
          </RecoveryCodes>
        ) : mode ? (
          <form onSubmit={confirm.submit}>
            <p>
              {mode === 'codes'
                ? t('Your unused recovery codes stop working and ten new ones are shown once.')
                : t(
                    'Your account will be protected by your password only, and your other sessions sign out.',
                  )}
            </p>
            <div className="form-fields">
              <PasswordField />
              <CodeField />
              <ErrorLine error={confirm.error} />
            </div>
            <div className="dialog-footer">
              <button
                type="button"
                className="button secondary"
                onClick={() => setMode(undefined)}
                disabled={confirm.pending}
              >
                {t('Cancel')}
              </button>
              <button className="button primary" disabled={confirm.pending}>
                {confirm.pending && <LoaderCircle className="spin" size={16} />}
                {mode === 'codes' ? t('Replace recovery codes') : t('Turn off')}
              </button>
            </div>
          </form>
        ) : user.mfaEnabled ? (
          <>
            {user.mfaRequired && (
              <p className="adm-muted">
                {t(
                  'Administrators must keep two-step sign-in on. If you change phones, ask another administrator to reset it, then set it up again.',
                )}
              </p>
            )}
            <div className="adm-buttons">
              <button className="button secondary small" onClick={() => setMode('codes')}>
                {t('Replace recovery codes')}
              </button>
              {!user.mfaRequired && (
                <button className="button danger-ghost small" onClick={() => setMode('disable')}>
                  {t('Turn off')}
                </button>
              )}
            </div>
          </>
        ) : (
          <div className="adm-buttons">
            <button className="button primary small" onClick={() => setMode('setup')}>
              <ShieldCheck size={13} />
              {t('Set up two-step sign-in')}
            </button>
          </div>
        )}
      </div>
    </Overlay>
  );
}
