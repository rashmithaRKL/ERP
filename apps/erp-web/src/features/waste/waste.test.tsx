import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeAll, describe, expect, it, vi } from 'vitest';
import type { User, WasteSummary } from '../../lib/api';
import { expiryCard } from '../overview/business';
import { WASTE, defaultChoice, leftoverLines } from './api';
import type { Expiry, LeftoverLot, Leftovers, Report } from './api';
import { ExpiringTab, daysLeft } from './ExpiringTab';
import { LeftoversTab } from './LeftoversTab';
import { MarkdownsTab, ruleWindow } from './MarkdownsTab';
import { SettingsTab } from './SettingsTab';
import { ReportTab, changeText } from './ReportTab';
import { SHOP_LOCALES, expectTranslated, loadShopLanguages } from '../i18n/shopTesting';

const workspace = vi.hoisted(() => ({ role: 'SALES' }));
vi.mock('../../app/workspace', () => ({
  useWorkspace: () => ({
    user: { id: 'u', role: workspace.role },
    can: (...roles: string[]) => workspace.role === 'ADMIN' || roles.includes(workspace.role),
    notify: () => undefined,
    refresh: async () => undefined,
  }),
  useStateData: () => ({ warehouses: [] }),
}));

const lot = (patch: Partial<LeftoverLot>): LeftoverLot => ({
  lot_id: 'l-bun',
  lot_number: 'BAKE-1',
  item_id: 'bun',
  sku: 'PS-FISHBUN',
  name: 'Fish bun',
  uom: 'pcs',
  category: 'Bread and short eats',
  made_on: '2026-12-25',
  expiry_date: null,
  shelf_life_days: 1,
  last_day: '2026-12-25',
  quantity: '10',
  on_hand: '10',
  unit_cost: '35',
  value: '350.00',
  days_over: 0,
  carried: false,
  markdown: null,
  can_keep: true,
  keep_until: '2026-12-26',
  ...patch,
});

const cake = lot({
  lot_id: 'l-cake',
  lot_number: 'BAKE-2',
  item_id: 'cake',
  name: 'Chocolate cake slice',
  quantity: '4',
  value: '600.00',
  markdown: {
    rule_id: 'r1',
    name: 'Day-old cakes',
    percent: '40',
    extra_days: 1,
    sellable_until: '2026-12-26',
  },
});

function render(node: ReactNode, seed: (client: QueryClient) => void) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  seed(client);
  return renderToStaticMarkup(<QueryClientProvider client={client}>{node}</QueryClientProvider>);
}

const leftovers: Leftovers = {
  date: '2026-12-25',
  today: '2026-12-25',
  warehouse_id: 'w-shop',
  warehouse_name: 'Shop',
  lines: [lot({ days_over: 1 }), cake],
  lots: 2,
  units: '14',
  value: '950.00',
  records: [],
};

const expiry: Expiry = {
  default_days: 7,
  categories: [{ category_id: 'c-dairy', name: 'Dairy', days: 2 }],
  items: [
    {
      lot_id: 'l1',
      lot_number: 'RCV-1',
      item_id: 'cream',
      sku: 'RM-CREAM',
      name: 'Fresh cream',
      uom: 'l',
      category: 'Dairy',
      warehouse_name: 'Raw store',
      expiry_date: '2026-12-26',
      quantity: '1',
      reserved: '0',
      value: '2200.00',
      alert_days: 2,
      days_left: 1,
    },
  ],
  totals: {
    lots: 1,
    value: '2200.00',
    week_lots: 1,
    week_value: '2200.00',
    expired_lots: 0,
    expired_value: '0',
  },
  alerts: { open: 1, last_raised: null },
};

const report: Report = {
  from: '2026-11-28',
  to: '2026-12-25',
  group: 'day',
  headline: {
    money_lost: '400.00',
    waste_quantity: '10',
    sold_quantity: '72',
    waste_pct: '12.2',
    previous_money_lost: '320.00',
    change_pct: '25.0',
    markdown_amount: '72.00',
    markdown_quantity: '3',
    days: 28,
  },
  trend: [
    {
      period: '2026-12-24',
      label: '24 Dec',
      waste_quantity: '10',
      waste_value: '400.00',
      sold_quantity: '72',
      waste_pct: '12.2',
    },
  ],
  reasons: [
    {
      reason: 'EXPIRED',
      label: 'Expired / end of day',
      quantity: '10',
      value: '400.00',
      value_pct: '100',
    },
  ],
  products: [
    {
      item_id: 'bun',
      sku: 'PS-FISHBUN',
      name: 'Fish bun',
      uom: 'pcs',
      waste_quantity: '10',
      waste_value: '400.00',
      sold_quantity: '72',
      waste_pct: '12.2',
      markdown_quantity: '3',
      markdown_amount: '72.00',
      reasons: { EXPIRED: '10' },
    },
  ],
  top: [],
};

describe('the leftovers command', () => {
  it('marks down what has a day-old rule and wastes the rest by default', () => {
    expect(defaultChoice(lot({}))).toEqual({ action: 'WASTE', reason: 'EXPIRED', waste: '' });
    expect(defaultChoice(cake).action).toBe('MARKDOWN');
    expect(defaultChoice({ ...cake, carried: true }).action).toBe('WASTE');
  });

  it('wastes a whole lot, or part of it before carrying over exactly the rest', () => {
    const keep = lot({ lot_id: 'l-keep', quantity: '2.5' });
    const later = lot({ lot_id: 'l-later' });
    expect(
      leftoverLines([lot({}), cake, keep, later], {
        'l-bun': { action: 'WASTE', reason: 'DAMAGED', waste: '' },
        'l-cake': { action: 'MARKDOWN', reason: 'QUALITY', waste: '1' },
        'l-keep': { action: 'KEEP', reason: 'EXPIRED', waste: '' },
        'l-later': { action: '', reason: 'EXPIRED', waste: '' },
      }),
    ).toEqual([
      { lotId: 'l-bun', action: 'WASTE', reason: 'DAMAGED', quantity: '10' },
      { lotId: 'l-cake', action: 'WASTE', reason: 'QUALITY', quantity: '1' },
      { lotId: 'l-cake', action: 'MARKDOWN', quantity: '3' },
      { lotId: 'l-keep', action: 'KEEP', quantity: '2.5' },
    ]);
  });

  it('refuses a part to waste that leaves nothing to carry over', () => {
    for (const waste of ['4', '7', '-1', 'x'])
      expect(() =>
        leftoverLines([cake], { 'l-cake': { action: 'MARKDOWN', reason: 'EXPIRED', waste } }),
      ).toThrow('Chocolate cake slice (BAKE-2)');
  });
});

describe('the waste page', () => {
  it("lists today's leftovers with the markdown each one may take", () => {
    workspace.role = 'SALES';
    const html = render(<LeftoversTab today="2026-12-25" />, (c) =>
      c.setQueryData([WASTE, 'leftovers', '2026-12-25'], leftovers),
    );
    expect(html).toContain('Fish bun');
    expect(html).toContain('1 day over');
    expect(html).toContain('Mark down −40% to');
    expect(html).toContain('Record leftovers');
    // The fish buns are wasted by default: 350 of the 950 left.
    expect(html).toContain('class="acc-attention">Rs. 350</strong>');
    expect(html).toContain('<input type="radio" disabled="" name="left-l-bun"/>Mark down</label>');
  });

  it('asks for the shop when none is set', () => {
    const html = render(<LeftoversTab today="2026-12-25" />, (c) =>
      c.setQueryData([WASTE, 'leftovers', '2026-12-25'], { ...leftovers, warehouse_id: null, lines: [] }),
    );
    expect(html).toContain('Choose the shop first');
  });

  it('shows what expires this week, soonest first', () => {
    const html = render(<ExpiringTab />, (c) => c.setQueryData([WASTE, 'expiry'], expiry));
    expect(html).toContain('Rs. 2,200');
    expect(html).toContain('1 day left');
    expect(html).toContain('Dairy: 2');
    expect(html).toContain('Check now');
  });

  it('reports the money lost, the reasons and the products', () => {
    const html = render(<ReportTab />, (c) => c.setQueryData([WASTE, 'report', '', '', 'day'], report));
    expect(html).toContain('Rs. 400');
    expect(html).toContain('up 25% on the 28 days before');
    expect(html).toContain('12.2 %');
    expect(html).toContain('Expired / end of day');
    expect(html).toContain('Export CSV');
  });

  it('words rule windows, days left and the change on the period before', () => {
    expect(ruleWindow({ kind: 'EVENING', starts_at: '18:00', ends_at: '21:30', extra_days: null })).toBe(
      '18:00 to 21:30',
    );
    expect(ruleWindow({ kind: 'EVENING', starts_at: '18:00', ends_at: null, extra_days: null })).toBe(
      'from 18:00',
    );
    expect(ruleWindow({ kind: 'DAY_OLD', starts_at: null, ends_at: null, extra_days: 2 })).toBe(
      'all day, 2 more days',
    );
    expect(daysLeft(-1)).toBe('expired yesterday');
    expect(daysLeft(-3)).toBe('expired 3 days ago');
    expect(daysLeft(0)).toBe('expires today');
    expect(daysLeft(2)).toBe('2 days left');
    const headline = (change: string | null) => ({ change_pct: change, days: 7 }) as Report['headline'];
    expect(changeText(headline('-4.0'))).toBe('down 4% on the 7 days before');
    expect(changeText(headline('0'))).toBe('the same as the 7 days before');
    expect(changeText(headline(null))).toBe('');
  });
});

describe('the overview expiry card', () => {
  const user = (role: string, modules = ['CORE', 'INVENTORY', 'POS']): User => ({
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
  const waste = (week: number, expired: number): WasteSummary => ({
    shop_warehouse_id: 'w',
    leftovers: { date: '2026-12-25', lots: 0, overdue: 0, due: false, units: 0, value: 0, recorded: false },
    expiring: {
      lots: week + expired,
      value: 4200,
      week_lots: week,
      week_value: week ? 4200 : 0,
      expired_lots: expired,
      expired_value: expired ? 300 : 0,
      top: [],
    },
    waste_week: { quantity: 0, value: 0 },
    markdown_hints: 0,
    alerts_open: 0,
  });

  it('says what expires this week to the roles that open the waste page', () => {
    expect(expiryCard(waste(3, 0), user('SALES'))).toEqual({
      value: 'Rs. 4,200',
      note: 'of stock expires this week (3 lots)',
      tone: 'amber',
    });
    expect(expiryCard(waste(1, 2), user('FINANCE'))?.note).toBe(
      'of stock expires this week (1 lot) · 2 lots already expired',
    );
    expect(expiryCard(waste(3, 0), user('CASHIER'))).toBeNull();
    expect(expiryCard(waste(3, 0), user('WAREHOUSE'))).toBeNull();
    expect(expiryCard(waste(3, 0), user('ADMIN', ['CORE', 'POS']))).toBeNull();
    expect(expiryCard(waste(0, 0), user('ADMIN'))).toBeNull();
    expect(expiryCard(null, user('ADMIN'))).toBeNull();
  });
});

describe('waste and expiry in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  it.each(SHOP_LOCALES)(
    '%s: the leftovers, expiring and report tabs have no English left',
    async (locale) => {
      workspace.role = 'SALES';
      await expectTranslated(
        locale,
        <LeftoversTab today="2026-12-25" />,
        (node) => render(node, (c) => c.setQueryData([WASTE, 'leftovers', '2026-12-25'], leftovers)),
        leftovers,
      );
      await expectTranslated(
        locale,
        <ExpiringTab />,
        (node) => render(node, (c) => c.setQueryData([WASTE, 'expiry'], expiry)),
        expiry,
      );
      await expectTranslated(
        locale,
        <ReportTab />,
        (node) => render(node, (c) => c.setQueryData([WASTE, 'report', '', '', 'day'], report)),
        report,
      );
    },
  );

  const rules = {
    items: [
      {
        id: 'm1',
        name: 'Evening buns',
        kind: 'EVENING' as const,
        item_id: 'bun',
        sku: 'PS-BUN',
        item_name: 'Tea bun',
        category_id: null,
        category_name: null,
        percent: '30',
        starts_at: '18:00',
        ends_at: null,
        extra_days: null,
        active: true,
        version: 1,
        updated_at: '2026-12-24T10:00:00Z',
        updated_by_name: 'Owner',
      },
      {
        id: 'm2',
        name: 'Day-old cakes',
        kind: 'DAY_OLD' as const,
        item_id: null,
        sku: null,
        item_name: null,
        category_id: 'c',
        category_name: 'Cakes',
        percent: '50',
        starts_at: null,
        ends_at: null,
        extra_days: 1,
        active: false,
        version: 1,
        updated_at: '2026-12-24T10:00:00Z',
        updated_by_name: null,
      },
    ],
    given: { lines: 12, amount: '1840', units: 40 },
  };
  const hints = {
    from: '17:00',
    active: true,
    items: [
      {
        item_id: 'bun',
        sku: 'PS-BUN',
        name: 'Tea bun',
        uom: 'pcs',
        stock: '30',
        expected: '12',
        surplus: '18',
        rule: 'Evening buns',
        rule_active: true,
      },
    ],
  };
  const settings = {
    warehouse_id: null,
    expiry_days: 3,
    heavy_waste_pct: '20',
    suggest_at: '17:00',
    suggest_margin_pct: '10',
    updated_at: '2026-12-20T10:00:00Z',
    shop_warehouse_id: null,
    categories: [{ category_id: 'c', name: 'Cakes', days: 2 }],
  };

  it.each(SHOP_LOCALES)('%s: the markdowns and the settings have no English left', async (locale) => {
    workspace.role = 'ADMIN';
    const markdowns = await expectTranslated(
      locale,
      <MarkdownsTab />,
      (node) =>
        render(node, (c) => {
          c.setQueryData([WASTE, 'markdowns'], rules);
          c.setQueryData([WASTE, 'hints'], hints);
        }),
      [rules, hints],
    );
    expect(markdowns).toContain('Evening buns');
    expect(markdowns).toContain('Day-old cakes');
    await expectTranslated(
      locale,
      <SettingsTab />,
      (node) =>
        render(node, (c) => {
          c.setQueryData([WASTE, 'settings'], settings);
          c.setQueryData(['item-categories'], { items: [{ id: 'c', name: 'Cakes' }] });
        }),
      settings,
    );
    workspace.role = 'SALES';
  });
});
