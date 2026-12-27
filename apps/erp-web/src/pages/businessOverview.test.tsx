import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { beforeAll, describe, expect, it, vi } from 'vitest';
import type { User } from '../lib/api';
import { today } from '../lib/format';
import { MotionProvider } from '../motion/motion';
import { POS } from '../features/pos/api';
import { addDays } from '../features/pos/cakeOrders';
import { SHOP_LOCALES, expectTranslated, loadShopLanguages } from '../features/i18n/shopTesting';
import { BusinessOverview } from './BusinessOverview';

const owner: User = {
  id: 'owner',
  name: 'Shop Owner',
  email: 'owner@choiceofcollection.demo',
  role: 'ADMIN',
  tenant: { id: 'cakerbakers' },
  entitlements: {
    plan: { code: 'CUSTOM', name: 'Custom' },
    modules: ['CORE', 'INVENTORY', 'FINANCE', 'POS', 'BAKERY'],
    seatLimit: 5,
    seatsUsed: 1,
    trialEndsOn: null,
    trialDaysLeft: null,
    readOnly: false,
    status: 'ACTIVE',
  },
};

const state = {
  items: [
    {
      id: 'i1',
      name: 'Tea bun',
      sku: 'PS-BUN',
      type: 'FINISHED_GOOD',
      uom: 'pcs',
      available: 4,
      reorder_level: 20,
    },
  ],
  financial: { revenue: 2450000 },
  branches: {
    simple: false,
    list: [
      {
        id: 'b1',
        code: 'NUG',
        name: 'Nugegoda',
        kind: 'CENTRAL',
        active: true,
        is_default: true,
        stock_warehouse_id: null,
      },
      {
        id: 'b2',
        code: 'MAH',
        name: 'Maharagama',
        kind: 'SHOP',
        active: true,
        is_default: false,
        stock_warehouse_id: null,
      },
    ],
    tomorrow: '2026-12-28',
    orders_tomorrow: [
      { status: 'DRAFT', n: 1 },
      { status: 'SUBMITTED', n: 2 },
    ],
    in_transit: 1,
  },
  bakery: {
    tomorrow: {
      date: '2026-12-28',
      calendar: null,
      status: 'SUGGESTED',
      products: 12,
      units: 340,
      ingredients_short: 2,
    },
    below_margin: 3,
    alerts: [],
  },
  waste: {
    shop_warehouse_id: null,
    leftovers: { date: '2026-12-27', lots: 0, overdue: 0, due: false, units: 0, value: 0, recorded: true },
    expiring: {
      lots: 3,
      value: 4200,
      week_lots: 3,
      week_value: 4200,
      expired_lots: 1,
      expired_value: 300,
      top: [],
    },
    waste_week: { quantity: 0, value: 0 },
    markdown_hints: 0,
    alerts_open: 0,
  },
  shop_servers: [
    {
      id: 's',
      name: 'Back office PC',
      site_id: 'site',
      site_name: 'Nugegoda',
      status: 'PAIRED',
      connectivity: 'OFFLINE',
      offline_since: '2026-12-27T03:00:00Z',
      last_heartbeat_at: '2026-12-27T03:00:00Z',
      version: '1.4.0',
      queue_length: 3,
      silent: false,
      update_required: false,
      min_version: '1.4.0',
    },
  ],
};

vi.mock('../app/workspace', () => ({
  useWorkspace: () => ({
    user: owner,
    data: state,
    can: () => true,
    allowed: () => true,
    notify: () => undefined,
  }),
  useOptionalWorkspace: () => undefined,
  useStateData: () => state,
}));
// The attention groups stay English until B6b; the overview's own cards are checked here.
vi.mock('../features/attention/useAttention', () => ({
  useAttention: () => ({ groups: [], total: 0, caughtUp: true }),
}));

function render(node: ReactNode) {
  const day = today();
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  client.setQueryData([POS, 'overview', 'report', day, ''], { days: [{ net_sales: 52000, receipts: 42 }] });
  client.setQueryData(['branches', 'performance', day, day, ''], {
    from: day,
    to: day,
    totals: {},
    branches: [
      {
        branch_id: 'b1',
        code: 'NUG',
        name: 'Nugegoda',
        kind: 'CENTRAL',
        receipts: 30,
        till_sales: 40000,
        wholesale_sales: 0,
        net_sales: 40000,
        waste_value: 300,
        loss_value: 0,
      },
    ],
  });
  client.setQueryData([POS, 'overview', 'shifts'], {
    items: [{ register_name: 'Front till', cashier: 'Nadeesha' }],
    counts: { open: 1 },
  });
  client.setQueryData([POS, 'overview', 'cakes', day], {
    days: [
      { date: day, cakes: 2, ready: 1 },
      { date: addDays(day, 1), cakes: 3, ready: 0 },
    ],
  });
  client.setQueryData([POS, 'overview', 'transfers'], { items: [{ id: 't' }], next: null });
  return renderToStaticMarkup(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <MotionProvider>{node}</MotionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('the business overview in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  it.each(SHOP_LOCALES)(
    '%s: every card, the bakery, branch and expiry lines have no English left',
    async (locale) => {
      const html = await expectTranslated(locale, <BusinessOverview />, render, [
        state,
        'Front till',
        'Nadeesha',
      ]);
      expect(html).toContain('Rs. 52,000');
      expect(html).toContain('Back office PC');
      expect(html).toContain('Rs. 4,200');
    },
  );
});
