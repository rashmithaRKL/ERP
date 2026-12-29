import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it } from 'vitest';
import { LocaleProvider } from '../features/i18n/LocaleProvider';
import { OfflineQueueProvider } from '../features/offline/OfflineQueueProvider';
import type { User } from '../lib/api';
import { MotionProvider } from '../motion/motion';
import WorkspaceShell from './WorkspaceShell';

function renderWorkspace(path: string, role: User['role'] = 'ADMIN') {
  const user: User = {
    id: 'shop-user',
    name: 'Shop User',
    email: 'user@shop.example',
    role,
    tenant: { id: 'shop', name: 'Shop', demo: false },
  };
  return renderToStaticMarkup(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter initialEntries={[path]}>
        <MotionProvider>
          <LocaleProvider>
            <OfflineQueueProvider owner={{ tenantId: user.tenant.id, userId: user.id }}>
              <WorkspaceShell user={user} dark={false} onToggleTheme={() => {}} />
            </OfflineQueueProvider>
          </LocaleProvider>
        </MotionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('desktop workspace sidebar', () => {
  it.each(['ADMIN', 'CASHIER'] as const)('opens POS with a collapsed navigation control for %s', (role) => {
    const html = renderWorkspace('/pos', role);
    expect(html).toContain('pos-sidebar-hidden');
    expect(html).toContain('id="primary-navigation"');
    expect(html).toMatch(
      /<button[^>]*aria-controls="primary-navigation"[^>]*aria-expanded="false"[^>]*aria-label="Open navigation"/,
    );
  });

  it('keeps the regular sidebar outside POS', () => {
    const html = renderWorkspace('/inventory');
    expect(html).toContain('id="primary-navigation"');
    expect(html).not.toContain('pos-sidebar-hidden');
    expect(html).not.toContain('pos-sidebar-toggle');
  });
});
