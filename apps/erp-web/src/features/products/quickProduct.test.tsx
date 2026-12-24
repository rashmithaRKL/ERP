import { renderToStaticMarkup } from 'react-dom/server';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { request } from '../../lib/api';
import { QuickProductForm, QuickProductSaved } from './QuickProductDialog';
import {
  barcodeKeyDown,
  checkBarcode,
  draftProblem,
  emptyDraft,
  nextDraft,
  saveQuickProduct,
  savedSummary,
  skuFromName,
} from './quickProduct';
import type { Draft, QuickLists } from './quickProduct';

vi.mock('../../lib/api', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../lib/api')>()),
  request: vi.fn(),
}));

const lists: QuickLists = {
  units: [
    { id: 'pcs', code: 'pcs', name: 'Pieces', active: true },
    { id: 'kg', code: 'kg', name: 'Kilogram', active: true },
  ],
  categories: [{ id: 'cat-cakes', path: 'Cakes', name: 'Cakes', active: true }],
  warehouses: [{ id: 'wh-shop', name: 'Shop counter' }],
  defaultWarehouseId: 'wh-shop',
  taxCodes: [],
};
const can = { price: true, stock: true };
const draft = (patch: Partial<Draft> = {}): Draft => ({ ...emptyDraft(lists), ...patch });
const notFound = () => Object.assign(new Error('No item has barcode 4791234567890'), { status: 404 });

beforeEach(() => vi.mocked(request).mockReset());

describe('Add product: barcode first', () => {
  it('moves from the barcode to the name on Enter (a scanner) without submitting, and checks the code', () => {
    const preventDefault = vi.fn();
    const focusName = vi.fn();
    const check = vi.fn();
    barcodeKeyDown(
      { key: 'Enter', preventDefault, currentTarget: { value: '4791234567890' } },
      focusName,
      check,
    );
    expect(preventDefault).toHaveBeenCalledOnce();
    expect(check).toHaveBeenCalledWith('4791234567890');
    expect(focusName).toHaveBeenCalledOnce();

    barcodeKeyDown({ key: '4', preventDefault, currentTarget: { value: '4' } }, focusName, check);
    expect(preventDefault).toHaveBeenCalledOnce();
    expect(focusName).toHaveBeenCalledOnce();
  });

  it('puts the autofocused barcode field first and the name second', () => {
    const html = renderToStaticMarkup(
      <QuickProductForm
        draft={draft()}
        lists={lists}
        can={can}
        barcode={{ state: 'idle' }}
        saving={false}
        error=""
        onChange={() => undefined}
        onCheck={() => undefined}
        onOpenItem={() => undefined}
        onSubmit={() => undefined}
        onCancel={() => undefined}
      />,
    );
    const inputs = [...html.matchAll(/<input[^>]*name="([a-zA-Z]+)"/g)].map((m) => m[1]);
    expect(inputs.slice(0, 2)).toEqual(['barcode', 'name']);
    expect(html).toMatch(/<input autofocus=""[^>]*name="barcode"/);
    expect(html).toContain('Scan or type barcode');
    expect(html).toContain('Selling price (Rs.)');
    expect(html).toContain('Opening stock');
    expect(html).toContain('<summary>More options</summary>');
    expect(html.indexOf('Item type')).toBeGreaterThan(html.indexOf('More options'));
  });

  it('offers to generate a barcode for a product that has none, and prints its label once saved', () => {
    const form = (generating: boolean) =>
      renderToStaticMarkup(
        <QuickProductForm
          draft={draft()}
          lists={lists}
          can={can}
          barcode={{ state: 'idle' }}
          saving={false}
          error=""
          generating={generating}
          onGenerate={() => undefined}
          onChange={() => undefined}
          onCheck={() => undefined}
          onOpenItem={() => undefined}
          onSubmit={() => undefined}
          onCancel={() => undefined}
        />,
      );
    const html = form(false);
    expect(html).toMatch(/name="barcode"[^>]*\/>.*No barcode\? Generate one<\/button>/s);
    expect(html).toContain('<button type="button" class="button secondary qp-generate">');
    expect(form(true)).toContain('<button type="button" class="button secondary qp-generate" disabled="">');
    const saved = renderToStaticMarkup(
      <QuickProductSaved
        result={{
          id: 'item-1',
          sku: 'CC-VAN',
          name: 'Vanilla cupcake',
          price: '110',
          barcode: '2900000000001',
          stock: null,
          stocked: true,
          warnings: [],
        }}
        can={can}
        onAddAnother={() => undefined}
        onDone={() => undefined}
        onPrintLabel={() => undefined}
      />,
    );
    expect(saved).toContain('Print label</button>');
  });

  it('warns at once when the barcode belongs to another item, links to it and blocks saving', async () => {
    vi.mocked(request).mockResolvedValueOnce({
      barcode: '4791234567890',
      unit: 'pcs',
      baseQuantity: 1,
      baseUnit: 'pcs',
      item: { id: 'item-7', name: 'Chocolate cake', sku: 'CK-CHOC' },
    });
    const taken = await checkBarcode(' 4791234567890\r');
    expect(vi.mocked(request).mock.calls[0][0]).toBe('/items/by-barcode?code=4791234567890');
    expect(taken).toEqual({
      state: 'taken',
      code: '4791234567890',
      itemId: 'item-7',
      name: 'Chocolate cake',
      sku: 'CK-CHOC',
    });
    const current = draft({ barcode: '4791234567890', name: 'Cake' });
    expect(draftProblem(current, taken)).toBe('This barcode is already used by Chocolate cake.');
    const html = renderToStaticMarkup(
      <QuickProductForm
        draft={current}
        lists={lists}
        can={can}
        barcode={taken}
        saving={false}
        error=""
        onChange={() => undefined}
        onCheck={() => undefined}
        onOpenItem={() => undefined}
        onSubmit={() => undefined}
        onCancel={() => undefined}
      />,
    );
    expect(html).toContain('This barcode is already used by');
    expect(html).toContain('href="/products?item=item-7"');
    expect(html).toMatch(/<button class="button primary" disabled=""/);

    vi.mocked(request).mockRejectedValueOnce(notFound());
    expect(await checkBarcode('4790000000001')).toEqual({ state: 'free', code: '4790000000001' });
  });
});

describe('Add product: saving', () => {
  it('creates a minimal product (just a name) as a sellable finished good with a generated SKU', async () => {
    vi.mocked(request).mockResolvedValueOnce({ id: 'item-1' });
    const result = await saveQuickProduct(draft({ name: 'Fish bun' }), can, 'k1');
    expect(vi.mocked(request)).toHaveBeenCalledOnce();
    const [url, body, key] = vi.mocked(request).mock.calls[0];
    expect(url).toBe('/items');
    expect(key).toBe('k1');
    expect(body).toMatchObject({
      name: 'Fish bun',
      type: 'FINISHED_GOOD',
      uom: 'pcs',
      standardCost: '0',
      reorderLevel: '0',
      soldAtPos: true,
      purchasable: false,
    });
    expect((body as { sku: string }).sku).toMatch(/^FISH-BUN-[2-9A-Z]{4}$/);
    expect(body).not.toHaveProperty('categoryId');
    expect(result).toMatchObject({ id: 'item-1', name: 'Fish bun', price: null, barcode: null, stock: null });
    expect(result.warnings).toEqual([]);
  });

  it('chains barcode, till price, photo and posted opening stock under keys of their own', async () => {
    const calls = vi.mocked(request);
    calls
      .mockResolvedValueOnce({ id: 'item-2', sku: 'CK-CHOC' })
      .mockResolvedValueOnce({})
      .mockResolvedValueOnce({})
      .mockResolvedValueOnce({})
      .mockResolvedValueOnce({ id: 'adj-1', number: 'ADJ-9' })
      .mockResolvedValueOnce({ status: 'POSTED', number: 'ADJ-9' });
    const result = await saveQuickProduct(
      draft({
        barcode: '4791234567890',
        name: 'Chocolate cake',
        sku: 'CK-CHOC',
        price: '2500',
        categoryId: 'cat-cakes',
        openingQty: '6',
        image: 'data:image/png;base64,AAAA',
        standardCost: '1200',
      }),
      can,
      'k2',
    );
    expect(calls.mock.calls.map(([url, , key]) => [url, key])).toEqual([
      ['/items', 'k2'],
      ['/items/item-2/barcodes', 'k2-barcode'],
      ['/pos/prices', 'k2-price'],
      ['/items/item-2/image', 'k2-photo'],
      ['/inventory/adjustments', 'k2-stock'],
      ['/inventory/adjustments/adj-1/post', 'k2-stock-post'],
    ]);
    expect(calls.mock.calls[0][1]).toMatchObject({ categoryId: 'cat-cakes', standardCost: '1200' });
    expect(calls.mock.calls[1][1]).toEqual({ barcode: '4791234567890' });
    expect(calls.mock.calls[2][1]).toMatchObject({
      kind: 'ITEM',
      itemId: 'item-2',
      unit: 'pcs',
      price: '2500',
    });
    expect(calls.mock.calls[4][1]).toMatchObject({
      reason: 'OTHER',
      lines: [{ kind: 'FOUND', itemId: 'item-2', warehouseId: 'wh-shop', quantity: '6', unitCost: '1200' }],
    });
    expect(result.warnings).toEqual([]);
    expect(savedSummary(result, can)).toEqual([
      'On the till now at Rs. 2500.',
      'Scanning 4791234567890 adds it to a sale.',
      'Opening stock: 6.',
    ]);
  });

  it('keeps the created product when a follow-up step fails, and says which', async () => {
    vi.mocked(request)
      .mockResolvedValueOnce({ id: 'item-3' })
      .mockRejectedValueOnce(new Error('Barcode 123 is already assigned to SKU X'))
      .mockResolvedValueOnce({});
    const result = await saveQuickProduct(draft({ name: 'Bun', barcode: '123', price: '50' }), can, 'k3');
    expect(result.id).toBe('item-3');
    expect(result.barcode).toBeNull();
    expect(result.price).toBe('50');
    expect(result.warnings).toEqual(['Barcode not saved: Barcode 123 is already assigned to SKU X']);
  });

  it('skips the till price and stock when the user may not set them', async () => {
    vi.mocked(request).mockResolvedValueOnce({ id: 'item-4' });
    await saveQuickProduct(
      draft({ name: 'Bun', price: '50', openingQty: '3' }),
      { price: false, stock: false },
      'k4',
    );
    expect(vi.mocked(request)).toHaveBeenCalledOnce();
  });

  it('"Add another" starts a fresh product but keeps category, unit and stock location', () => {
    const previous = draft({
      barcode: '111',
      name: 'Vanilla cupcake',
      price: '110',
      categoryId: 'cat-cakes',
      uom: 'kg',
      openingQty: '4',
      image: 'data:image/png;base64,AAAA',
      sku: 'CC-VAN',
    });
    const next = nextDraft(previous, lists);
    expect(next).toMatchObject({
      barcode: '',
      name: '',
      price: '',
      openingQty: '',
      image: '',
      sku: '',
      categoryId: 'cat-cakes',
      uom: 'kg',
      warehouseId: 'wh-shop',
      type: 'FINISHED_GOOD',
    });
    const html = renderToStaticMarkup(
      <QuickProductSaved
        result={{
          id: 'item-1',
          sku: 'CC-VAN',
          name: 'Vanilla cupcake',
          price: '110',
          barcode: null,
          stock: null,
          stocked: true,
          warnings: [],
        }}
        can={can}
        onAddAnother={() => undefined}
        onDone={() => undefined}
      />,
    );
    expect(html).toContain('Vanilla cupcake added (CC-VAN)');
    expect(html).toContain('On the till now at Rs. 110.');
    expect(html).toContain('The till shows it as out of stock until you add stock');
    expect(html).toMatch(/<button type="button" class="button primary" autofocus="">Add another<\/button>/i);
    expect(html).toContain('>Done</button>');
  });

  it('makes a readable SKU from the name', () => {
    expect(skuFromName('Chocolate fudge cake slice', () => 0)).toBe('CHOC-FUDG-CAKE-2222');
    expect(skuFromName('  ', () => 0.99)).toBe('ITEM-ZZZZ');
  });
});
