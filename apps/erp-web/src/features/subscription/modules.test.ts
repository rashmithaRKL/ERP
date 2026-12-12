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
});
