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

async function renderSession(user: User | null) {
  const client = new QueryClient();
  client.setQueryData(['user'], user);
  client.setQueryData(['inventory', 'scoped-warehouses'], { items: [] });
  const stream = await renderToReadableStream(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={['/inventory']}>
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
