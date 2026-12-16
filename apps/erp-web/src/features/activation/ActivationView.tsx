import type { FormEvent, MouseEvent, Ref } from 'react';
import { ArrowRight, CircleCheck, KeyRound, LinkIcon, LoaderCircle, TriangleAlert } from 'lucide-react';
import { PASSWORD_MIN } from '../admin/api';
import { PasswordFields } from '../admin/PasswordFields';
import type { Locale } from '../i18n/locale';
import { formatExpiry, RATE_LIMITED_MESSAGE, SESSION_EXPIRED_MESSAGE } from './activation';
import type { ActivationPhase } from './activation';

/** The `/activate` screen for each phase; `ActivationPage` owns the token, the requests and focus. */
export function ActivationView({
  phase,
  locale,
  pending = false,
  error = '',
  headingRef,
  onSubmit,
  onRetry,
  onSignIn,
}: {
  phase: ActivationPhase;
  locale: Locale;
  pending?: boolean;
  error?: string;
  headingRef?: Ref<HTMLHeadingElement>;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  onRetry: () => void;
  onSignIn?: (event: MouseEvent<HTMLAnchorElement>) => void;
}) {
  const heading = (text: string) => (
    <h2 ref={headingRef} tabIndex={-1}>
      {text}
    </h2>
  );
  const signIn = (
    <a className="button primary" href="/" onClick={onSignIn}>
      Go to sign-in
      <ArrowRight size={16} aria-hidden="true" />
    </a>
  );
  let body;
  switch (phase.name) {
    case 'checking':
      body = (
        <div className="activation-status" role="status">
          <LoaderCircle className="spin" size={30} aria-hidden="true" />
          {heading('Checking your activation link…')}
        </div>
      );
      break;
    case 'invalid':
      body = (
        <>
          <LinkIcon size={30} aria-hidden="true" />
          {heading('This activation link cannot be used')}
          <p>
            The link may be incomplete, expired, or already used. Activation links work once and expire after
            24 hours. Ask your platform provider to issue a new activation link.
          </p>
          {signIn}
        </>
      );
      break;
    case 'rate-limited':
      body = (
        <>
          <TriangleAlert size={30} aria-hidden="true" />
          {heading('Please wait before trying again')}
          <p>{RATE_LIMITED_MESSAGE}</p>
        </>
      );
      break;
    case 'session-expired':
      body = (
        <>
          <TriangleAlert size={30} aria-hidden="true" />
          {heading('This page could not renew its session')}
          <p>{SESSION_EXPIRED_MESSAGE}</p>
        </>
      );
      break;
    case 'unavailable':
      body = (
        <>
          <TriangleAlert size={30} aria-hidden="true" />
          {heading('The activation service could not be reached')}
          <div className="form-error" role="alert">
            {phase.message}
          </div>
          <button type="button" className="button primary" onClick={onRetry}>
            Try again
          </button>
        </>
      );
      break;
    case 'done':
      body = (
        <>
          <CircleCheck size={30} aria-hidden="true" />
          {heading('Your account is ready')}
          <p>
            Your password is set for {phase.details.email}. Sign in to open {phase.details.workspaceName}.
          </p>
          <p>If this browser is signed in to another account, it will be signed out first.</p>
          {signIn}
        </>
      );
      break;
    case 'ready': {
      const { details } = phase;
      body = (
        <>
          <KeyRound size={30} aria-hidden="true" />
          {heading('Set your password')}
          <p>
            Use {PASSWORD_MIN} or more characters; a short sentence works well. It cannot be your email
            address.
          </p>
          <dl className="activation-details">
            <div>
              <dt>Workspace</dt>
              <dd>{details.workspaceName}</dd>
            </div>
            <div>
              <dt>Account</dt>
              <dd>{details.email}</dd>
            </div>
            <div>
              <dt>Link expires</dt>
              <dd>{formatExpiry(locale, details.expiresAt)}</dd>
            </div>
          </dl>
          <form onSubmit={onSubmit}>
            <input type="hidden" name="username" autoComplete="username" value={details.email} readOnly />
            <PasswordFields>
              {error && (
                <div className="form-error" role="alert">
                  {error}
                </div>
              )}
            </PasswordFields>
            <button className="button primary" disabled={pending}>
              {pending && <LoaderCircle className="spin" size={16} aria-hidden="true" />}
              Activate account
              <ArrowRight size={16} aria-hidden="true" />
            </button>
          </form>
        </>
      );
      break;
    }
  }
  return (
    <div className="login-page activation-page">
      <div className="login-story">
        <div className="brand">
          <span>Dex</span>Lanka
        </div>
        <span className="login-eyebrow">MANUFACTURING PRO</span>
        <div>
          <span className="eyebrow">ACCOUNT ACTIVATION</span>
          <h1>
            Welcome to
            <br />
            your workspace.
          </h1>
          <p>Choose your own password to finish setting up your administrator account.</p>
        </div>
        <span className="login-foot">Precision in every process.</span>
      </div>
      <main className="login-form">{body}</main>
    </div>
  );
}
