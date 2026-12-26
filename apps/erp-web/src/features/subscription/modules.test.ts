import { describe, expect, it } from 'vitest';
import { findRoute, navItems, navSections, routes } from '../../app/routes';
import type { User } from '../../lib/api';
import { canNavigate, hasModule, modules } from './modules';
import { writeBlock } from './subscription';

const trial: User = {
  id: 'person',
  name: 'Trial Admin',
  email: 'trial@example.test',
  role: 'ADMIN',
  tenant: { id: 'trial' },
  entitlements: {
    plan: { code: 'TRIAL', name: 'Trial' },
    modules: ['CORE', 'QUALITY'],
    seatLimit: 2,
    seatsUsed: 1,
    trialEndsOn: '2026-12-12',
    trialDaysLeft: 10,
    readOnly: false,
    status: 'ACTIVE',
  },
};

describe('workspace subscription access', () => {
  it('classifies all tenant pages with the shared catalog and excludes the platform route', () => {
    expect(routes.map((route) => route.path).sort()).toEqual(
      modules.flatMap((module) => module.pages).sort(),
    );
    expect(findRoute('/operator')).toBeUndefined();
  });

  it('requires both role and module for navigation and denies direct URLs to excluded modules', () => {
    const quality = findRoute('/traceability')!;
    const finance = findRoute('/accounting')!;
    const scheduled = findRoute('/schedule')!;
    expect(canNavigate(trial, quality)).toBe(true);
    expect(canNavigate(trial, finance)).toBe(false);
    expect(hasModule(trial, finance.module)).toBe(false);
    expect(canNavigate({ ...trial, role: 'PLANNER', entitlements: undefined }, finance)).toBe(false);
    expect(canNavigate({ ...trial, entitlements: undefined }, scheduled)).toBe(true);
    expect(canNavigate(trial, findRoute('/')!)).toBe(true);
  });

  it('blocks trial writes while keeping the read-only licence a separate control', () => {
    expect(writeBlock(undefined, trial.entitlements)).toBeUndefined();
    const expired = { ...trial.entitlements!, readOnly: true };
    expect(writeBlock(undefined, expired)).toContain('trial has ended');
    const readOnlyLicence = { readOnly: true } as Parameters<typeof writeBlock>[0];
    expect(writeBlock(readOnlyLicence, trial.entitlements)).toContain('licence');
    expect(writeBlock(readOnlyLicence, expired)).toContain('trial has ended and the licence');
  });

  it('shows the till as the cashier’s only workspace page when the plan includes POS', () => {
    const cashier = { ...trial, role: 'CASHIER' };
    const withPos = { ...cashier, entitlements: { ...trial.entitlements!, modules: ['CORE', 'POS'] } };
    expect(routes.filter((route) => canNavigate(withPos, route)).map((route) => route.path)).toEqual([
      '/pos',
    ]);
    expect(routes.filter((route) => canNavigate(cashier, route))).toEqual([]);
  });

  it('leaves out sidebar sections without a page the role may open', () => {
    const cashier = {
      ...trial,
      role: 'CASHIER',
      entitlements: { ...trial.entitlements!, modules: ['CORE', 'POS'] },
    };
    const sections = navSections(navItems.filter((route) => canNavigate(cashier, route)));
    expect(sections.map(({ group, items }) => [group, items.map((item) => item.path)])).toEqual([
      ['BUSINESS', ['/pos']],
    ]);
    const admin = navSections(
      navItems.filter((route) => canNavigate({ ...trial, entitlements: undefined }, route)),
    );
    expect(admin.map(({ group }) => group)).toEqual(['WORKSPACE', 'MANUFACTURING', 'BUSINESS']);
  });

  // V113 (MB-0h): the core split into Base, Inventory, Warehouses and Manufacturing, sold per client.
  const client = (modules: string[]): User => ({
    ...trial,
    entitlements: { ...trial.entitlements!, modules: ['CORE', ...modules] },
  });

  it('gives a POS + Accounts + Inventory client only its own pages, and Warehouses only adds tabs', () => {
    const pages = (user: User) =>
      routes.filter((route) => canNavigate(user, route)).map((route) => route.path);
    const clientA = client(['INVENTORY', 'FINANCE', 'POS']);
    expect(pages(clientA)).toEqual([
      '/',
      '/inventory',
      '/quality',
      '/products',
      '/accounting',
      '/receivables',
      '/pos',
      // V125: the bake plan and recipe margins belong to Inventory; so does V128 waste and expiry.
      '/bake-plan',
      '/margins',
      '/waste',
      // V132: branches belong to Inventory, wholesale to Point of sale.
      '/branches',
      '/wholesale',
      '/payables',
      '/settings',
    ]);
    expect(pages(client(['INVENTORY', 'WAREHOUSE', 'FINANCE', 'POS']))).toEqual(pages(clientA));
    for (const path of [
      '/manufacturing',
      '/planning',
      '/boms',
      '/machines',
      '/costing',
      '/reports',
      '/sales',
    ]) {
      expect(canNavigate(clientA, findRoute(path)!)).toBe(false);
    }
    expect(pages(client([]))).toEqual(['/', '/products', '/settings']);
  });

  it('hides production actions without Manufacturing and keeps every requirement inside the catalog', () => {
    expect(findRoute('/')!.action?.module).toBe('MANUFACTURING');
    expect(hasModule(client(['INVENTORY']), findRoute('/')!.action?.module)).toBe(false);
    expect(hasModule(client(['INVENTORY', 'MANUFACTURING']), findRoute('/')!.action?.module)).toBe(true);
    const codes = new Set(modules.map((module) => module.code));
    for (const module of modules) {
      for (const required of module.requires) {
        expect(codes.has(required) && required !== 'CORE' && required !== module.code).toBe(true);
      }
    }
    expect(modules.find((module) => module.code === 'WAREHOUSE')?.requires).toEqual(['INVENTORY']);
    expect(modules.find((module) => module.code === 'POS')?.requires).toEqual(['INVENTORY']);
  });
});
