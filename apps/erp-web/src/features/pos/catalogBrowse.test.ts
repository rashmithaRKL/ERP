import { describe, expect, it } from 'vitest';
import type { Row } from '../../lib/api';
import {
  cartBaseQuantities,
  categoryTree,
  groupVariants,
  inCategory,
  lineShortfall,
  mergeResults,
  packLabel,
  pickVariant,
  rankRows,
  searchScore,
  stockOf,
  stockText,
  variantOf,
} from './catalogBrowse';
import type { Details, ItemDetail } from './catalogBrowse';

const row = (fields: Record<string, string | number | boolean | null>): Row =>
  ({ id: String(fields.item_id ?? fields.charge_code ?? 'x'), kind: 'ITEM', unit: 'pcs', ...fields }) as Row;

const details = (...items: ItemDetail[]): Details => new Map(items.map((item) => [item.item_id, item]));

const nozzle = row({ item_id: 'n1', name: 'Piping nozzle 1M', sku: 'NZ-1M', unit_price: 350, available: 12 });
const bag = row({ item_id: 'b1', name: 'Piping bag large', sku: 'PB-L', unit_price: 120, available: 40 });
const flour = row({
  item_id: 'f1',
  name: 'Cake flour 1kg',
  sku: 'FL-1',
  unit_price: 520,
  available: 3,
  brand: 'Prima',
});
const candle = row({ item_id: 'c1', name: 'Number candle gold', sku: 'CN-7', unit_price: 90, available: 0 });

describe('instant search ranking', () => {
  it('puts an exact SKU or barcode first, then prefixes, words, brand and text anywhere', () => {
    expect(searchScore(nozzle, 'nz-1m')).toBe(950);
    expect(searchScore({ ...nozzle, barcode: '4791234567892' } as Row, '4791234567892')).toBe(1000);
    expect(searchScore(nozzle, 'nz')).toBe(800);
    expect(searchScore(nozzle, 'piping')).toBe(700);
    expect(searchScore(nozzle, 'nozzle')).toBe(600);
    expect(searchScore(flour, 'prima')).toBe(560);
    expect(searchScore(flour, 'pri')).toBe(520);
    expect(searchScore(bag, 'iping')).toBe(400);
    expect(searchScore(bag, 'bag piping')).toBe(250);
    expect(searchScore(bag, 'chocolate')).toBe(0);
    expect(rankRows([bag, nozzle, flour, candle], 'piping').map((r) => r.name)).toEqual([
      'Piping bag large',
      'Piping nozzle 1M',
    ]);
    expect(rankRows([bag, nozzle], 'pb-l')[0]).toBe(bag);
  });

  it('shows local matches at once and adds server matches (barcode hits) when they arrive', () => {
    const local = [bag, nozzle, flour, candle];
    expect(mergeResults(local, undefined, 'prima')).toEqual([flour]);
    // The server found a product by its barcode: it has no text match but stays, after text matches.
    const byBarcode = row({ item_id: 'x9', name: 'Gold leaf', sku: 'GL', unit_price: 900 });
    expect(mergeResults(local, [byBarcode, nozzle], 'nz').map((r) => r.item_id)).toEqual(['n1', 'x9']);
    expect(mergeResults(local, [byBarcode], '8901234').map((r) => r.item_id)).toEqual(['x9']);
    // No duplicates when the same row comes from both.
    expect(mergeResults(local, [nozzle], 'piping')).toHaveLength(2);
  });
});

describe('categories and subcategories', () => {
  const info = details(
    { item_id: 'n1', category: 'Cake tools', subcategory: 'Nozzles' },
    { item_id: 'b1', category: 'Cake tools', subcategory: 'Piping bags' },
    { item_id: 'f1', category: 'Ingredients', subcategory: null },
  );

  it('builds the category grid from item categories when the V104 fields are absent', () => {
    expect(categoryTree([nozzle, bag, flour, candle], info)).toEqual([
      {
        name: 'Cake tools',
        count: 2,
        subcategories: [
          { name: 'Nozzles', count: 1 },
          { name: 'Piping bags', count: 1 },
        ],
      },
      { name: 'Ingredients', count: 1, subcategories: [] },
    ]);
    expect(inCategory([nozzle, bag, flour], info, 'Cake tools', 'Nozzles')).toEqual([nozzle]);
    expect(inCategory([nozzle, bag, flour], info, 'Cake tools')).toEqual([nozzle, bag]);
  });

  it('prefers the V104 category and subcategory fields when the catalog sends them', () => {
    const v104 = [
      { ...nozzle, category: 'Decorating', subcategory: 'Tips' } as Row,
      { ...candle, category: 'Celebration', subcategory: 'Candles' } as Row,
    ];
    expect(categoryTree(v104, info).map((n) => [n.name, n.subcategories.map((s) => s.name)])).toEqual([
      ['Celebration', ['Candles']],
      ['Decorating', ['Tips']],
    ]);
  });

  it('has no product categories with neither (the till falls back to quick-key groups)', () => {
    expect(categoryTree([nozzle, bag], new Map())).toEqual([]);
  });
});

describe('variants and packs', () => {
  it('groups V104 size, colour and flavour variants into one tile with a picker', () => {
    const red = row({
      item_id: 'g1',
      name: 'Gel colour red 20g',
      family_id: 'gel',
      family: 'Gel colour',
      colour: 'Red',
      size: '20g',
      unit_price: 280,
    });
    const blue = row({
      item_id: 'g2',
      name: 'Gel colour blue 20g',
      family_id: 'gel',
      family: 'Gel colour',
      colour: 'Blue',
      size: '20g',
      unit_price: 280,
    });
    const big = row({
      item_id: 'g3',
      name: 'Gel colour red 50g',
      family_id: 'gel',
      family: 'Gel colour',
      colour: 'Red',
      size: '50g',
      unit_price: 560,
    });
    const [group, single] = groupVariants([red, blue, big, flour], new Map());
    expect(group.name).toBe('Gel colour');
    expect(group.rows).toHaveLength(3);
    expect(group.axes).toEqual([
      { name: 'Size', values: ['20g', '50g'] },
      { name: 'Colour', values: ['Red', 'Blue'] },
    ]);
    expect(single.rows).toEqual([flour]);
    expect(pickVariant(group, { Colour: 'Red' }, new Map())).toEqual([red, big]);
    expect(pickVariant(group, { Colour: 'Red', Size: '50g' }, new Map())).toEqual([big]);
  });

  it('uses the item family and attributes from the details without the V104 fields', () => {
    const vanilla = row({ item_id: 'e1', name: 'Essence vanilla', unit_price: 150 });
    const rose = row({ item_id: 'e2', name: 'Essence rose', unit_price: 150 });
    const info = details(
      { item_id: 'e1', family_id: 'ess', family: 'Flavouring essence', variant: { Flavour: 'Vanilla' } },
      { item_id: 'e2', family_id: 'ess', family: 'Flavouring essence', variant: { Flavour: 'Rose' } },
    );
    const [group] = groupVariants([vanilla, rose], info);
    expect(group.name).toBe('Flavouring essence');
    expect(group.axes).toEqual([{ name: 'Flavour', values: ['Vanilla', 'Rose'] }]);
    expect(variantOf(rose, info)).toEqual({ Flavour: 'Rose' });
  });

  it('offers the packs of an item sold as singles as a Pack choice', () => {
    const single = row({ item_id: 'k1', name: 'Cupcake liners', unit: 'pcs', unit_price: 5 });
    const pack = row({ item_id: 'k1', name: 'Cupcake liners', unit: 'pack', unit_price: 220 });
    const info = details({ item_id: 'k1', uom: 'pcs', units: { pack: '50' }, sellable: '120' });
    const [group] = groupVariants([single, pack], info);
    expect(group.name).toBe('Cupcake liners');
    expect(group.axes).toEqual([{ name: 'Pack', values: ['pcs', 'pack (50 pcs)'] }]);
    expect(packLabel(pack, info)).toBe('pack (50 pcs)');
    expect(pickVariant(group, { Pack: 'pack (50 pcs)' }, info)).toEqual([pack]);
    // 120 singles are 2 whole packs; the pack runs low before the singles do.
    expect(stockOf(pack, info)).toMatchObject({ state: 'ok', quantity: 2 });
    expect(stockOf(single, info)).toMatchObject({ state: 'ok', quantity: 120 });
  });
});

describe('live availability', () => {
  it('reads sellable, low, out and expired-only stock from the details', () => {
    const info = details(
      { item_id: 'n1', sellable: '12', expired: '0', reorder_level: '5' },
      { item_id: 'b1', sellable: '4', expired: '0', reorder_level: '5' },
      { item_id: 'f1', sellable: '0', expired: '6', reorder_level: '0' },
      { item_id: 'c1', sellable: '0', expired: '0', reorder_level: '0' },
    );
    expect(stockOf(nozzle, info)).toEqual({ state: 'ok', quantity: 12, sellable: 12, expired: 0 });
    expect(stockOf(bag, info).state).toBe('low');
    expect(stockOf(flour, info).state).toBe('expired');
    expect(stockOf(candle, info).state).toBe('out');
    expect(stockText(stockOf(bag, info), 'pcs')).toBe('Low stock (4 pcs)');
    expect(stockText(stockOf(flour, info), 'pcs')).toBe('Expired stock only');
    expect(stockText(stockOf(candle, info), 'pcs')).toBe('Out of stock');
    expect(stockText({ state: 'ok', quantity: null, sellable: null, expired: 0 }, '')).toBe('In stock');
    expect(stockText({ state: 'low', quantity: null, sellable: null, expired: 0 }, 'pcs')).toBe('Low stock');
  });

  it('falls back to the catalog count, and to nothing for charges', () => {
    expect(stockOf(nozzle, new Map())).toMatchObject({ state: 'ok', quantity: 12 });
    expect(stockOf(candle, new Map()).state).toBe('out');
    expect(stockOf(row({ charge_code: 'DELIVERY', item_id: null }), new Map()).state).toBe('unknown');
    expect(stockText(stockOf(row({ charge_code: 'DELIVERY', item_id: null }), new Map()), '')).toBe('');
  });

  it('honours a V104 availability flag whatever the count', () => {
    expect(stockOf({ ...nozzle, availability: 'UNAVAILABLE' } as Row, new Map()).state).toBe('out');
    expect(stockOf({ ...nozzle, availability: 'AVAILABLE' } as Row, new Map()).state).toBe('ok');
  });

  it('flags cart lines asking for more than can be sold, across units of one item', () => {
    const info = details({ item_id: 'k1', uom: 'pcs', units: { pack: '50' }, sellable: '120' });
    const pack = { itemId: 'k1', unit: 'pack', quantity: '3' };
    const singles = { itemId: 'k1', unit: 'pcs', quantity: '30' };
    expect(lineShortfall(pack, info)).toBeCloseTo(0.6);
    expect(lineShortfall({ ...pack, quantity: '2' }, info)).toBeNull();
    expect(cartBaseQuantities([pack, singles], info).get('k1')).toBe(180);
    // 2 packs (100) already in the cart leave 20 singles.
    expect(lineShortfall(singles, info, 100)).toBe(10);
    expect(lineShortfall({ itemId: null, unit: null, quantity: '1' }, info)).toBeNull();
    expect(lineShortfall({ itemId: 'zz', unit: 'pcs', quantity: '1' }, info)).toBeNull();
  });
});
