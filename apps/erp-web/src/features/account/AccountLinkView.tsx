import type { FormEvent, ReactNode, Ref } from 'react';
import {
  ArrowRight,
  CircleCheck,
  KeyRound,
  LinkIcon,
  LoaderCircle,
  MailCheck,
  TriangleAlert,
  UserPlus,
} from 'lucide-react';
import { PASSWORD_MIN, ROLE_LABELS } from '../admin/api';
import { PasswordFields } from '../admin/PasswordFields';
import { formatExpiry } from '../activation/activation';
import { platformBrand } from '../branding/brand';
import { SignInBrand, SignInFoot } from '../branding/WorkspaceBrand';
import type { Locale } from '../i18n/locale';
import type { InvitationDetails } from './account';
import '../activation/activation.css';

export type LinkKind = 'forgot' | 'reset' | 'verify' | 'invite';

/** What a one-time link page shows; `AccountLinkPage` owns the token, the requests and focus. */
export type LinkPhase =
  | { name: 'checking' }
  | { name: 'forgot' }
  | { name: 'requested'; message: string }
  | { name: 'reset'; email: string; expiresAt: string }
  | { name: 'verify' }
  | { name: 'invite'; details: InvitationDetails }
  | { name: 'done' }
  | { name: 'invalid' }
  | { name: 'rate-limited' }
  | { name: 'unavailable'; message: string };

export const LINK_RATE_LIMITED =
  'Too many attempts from this browser. Wait a few minutes, then open the link from your e-mail again.';

const STORY: Record<LinkKind, { eyebrow: string; title: [string, string]; text: string }> = {
  forgot: {
    eyebrow: 'PASSWORD RESET',
    title: ['Locked out?', 'Get back in.'],
    text: 'We e-mail a link that lets you choose a new password. It works once and expires after 30 minutes.',
  },
  reset: {
    eyebrow: 'PASSWORD RESET',
    title: ['Choose a', 'new password.'],
    text: 'Every other browser signed in with your old password is signed out.',
  },
  verify: {
    eyebrow: 'E-MAIL ADDRESS',
    title: ['Confirm your', 'address.'],
    text: 'A confirmed address is where password reset links and account messages go.',
  },
  invite: {
    eyebrow: 'INVITATION',
    title: ['Welcome to', 'the team.'],
    text: 'One sign-in works for every workspace you belong to; switch between them from the profile menu.',
  },
};

const INVALID: Record<LinkKind, string> = {
  forgot: '',
  reset:
    'The link may be incomplete, expired or already used. Reset links work once and expire after 30 minutes; ask for a new one.',
  verify: 'The link may be incomplete, expired or already used. Send a new one from your profile menu.',
  invite:
    'The invitation may have expired, been withdrawn or already been accepted. Ask the administrator who invited you to send a new one.',
};

/** One-time link pages: forgot password, reset password, confirm e-mail, accept an invitation (V129, MB-2b). */
export function AccountLinkView({
  kind,
  phase,
  locale,
  pending = false,
  error = '',
  headingRef,
  signIn,
  onSubmit,
  onRetry,
}: {
  kind: LinkKind;
  phase: LinkPhase;
  locale: Locale;
  pending?: boolean;
  error?: string;
  headingRef?: Ref<HTMLHeadingElement>;
  /** The inline sign-in form an existing person uses before joining (invitation only). */
  signIn?: ReactNode;
  onSubmit: (event: FormEvent<HTMLFormElement>) => void;
  onRetry: () => void;
}) {
  const heading = (text: string) => (
    <h2 ref={headingRef} tabIndex={-1}>
      {text}
    </h2>
  );
  const toSignIn = (
    <a className="button primary" href="/">
      Go to sign-in
      <ArrowRight size={16} aria-hidden="true" />
    </a>
  );
  const failure = error && (
    <div className="form-error" role="alert">
      {error}
    </div>
  );
  const submit = (label: string) => (
    <button className="button primary" disabled={pending}>
      {pending && <LoaderCircle className="spin" size={16} aria-hidden="true" />}
      {label}
      <ArrowRight size={16} aria-hidden="true" />
    </button>
  );
  let body: ReactNode;
  switch (phase.name) {
    case 'checking':
      body = (
        <div className="activation-status" role="status">
          <LoaderCircle className="spin" size={30} aria-hidden="true" />
          {heading('Checking your link…')}
        </div>
      );
      break;
    case 'invalid':
      body = (
        <>
          <LinkIcon size={30} aria-hidden="true" />
          {heading('This link cannot be used')}
          <p>{INVALID[kind]}</p>
          {kind === 'reset' ? (
            <a className="button primary" href="/forgot-password">
              Send a new link
              <ArrowRight size={16} aria-hidden="true" />
            </a>
          ) : (
            toSignIn
          )}
        </>
      );
      break;
    case 'rate-limited':
      body = (
        <>
          <TriangleAlert size={30} aria-hidden="true" />
          {heading('Please wait before trying again')}
          <p>{LINK_RATE_LIMITED}</p>
        </>
      );
      break;
    case 'unavailable':
      body = (
        <>
          <TriangleAlert size={30} aria-hidden="true" />
          {heading('The service could not be reached')}
          <div className="form-error" role="alert">
            {phase.message}
          </div>
          <button type="button" className="button primary" onClick={onRetry}>
            Try again
          </button>
        </>
      );
      break;
    case 'forgot':
      body = (
        <>
          <KeyRound size={30} aria-hidden="true" />
          {heading('Reset your password')}
          <p>Enter the e-mail address you sign in with. If it has an account, a reset link is on its way.</p>
          <form onSubmit={onSubmit}>
            <label className="field">
              <span>Work email</span>
              <input name="email" type="email" autoComplete="username" required maxLength={320} />
            </label>
            {failure}
            {submit('Send reset link')}
          </form>
          <p className="muted">
            <a href="/">Back to sign-in</a>
          </p>
        </>
      );
      break;
    case 'requested':
      body = (
        <>
          <MailCheck size={30} aria-hidden="true" />
          {heading('Check your e-mail')}
          <p>{phase.message}</p>
          <p className="muted">
            Nothing arrived? Check the spam folder, or ask your workspace administrator. The link works once
            and expires after 30 minutes.
          </p>
          {toSignIn}
        </>
      );
      break;
    case 'reset':
      body = (
        <>
          <KeyRound size={30} aria-hidden="true" />
          {heading('Choose a new password')}
          <p>
            Use {PASSWORD_MIN} or more characters; a short sentence works well. It cannot be your e-mail
            address.
          </p>
          <dl className="activation-details">
            <div>
              <dt>Account</dt>
              <dd>{phase.email}</dd>
            </div>
            <div>
              <dt>Link expires</dt>
              <dd>{formatExpiry(locale, phase.expiresAt)}</dd>
            </div>
          </dl>
          <form onSubmit={onSubmit}>
            <input type="hidden" name="username" autoComplete="username" value={phase.email} readOnly />
            <PasswordFields>{failure}</PasswordFields>
            {submit('Set new password')}
          </form>
        </>
      );
      break;
    case 'verify':
      body = (
        <>
          <MailCheck size={30} aria-hidden="true" />
          {heading('Confirm your e-mail address')}
          <p>Confirm that this address is yours. You can close this page afterwards.</p>
          <form onSubmit={onSubmit}>
            {failure}
            {submit('Confirm my address')}
          </form>
        </>
      );
      break;
    case 'invite': {
      const { details } = phase;
      const facts = (
        <dl className="activation-details">
          <div>
            <dt>Workspace</dt>
            <dd>{details.workspaceName}</dd>
          </div>
          <div>
            <dt>Invited address</dt>
            <dd>{details.email}</dd>
          </div>
          <div>
            <dt>Role</dt>
            <dd>{ROLE_LABELS[details.role] ?? details.role}</dd>
          </div>
          <div>
            <dt>Invitation expires</dt>
            <dd>{formatExpiry(locale, details.expiresAt)}</dd>
          </div>
        </dl>
      );
      if (details.existingAccount && !details.signedInAsInvitee)
        body = (
          <>
            <UserPlus size={30} aria-hidden="true" />
            {heading(`Join ${details.workspaceName}`)}
            <p>
              {details.email} already has a sign-in. Sign in with it to add this workspace; your password and
              two-step sign-in stay the same.
            </p>
            {facts}
            {signIn}
          </>
        );
      else if (details.existingAccount)
        body = (
          <>
            <UserPlus size={30} aria-hidden="true" />
            {heading(`Join ${details.workspaceName}`)}
            <p>You are signed in as {details.email}. Joining adds this workspace to your sign-in.</p>
            {facts}
            <form onSubmit={onSubmit}>
              {failure}
              {submit('Join workspace')}
            </form>
          </>
        );
      else
        body = (
          <>
            <UserPlus size={30} aria-hidden="true" />
            {heading(`Join ${details.workspaceName}`)}
            <p>Choose your name and password to create your sign-in.</p>
            {facts}
            <form onSubmit={onSubmit}>
              <input type="hidden" name="username" autoComplete="username" value={details.email} readOnly />
              <label className="field">
                <span>Your name</span>
                <input
                  name="name"
                  defaultValue={details.name ?? ''}
                  required
                  maxLength={160}
                  autoComplete="name"
                />
              </label>
              <PasswordFields>{failure}</PasswordFields>
              {submit('Create account and join')}
            </form>
          </>
        );
      break;
    }
    case 'done':
      body = (
        <>
          <CircleCheck size={30} aria-hidden="true" />
          {heading(
            kind === 'reset'
              ? 'Your password is changed'
              : kind === 'verify'
                ? 'Your address is confirmed'
                : 'You joined the workspace',
          )}
          <p>
            {kind === 'reset'
              ? 'Sign in with your new password. Other browsers that were signed in have been signed out.'
              : kind === 'verify'
                ? 'Thank you. Account messages and password reset links go to this address.'
                : 'You are signed in. Open the workspace to start.'}
          </p>
          {kind === 'invite' ? (
            <a className="button primary" href="/">
              Open the workspace
              <ArrowRight size={16} aria-hidden="true" />
            </a>
          ) : (
            toSignIn
          )}
        </>
      );
      break;
  }
  const story = STORY[kind];
  return (
    <div className="login-page activation-page">
      <div className="login-story">
        <SignInBrand brand={platformBrand} />
        <div>
          <span className="eyebrow">{story.eyebrow}</span>
          <h1>
            {story.title[0]}
            <br />
            {story.title[1]}
          </h1>
          <p>{story.text}</p>
        </div>
        <SignInFoot brand={platformBrand} />
      </div>
      <main className="login-form">{body}</main>
    </div>
  );
}
