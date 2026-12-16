import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToReadableStream } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { LocaleProvider } from '../features/i18n/LocaleProvider';
import type { User } from '../lib/api';
import { MotionProvider } from '../motion/motion';
import App from './App';

vi.mock('./WorkspaceShell', () => ({
  default: () => <h1>Company-wide workspace</h1>,
}));

const scopedUser: User = {
  id: 'scoped-user',
  name: 'Scoped user',
  email: 'scoped@example.test',
  role: 'WAREHOUSE',
  tenant: { id: 'company', name: 'Example Manufacturing', demo: false },
  warehouseScoped: true,
};

async function renderSession(user: User | null, path = '/inventory') {
  const client = new QueryClient();
  client.setQueryData(['user'], user);
  client.setQueryData(['inventory', 'scoped-warehouses'], { items: [] });
  const stream = await renderToReadableStream(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <MotionProvider>
          <LocaleProvider>
            <App />
          </LocaleProvider>
        </MotionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  await stream.allReady;
  const html = await new Response(stream).text();
  return {
    html,
    queryKeys: client
      .getQueryCache()
      .getAll()
      .map((query) => query.queryKey),
  };
}

describe('workspace session gate', () => {
  beforeEach(() => vi.stubGlobal('localStorage', { getItem: () => null }));
  afterEach(() => vi.unstubAllGlobals());

  it('opens the scoped inventory and shows the empty-assignment state', async () => {
    const { html, queryKeys } = await renderSession(scopedUser);
    expect(queryKeys).toEqual([['user'], ['inventory', 'scoped-warehouses']]);
    expect(html).toContain('No warehouses assigned');
    expect(html).not.toContain('Company-wide workspace');
    expect(html).not.toContain('Search workspace');
  });

  it('shows the V42 ended-trial banner in the scoped inventory without loading company-wide data', async () => {
    const { html, queryKeys } = await renderSession({
      ...scopedUser,
      entitlements: {
        plan: { code: 'TRIAL', name: 'Manufacturing trial' },
        modules: ['CORE'],
        seatLimit: 3,
        seatsUsed: 2,
        trialEndsOn: '2026-12-01',
        trialDaysLeft: 0,
        readOnly: true,
        status: 'ACTIVE',
      },
    });
    expect(queryKeys).toEqual([['user'], ['inventory', 'scoped-warehouses']]);
    expect(html).toContain('Workspace is read-only.');
    expect(html).not.toContain('View subscription');
    expect(html).not.toContain('Company-wide workspace');
  });

  it('keeps a scoped account out of the operator console', async () => {
    const { html } = await renderSession(scopedUser, '/operator');
    expect(html).toContain('Platform operator access required');
    expect(html).not.toContain('Company-wide workspace');
  });

  it('displays sign-in when there is no session', async () => {
    const { html } = await renderSession(null);
    expect(html).toContain('Welcome to your workspace');
    expect(html).not.toContain('No warehouses assigned');
    expect(html).not.toContain('Company-wide workspace');
  });

  it('opens the company-wide workspace for unrestricted users', async () => {
    const { html } = await renderSession({ ...scopedUser, warehouseScoped: false });
    expect(html).toContain('Company-wide workspace');
    expect(html).not.toContain('No warehouses assigned');
  });

  it.each([null, scopedUser])('opens the V97 activation page outside the session (%#)', async (user) => {
    vi.stubGlobal('window', { location: { hash: '', pathname: '/activate', search: '' } });
    const { html } = await renderSession(user, '/activate');
    expect(html).toContain('This activation link cannot be used');
    expect(html).not.toContain('Welcome to your workspace');
    expect(html).not.toContain('No warehouses assigned');
    expect(html).not.toContain('Company-wide workspace');
  });

  it.each([
    ['mfaPending', 'Enter your code'],
    ['mustChangePassword', 'Set a new password'],
    ['mfaSetupRequired', 'Two-step sign-in'],
  ] as const)('requires %s before opening the workspace', async (requirement, heading) => {
    const { html } = await renderSession({ ...scopedUser, [requirement]: true });
    expect(html).toContain(heading);
    expect(html).not.toContain('No warehouses assigned');
    expect(html).not.toContain('Company-wide workspace');
  });
});
