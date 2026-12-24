import { beforeEach, describe, expect, it, vi } from 'vitest';
import { request } from '../../lib/api';
import { addToCart, emptyCart } from '../pos/cart';
import type { Entry } from '../pos/cart';
import { serialRow } from '../pos/receipt';
import { scanProblem } from '../pos/scanner';
import { productLabelHtml } from '../products/barcodeLabels';
import { addUnitToCart } from './tillUnits';
import {
  addScan,
  allUnitCodes,
  generateAllLabel,
  loadLabelGroups,
  markPrinted,
  readyCodes,
  removeScan,
  scanTotals,
  settleScan,
  summaryLine,
  unitLabelJobs,
} from './unitCodes';
import type { ScanEntry } from './unitCodes';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(),
}));

beforeEach(() => {
  vi.mocked(request).mockReset();
});

describe('unit barcodes: continuous scan session', () => {
  it('lists each scan newest first, refuses a code scanned twice and checks the format at once', () => {
    let list: ScanEntry[] = [];
    ({ list } = addScan(list, ' ck-0001 '));
    ({ list } = addScan(list, '2912345678904'));
    expect(list.map((e) => [e.code, e.state])).toEqual([
      ['2912345678904', 'checking'],
      ['CK-0001', 'checking'],
    ]);
    const again = addScan(list, 'CK-0001');
    expect(again.list).toBe(list);
    expect(again.entry).toEqual({
      code: 'CK-0001',
      state: 'refused',
      reason: 'Already scanned in this session.',
    });
    const bad = addScan(list, 'two words');
    expect(bad.entry?.state).toBe('refused');
    expect(bad.list[0].code).toBe('TWO WORDS');
    expect(addScan(list, '   ').entry).toBeNull();
  });

  it('takes the server answer, lets a mistaken scan be removed and saves the ready codes in scan order', () => {
    let list: ScanEntry[] = [];
    for (const code of ['A1', 'A2', 'B9', 'A3']) ({ list } = addScan(list, code));
    list = settleScan(list, 'A1', true, '');
    list = settleScan(list, 'A2', true, '');
    list = settleScan(list, 'B9', false, 'Code B9 is already on another product (SKU CK-2).');
    expect(scanTotals(list, 10).problem).toBe('Checking the last codes…');
    list = settleScan(list, 'A3', true, '');
    expect(list.find((e) => e.code === 'B9')).toMatchObject({
      state: 'refused',
      reason: 'Code B9 is already on another product (SKU CK-2).',
    });
    expect(scanTotals(list, 10)).toMatchObject({ ready: 3, refused: 1, problem: '' });
    expect(scanTotals(list, 10).line).toBe('4 scanned · 3 ready · 1 refused');
    expect(scanTotals(list, 2).problem).toBe(
      'Only 2 units in stock without a code here: remove 1 code or receive the stock first.',
    );
    list = removeScan(list, 'A2');
    expect(readyCodes(list)).toEqual(['A1', 'A3']);
    expect(scanTotals([], null).problem).toBe('Scan at least one new code.');
  });
});

describe('unit barcodes: generate and summary', () => {
  it('offers to generate a code for every unit in stock without one, up to 500 at a time', () => {
    expect(generateAllLabel(12)).toBe('Generate codes for all 12 in stock');
    expect(generateAllLabel(620)).toBe('Generate codes for 500 of 620');
    expect(generateAllLabel(0)).toBe('Every unit in stock has a code');
  });

  it('summarises units by status and labels not yet printed', () => {
    expect(
      summaryLine({
        total: 9,
        statuses: { IN_STOCK: 6, SOLD: 2, RETURNED: 1 },
        not_printed: 4,
        without_code: 3,
        locations: [],
      }),
    ).toBe('6 in stock · 2 sold · 1 returned (to check) · 4 not printed');
  });

  it('reads every page of a product’s codes for printing', async () => {
    vi.mocked(request)
      .mockResolvedValueOnce({ items: [{ id: 'u1', code: 'C1' }], next: 'u1', summary: {}, item: {} })
      .mockResolvedValueOnce({ items: [{ id: 'u2', code: 'C2' }], next: '', summary: {}, item: {} });
    const rows = await allUnitCodes('cake', { status: 'IN_STOCK', printed: 'no' });
    expect(rows.map((r) => r.code)).toEqual(['C1', 'C2']);
    expect(vi.mocked(request).mock.calls[0][0]).toBe(
      '/serials/items/cake/unit-codes?status=IN_STOCK&printed=no&limit=500',
    );
    expect(vi.mocked(request).mock.calls[1][0]).toContain('after=u1');
  });
});

describe('unit barcodes: printing', () => {
  const groups = [
    {
      item: { id: 'cake', sku: 'CK-CHOC-1KG', name: 'Chocolate cake 1 kg', uom: 'pcs' },
      units: [
        { id: 'u1', code: '2912345678904' },
        { id: 'u2', code: 'CK-0002' },
      ],
    },
  ];

  it('prints one label per unit, each with its own code and the product’s price', () => {
    const jobs = unitLabelJobs(groups, { cake: '3500.00' });
    expect(jobs).toEqual([
      expect.objectContaining({ barcode: '2912345678904', copies: 1, price: '3500.00', sku: 'CK-CHOC-1KG' }),
      expect.objectContaining({ barcode: 'CK-0002', copies: 1 }),
    ]);
    const html = productLabelHtml(jobs, 'xp80', { price: true });
    expect(html.match(/<section class="label">/g)).toHaveLength(2);
    expect(html).toContain('2912345678904');
    expect(html).toContain('CK-0002');
  });

  it('marks the printed labels, in chunks the server accepts', async () => {
    vi.mocked(request).mockResolvedValue({ count: 0 });
    const ids = Array.from({ length: 2001 }, (_, i) => `u${i}`);
    expect(await markPrinted(ids)).toBe(2001);
    expect(vi.mocked(request)).toHaveBeenCalledTimes(2);
    expect(vi.mocked(request).mock.calls[0]).toEqual([
      '/serials/unit-codes/printed',
      { unitIds: ids.slice(0, 2000) },
    ]);
    expect(vi.mocked(request).mock.calls[1]).toEqual(['/serials/unit-codes/printed', { unitIds: ['u2000'] }]);
  });

  it('loads the units never printed, or every unit in stock, for each selected product', async () => {
    vi.mocked(request).mockResolvedValue({
      items: [{ id: 'u1', code: 'C1' }],
      next: '',
      summary: {},
      item: {},
    });
    const products = [
      { id: 'a', sku: 'A', name: 'A' },
      { id: 'b', sku: 'B', name: 'B' },
    ];
    const notPrinted = await loadLabelGroups(products, 'not_printed');
    expect(notPrinted.map((g) => [g.item.id, g.units])).toEqual([
      ['a', [{ id: 'u1', code: 'C1' }]],
      ['b', [{ id: 'u1', code: 'C1' }]],
    ]);
    expect(vi.mocked(request).mock.calls[0][0]).toContain('status=IN_STOCK&printed=no');
    vi.mocked(request).mockClear();
    await loadLabelGroups(products.slice(0, 1), 'in_stock');
    expect(vi.mocked(request).mock.calls[0][0]).toBe('/serials/items/a/unit-codes?status=IN_STOCK&limit=500');
  });
});

describe('unit barcodes at the till', () => {
  const cake: Entry = {
    itemId: 'cake',
    chargeCode: null,
    unit: 'pcs',
    description: 'Chocolate cake 1 kg',
    sku: 'CK-CHOC-1KG',
    unitPrice: '3500.00',
    openPrice: false,
    serialTracked: true,
    serialFormat: 'ANY',
  };

  it('adds the exact unit of a scanned code, and the same code again is already in this sale', () => {
    const first = addUnitToCart(emptyCart(), cake, '2912345678904');
    expect(first.problem).toBe('');
    expect(first.cart.lines).toHaveLength(1);
    expect(first.cart.lines[0]).toMatchObject({
      quantity: '1',
      serials: ['2912345678904'],
      serialTracked: true,
    });

    const twice = addUnitToCart(first.cart, cake, '2912345678904');
    expect(twice.problem).toBe('Already in this sale: Chocolate cake 1 kg (code 2912345678904).');
    expect(twice.cart).toBe(first.cart);

    const second = addUnitToCart(first.cart, cake, 'ck-0002');
    expect(second.cart.lines).toHaveLength(1);
    expect(second.cart.lines[0]).toMatchObject({ quantity: '2', serials: ['2912345678904', 'CK-0002'] });
  });

  it('gives a scanned code to a line of the product still waiting for its unit', () => {
    const byProductBarcode = addToCart(emptyCart(), cake, '2');
    const filled = addUnitToCart(byProductBarcode, cake, '2912345678904');
    expect(filled.cart.lines).toHaveLength(1);
    expect(filled.cart.lines[0]).toMatchObject({ quantity: '2', serials: ['2912345678904'] });
  });

  it('shows why a sold code cannot be sold again, as the server says it', () => {
    const message =
      'Already sold: Chocolate cake 1 kg (code 2912345678904) was sold on 2026-12-24, receipt FC-000012.';
    expect(scanProblem('2912345678904', 409, message)).toBe(message);
  });

  it('prints the unit codes under the receipt line', () => {
    expect(serialRow({ id: 'l1', serials: ['2912345678904', 'CK-0002'] } as never)).toContain(
      'Code: 2912345678904, CK-0002',
    );
    expect(serialRow({ id: 'l1', serial_format: 'IMEI', serials: ['358472110000147'] } as never)).toContain(
      'IMEI: 358472110000147',
    );
    expect(serialRow({ id: 'l1' } as never)).toBe('');
  });
});
