import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToReadableStream } from 'react-dom/server';
import type { ReactNode } from 'react';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { session } from '../lib/api';
import type { AuthConfig } from './DemoAccounts';
import { Login } from './Login';
import { platformBrand } from '../features/branding/brand';
import { SHOP_LOCALES, expectTranslated, loadShopLanguages } from '../features/i18n/shopTesting';

const sample: AuthConfig = {
  demo: true,
  publicDemo: false,
  demoPersonas: true,
  demoAccounts: [
    {
      role: 'platform',
      label: 'Super admin (platform operator)',
      email: 'operator@sample.test',
      password: 'sample-password-for-test',
    },
  ],
};

async function renderLogin(config: AuthConfig) {
  const client = new QueryClient();
  client.setQueryData(['auth-config'], config);
  const stream = await renderToReadableStream(
    <QueryClientProvider client={client}>
      <Login onSuccess={() => undefined} />
    </QueryClientProvider>,
  );
  await stream.allReady;
  return new Response(stream).text();
}

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

describe('sign-in page', () => {
  afterEach(() => vi.unstubAllGlobals());

  it('lists the demo sample accounts the server sent, with copy buttons and the reset note', async () => {
    const html = await renderLogin(sample);
    expect(html).toContain('Demo accounts');
    expect(html).toContain('operator@sample.test');
    expect(html).toContain('sample-password-for-test');
    expect(html).toContain('Copy password of Super admin (platform operator)');
    expect(html).toContain('Sample data only. Resets with the demo.');
    expect(html).toContain('Explore the demo without a password');
  });

  it('lists a sample client workspace under its own heading', async () => {
    const html = await renderLogin({
      ...sample,
      demoAccounts: [
        ...(sample.demoAccounts ?? []),
        {
          role: 'cakerbakers-cashier',
          label: 'Cashier',
          email: 'cashier@client.test',
          password: 'client-sample-password',
          client: 'Choice Of Collection',
        },
      ],
    });
    expect(html).toContain('Choice Of Collection (sample client workspace)');
    expect(html).toContain('cashier@client.test');
    expect(html).toContain('Copy password of Cashier (Choice Of Collection)');
    expect(html).toContain('Copy password of Super admin (platform operator)');
  });

  it('shows a link shared with clients no sample sign-ins and no password-less way in', async () => {
    // The server's default (app.demo.show-sample-accounts unset): demo build, no accounts, persona switch closed.
    const html = await renderLogin({ demo: true, publicDemo: false, demoPersonas: false });
    expect(html).toContain('Welcome to your workspace');
    expect(html).not.toContain('Demo accounts');
    expect(html).not.toContain('Explore the demo');
    expect(html).not.toContain('Password</span><code');
    expect(html).not.toMatch(/@[a-z]+\.(demo|test)/);
    expect(html).not.toMatch(/<input[^>]*value=/);
  });

  it('never signs a visitor of the shared link in as a demo persona', async () => {
    const calls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url);
        if (url === '/api/auth/me') return json({ message: 'Please sign in' }, 401);
        if (url === '/api/auth/config') return json({ demo: true, publicDemo: false, demoPersonas: false });
        return json({ headerName: 'X-XSRF-TOKEN', token: 't' });
      }),
    );
    // Anywhere in the app, not only on /sign-in.
    await expect(session(() => undefined)).resolves.toBeNull();
    expect(calls).toEqual(['/api/auth/me', '/api/auth/config']);
  });

  it('has no demo panel outside the demo', async () => {
    const html = await renderLogin({ demo: false, publicDemo: false });
    expect(html).toContain('Welcome to your workspace');
    expect(html).not.toContain('Demo accounts');
    expect(html).not.toContain('Explore the demo');
  });

  it('stays signed out on the sign-in page of the demo instead of opening a persona', async () => {
    const calls: string[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url);
        if (url === '/api/auth/me') return json({ message: 'Please sign in' }, 401);
        if (url === '/api/auth/config') return json({ demo: true, publicDemo: false });
        return json({ headerName: 'X-XSRF-TOKEN', token: 't' });
      }),
    );
    await expect(session(() => undefined, false)).resolves.toBeNull();
    expect(calls).toEqual(['/api/auth/me', '/api/auth/config']);
  });

  it('still opens a demo persona automatically anywhere else while the persona switch is open', async () => {
    const calls: string[] = [];
    let signedIn = false;
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string) => {
        calls.push(url);
        if (url === '/api/auth/me')
          return signedIn ? json({ id: 'demo-admin' }) : json({ message: 'Please sign in' }, 401);
        if (url === '/api/auth/config') return json({ demo: true, publicDemo: false, demoPersonas: true });
        if (url === '/api/auth/demo') {
          signedIn = true;
          return json({ authenticated: true });
        }
        return json({ headerName: 'X-XSRF-TOKEN', token: 't' });
      }),
    );
    await expect(session(() => undefined)).resolves.toEqual({ id: 'demo-admin' });
    expect(calls).toContain('/api/auth/demo');
  });
});

describe('sign-in page in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  const render = (config: AuthConfig) => async (node: ReactNode) => {
    const client = new QueryClient();
    client.setQueryData(['auth-config'], config);
    const stream = await renderToReadableStream(
      <QueryClientProvider client={client}>{node}</QueryClientProvider>,
    );
    await stream.allReady;
    return new Response(stream).text();
  };

  it.each(SHOP_LOCALES)(
    '%s: the form, the language choice and the sample sign-ins have no English left',
    async (locale) => {
      const html = await expectTranslated(locale, <Login onSuccess={() => undefined} />, render(sample), [
        sample,
        platformBrand,
      ]);
      expect(html).toContain('සිංහල');
      expect(html).toContain('தமிழ்');
      await expectTranslated(
        locale,
        <Login onSuccess={() => undefined} />,
        render({ demo: false, publicDemo: false }),
        platformBrand,
      );
    },
  );
});
