import { describe, expect, it } from 'vitest';
import { availableActions, adminStatus } from './adminActions';
import type { ClientAdmin } from './api';
import {
  catalog,
  dependencyHint,
  groupModules,
  missingDependencies,
  missingText,
  moduleChange,
  neededBy,
  toggleModule,
} from './moduleCatalog';
import type { CatalogModule } from './moduleCatalog';
import { idleState } from './session';

/** The V113 catalog shape (docs/api/API.md "MB-0h client modules"), trimmed to what the rules need. */
const v113: CatalogModule[] = [
  { code: 'CORE', label: 'Base', description: '', group: 'Base', core: true, requires: [] },
  { code: 'INVENTORY', label: 'Inventory', description: '', group: 'Stock', core: false, requires: [] },
  {
    code: 'WAREHOUSE',
    label: 'Warehouses',
    description: '',
    group: 'Stock',
    core: false,
    requires: ['INVENTORY'],
  },
  {
    code: 'MANUFACTURING',
    label: 'Manufacturing',
    description: '',
    group: 'Production',
    core: false,
    requires: ['INVENTORY'],
  },
  {
    code: 'MAINTENANCE',
    label: 'Maintenance',
    description: '',
    group: 'Production',
    core: false,
    requires: ['MANUFACTURING'],
  },
  {
    code: 'FINANCE',
    label: 'Finance and accounting',
    description: '',
    group: 'Finance',
    core: false,
    requires: [],
  },
  {
    code: 'POS',
    label: 'Point of sale',
    description: '',
    group: 'Sales & POS',
    core: false,
    requires: ['INVENTORY'],
  },
];

describe('module dependency hints (MB-0h)', () => {
  it('names what a module needs', () => {
    expect(dependencyHint('WAREHOUSE', v113)).toBe('Warehouses needs Inventory');
    expect(dependencyHint('FINANCE', v113)).toBe('');
  });

  it('ticks the requirements with the module, through every level', () => {
    expect(toggleModule([], 'MAINTENANCE', true, v113)).toEqual([
      'INVENTORY',
      'MANUFACTURING',
      'MAINTENANCE',
    ]);
    expect(toggleModule(['FINANCE'], 'POS', true, v113)).toEqual(['INVENTORY', 'FINANCE', 'POS']);
  });

  it('keeps a module another ticked module needs, and never changes the core', () => {
    const selected = ['INVENTORY', 'WAREHOUSE', 'POS'];
    expect(neededBy('INVENTORY', selected, v113)).toEqual(['WAREHOUSE', 'POS']);
    expect(toggleModule(selected, 'INVENTORY', false, v113)).toBe(selected);
    expect(toggleModule(selected, 'WAREHOUSE', false, v113)).toEqual(['INVENTORY', 'POS']);
    expect(toggleModule(selected, 'CORE', false, v113)).toBe(selected);
  });

  it('reports a set with a missing requirement in the API’s words', () => {
    const missing = missingDependencies(['WAREHOUSE', 'FINANCE'], v113);
    expect(missing).toEqual([{ module: 'WAREHOUSE', missing: ['INVENTORY'] }]);
    expect(missingText(missing, v113)).toBe('Warehouses needs Inventory');
    expect(missingDependencies(['INVENTORY', 'WAREHOUSE'], v113)).toEqual([]);
  });

  it('summarises a save as added, removed and unchanged, in catalog order', () => {
    expect(moduleChange(['POS', 'INVENTORY', 'FINANCE'], ['WAREHOUSE', 'INVENTORY', 'POS'], v113)).toEqual({
      added: ['WAREHOUSE'],
      removed: ['FINANCE'],
      unchanged: ['INVENTORY', 'POS'],
    });
  });

  it('lists modules under the catalog’s own groups, in catalog order', () => {
    expect(groupModules(v113).map(({ group, modules }) => [group, modules.map((m) => m.code)])).toEqual([
      ['Base', ['CORE']],
      ['Stock', ['INVENTORY', 'WAREHOUSE']],
      ['Production', ['MANUFACTURING', 'MAINTENANCE']],
      ['Finance', ['FINANCE']],
      ['Sales & POS', ['POS']],
    ]);
  });

  it('every module of the shared catalog has one of the documented groups', () => {
    const groups = new Set(['Base', 'Stock', 'Production', 'Sales & POS', 'Finance', 'Other']);
    expect(catalog.filter((module) => !groups.has(module.group))).toEqual([]);
    expect(groupModules()[0]).toMatchObject({ group: 'Base', modules: [{ code: 'CORE' }] });
  });
});

describe('client administrator actions (MB-0i)', () => {
  const admin: ClientAdmin = {
    id: 'u1',
    name: 'Nimal',
    email: 'nimal@client.example',
    status: 'ACTIVE',
    firstAdmin: true,
    mfaEnabled: true,
    locked: false,
    lockedUntil: null,
    lastSignInAt: null,
    createdAt: '2026-12-01T00:00:00Z',
    activationExpiresAt: null,
  };
  const codes = (a: ClientAdmin) => availableActions(a).map((action) => action.code);

  it('offers only the commands the API accepts for the account’s state', () => {
    expect(codes(admin)).toEqual(['reset-password', 'reset-mfa', 'disable']);
    expect(codes({ ...admin, locked: true })).toEqual(['unlock', 'reset-password', 'reset-mfa', 'disable']);
    expect(codes({ ...admin, status: 'PENDING_ACTIVATION', mfaEnabled: false })).toEqual([
      'activation-link',
      'disable',
    ]);
    expect(codes({ ...admin, status: 'DISABLED' })).toEqual(['enable']);
    expect(adminStatus({ ...admin, locked: true })).toBe('LOCKED');
  });

  it('names the client and the administrator in every confirmation', () => {
    for (const action of availableActions({ ...admin, locked: true })) {
      const text = action.message('Lanka Corner Store', 'Nimal (nimal@client.example)');
      expect(text).toContain('Lanka Corner Store');
      expect(text).toContain('Nimal (nimal@client.example)');
    }
  });
});

describe('operator idle timeout (MB-0i)', () => {
  const start = Date.parse('2026-12-22T10:00:00Z');
  it('warns one minute before the idle end and expires at it', () => {
    expect(idleState(start + 13 * 60_000, start, 900, null).phase).toBe('active');
    expect(idleState(start + 14 * 60_000 + 1, start, 900, null)).toMatchObject({
      phase: 'warning',
      secondsLeft: 60,
      absolute: false,
    });
    expect(idleState(start + 15 * 60_000, start, 900, null).phase).toBe('expired');
  });

  it('uses the absolute session end when it comes first', () => {
    const end = start + 10 * 60_000;
    expect(idleState(end - 30_000, start, 900, end)).toMatchObject({ phase: 'warning', absolute: true });
  });
});
