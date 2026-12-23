import { useEffect, useRef, useState } from 'react';
import type { FormEvent, MouseEvent } from 'react';
import { request } from '../lib/api';
import { endBrowserSession } from '../lib/browserStorage';
import { newPasswordProblem } from '../features/admin/PasswordFields';
import {
  checkActivation,
  clearActivationHash,
  parseActivationHash,
  phaseAfterCheck,
  RATE_LIMITED_MESSAGE,
  submitActivation,
} from '../features/activation/activation';
import type { ActivationPhase } from '../features/activation/activation';
import { ActivationView } from '../features/activation/ActivationView';
import { useLocale } from '../features/i18n/LocaleProvider';

/**
 * Public `/activate` (V97): opened from an operator-issued link, outside any session. The token is read from the
 * fragment once, kept only in memory and removed from the address bar before the link is checked.
 */
export default function ActivationPage() {
  const { locale } = useLocale();
  const [token] = useState(() => parseActivationHash(window.location.hash));
  const [phase, setPhase] = useState<ActivationPhase>(() =>
    token ? { name: 'checking' } : { name: 'invalid' },
  );
  const [attempt, setAttempt] = useState(0);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const heading = useRef<HTMLHeadingElement>(null);

  useEffect(() => clearActivationHash(), []);

  useEffect(() => {
    if (!token) return;
    const controller = new AbortController();
    setPhase({ name: 'checking' });
    checkActivation(token, controller.signal).then(
      (outcome) => setPhase(phaseAfterCheck(outcome)),
      () => undefined,
    );
    return () => controller.abort();
  }, [token, attempt]);

  useEffect(() => {
    if (phase.name !== 'checking') heading.current?.focus();
  }, [phase.name]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (phase.name !== 'ready' || !token || pending) return;
    const values = new FormData(event.currentTarget);
    const password = String(values.get('newPassword') ?? '');
    const problem = newPasswordProblem(
      password,
      String(values.get('confirmPassword') ?? ''),
      phase.details.email,
    );
    setError(problem);
    if (problem) return;
    setPending(true);
    try {
      const outcome = await submitActivation(token, password);
      if (outcome.kind === 'done') setPhase({ name: 'done', details: phase.details });
      else if (outcome.kind === 'invalid') setPhase({ name: 'invalid' });
      else setError(outcome.kind === 'rate-limited' ? RATE_LIMITED_MESSAGE : outcome.message);
    } finally {
      setPending(false);
    }
  }

  async function signIn(event: MouseEvent<HTMLAnchorElement>) {
    event.preventDefault();
    try {
      await request('/auth/logout', {}, undefined, { refreshSessionOnError: false });
      endBrowserSession(null);
    } catch {
      // Not signed in, or the session is already gone: continue to sign-in.
    }
    window.location.assign('/');
  }

  return (
    <ActivationView
      phase={phase}
      locale={locale}
      pending={pending}
      error={error}
      headingRef={heading}
      onSubmit={(event) => void submit(event)}
      onSignIn={(event) => void signIn(event)}
      onRetry={() => setAttempt((count) => count + 1)}
    />
  );
}
