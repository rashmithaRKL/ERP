import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { renderToReadableStream } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { WorkspaceProvider } from '../../app/workspace';
import type { Workspace } from '../../app/workspace';
import type { Row, State, User } from '../../lib/api';
import { LocaleProvider } from '../i18n/LocaleProvider';
import { MotionProvider } from '../../motion/motion';
import type { ItemDetail } from '../products/itemMaster';
import {
  draftOrderFor,
  groupValue,
  lifecycleTargets,
  openLinesWarning,
  sourcingKeys,
  stockLevelBody,
  stockLevelProblem,
  supplierLinkBody,
} from './api';
import type { ItemSourcing, ReorderGroup, ReorderSuggestions } from './api';
import { reorderViews, ReorderTab } from './ReorderTab';
import { SourcingSection } from './SourcingSection';

const line = (over: Partial<Row>): Row => ({
  id: 'x',
  key: 'i1:w1',
  item_id: 'i1',
  sku: 'RM-001',
  name: 'Flour',
  uom: 'kg',
  purchase_unit: 'bag',
  purchase_factor: 25,
  suggested_purchase_quantity: 4,
  suggested_quantity: 100,
  po_unit_cost: 5000,
  expected_date: '2026-12-29',
  ...over,
});

const group: ReorderGroup = {
  supplier_id: 's1',
  supplier: 'Lanka Mills',
  line_count: 3,
  estimated_value: 40000,
  lines: [
    line({}),
    line({ key: 'i1:w2', suggested_purchase_quantity: 2, expected_date: '2027-01-03' }),
    line({
      key: 'i2:w1',
      item_id: 'i2',
      sku: 'PK-001',
      purchase_unit: 'pcs',
      po_unit_cost: 12,
      suggested_purchase_quantity: 500,
      expected_date: '2026-12-24',
    }),
  ],
};

describe('draft purchase orders from reorder suggestions', () => {
  it('merges the warehouse rows of one item and is due on the latest expected date', () => {
    const order = draftOrderFor(group, '2026-12-22');
    expect(order).toEqual({
      supplierId: 's1',
      supplierReference: null,
      dueDate: '2027-01-03',
      notes: 'From reorder suggestions 2026-12-22',
      lines: [
        { itemId: 'i1', quantity: '6', unit: 'bag', unitCost: '5000', expectedDate: '2026-12-29' },
        { itemId: 'i2', quantity: '500', unit: 'pcs', unitCost: '12', expectedDate: '2026-12-24' },
      ],
    });
  });

  it('leaves out unchecked lines, applies edited quantities and drops zero quantities', () => {
    const order = draftOrderFor(group, '2026-12-22', (l) => l.key !== 'i1:w2', {
      'i1:w1': '1.5',
      'i2:w1': '0',
    });
    expect(order?.lines).toEqual([
      { itemId: 'i1', quantity: '1.5', unit: 'bag', unitCost: '5000', expectedDate: '2026-12-29' },
    ]);
    expect(order?.dueDate).toBe('2026-12-29');
    expect(draftOrderFor(group, '2026-12-22', () => false)).toBeNull();
  });

  it('sends no supplier for the group without one and values only the chosen lines', () => {
    expect(draftOrderFor({ ...group, supplier_id: null }, 'd')?.supplierId).toBeNull();
    expect(groupValue(group)).toBe(4 * 5000 + 2 * 5000 + 500 * 12);
    expect(groupValue(group, (l) => l.item_id === 'i2')).toBe(6000);
  });
});

describe('sourcing form bodies and checks', () => {
  it('sends empty optional supplier fields as null and the flags as booleans', () => {
    expect(
      supplierLinkBody({
        supplierId: 's1',
        purchaseUnit: 'bag',
        packSize: '',
        agreedPrice: '',
        currency: 'lkr',
        preferred: 'true',
      }),
    ).toEqual({
      supplierId: 's1',
      supplierItemCode: null,
      purchaseUnit: 'bag',
      packSize: null,
      minOrderQty: null,
      agreedPrice: null,
      currency: 'LKR',
      leadTimeDays: null,
      preferred: true,
      notes: null,
    });
  });

  it('checks the min ≤ reorder point ≤ max rules and requires a max or a reorder quantity', () => {
    const body = (v: Record<string, string>) => stockLevelBody({ warehouseId: 'w1', ...v });
    expect(stockLevelProblem(body({ minQty: '10', reorderPoint: '5', maxQty: '50' }))).toMatch(
      /below the minimum/,
    );
    expect(stockLevelProblem(body({ minQty: '10', reorderPoint: '20', maxQty: '15' }))).toMatch(
      /below the reorder/,
    );
    expect(stockLevelProblem(body({ minQty: '10' }))).toMatch(/maximum or a reorder quantity/);
    expect(stockLevelProblem(body({ minQty: '10', reorderQty: '40' }))).toBeNull();
    expect(stockLevelProblem(body({ minQty: '', maxQty: '50' }))).toBeNull();
    expect(body({ minQty: '' }).minQty).toBe('0');
  });

  it('offers every other lifecycle status and warns about open lines only when buying stops', () => {
    expect(lifecycleTargets('PHASE_OUT')).toEqual(['ACTIVE', 'DISCONTINUED', 'BLOCKED']);
    expect(lifecycleTargets(null)).toEqual(['PHASE_OUT', 'DISCONTINUED', 'BLOCKED']);
    expect(openLinesWarning('DISCONTINUED', 2)).toMatch(/2 open purchase-order lines/);
    expect(openLinesWarning('PHASE_OUT', 2)).toBe('');
    expect(openLinesWarning('BLOCKED', 0)).toBe('');
  });
});

const user = (role: string, modules = ['CORE', 'SALES_PROCUREMENT']): User =>
  ({
    id: 'u',
    name: 'User',
    email: 'u@example.test',
    role,
    tenant: { id: 't', name: 'Example', demo: false },
    entitlements: {
      plan: { code: 'T', name: 'T' },
      modules,
      seatLimit: null,
      seatsUsed: null,
      trialEndsOn: null,
      trialDaysLeft: null,
      readOnly: false,
      status: 'ACTIVE',
    },
  }) as User;

function workspace(role: string, modules?: string[]): Workspace {
  const allowed = (roles: string[]) => roles.includes(role);
  return {
    user: user(role, modules),
    allowed,
    can: (...roles: string[]) => allowed(['ADMIN', ...roles]),
    data: { warehouses: [{ id: 'w1', name: 'Main store', active: true }] } as unknown as State,
    busy: false,
  } as unknown as Workspace;
}

async function render(node: ReactNode, ws: Workspace, seed: (client: QueryClient) => void) {
  const client = new QueryClient();
  seed(client);
  const stream = await renderToReadableStream(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <MotionProvider>
          <LocaleProvider>
            <WorkspaceProvider value={ws}>{node}</WorkspaceProvider>
          </LocaleProvider>
        </MotionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
  await stream.allReady;
  return new Response(stream).text();
}

const detail = {
  item: {
    id: 'i1',
    sku: 'RM-001',
    name: 'Flour',
    type: 'RAW_MATERIAL',
    uom: 'kg',
    reorder_level: 0,
    reorder_qty: 0,
  },
  units: [
    {
      code: 'kg',
      name: 'Kilogram',
      kind: 'MASS',
      decimals: 3,
      factor: 1,
      source: 'BASE',
      purchase: true,
      sales: true,
    },
  ],
} as unknown as ItemDetail;

const sourcing: ItemSourcing = {
  item: {
    id: 'i1',
    sku: 'RM-001',
    name: 'Flour',
    type: 'RAW_MATERIAL',
    uom: 'kg',
    lifecycle_status: 'PHASE_OUT',
    lifecycle_reason: 'New recipe',
  },
  suppliers: [
    {
      id: 'l1',
      supplier_id: 's1',
      supplier: 'Lanka Mills',
      preferred: true,
      purchase_unit: 'kg',
      purchase_factor: 1,
      pack_size: 1,
      min_order_qty: 0,
      agreed_price: 210,
      currency: 'LKR',
    },
    {
      id: 'l2',
      supplier_id: 's2',
      supplier: 'Ceylon Grain',
      preferred: false,
      purchase_unit: 'kg',
      purchase_factor: 1,
      pack_size: 1,
      min_order_qty: 0,
      agreed_price: 3.5,
      currency: 'USD',
      last_price: 0.7,
    },
  ],
  stockLevels: [
    {
      id: 'sl1',
      warehouse_id: 'w1',
      warehouse: 'Main store',
      warehouse_code: 'MAIN',
      min_qty: 50,
      reorder_point: 80,
      max_qty: 200,
      reorder_qty: null,
      on_hand: 60,
      reserved: 0,
      available: 60,
    },
  ],
  substitutes: [],
  substituteFor: [],
  compatibility: [
    { id: 'c1', compatible_item_id: null, model: 'Hobart HL200', notes: null, created_at: '2026-12-01' },
  ],
  lifecycleHistory: [],
  currency: 'LKR',
  openPurchaseLines: 0,
};

describe('Suppliers & reorder tab', () => {
  beforeEach(() => vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => {} }));
  afterEach(() => vi.unstubAllGlobals());
  const seed = (client: QueryClient) => client.setQueryData(sourcingKeys.item('i1'), sourcing);

  it('shows suppliers, the preferred flag, levels, compatibility and the lifecycle to a planner with every action', async () => {
    const html = await render(<SourcingSection data={detail} />, workspace('PLANNER'), seed);
    expect(html).toContain('Lanka Mills');
    expect(html).toContain('Preferred');
    expect(html).toContain('Last Rs. 0.7');
    expect(html).toContain('USD 3.5');
    expect(html).toContain('Main store');
    expect(html).toContain('at or below reorder point');
    expect(html).toContain('Hobart HL200');
    expect(html).toContain('Phase-out');
    expect(html).toContain('New recipe');
    expect(html).toContain('Add supplier');
    expect(html).toContain('Add substitute');
    expect(html).toContain('Discontinue');
    expect(html).toContain('Make Ceylon Grain preferred');
  });

  it('lets the warehouse edit suppliers and levels but not the item master parts', async () => {
    const html = await render(<SourcingSection data={detail} />, workspace('WAREHOUSE'), seed);
    expect(html).toContain('Add supplier');
    expect(html).toContain('Set levels');
    expect(html).not.toContain('Add substitute');
    expect(html).not.toContain('Discontinue');
  });

  it('is read-only for other roles that can open it and closed to the rest', async () => {
    const viewer = { ...workspace('VIEWER'), allowed: () => true, can: () => false } as Workspace;
    const html = await render(<SourcingSection data={detail} />, viewer, seed);
    expect(html).toContain('Lanka Mills');
    expect(html).not.toContain('Add supplier');
    const closed = await render(<SourcingSection data={detail} />, workspace('QUALITY'), seed);
    expect(closed).toContain('Not available for your role');
  });
});

describe('Inventory → Reorder', () => {
  beforeEach(() => vi.stubGlobal('localStorage', { getItem: () => null, setItem: () => {} }));
  afterEach(() => vi.unstubAllGlobals());

  it('shows suggestions only with the procurement module and only to the reading roles', () => {
    expect(reorderViews(workspace('PLANNER'), true)).toEqual(['suggestions', 'levels']);
    expect(reorderViews(workspace('PLANNER'), false)).toEqual(['levels']);
    expect(reorderViews(workspace('QUALITY'), true)).toEqual([]);
  });

  it('groups suggestions by supplier with a draft order button for buyers', async () => {
    const result: ReorderSuggestions = {
      asOf: '2026-12-22',
      currency: 'LKR',
      lineCount: 3,
      groups: [
        group,
        {
          ...group,
          supplier_id: null,
          supplier: null,
          line_count: 1,
          lines: [line({ key: 'i3:*', item_id: 'i3', scope: 'ITEM' })],
        },
      ],
      skipped: { phase_out: 2, discontinued: 0, blocked: 1, inactive: 0, not_purchasable: 0 },
    };
    const seed = (client: QueryClient) =>
      client.setQueryData(
        sourcingKeys.suggestions({ warehouseId: '', supplierId: '', includePhaseOut: false }),
        result,
      );
    const html = await render(<ReorderTab />, workspace('PLANNER'), seed);
    expect(html).toContain('Lanka Mills');
    expect(html).toContain('No supplier known');
    expect(html).toContain('all warehouses');
    expect(html).toContain('Create draft PO');
    expect(html).toContain('phase-out');
    const viewer = await render(
      <ReorderTab />,
      { ...workspace('PLANNER'), can: () => false } as Workspace,
      seed,
    );
    expect(viewer).not.toContain('Create draft PO');
  });
});
