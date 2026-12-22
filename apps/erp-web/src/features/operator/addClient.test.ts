import { beforeEach, describe, expect, it, vi } from 'vitest';
import { request } from '../../lib/api';
import { createClient, requestedModules, validateClient } from './addClient';
import type { ProvisionValues } from './api';
import type { CatalogModule } from './moduleCatalog';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(),
}));

const catalog: CatalogModule[] = [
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

  it('allows the base only and needs every requirement of a hand-picked set', () => {
    expect(validateClient(valid, { mode: 'custom', modules: [] }, ['RETAIL_POS'], catalog)).toEqual({});
    expect(requestedModules({ mode: 'custom', modules: [] }, catalog)).toEqual([]);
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

describe('add client command (V113: one step)', () => {
  const created = {
    id: 'w9',
    name: 'Lanka Corner Store',
    planCode: 'RETAIL_POS',
    trialEndsOn: null,
    modules: ['INVENTORY', 'FINANCE', 'POS'],
    adminId: 'u1',
    adminEmail: 'nimal@corner.example',
    activation: { path: '/activate#token=t', expiresAt: '2026-12-23T10:00:00Z' },
  };
  beforeEach(() => vi.mocked(request).mockReset());

  it('sends no modules when the package’s sections are used', async () => {
    vi.mocked(request).mockResolvedValueOnce(created);
    const result = await createClient(valid, { mode: 'package' }, 'key-provision', catalog);
    expect(vi.mocked(request)).toHaveBeenCalledTimes(1);
    const [url, body, key] = vi.mocked(request).mock.calls[0];
    expect(url).toBe('/operator/workspaces');
    expect(body).toMatchObject({ currency: 'LKR', taxRegime: 'LK' });
    expect((body as { modules?: unknown }).modules).toBeUndefined();
    expect(key).toBe('key-provision');
    expect(result).toEqual({
      id: 'w9',
      modules: created.modules,
      adminEmail: created.adminEmail,
      activation: created.activation,
    });
  });

  it('sends the chosen sections in catalog order with the same request, never a second command', async () => {
    vi.mocked(request).mockResolvedValueOnce({
      ...created,
      modules: ['INVENTORY', 'WAREHOUSE', 'FINANCE', 'POS'],
    });
    const result = await createClient(
      valid,
      { mode: 'custom', modules: ['WAREHOUSE', 'INVENTORY', 'FINANCE', 'POS'] },
      'key-provision',
      catalog,
    );
    expect(vi.mocked(request)).toHaveBeenCalledTimes(1);
    expect(vi.mocked(request).mock.calls[0][1]).toMatchObject({
      modules: ['INVENTORY', 'WAREHOUSE', 'FINANCE', 'POS'],
    });
    expect(result.modules).toEqual(['INVENTORY', 'WAREHOUSE', 'FINANCE', 'POS']);
  });

  it('a refusal (for example a missing requirement) creates nothing and is shown as is', async () => {
    const refusal = Object.assign(new Error('Warehouses needs Inventory.'), {
      status: 409,
      code: 'MODULE_DEPENDENCY',
    });
    vi.mocked(request).mockRejectedValueOnce(refusal);
    await expect(
      createClient(valid, { mode: 'custom', modules: ['WAREHOUSE'] }, 'key-provision', catalog),
    ).rejects.toBe(refusal);
    expect(vi.mocked(request)).toHaveBeenCalledTimes(1);
  });
});
