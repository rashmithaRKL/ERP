import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToReadableStream } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { User } from '../lib/api';
import { MotionProvider } from '../motion/motion';
import type { AuthConfig } from './DemoAccounts';
import { ProfileDialog } from './ProfileDialog';

const clientOwner: User = {
  id: 'owner',
  name: 'Bakery owner',
  email: 'owner@client.test',
  role: 'ADMIN',
  tenant: { id: 'client', name: 'Sample bakery', demo: true },
};

async function renderProfile(config: AuthConfig) {
  const client = new QueryClient();
  client.setQueryData(['auth-config'], config);
  client.setQueryData(['build-version'], null);
  const stream = await renderToReadableStream(
    <QueryClientProvider client={client}>
      <MotionProvider>
        <ProfileDialog
          user={clientOwner}
          onChangePassword={() => undefined}
          onTwoStep={() => undefined}
          onClose={() => undefined}
        />
      </MotionProvider>
    </QueryClientProvider>,
  );
  await stream.allReady;
  return new Response(stream).text();
}

describe('profile dialog of a sample client workspace', () => {
  it('offers no persona switch or demo restart while the server keeps them closed', async () => {
    const html = await renderProfile({ demo: true, publicDemo: false, demoPersonas: false });
    expect(html).toContain('Sign out');
    expect(html).not.toContain('Explore the demo');
    expect(html).not.toContain('Company administrator');
    expect(html).not.toContain('Platform operator console');
    expect(html).not.toContain('Restart demo session');
  });

  it('still offers them for the owner’s own walkthrough when the server opens them', async () => {
    const html = await renderProfile({ demo: true, publicDemo: false, demoPersonas: true });
    expect(html).toContain('Explore the demo');
    expect(html).toContain('Restart demo session');
  });
});
