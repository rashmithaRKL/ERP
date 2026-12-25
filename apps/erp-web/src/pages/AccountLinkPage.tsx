import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { request, token as refreshCsrfToken } from '../lib/api';
import { clearActivationHash, parseActivationHash } from '../features/activation/activation';
import { newPasswordProblem } from '../features/admin/PasswordFields';
import {
  acceptInvitation,
  browserTimeZone,
  checkInvitation,
  checkResetLink,
  FORGOT_PASSWORD_PATH,
  INVITE_PATH,
  linkProblem,
  requestPasswordReset,
  resetPassword,
  RESET_PASSWORD_PATH,
  verifyEmail,
} from '../features/account/account';
import { AccountLinkView, LINK_RATE_LIMITED } from '../features/account/AccountLinkView';
import type { LinkKind, LinkPhase } from '../features/account/AccountLinkView';
import { useLocale } from '../features/i18n/LocaleProvider';

export function linkKind(pathname: string): LinkKind {
  if (pathname === FORGOT_PASSWORD_PATH) return 'forgot';
  if (pathname === RESET_PASSWORD_PATH) return 'reset';
  if (pathname === INVITE_PATH) return 'invite';
  return 'verify';
}

/** The phase a failed request leads to, or null when the form should show `message` instead. */
export function phaseAfterError(error: unknown): LinkPhase | null {
  switch (linkProblem(error)) {
    case 'invalid':
      return { name: 'invalid' };
    case 'rate-limited':
      return { name: 'rate-limited' };
    default:
      return null;
  }
}

/** A 403 without a code is an expired CSRF token: renew it and repeat the call once. */
async function once<T>(call: () => Promise<T>): Promise<T> {
  try {
    return await call();
  } catch (error) {
    const { status, code } = (error ?? {}) as { status?: number; code?: string };
    if (status !== 403 || code) throw error;
    await refreshCsrfToken();
    return call();
  }
}

/**
 * Public one-time link pages (V129, MB-2b): `/forgot-password`, `/reset-password`, `/verify-email` and `/invite`. The
 * token is read from the fragment once, kept only in memory and removed from the address bar before it is checked.
 */
export default function AccountLinkPage() {
  const { locale } = useLocale();
  const [kind] = useState(() => linkKind(window.location.pathname));
  const [token] = useState(() => (kind === 'forgot' ? null : parseActivationHash(window.location.hash)));
  const [phase, setPhase] = useState<LinkPhase>(() =>
    kind === 'forgot' ? { name: 'forgot' } : token ? { name: 'checking' } : { name: 'invalid' },
  );
  const [attempt, setAttempt] = useState(0);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const heading = useRef<HTMLHeadingElement>(null);

  useEffect(() => clearActivationHash(), []);

  useEffect(() => {
    if (!token || kind === 'forgot') return;
    if (kind === 'verify') {
      setPhase({ name: 'verify' });
      return;
    }
    const controller = new AbortController();
    setPhase({ name: 'checking' });
    const check =
      kind === 'reset'
        ? once(() => checkResetLink(token, controller.signal)).then((link): LinkPhase => ({
            name: 'reset',
            email: link.email,
            expiresAt: link.expiresAt,
          }))
        : once(() => checkInvitation(token, controller.signal)).then((details): LinkPhase => ({
            name: 'invite',
            details,
          }));
    check.then(setPhase, (failure) => {
      if (controller.signal.aborted) return;
      setPhase(phaseAfterError(failure) ?? { name: 'unavailable', message: (failure as Error).message });
    });
    return () => controller.abort();
  }, [kind, token, attempt]);

  useEffect(() => {
    if (phase.name !== 'checking') heading.current?.focus();
  }, [phase.name]);

  async function run(work: () => Promise<LinkPhase>) {
    setPending(true);
    setError('');
    try {
      setPhase(await once(work));
    } catch (failure) {
      const next = phaseAfterError(failure);
      if (next) setPhase(next);
      else setError((failure as Error).message);
    } finally {
      setPending(false);
    }
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pending) return;
    const values = new FormData(event.currentTarget);
    const field = (name: string) => String(values.get(name) ?? '');
    if (phase.name === 'forgot') {
      void run(async () => ({
        name: 'requested',
        message: (await requestPasswordReset(field('email'))).message,
      }));
      return;
    }
    if (!token) return;
    if (phase.name === 'verify') {
      void run(async () => {
        await verifyEmail(token);
        return { name: 'done' };
      });
      return;
    }
    if (phase.name === 'reset') {
      const problem = newPasswordProblem(field('newPassword'), field('confirmPassword'), phase.email);
      setError(problem);
      if (!problem)
        void run(async () => {
          await resetPassword(token, field('newPassword'));
          return { name: 'done' };
        });
      return;
    }
    if (phase.name === 'invite') {
      const { details } = phase;
      if (details.existingAccount) {
        void run(async () => {
          await acceptInvitation({ token });
          return { name: 'done' };
        });
        return;
      }
      const problem = newPasswordProblem(field('newPassword'), field('confirmPassword'), details.email);
      setError(problem);
      if (!problem)
        void run(async () => {
          await acceptInvitation({
            token,
            name: field('name').trim(),
            password: field('newPassword'),
            timeZone: browserTimeZone(),
          });
          return { name: 'done' };
        });
    }
  }

  const signIn =
    phase.name === 'invite' && phase.details.existingAccount && !phase.details.signedInAsInvitee ? (
      <InviteeSignIn email={phase.details.email} onSignedIn={() => setAttempt((count) => count + 1)} />
    ) : undefined;

  return (
    <AccountLinkView
      kind={kind}
      phase={phase}
      locale={locale}
      pending={pending}
      error={error}
      headingRef={heading}
      signIn={signIn}
      onSubmit={submit}
      onRetry={() => setAttempt((count) => count + 1)}
    />
  );
}

/**
 * An existing person signs in on the invitation page (password, then the two-step code when it is on), so the link
 * stays in memory; the invitation is then checked again and offers to join.
 */
function InviteeSignIn({ email, onSignedIn }: { email: string; onSignedIn: () => void }) {
  const [code, setCode] = useState(false);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (pending) return;
    const values = new FormData(event.currentTarget);
    setPending(true);
    setError('');
    try {
      if (!code) {
        const csrf = await fetch('/api/auth/csrf', { credentials: 'same-origin' }).then((r) => r.json());
        const body = new URLSearchParams({ email, password: String(values.get('password') ?? '') });
        const zone = browserTimeZone();
        if (zone) body.set('timeZone', zone);
        const res = await fetch('/api/auth/login', {
          method: 'POST',
          credentials: 'same-origin',
          headers: { [csrf.headerName]: csrf.token },
          body,
        });
        const answer = await res.json().catch(() => ({}));
        if (!res.ok) throw new Error(answer.message || 'The sign-in failed.');
        await refreshCsrfToken();
        if (answer.mfaRequired) {
          setCode(true);
          return;
        }
      } else {
        await request('/auth/mfa/verify', { code: String(values.get('code') ?? '').trim() }, undefined, {
          refreshSessionOnError: false,
        });
        await refreshCsrfToken();
      }
      onSignedIn();
    } catch (failure) {
      setError((failure as Error).message || LINK_RATE_LIMITED);
    } finally {
      setPending(false);
    }
  }

  return (
    <form onSubmit={(event) => void submit(event)}>
      <input type="hidden" name="username" autoComplete="username" value={email} readOnly />
      {code ? (
        <label className="field">
          <span>Code from your authenticator app (or a recovery code)</span>
          <input name="code" autoComplete="one-time-code" required maxLength={32} />
        </label>
      ) : (
        <label className="field">
          <span>Password for {email}</span>
          <input name="password" type="password" autoComplete="current-password" required />
        </label>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      <button className="button primary" disabled={pending}>
        {pending && <LoaderCircle className="spin" size={16} aria-hidden="true" />}
        {code ? 'Verify and continue' : 'Sign in to join'}
      </button>
    </form>
  );
}
