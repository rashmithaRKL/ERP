import { beforeEach, describe, expect, it, vi } from 'vitest';
import { request } from '../../lib/api';
import { createClient, validateClient } from './addClient';
import type { ProvisionValues } from './api';
import type { CatalogModule } from './moduleCatalog';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(),
}));

const catalog: CatalogModule[] = [
  { code: 'CORE', label: 'Base', description: '', core: true, requires: [] },
  { code: 'INVENTORY', label: 'Inventory', description: '', core: false, requires: [] },
  { code: 'WAREHOUSE', label: 'Warehouses', description: '', core: false, requires: ['INVENTORY'] },
  { code: 'FINANCE', label: 'Finance and accounting', description: '', core: false, requires: [] },
  { code: 'POS', label: 'Point of sale', description: '', core: false, requires: ['INVENTORY'] },
];

const valid: ProvisionValues = {
  name: 'Lanka Corner Store',
  location: 'Kandy',
  currency: 'lkr',
  taxRegime: 'lk',
  planCode: 'RETAIL_POS',
  industryPackage: '',
  trialEndsOn: '',
  adminName: 'Nimal Perera',
  adminEmail: 'nimal@corner.example',
};

describe('add client validation (MB-0h/0i)', () => {
  it('accepts a complete client with the package’s sections', () => {
    expect(validateClient(valid, { mode: 'package' }, ['RETAIL_POS'], catalog)).toEqual({});
  });

  it('reports every problem at once', () => {
    const errors = validateClient(
      {
        ...valid,
        name: ' ',
        currency: 'RUPEES',
        taxRegime: '1',
        planCode: 'GONE',
        trialEndsOn: '2000-01-01',
        adminName: '',
        adminEmail: 'not-an-email',
      },
      { mode: 'package' },
      ['RETAIL_POS'],
      catalog,
    );
    expect(Object.keys(errors).sort()).toEqual(
      ['adminEmail', 'adminName', 'currency', 'name', 'planCode', 'taxRegime', 'trialEndsOn'].sort(),
    );
  });

  it('needs at least one section and every requirement of a hand-picked set', () => {
    expect(validateClient(valid, { mode: 'custom', modules: [] }, ['RETAIL_POS'], catalog).modules).toBe(
      'Tick at least one section for this client.',
    );
    expect(
      validateClient(valid, { mode: 'custom', modules: ['WAREHOUSE', 'POS'] }, ['RETAIL_POS'], catalog)
        .modules,
    ).toBe('Warehouses needs Inventory. Point of sale needs Inventory.');
    expect(
      validateClient(
        valid,
        { mode: 'custom', modules: ['INVENTORY', 'POS', 'FINANCE'] },
        ['RETAIL_POS'],
        catalog,
      ),
    ).toEqual({});
  });
});

describe('add client commands', () => {
  const created = {
    id: 'w9',
    name: 'Lanka Corner Store',
    planCode: 'RETAIL_POS',
    trialEndsOn: null,
    adminId: 'u1',
    adminEmail: 'nimal@corner.example',
    activation: { path: '/activate#token=t', expiresAt: '2026-12-23T10:00:00Z' },
  };
  const keys = { provision: 'key-provision', modules: 'key-modules' };
  beforeEach(() => vi.mocked(request).mockReset());

  it('provisions only, when the package’s sections are used', async () => {
    vi.mocked(request).mockResolvedValueOnce(created);
    const result = await createClient(
      valid,
      { mode: 'package' },
      ['INVENTORY', 'FINANCE', 'POS'],
      keys,
      catalog,
    );
    expect(vi.mocked(request)).toHaveBeenCalledTimes(1);
    expect(vi.mocked(request).mock.calls[0][0]).toBe('/operator/workspaces');
    expect(vi.mocked(request).mock.calls[0][1]).toMatchObject({ currency: 'LKR', taxRegime: 'LK' });
    expect(vi.mocked(request).mock.calls[0][1]).not.toHaveProperty('modules');
    expect(result).toEqual({ access: { adminEmail: created.adminEmail, activation: created.activation } });
  });

  it('then sets the chosen sections from the new client’s revision', async () => {
    vi.mocked(request)
      .mockResolvedValueOnce(created)
      .mockResolvedValueOnce({ revision: 0, modules: ['INVENTORY', 'FINANCE', 'POS'] })
      .mockResolvedValueOnce({ revision: 1, changed: true });
    const result = await createClient(
      valid,
      { mode: 'custom', modules: ['WAREHOUSE', 'INVENTORY', 'FINANCE', 'POS'] },
      ['INVENTORY', 'FINANCE', 'POS'],
      keys,
      catalog,
    );
    expect(vi.mocked(request).mock.calls[2]).toEqual([
      '/operator/workspaces/w9/modules',
      {
        modules: ['INVENTORY', 'WAREHOUSE', 'FINANCE', 'POS'],
        expectedRevision: 0,
        reason: 'Sections chosen when the client was added',
      },
      'key-modules',
    ]);
    expect(result.warning).toBeUndefined();
  });

  it('still hands over the activation link when the sections could not be saved', async () => {
    vi.mocked(request)
      .mockResolvedValueOnce(created)
      .mockRejectedValueOnce(Object.assign(new Error('Server unavailable'), { status: 503 }));
    const result = await createClient(
      valid,
      { mode: 'custom', modules: ['INVENTORY', 'WAREHOUSE'] },
      ['INVENTORY', 'FINANCE', 'POS'],
      keys,
      catalog,
    );
    expect(result.access.activation).toEqual(created.activation);
    expect(result.warning).toContain('Server unavailable');
  });
});
