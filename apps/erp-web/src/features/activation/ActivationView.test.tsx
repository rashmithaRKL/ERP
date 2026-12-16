import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import ActivationPage from '../../pages/ActivationPage';
import { LocaleProvider } from '../i18n/LocaleProvider';
import { RATE_LIMITED_MESSAGE } from './activation';
import type { ActivationDetails, ActivationPhase } from './activation';
import { ActivationView } from './ActivationView';

const details: ActivationDetails = {
  email: 'owner@aroma.example',
  workspaceName: 'Cafe Aroma',
  expiresAt: '2026-12-17T04:30:00Z',
};

const view = (phase: ActivationPhase, error = '') =>
  renderToStaticMarkup(
    <ActivationView phase={phase} locale="en-LK" error={error} onSubmit={() => {}} onRetry={() => {}} />,
  );

describe('activation page states', () => {
  it('shows the workspace, the account and only the new-password fields for a valid link', () => {
    const html = view({ name: 'ready', details });
    expect(html).toContain('Set your password');
    expect(html).toContain('Cafe Aroma');
    expect(html).toContain('owner@aroma.example');
    expect(html).toContain('Link expires');
    expect(html).toContain('16+ characters');
    expect(html).toContain('name="newPassword"');
    expect(html).toContain('name="confirmPassword"');
    expect(html).toContain('autoComplete="new-password"');
    expect(html).not.toContain('currentPassword');
    expect(html).toContain('Activate account');
    expect(html).not.toContain('role="alert"');
  });

  it('labels every password field', () => {
    const html = view({ name: 'ready', details });
    expect(html).toMatch(/<label class="field"><span>New password/);
    expect(html).toMatch(/<label class="field"><span>Confirm new password/);
  });

  it('shows a policy refusal and the rate limit as alerts next to the form', () => {
    const policy = view({ name: 'ready', details }, 'Your password cannot be your email address');
    expect(policy).toContain('role="alert"');
    expect(policy).toContain('Your password cannot be your email address');
    expect(policy).toContain('name="newPassword"');
    const limited = view({ name: 'ready', details }, RATE_LIMITED_MESSAGE);
    expect(limited).toContain(RATE_LIMITED_MESSAGE);
  });

  it('gives one generic message for an invalid, expired or used link', () => {
    const html = view({ name: 'invalid' });
    expect(html).toContain('This activation link cannot be used');
    expect(html).toContain('expired, or already used');
    expect(html).toContain('href="/"');
    expect(html).not.toContain('name="newPassword"');
  });

  it('explains the rate limit when the check is refused', () => {
    const html = view({ name: 'rate-limited' });
    expect(html).toContain('Please wait before trying again');
    expect(html).toContain(RATE_LIMITED_MESSAGE);
    expect(html).not.toContain('name="newPassword"');
  });

  it('links to sign-in after a successful activation', () => {
    const html = view({ name: 'done', details });
    expect(html).toContain('Your account is ready');
    expect(html).toContain('owner@aroma.example');
    expect(html).toContain('Go to sign-in');
    expect(html).toContain('href="/"');
    expect(html).not.toContain('name="newPassword"');
  });

  it('offers a retry when the service cannot be reached', () => {
    const html = view({ name: 'unavailable', message: 'The server is unavailable.' });
    expect(html).toContain('The server is unavailable.');
    expect(html).toContain('Try again');
  });

  it('makes the heading focusable for focus management', () => {
    expect(view({ name: 'invalid' })).toContain('<h2 tabindex="-1">');
  });
});

describe('activation page entry', () => {
  afterEach(() => vi.unstubAllGlobals());

  const render = (hash: string) => {
    vi.stubGlobal('window', { location: { hash, pathname: '/activate', search: '' } });
    vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => {} });
    return renderToStaticMarkup(
      <LocaleProvider>
        <ActivationPage />
      </LocaleProvider>,
    );
  };

  it('checks the link when the fragment carries a token', () => {
    const html = render('#token=abc');
    expect(html).toContain('Checking your activation link');
    expect(html).not.toContain('abc');
  });

  it('reports an invalid link straight away when there is no token', () => {
    expect(render('')).toContain('This activation link cannot be used');
  });
});
