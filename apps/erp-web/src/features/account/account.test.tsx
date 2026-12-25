import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { User } from '../../lib/api';
import { linkKind, phaseAfterError } from '../../pages/AccountLinkPage';
import { invitationLink } from '../admin/InvitationsPanel';
import { ACCOUNT_LINK_PATHS, deviceLine, linkProblem, otherWorkspaces } from './account';
import type { InvitationDetails, SignInSession } from './account';
import { AccountLinkView } from './AccountLinkView';
import type { LinkKind, LinkPhase } from './AccountLinkView';
import { SessionRow } from './AccountSecurity';
import { WorkspaceSwitcher } from './WorkspaceSwitcher';

const invitation: InvitationDetails = {
  workspaceName: 'Choice Of Collection',
  email: 'assistant@choiceofcollection.demo',
  name: 'Shop assistant',
  role: 'SALES',
  expiresAt: '2026-12-31T04:30:00Z',
  existingAccount: false,
  signedInAsInvitee: false,
};

const view = (kind: LinkKind, phase: LinkPhase, extra: { error?: string; signIn?: string } = {}) =>
  renderToStaticMarkup(
    <AccountLinkView
      kind={kind}
      phase={phase}
      locale="en-LK"
      error={extra.error}
      signIn={extra.signIn ? <p>{extra.signIn}</p> : undefined}
      onSubmit={() => {}}
      onRetry={() => {}}
    />,
  );

const session = (over: Partial<SignInSession> = {}): SignInSession => ({
  id: 's1',
  device: 'Mac',
  browser: 'Brave',
  place: 'Colombo',
  address: '10.0.0.4',
  workspace: 'Choice Of Collection',
  method: 'PASSWORD',
  signedInAt: '2026-12-25T03:00:00Z',
  lastActiveAt: '2026-12-25T04:00:00Z',
  expiresAt: '2026-12-25T15:00:00Z',
  current: false,
  ...over,
});

describe('account links', () => {
  it('treats the four link pages as public and maps each path to its page', () => {
    expect(ACCOUNT_LINK_PATHS).toEqual(['/forgot-password', '/reset-password', '/verify-email', '/invite']);
    expect(linkKind('/forgot-password')).toBe('forgot');
    expect(linkKind('/reset-password')).toBe('reset');
    expect(linkKind('/invite')).toBe('invite');
    expect(linkKind('/verify-email')).toBe('verify');
  });

  it('turns an unusable link and a rate limit into their own pages, anything else into a form message', () => {
    expect(linkProblem({ code: 'LINK_INVALID', status: 400 })).toBe('invalid');
    expect(linkProblem({ code: 'SIGN_IN_REQUIRED', status: 409 })).toBe('sign-in');
    expect(linkProblem({ status: 429 })).toBe('rate-limited');
    expect(phaseAfterError({ code: 'LINK_INVALID' })).toEqual({ name: 'invalid' });
    expect(phaseAfterError({ status: 429 })).toEqual({ name: 'rate-limited' });
    expect(phaseAfterError(new Error('Choose a longer password'))).toBeNull();
  });

  it('asks only for the address on the forgot-password page', () => {
    const html = view('forgot', { name: 'forgot' });
    expect(html).toContain('Reset your password');
    expect(html).toContain('name="email"');
    expect(html).not.toContain('newPassword');
    expect(html).toContain('Send reset link');
  });

  it('answers a reset request the same way whatever the address', () => {
    const message = 'If this address has an account, a link to reset the password is on its way.';
    const html = view('forgot', { name: 'requested', message });
    expect(html).toContain('Check your e-mail');
    expect(html).toContain(message);
  });

  it('shows the account and the new-password fields for a usable reset link', () => {
    const html = view('reset', {
      name: 'reset',
      email: 'owner@choiceofcollection.demo',
      expiresAt: invitation.expiresAt,
    });
    expect(html).toContain('Choose a new password');
    expect(html).toContain('owner@choiceofcollection.demo');
    expect(html).toContain('name="newPassword"');
    expect(html).toContain('name="confirmPassword"');
    expect(html).not.toContain('currentPassword');
  });

  it('offers a new reset link when the old one cannot be used', () => {
    const html = view('reset', { name: 'invalid' });
    expect(html).toContain('This link cannot be used');
    expect(html).toContain('href="/forgot-password"');
  });

  it('lets a new person choose a name and password to join', () => {
    const html = view('invite', { name: 'invite', details: invitation });
    expect(html).toContain('Join Choice Of Collection');
    expect(html).toContain('Sales');
    expect(html).toContain('name="name"');
    expect(html).toContain('value="Shop assistant"');
    expect(html).toContain('name="newPassword"');
    expect(html).toContain('Create account and join');
  });

  it('asks an existing person to sign in first, then offers to join', () => {
    const existing = { ...invitation, existingAccount: true };
    const signedOut = view('invite', { name: 'invite', details: existing }, { signIn: 'SIGN-IN FORM' });
    expect(signedOut).toContain('already has a sign-in');
    expect(signedOut).toContain('SIGN-IN FORM');
    expect(signedOut).not.toContain('newPassword');
    const signedIn = view('invite', { name: 'invite', details: { ...existing, signedInAsInvitee: true } });
    expect(signedIn).toContain('Join workspace');
    expect(signedIn).not.toContain('SIGN-IN FORM');
    expect(signedIn).not.toContain('newPassword');
  });

  it('confirms an address only when the person presses the button', () => {
    const html = view('verify', { name: 'verify' });
    expect(html).toContain('Confirm my address');
    expect(view('verify', { name: 'done' })).toContain('Your address is confirmed');
  });

  it('accepts only a handed-over invitation link on this origin', () => {
    const origin = 'https://erp.example.lk';
    expect(invitationLink({ link: '/invite#token=abc' }, origin)).toBe(
      'https://erp.example.lk/invite#token=abc',
    );
    expect(invitationLink({ link: 'https://evil.example/invite#token=abc' }, origin)).toBeNull();
    expect(invitationLink({}, origin)).toBeNull();
  });
});

describe('signed-in devices and workspaces', () => {
  it('describes a device as device, browser and place', () => {
    expect(deviceLine(session())).toBe('Mac · Brave · Colombo');
    expect(deviceLine(session({ place: null }))).toBe('Mac · Brave');
  });

  it('offers Sign out on other browsers but not on this one', () => {
    const other = renderToStaticMarkup(<SessionRow session={session()} busy={false} onRevoke={() => {}} />);
    expect(other).toContain('Mac · Brave · Colombo');
    expect(other).toContain('aria-label="Sign out Mac · Brave · Colombo"');
    const current = renderToStaticMarkup(
      <SessionRow session={session({ current: true })} busy={false} onRevoke={() => {}} />,
    );
    expect(current).toContain('This browser');
    expect(current).not.toContain('aria-label="Sign out');
  });

  it('shows the workspace switcher only to a person with more than one workspace', () => {
    const base = {
      id: 'u',
      name: 'Owner',
      email: 'owner@choiceofcollection.demo',
      role: 'ADMIN',
      tenant: { id: 'a' },
    };
    const one = {
      ...base,
      workspaces: [{ id: 'a', name: 'Choice Of Collection', role: 'ADMIN', current: true }],
    } as User;
    expect(otherWorkspaces(one)).toEqual([]);
    expect(renderToStaticMarkup(<WorkspaceSwitcher user={one} notify={() => {}} />)).toBe('');
    const two = {
      ...base,
      workspaces: [
        { id: 'a', name: 'Choice Of Collection', role: 'ADMIN', current: true },
        { id: 'b', name: 'Second shop', role: 'CASHIER', current: false },
      ],
    } as User;
    expect(otherWorkspaces(two).map((workspace) => workspace.id)).toEqual(['b']);
    const html = renderToStaticMarkup(<WorkspaceSwitcher user={two} notify={() => {}} />);
    expect(html).toContain('aria-label="Workspace"');
    expect(html).toContain('Second shop · Cashier');
  });
});
