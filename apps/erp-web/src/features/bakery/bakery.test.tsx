import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeAll, describe, expect, it, vi } from 'vitest';
import type { BakerySummary, User } from '../../lib/api';
import { bakeryLines } from '../overview/business';
import { BAKERY, whatIfQuery } from './api';
import type { Margin, Margins, PlanView, Suggestion } from './api';
import { MarginsView } from './MarginsView';
import { PlanTab } from './PlanTab';
import {
  bakerSheetHtml,
  bySection,
  confirmBody,
  edited,
  sortMargins,
  sparkline,
  startingQuantities,
  validQuantity,
} from './plan';
import { translate } from '../i18n/catalog';
import { SHOP_LOCALES, englishLeft, expectTranslated, loadShopLanguages } from '../i18n/shopTesting';

const workspace = vi.hoisted(() => ({ role: 'PLANNER' }));
vi.mock('../../app/workspace', () => ({
  useWorkspace: () => ({
    can: (...roles: string[]) => workspace.role === 'ADMIN' || roles.includes(workspace.role),
    notify: () => undefined,
    refresh: async () => undefined,
  }),
  useStateData: () => ({ company: { name: 'Choice Of Collection' } }),
}));

const suggestion = (patch: Partial<Suggestion>): Suggestion => ({
  item_id: 'fish-bun',
  sku: 'PS-FISHBUN',
  name: 'Fish bun',
  uom: 'pcs',
  type: 'FINISHED_GOOD',
  section: 'Short eats',
  recipe_source: 'RECIPE',
  rounding: 10,
  status: 'AVAILABLE',
  history_days: 5,
  trimmed_days: 0,
  weekday_average: 38,
  trend_pct: 5,
  day_multiplier: 1,
  forecast: 39.9,
  buffer_pct: 10,
  orders_quantity: 4,
  on_hand: 6,
  need: 41.89,
  suggested_quantity: 50,
  reason: 'Avg Tue 38 (5 days) · trend +5% · buffer 10% · orders 4 · on hand 6 → bake 50',
  ...patch,
});

const view = (patch: Partial<PlanView> = {}): PlanView => ({
  date: '2026-12-29',
  today: '2026-12-25',
  warehouse_id: 'shop',
  warehouses: [{ id: 'shop', name: 'Main shop' }],
  settings: {
    history_weeks: 6,
    buffer_pct: 10,
    trend_cap_pct: 20,
    sold_out_uplift_pct: 15,
    margin_threshold_pct: 25,
    cost_method: 'LATEST',
    warehouse_id: null,
  },
  calendar: null,
  manufacturing: false,
  procurement: true,
  machines: [],
  plan: null,
  suggestions: [
    suggestion({}),
    suggestion({
      item_id: 'sandwich-bread',
      sku: 'BR-SANDWICH',
      name: 'Sandwich bread',
      section: 'Bread',
      suggested_quantity: 24,
      orders_quantity: 0,
      reason: 'Avg Tue 22 (6 days) · buffer 10% · on hand 0 → bake 24',
    }),
  ],
  ingredients: [
    {
      item_id: 'flour',
      sku: 'RM-FLOUR',
      name: 'Wheat flour',
      uom: 'kg',
      type: 'RAW_MATERIAL',
      stocked: true,
      needed: 12.5,
      available: 9,
      short: 3.5,
      unit_cost: 240,
      short_value: 840,
    },
  ],
  ...patch,
});

const margin = (patch: Partial<Margin>): Margin => ({
  item_id: 'x',
  sku: 'X',
  name: 'X',
  uom: 'pcs',
  type: 'FINISHED_GOOD',
  category: 'Short eats',
  recipe_source: 'RECIPE',
  material_cost: 30,
  labour_overhead: 0,
  unit_cost: 30,
  gross_price: 80,
  price: 80,
  margin_amount: 50,
  margin_pct: 62.5,
  threshold_pct: 25,
  below_threshold: false,
  parts: [],
  history: [],
  ...patch,
});

function render(node: React.ReactNode, seed: (client: QueryClient) => void) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  seed(client);
  return renderToStaticMarkup(<QueryClientProvider client={client}>{node}</QueryClientProvider>);
}

const confirmed = view({
  plan: {
    id: 'plan-1',
    number: 'BKP-1',
    plan_date: '2026-12-29',
    warehouse_id: 'shop',
    warehouse_name: 'Main shop',
    status: 'CONFIRMED',
    version: 2,
    notes: '',
    confirmed_by_name: 'Planner',
    confirmed_at: '2026-12-25T10:00:00Z',
    baked_by_name: null,
    baked_at: null,
    bake_kind: null,
    bake_value: null,
    past: false,
    lines: [
      { line_no: 1, item_id: 'fish-bun', planned_quantity: 60 },
      { line_no: 2, item_id: 'sandwich-bread', planned_quantity: '24.000000' },
    ] as never,
  },
});

describe('bake plan editing', () => {
  it('starts from the suggestions, or from the confirmed plan once there is one', () => {
    expect(startingQuantities(view())).toEqual({ 'fish-bun': '50', 'sandwich-bread': '24' });
    expect(startingQuantities(confirmed)).toEqual({ 'fish-bun': '60', 'sandwich-bread': '24' });
    expect(edited(confirmed, { 'fish-bun': '60' }, 'fish-bun')).toBe(true);
    expect(
      confirmBody(confirmed, { 'fish-bun': '60', 'sandwich-bread': '20' }, 'Extra for the Poya').version,
    ).toBe(2);
  });

  it('confirms every product with the edited quantity, as a new plan when none is confirmed', () => {
    const body = confirmBody(view(), { 'fish-bun': '60', 'sandwich-bread': '24' }, 'More buns');
    expect(body).toEqual({
      date: '2026-12-29',
      warehouseId: 'shop',
      notes: 'More buns',
      version: null,
      lines: [
        { itemId: 'fish-bun', quantity: '60' },
        { itemId: 'sandwich-bread', quantity: '24' },
      ],
    });
    expect(edited(view(), { 'fish-bun': '60' }, 'fish-bun')).toBe(true);
    expect(edited(view(), { 'fish-bun': '50' }, 'fish-bun')).toBe(false);
  });

  it('accepts whole pieces and decimals for weighed products, never negatives or blanks', () => {
    expect(validQuantity('40', 'pcs')).toBe(true);
    expect(validQuantity('0', 'pcs')).toBe(true);
    expect(validQuantity('2.5', 'pcs')).toBe(false);
    expect(validQuantity('2.5', 'kg')).toBe(true);
    expect(validQuantity('-1', 'kg')).toBe(false);
    expect(validQuantity('', 'kg')).toBe(false);
    expect(validQuantity('abc', 'kg')).toBe(false);
  });

  it('renders each line with its reasoning, an editable quantity, the shortage and confirm', () => {
    workspace.role = 'PLANNER';
    const html = render(<PlanTab date="2026-12-29" today="2026-12-25" setDate={() => undefined} />, (c) =>
      c.setQueryData([BAKERY, 'plan', '2026-12-29', ''], view()),
    );
    expect(html).toContain('Avg Tue 38 (5 days) · trend +5% · buffer 10% · orders 4 · on hand 6 → bake 50');
    expect(html).toContain('aria-label="Bake Fish bun"');
    expect(html).toContain('value="50"');
    expect(html.indexOf('Short eats')).toBeLessThan(html.indexOf('Bread'));
    expect(html).toContain('Wheat flour');
    expect(html).toContain('3.5 kg');
    expect(html).toContain('Confirm plan');
    expect(html).not.toContain('Record bake');
  });

  it('offers recording the bake once confirmed, and leaves the inputs read-only to other roles', () => {
    workspace.role = 'FINANCE';
    const confirmed = view({
      plan: {
        id: 'plan-1',
        number: 'BKP-1',
        plan_date: '2026-12-29',
        warehouse_id: 'shop',
        warehouse_name: 'Main shop',
        status: 'CONFIRMED',
        version: 1,
        notes: '',
        confirmed_by_name: 'Planner',
        confirmed_at: '2026-12-25T10:00:00Z',
        baked_by_name: null,
        baked_at: null,
        bake_kind: null,
        bake_value: null,
        past: false,
        lines: view().suggestions.map((s, i) => ({
          line_no: i + 1,
          item_id: s.item_id,
          sku: s.sku,
          name: s.name,
          uom: s.uom,
          type: s.type,
          section: s.section,
          suggested_quantity: s.suggested_quantity,
          planned_quantity: s.suggested_quantity,
          baked_quantity: null,
          bake_value: null,
          output_lot: null,
          production_order: null,
          production_order_id: null,
          reason: s.reason,
        })),
      },
    });
    const html = render(<PlanTab date="2026-12-29" today="2026-12-25" setDate={() => undefined} />, (c) =>
      c.setQueryData([BAKERY, 'plan', '2026-12-29', ''], confirmed),
    );
    expect(html).toContain('BKP-1 · confirmed by Planner · version 1');
    expect(html).toContain('Record bake');
    expect(html).toMatch(/aria-label="Bake Fish bun"[^>]*disabled/);
  });
});

const sheet = {
  business: 'Choice Of Collection <Main>',
  date: '2026-12-29',
  label: 'Unduvap Poya · busier day ×1.30',
  number: 'BKP-1',
  lines: [
    {
      section: 'Short eats',
      name: 'Fish bun',
      uom: 'pcs',
      quantity: 50,
      note: 'includes 4 pcs for cake orders',
    },
    { section: 'Bread', name: 'Sandwich bread', uom: 'pcs', quantity: 24 },
    { section: 'Short eats', name: 'Egg & <onion> roll', uom: 'pcs', quantity: 30 },
    { section: 'Cakes', name: 'Butter cake', uom: 'pcs', quantity: 0 },
  ],
};

describe("baker's sheet", () => {
  const html = bakerSheetHtml(sheet);

  it('prints on A4 in large type, one block per section in plan order', () => {
    expect(html).toContain('size:A4');
    expect(html).toContain('.q{font-size:32px');
    expect(html.match(/<h2>/g)).toHaveLength(2);
    expect(html.indexOf('<h2>Short eats</h2>')).toBeLessThan(html.indexOf('<h2>Bread</h2>'));
    expect(html).toMatch(/Tuesday,? 29 December 2026/);
    expect(html).toContain('Unduvap Poya · busier day ×1.30');
    expect(html).toContain('3 products · 104 units');
  });

  it('leaves out products with nothing to bake and escapes every value', () => {
    expect(html).not.toContain('Butter cake');
    expect(html).not.toContain('<h2>Cakes</h2>');
    expect(html).toContain('Egg &amp; &lt;onion&gt; roll');
    expect(html).toContain('Choice Of Collection &lt;Main&gt;');
    expect(html).not.toContain('<onion>');
  });

  it('groups rows by section in first-seen order', () => {
    expect(
      bySection([
        { section: 'Bread', id: 1 },
        { section: 'Cakes', id: 2 },
        { section: 'Bread', id: 3 },
        { section: '', id: 4 },
      ]).map((g) => [g.section, g.rows.map((r) => r.id)]),
    ).toEqual([
      ['Bread', [1, 3]],
      ['Cakes', [2]],
      ['Other', [4]],
    ]);
  });
});

describe('recipe margins', () => {
  const products = [
    margin({ item_id: 'cake', name: 'Chocolate gateau', margin_pct: 41.2, unit_cost: 1067.3 }),
    margin({ item_id: 'bun', name: 'Fish bun', margin_pct: 18.4, below_threshold: true, unit_cost: 36.75 }),
    margin({ item_id: 'loaf', name: 'Bread loaf', margin_pct: null, price: null, gross_price: null }),
    margin({ item_id: 'roll', name: 'Egg roll', margin_pct: 55, unit_cost: 22 }),
  ];

  it('sorts by margin either way with unpriced products last, by cost and by name', () => {
    expect(sortMargins(products, 'margin').map((m) => m.item_id)).toEqual(['bun', 'cake', 'roll', 'loaf']);
    expect(sortMargins(products, 'margin-desc').map((m) => m.item_id)).toEqual([
      'roll',
      'cake',
      'bun',
      'loaf',
    ]);
    expect(sortMargins(products, 'cost').map((m) => m.item_id)).toEqual(['cake', 'bun', 'loaf', 'roll']);
    expect(sortMargins(products, 'name').map((m) => m.name)).toEqual([
      'Bread loaf',
      'Chocolate gateau',
      'Egg roll',
      'Fish bun',
    ]);
  });

  it('draws the margin history oldest to newest, higher margins higher up', () => {
    const point = (margin_pct: number) => ({ at: '', unit_cost: 0, price: 0, margin_pct, cause: '' });
    expect(sparkline([point(30)])).toBe('');
    const pts = sparkline([point(30), point(20), point(40)], 80, 22)
      .split(' ')
      .map((p) => p.split(',').map(Number));
    expect(pts.map(([x]) => x)).toEqual([0, 40, 80]);
    expect(pts[2][1]).toBeLessThan(pts[0][1]);
    expect(pts[1][1]).toBeGreaterThan(pts[0][1]);
  });

  it('asks the what-if only for complete changes, with the target and method', () => {
    expect(whatIfQuery([{ itemId: '', cost: '' }], '', 'LATEST')).toBe('');
    expect(whatIfQuery([{ itemId: 'flour', cost: '' }], '30', 'LATEST')).toBe('');
    expect(
      whatIfQuery(
        [
          { itemId: 'flour', cost: '260' },
          { itemId: 'sugar', cost: '-5' },
          { itemId: 'eggs', cost: ' 55 ' },
        ],
        ' 30 ',
        'AVERAGE',
      ),
    ).toBe('item=flour&cost=260&item=eggs&cost=55&target=30&method=AVERAGE');
  });

  it('lists the lowest margin first with its alert and history line', () => {
    workspace.role = 'FINANCE';
    const data: Margins = {
      method: 'LATEST',
      threshold_pct: 25,
      products: products.map((p) =>
        p.item_id === 'bun'
          ? {
              ...p,
              history: [
                { at: '2026-12-20', unit_cost: 30, price: 45, margin_pct: 33, cause: 'Recipe saved' },
                { at: '2026-12-24', unit_cost: 36.75, price: 45, margin_pct: 18.4, cause: 'Supplier price' },
              ],
            }
          : p,
      ),
      alerts: [
        {
          id: 'a1',
          item_id: 'bun',
          sku: 'PS-FISHBUN',
          name: 'Fish bun',
          status: 'OPEN',
          margin_pct: 18.4,
          threshold_pct: 25,
          unit_cost: 36.75,
          price: 45,
          cause: 'Supplier price: Mackerel Rs. 2,000/kg from 2026-12-24',
          raised_at: '2026-12-24',
          updated_at: '2026-12-24',
          resolved_at: null,
        },
      ],
      ingredients: [],
    };
    const html = render(<MarginsView />, (c) => c.setQueryData([BAKERY, 'margins', ''], data));
    expect(html.indexOf('Fish bun')).toBeLessThan(html.indexOf('Chocolate gateau'));
    expect(html).toContain('Supplier price: Mackerel Rs. 2,000/kg from 2026-12-24');
    expect(html).toContain('aria-label="Margin history of Fish bun"');
    expect(html).toContain('Supplier price');
    expect(html).toContain('What if');
  });
});

describe('bakery on the overview and in attention', () => {
  const summary: BakerySummary = {
    tomorrow: {
      date: '2026-12-26',
      calendar: 'Unduvap Poya',
      status: 'SUGGESTED',
      products: 14,
      units: 420,
      ingredients_short: 3,
    },
    below_margin: 2,
    alerts: [
      { id: 'a1', name: 'Fish bun', margin_pct: 18.4, threshold_pct: 25, cause: 'Supplier price: Mackerel' },
      { id: 'a2', name: 'Egg roll', margin_pct: 21, threshold_pct: 25, cause: 'Supplier price: Eggs' },
    ],
  };
  const user = (role: string, modules = ['CORE', 'INVENTORY', 'POS', 'FINANCE']): User => ({
    id: 'u',
    name: 'U',
    email: 'u@x.test',
    role,
    tenant: { id: 't' },
    entitlements: {
      plan: { code: 'CUSTOM', name: 'Custom' },
      modules,
      seatLimit: 5,
      seatsUsed: 1,
      trialEndsOn: null,
      trialDaysLeft: null,
      readOnly: false,
      status: 'ACTIVE',
    },
  });

  it("shows tomorrow's bake and the margin line to the roles that open them", () => {
    expect(bakeryLines(summary, user('SALES')).map((l) => l.title)).toEqual([
      "Tomorrow's bake: 14 products · 3 ingredients short",
      '2 products below target margin',
    ]);
    expect(bakeryLines(summary, user('FINANCE')).map((l) => l.path)).toEqual(['/margins']);
    expect(bakeryLines(summary, user('CASHIER'))).toEqual([]);
    expect(bakeryLines(summary, user('ADMIN', ['CORE', 'POS']))).toEqual([]);
    expect(bakeryLines(null, user('ADMIN'))).toEqual([]);
    expect(
      bakeryLines(
        { ...summary, below_margin: 0, tomorrow: { ...summary.tomorrow, ingredients_short: 0, products: 1 } },
        user('ADMIN'),
      ).map((l) => l.title),
    ).toEqual(["Tomorrow's bake: 1 product · all ingredients in stock"]);
  });
});

describe('the bake plan in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  it.each(SHOP_LOCALES)('%s: the suggested and the confirmed plan have no English left', async (locale) => {
    const plan = <PlanTab date="2026-12-29" today="2026-12-25" setDate={() => undefined} />;
    workspace.role = 'PLANNER';
    const html = await expectTranslated(
      locale,
      plan,
      (node) => render(node, (c) => c.setQueryData([BAKERY, 'plan', '2026-12-29', ''], view())),
      { ...view(), suggestions: view().suggestions.map((s) => ({ ...s, reason: '' })) },
    );
    expect(html).not.toContain('Avg Tue');
    workspace.role = 'FINANCE';
    await expectTranslated(
      locale,
      plan,
      (node) => render(node, (c) => c.setQueryData([BAKERY, 'plan', '2026-12-29', ''], confirmed)),
      {
        ...confirmed,
        suggestions: confirmed.suggestions.map((s) => ({ ...s, reason: '' })),
        plan: { ...confirmed.plan, lines: confirmed.plan!.lines.map((l) => ({ ...l, reason: '' })) },
      },
    );
  });

  it.each(SHOP_LOCALES)(
    "%s: the baker's sheet prints in the language, with the day in its words",
    (locale) => {
      const html = bakerSheetHtml(sheet, (key, values) => translate(locale, key, values), locale);
      expect(html).toContain(`<html lang="${locale.slice(0, 2)}">`);
      expect(englishLeft(html, sheet)).toEqual([]);
      expect(html).not.toMatch(/Tuesday|December/);
      expect(html).toContain("'Noto Sans Sinhala'");
    },
  );
});
