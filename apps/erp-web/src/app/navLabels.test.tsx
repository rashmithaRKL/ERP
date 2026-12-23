import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { describe, expect, it, vi } from 'vitest';
import InventoryPage from '../pages/InventoryPage';
import type { User } from '../lib/api';
import { MotionProvider } from '../motion/motion';
import { navItems, navRoutes, navSections, workspaceCaptionKey } from './routes';

const session = vi.hoisted(() => ({ user: undefined as unknown }));
vi.mock('./workspace', () => ({
  useWorkspace: () => ({ user: session.user, allowed: () => false }),
  useOptionalWorkspace: () => undefined,
  useStateData: () => ({ warehouses: [{ active: true }], lots: [], items: [] }),
}));
vi.mock('../features/inventory/LotsTab', () => ({ LotsTab: () => null }));

const client = (modules: string[]): User => ({
  id: 'owner',
  name: 'Shop Owner',
  email: 'owner@corner.example',
  role: 'ADMIN',
  tenant: { id: 'corner' },
  entitlements: {
    plan: { code: 'CUSTOM', name: 'Custom' },
    modules: ['CORE', ...modules],
    seatLimit: 5,
    seatsUsed: 1,
    trialEndsOn: null,
    trialDaysLeft: null,
    readOnly: false,
    status: 'ACTIVE',
  },
});
const retail = client(['INVENTORY', 'FINANCE', 'POS']);
const factory = client(['INVENTORY', 'WAREHOUSE', 'MANUFACTURING', 'FINANCE']);

const sections = (user: User) =>
  Object.fromEntries(
    navSections(navRoutes(navItems, user)).map(({ group, items }) => [group, items.map((item) => item.path)]),
  );

describe('navigation labels without the Manufacturing module', () => {
  it('has no Manufacturing section and lists quality control beside Inventory', () => {
    expect(Object.keys(sections(retail))).toEqual(['WORKSPACE', 'BUSINESS']);
    expect(sections(retail).WORKSPACE).toEqual(['/', '/inventory', '/quality']);
    expect(sections(client(['INVENTORY', 'QUALITY'])).WORKSPACE).toContain('/traceability');
    expect(workspaceCaptionKey(retail)).toBe('shell.workspace');
  });

  it('leaves a manufacturing client’s sidebar as it was', () => {
    expect(Object.keys(sections(factory))).toEqual(['WORKSPACE', 'MANUFACTURING', 'BUSINESS']);
    expect(sections(factory).MANUFACTURING).toContain('/quality');
    expect(workspaceCaptionKey(factory)).toBe('shell.manufacturingWorkspace');
  });

  it('shows the active warehouses figure only with the Warehouses module', () => {
    const page = (user: User) => {
      session.user = user;
      return renderToStaticMarkup(
        <QueryClientProvider client={new QueryClient()}>
          <MemoryRouter>
            <MotionProvider>
              <InventoryPage />
            </MotionProvider>
          </MemoryRouter>
        </QueryClientProvider>,
      );
    };
    expect(page(retail)).not.toContain('Active warehouses');
    expect(page(retail)).toContain('Lots in stock');
    expect(page(factory)).toContain('Active warehouses');
    expect(page(retail)).toContain('inv-summary-fill');
    expect(page(factory)).not.toContain('inv-summary-fill');
  });
});
