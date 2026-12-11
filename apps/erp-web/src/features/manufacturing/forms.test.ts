import { beforeEach, describe, expect, it, vi } from 'vitest';
import type { Workspace } from '../../app/workspace';
import type { FormSpec } from '../../components';
import { request } from '../../lib/api';
import { createOrder, createPlannedOrder } from './forms';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(),
}));

function workspaceWithCappedBoms() {
  const openForm = vi.fn<(spec: FormSpec) => void>();
  const workspace = {
    openForm,
    data: { items: [], boms: [], salesLines: [], machines: [], truncated: { boms: true } },
  } as unknown as Workspace;
  return { workspace, form: () => openForm.mock.calls[0][0] };
}

describe('manufacturing order forms with capped workspace BOMs', () => {
  beforeEach(() => vi.mocked(request).mockReset());

  it('keeps the BOM from a planning recommendation selectable beyond the snapshot', () => {
    const { workspace, form } = workspaceWithCappedBoms();
    createPlannedOrder(workspace, {
      id: 'product',
      item_id: 'product',
      sku: 'FG-300',
      name: 'Product 300',
      uom: 'pcs',
      type: 'FINISHED_GOOD',
      level: 1,
      lead_time_days: 1,
      quantity: 2,
      need_date: '2026-12-12',
      late: false,
      drivers: [],
      safety_shortfall: false,
      start_date: '2026-12-11',
      bom_id: 'bom300',
      bom_revision: 'R02',
      parent_orders: [],
    });

    expect(form().fields.find(({ name }) => name === 'bomId')).toMatchObject({
      defaultValue: 'bom300',
      options: [{ value: 'bom300', label: 'Product 300 · R02' }],
    });
  });

  it('resolves the active BOM for a sales line beyond the snapshot before creating the order', async () => {
    const { workspace, form } = workspaceWithCappedBoms();
    vi.mocked(request)
      .mockResolvedValueOnce({ bom: { bomId: 'bom300' } })
      .mockResolvedValueOnce({});
    createOrder(workspace, { id: 'line300', product_id: 'product300', quantity: 2 });

    await form().run({ salesOrderLineId: 'line300', bomId: '' }, 'key');

    expect(request).toHaveBeenNthCalledWith(1, '/boms/explosion?productId=product300');
    expect(request).toHaveBeenNthCalledWith(
      2,
      '/manufacturing',
      expect.objectContaining({ bomId: 'bom300', salesOrderLineId: 'line300', quantity: '2' }),
      'key',
    );
  });
});
