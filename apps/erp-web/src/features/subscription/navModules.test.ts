import { describe, expect, it } from 'vitest';
import { routes } from '../../app/routes';
import type { User } from '../../lib/api';
import { canNavigate, hasModule, modules, pageModule } from './modules';

/**
 * MB-0h: navigation follows the shared catalog (`entitlements/modules.json`, imported as the app does). A client sold
 * "POS + Accounts + Inventory" sees those pages plus Base, and nothing of manufacturing or warehouses.
 */
const retail: User = {
  id: 'owner',
  name: 'Shop Owner',
  email: 'owner@corner.example',
  role: 'ADMIN',
  tenant: { id: 'corner' },
  entitlements: {
    plan: { code: 'RETAIL_POS', name: 'POS + Accounts + Inventory' },
    modules: ['CORE', 'INVENTORY', 'FINANCE', 'POS'],
    seatLimit: 5,
    seatsUsed: 1,
    trialEndsOn: null,
    trialDaysLeft: null,
    readOnly: false,
    status: 'ACTIVE',
  },
};

const visible = (user: User) => routes.filter((route) => canNavigate(user, route)).map((route) => route.path);
const core = modules.find((module) => module.core)!.code;
const v113 = modules.some((module) => module.code === 'INVENTORY');

describe('navigation by client modules (MB-0h)', () => {
  it('shows exactly the pages of the client’s modules and of the core', () => {
    const allowed = new Set([core, ...retail.entitlements!.modules]);
    expect(visible(retail).sort()).toEqual(
      routes
        .filter((route) => allowed.has(pageModule(route.path) ?? core) && canNavigate(retail, route))
        .map((route) => route.path)
        .sort(),
    );
    expect(visible(retail)).toContain('/pos');
    expect(visible(retail)).toContain('/accounting');
    expect(visible(retail)).not.toContain('/sales');
    expect(visible(retail)).not.toContain('/maintenance');
  });

  it.runIf(v113)('with the V113 catalog: POS + Accounts + Inventory sees only those pages plus Base', () => {
    expect(visible(retail).sort()).toEqual(
      [
        '/',
        '/products',
        '/settings',
        '/inventory',
        '/quality',
        '/pos',
        '/bake-plan',
        '/margins',
        '/waste',
        '/branches',
        '/wholesale',
        '/accounting',
        '/receivables',
        '/payables',
      ].sort(),
    );
    expect(hasModule(retail, 'WAREHOUSE')).toBe(false);
    expect(
      hasModule(
        { ...retail, entitlements: { ...retail.entitlements!, modules: ['CORE', 'INVENTORY', 'WAREHOUSE'] } },
        'WAREHOUSE',
      ),
    ).toBe(true);
  });

  it('treats a module code the catalog does not list yet as included', () => {
    expect(hasModule(retail, 'NOT_IN_CATALOG')).toBe(true);
    expect(hasModule(retail, 'SALES_PROCUREMENT')).toBe(false);
  });
});
