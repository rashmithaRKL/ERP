import { beforeEach, describe, expect, it, vi } from 'vitest';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { isStoreBarcode, productLabelHtml } from './barcodeLabels';
import { generatedSummary, labelItem, withoutBarcode } from './ProductBulkActions';
import {
  barcodeIsFree,
  currentPrice,
  generateBarcodes,
  itemsWithoutBarcode,
  labelJobs,
  labelPrices,
  selectRows,
} from './labelPrinting';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(),
}));

const fail = (status: number, message = `HTTP ${status}`) => Object.assign(new Error(message), { status });
const item = (id: string, patch: Partial<Row> = {}): Row => ({
  id,
  sku: id.toUpperCase(),
  name: `Product ${id}`,
  uom: 'pcs',
  barcodes: 0,
  label_barcode: null,
  available: 0,
  ...patch,
});

beforeEach(() => {
  // A block body: a function returned from beforeEach would run as teardown and call the mock.
  vi.mocked(request).mockReset();
});

describe('barcode availability', () => {
  it('is free only when the lookup finds nothing', async () => {
    vi.mocked(request).mockRejectedValueOnce(fail(404));
    await expect(barcodeIsFree('2900000000001')).resolves.toBe(true);
    vi.mocked(request).mockResolvedValueOnce({ item: { id: 'a' } });
    await expect(barcodeIsFree('2900000000001')).resolves.toBe(false);
    // A scale label whose prefix matches answers with a rule (409): not free either.
    vi.mocked(request).mockRejectedValueOnce(fail(409));
    await expect(barcodeIsFree('2900000000001')).resolves.toBe(false);
    vi.mocked(request).mockRejectedValueOnce(fail(503, 'Offline'));
    await expect(barcodeIsFree('2900000000001')).rejects.toThrow('Offline');
    expect(vi.mocked(request).mock.calls[0][0]).toBe('/items/by-barcode?code=2900000000001');
  });
});

describe('bulk barcode generation', () => {
  it('gives each product a free store EAN-13 through the barcode command, retrying a clash at save', async () => {
    const saved: { url: string; barcode: string; key: string }[] = [];
    let clashOnce = true;
    vi.mocked(request).mockImplementation(async (url: string, body?: unknown, key?: string) => {
      if (url.startsWith('/items/by-barcode')) throw fail(404);
      const barcode = (body as { barcode: string }).barcode;
      if (url === '/items/b/barcodes' && clashOnce) {
        clashOnce = false;
        throw fail(409, `Barcode ${barcode} is already assigned to SKU X`);
      }
      if (url === '/items/c/barcodes') throw fail(403, 'Not allowed');
      saved.push({ url, barcode, key: key! });
      return { id: 'bc', barcode };
    });
    const progress: number[] = [];
    const result = await generateBarcodes([item('a'), item('b'), item('c')], 'k1', (done) =>
      progress.push(done),
    );
    expect(result.done.map((d) => d.id)).toEqual(['a', 'b']);
    expect(result.failed).toEqual([{ sku: 'C', name: 'Product c', message: 'Not allowed' }]);
    expect(progress).toEqual([1, 2, 3]);
    expect(saved.map((s) => s.url)).toEqual(['/items/a/barcodes', '/items/b/barcodes']);
    expect(saved.every((s) => isStoreBarcode(s.barcode))).toBe(true);
    expect(new Set(saved.map((s) => s.barcode)).size).toBe(2);
    expect(saved[0].key).toBe('k1-a-0');
    expect(saved[1].key).toBe('k1-b-1'); // the retry after the clash has a key of its own
    expect(generatedSummary(result)).toBe('2 barcodes generated. 1 failed (C: Not allowed).');
  });

  it('collects every product without a barcode across pages', async () => {
    vi.mocked(request)
      .mockResolvedValueOnce({ items: [item('a'), item('b')], next: 'b' })
      .mockResolvedValueOnce({ items: [item('c')], next: '' });
    const rows = await itemsWithoutBarcode({ q: 'cake', type: '', category: '', active: 'true', brand: '' });
    expect(rows.map((r) => r.id)).toEqual(['a', 'b', 'c']);
    const [first, second] = vi.mocked(request).mock.calls.map((c) => c[0]);
    expect(first).toBe('/items?q=cake&active=true&barcode=none&limit=200');
    expect(second).toBe('/items?q=cake&active=true&barcode=none&limit=200&after=b');
  });
});

describe('bulk label printing', () => {
  it('keeps a selection across pages and drops products on request', () => {
    let selected = selectRows(new Map(), [item('a'), item('b')], true);
    selected = selectRows(selected, [item('c')], true);
    expect([...selected.keys()]).toEqual(['a', 'b', 'c']);
    selected = selectRows(selected, [item('b')], false);
    expect([...selected.keys()]).toEqual(['a', 'c']);
  });

  it('prints the selected products with their barcodes, prices and copies', () => {
    const rows = [
      item('a', { label_barcode: '2900000000001', barcodes: 1, available: 3 }),
      item('b', { label_barcode: '4006381333931', barcodes: 1 }),
      item('c'),
    ];
    expect(withoutBarcode(rows).map((r) => r.id)).toEqual(['c']);
    expect(withoutBarcode([item('d', { barcodes: 1 })])).toEqual([]); // a carton barcode counts
    const items = rows.map(labelItem);
    expect(items[0]).toMatchObject({
      id: 'a',
      barcode: '2900000000001',
      sku: 'A',
      unit: 'pcs',
      available: 3,
    });
    expect(items[2].barcode).toBe('');
    const jobs = labelJobs(
      items.map((i) => ({
        id: i.id,
        name: i.name,
        sku: i.sku,
        uom: i.unit,
        label_barcode: i.barcode,
        copies: i.barcode ? 2 : 0,
      })),
      { a: '450', b: '1250.5' },
    );
    expect(jobs).toEqual([
      { barcode: '2900000000001', name: 'Product a', sku: 'A', unit: 'pcs', price: '450', copies: 2 },
      { barcode: '4006381333931', name: 'Product b', sku: 'B', unit: 'pcs', price: '1250.5', copies: 2 },
      { barcode: '', name: 'Product c', sku: 'C', unit: 'pcs', price: null, copies: 0 },
    ]);
    const html = productLabelHtml(jobs, '50x30', { price: true });
    expect(html.split('<section class="label">')).toHaveLength(5);
    expect(html).toContain('Rs. 1,250.50');
  });

  it('takes the register-wide till price in the base unit', () => {
    const cake = item('a');
    const rows: Row[] = [
      {
        id: 'p1',
        kind: 'ITEM',
        item_id: 'a',
        unit: 'pcs',
        register_id: 'front',
        unit_price: 500,
        current: true,
      },
      {
        id: 'p2',
        kind: 'ITEM',
        item_id: 'a',
        unit: 'box',
        register_id: null,
        unit_price: 2400,
        current: true,
      },
      {
        id: 'p3',
        kind: 'ITEM',
        item_id: 'a',
        unit: 'pcs',
        register_id: null,
        unit_price: 450,
        current: true,
      },
      {
        id: 'p4',
        kind: 'ITEM',
        item_id: 'a',
        unit: 'pcs',
        register_id: null,
        unit_price: 400,
        current: false,
      },
      {
        id: 'p5',
        kind: 'ITEM',
        item_id: 'other',
        unit: 'pcs',
        register_id: null,
        unit_price: 1,
        current: true,
      },
    ];
    expect(currentPrice(rows, cake)).toBe('450');
    expect(currentPrice(rows.slice(0, 1), cake)).toBe('500');
    expect(currentPrice([], cake)).toBeNull();
  });

  it('loads label prices from the price book and starts without one when it is not allowed', async () => {
    vi.mocked(request).mockImplementation(async (url: string) => {
      if (url.includes('q=A&'))
        return { items: [{ kind: 'ITEM', item_id: 'a', unit: 'pcs', unit_price: 450 }] };
      throw fail(403);
    });
    await expect(labelPrices([item('a'), item('b')])).resolves.toEqual({ a: '450' });
  });
});
