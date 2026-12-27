import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeAll, describe, expect, it, vi } from 'vitest';
import { MotionProvider } from '../../motion/motion';
import type { BranchesSummary } from '../../lib/api';
import { branchChoices, branchLine } from '../overview/business';
import { breakPrice, creditText, weekdaysText } from '../wholesale/api';
import type { Overview } from '../wholesale/api';
import { OrdersTab as WholesaleOrders } from '../wholesale/OrdersTab';
import { priceLines } from '../wholesale/SetupTabs';
import { BRANCHES, commandLines, fullReceipt, receiptLines } from './api';
import type { Branches, TransferDetail, TransferLine } from './api';
import { BranchesTab, everyDay, hoursText } from './BranchesTab';
import { noteHtml } from './notes';
import { TransfersTab, dispatchNote } from './TransfersTab';
import { OrdersTab } from './OrdersTab';
import { StockTab } from './StockTab';
import { deliveryNote } from '../wholesale/OrdersTab';
import type { OrderDetail } from '../wholesale/api';
import { translate } from '../i18n/catalog';
import { SHOP_LOCALES, englishLeft, expectTranslated, loadShopLanguages } from '../i18n/shopTesting';
import { today } from '../../lib/format';

const workspace = vi.hoisted(() => ({ role: 'ADMIN' }));
vi.mock('../../app/workspace', () => ({
  useWorkspace: () => ({
    user: { id: 'u', role: workspace.role },
    can: (...roles: string[]) => workspace.role === 'ADMIN' || roles.includes(workspace.role),
    notify: () => undefined,
    refresh: async () => undefined,
  }),
  useStateData: () => ({ warehouses: [] }),
}));

function render(node: ReactNode, seed: (client: QueryClient) => void = () => undefined) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  seed(client);
  return renderToStaticMarkup(
    <QueryClientProvider client={client}>
      <MotionProvider>{node}</MotionProvider>
    </QueryClientProvider>,
  );
}

const line = (patch: Partial<TransferLine> = {}): TransferLine => ({
  id: 'l1',
  line_no: 1,
  item_id: 'bun',
  sku: 'PS-FISHBUN',
  name: 'Fish bun',
  uom: 'pcs',
  quantity: '40',
  dispatched_quantity: '40',
  received_quantity: '0',
  short_quantity: '0',
  damaged_quantity: '0',
  reason: null,
  ...patch,
});

const wholesaleDay: Overview = {
  date: '2026-12-26',
  price_lists: [],
  standing_orders: [],
  customers: [
    {
      id: 'p',
      name: 'Sunrise Supermarket',
      email: null,
      phone: null,
      payment_days: 30,
      price_list_id: null,
      price_list_name: null,
      branch_id: 'b1',
      branch_name: 'Nugegoda',
      delivery_address: null,
      delivery_notes: null,
      active: true,
      credit: { over_limit: false, on_hold: false, hold_level: null },
    },
  ],
  orders: [
    {
      id: 'o1',
      number: 'SO-1',
      sales_order_id: 's1',
      customer_id: 'p',
      customer_name: 'Sunrise Supermarket',
      branch_id: 'b1',
      branch_name: 'Nugegoda',
      delivery_date: '2026-12-26',
      status: 'HELD',
      total: '1320',
      delivery_note: null,
      delivered_at: null,
      invoice_id: null,
      invoice_number: null,
      override_reason: null,
      override_at: null,
      standing_order_number: null,
    },
    {
      id: 'o2',
      number: 'SO-2',
      sales_order_id: 's2',
      customer_id: 'p',
      customer_name: 'Sunrise Supermarket',
      branch_id: 'b1',
      branch_name: 'Nugegoda',
      delivery_date: '2026-12-26',
      status: 'INVOICED',
      total: '940',
      delivery_note: 'DN-000001',
      delivered_at: '2026-12-26T04:00:00Z',
      invoice_id: 'i',
      invoice_number: 'INV-1',
      override_reason: null,
      override_at: null,
      standing_order_number: null,
    },
  ],
  can: {
    price_lists: true,
    customers: true,
    orders: true,
    override: false,
    deliver: false,
    invoice: false,
  },
};

const transfer: TransferDetail = {
  id: 't',
  number: 'BT-000001',
  status: 'RECEIVED',
  from_branch_id: 'b1',
  from_branch_name: 'Nugegoda',
  to_branch_id: 'b2',
  to_branch_name: 'Maharagama <shop>',
  branch_order_id: 'o',
  branch_order_number: 'BO-000001',
  delivery_date: '2026-12-26',
  created_at: '2026-12-26T01:00:00Z',
  dispatched_at: '2026-12-26T01:30:00Z',
  received_at: '2026-12-26T03:00:00Z',
  notes: null,
  receive_notes: null,
  company_name: 'Choice Of Collection',
  from_address: '128 High Level Road',
  from_phone: null,
  to_address: '52 High Level Road',
  to_phone: null,
  created_by_name: 'Owner',
  dispatched_by_name: 'Owner',
  received_by_name: 'Owner',
  lines: [line({ received_quantity: '38', short_quantity: '2', reason: 'Two missing' })],
  lots: [
    {
      line_id: 'l1',
      source_lot: 'BAKE-7',
      transit_lot: 'BAKE-7-T',
      received_lot: 'BAKE-7-R',
      quantity: '40',
      received_quantity: '38',
      expiry_date: '2026-12-27',
    },
  ],
  can: { dispatch: false, receive: false, cancel: false },
};

describe('receiving a transfer', () => {
  it('lists only the lines that did not arrive in full, with their reason', () => {
    const bun = line();
    const roll = line({ id: 'l2', name: 'Chicken roll', dispatched_quantity: '24' });
    expect(fullReceipt(bun)).toEqual({ received: '40', short: '0', damaged: '0', reason: '' });
    expect(
      receiptLines([bun, roll], {
        l1: { received: '37', short: '2', damaged: '1', reason: ' Two missing, one crushed ' },
        l2: fullReceipt(roll),
      }),
    ).toEqual([
      { lineId: 'l1', received: '37', shortQuantity: '2', damaged: '1', reason: 'Two missing, one crushed' },
    ]);
  });

  it('refuses quantities that do not add up to what was sent, and a loss without a reason', () => {
    expect(() =>
      receiptLines([line()], { l1: { received: '37', short: '2', damaged: '0', reason: 'Van' } }),
    ).toThrow('Fish bun: received, short and damaged must add up to the 40 sent.');
    expect(() =>
      receiptLines([line()], { l1: { received: '38', short: '2', damaged: '0', reason: ' ' } }),
    ).toThrow('say why');
    expect(() =>
      receiptLines([line()], { l1: { received: 'x', short: '0', damaged: '0', reason: '' } }),
    ).toThrow('numbers of zero or more');
  });

  it('turns the line editor into command lines and names a bad quantity', () => {
    expect(
      commandLines([
        { item_id: 'bun', name: 'Fish bun', quantity: '40' },
        { item_id: '', name: '', quantity: '' },
      ]),
    ).toEqual([{ itemId: 'bun', quantity: '40' }]);
    expect(() => commandLines([{ item_id: 'bun', name: 'Fish bun', quantity: '0' }])).toThrow('Fish bun');
    expect(() => commandLines([])).toThrow('Add at least one product.');
  });
});

describe('branches', () => {
  it('writes opening hours in one line', () => {
    expect(hoursText(everyDay('07:00', '20:00'))).toBe('Daily 07:00–20:00');
    expect(
      hoursText({ mon: { open: '08:00', close: '17:00' }, sat: { open: '08:00', close: '13:00' } }),
    ).toBe('Mon 08:00–17:00, Sat 08:00–13:00');
    expect(hoursText(null)).toBe('Opening hours not set');
    expect(everyDay('07:00', '')).toBeNull();
  });

  it('shows each branch with its tills and lets an administrator open one', () => {
    workspace.role = 'ADMIN';
    const data: Branches = {
      simple: false,
      kinds: ['SHOP', 'CENTRAL', 'SITE'],
      departments: [],
      cost_centres: [],
      branches: [
        {
          id: 'b1',
          code: 'NUGEGODA',
          name: 'Nugegoda',
          kind: 'CENTRAL',
          site_id: 'f1',
          company_id: 'c',
          address: '128 High Level Road',
          phone: null,
          opening_hours: everyDay('06:30', '21:00'),
          receipt_prefix: null,
          stock_warehouse_id: 'w1',
          stock_warehouse_name: 'Counter',
          supplied_by: null,
          is_default: true,
          active: true,
          registers: [{ id: 'r1', code: 'FRONT', name: 'Front', receipt_prefix: 'FC', active: true }],
        },
        {
          id: 'b2',
          code: 'MAHARAGAMA',
          name: 'Maharagama',
          kind: 'SHOP',
          site_id: 'f2',
          company_id: 'c',
          address: null,
          phone: null,
          opening_hours: null,
          receipt_prefix: 'MH',
          stock_warehouse_id: 'w2',
          supplied_by: 'b1',
          supplied_by_name: 'Nugegoda',
          is_default: false,
          active: true,
          registers: [],
        },
      ],
    };
    const html = render(<BranchesTab />, (c) => c.setQueryData([BRANCHES, 'list'], data));
    expect(html).toContain('Open a branch');
    expect(html).toContain('central bakery');
    expect(html).toContain('Daily 06:30–21:00');
    expect(html).toContain('FRONT (FC)');
    expect(html).toContain('Supplied by');
    workspace.role = 'WAREHOUSE';
    expect(render(<BranchesTab />, (c) => c.setQueryData([BRANCHES, 'list'], data))).not.toContain(
      'Open a branch',
    );
  });

  it('filters the overview by branch only with two or more', () => {
    const state: BranchesSummary = {
      simple: false,
      list: [
        {
          id: 'b1',
          code: 'MAIN',
          name: 'Nugegoda',
          kind: 'CENTRAL',
          active: true,
          is_default: true,
          stock_warehouse_id: 'w1',
        },
        {
          id: 'b2',
          code: 'B02',
          name: 'Old store',
          kind: 'SITE',
          active: false,
          is_default: false,
          stock_warehouse_id: null,
        },
      ],
      tomorrow: '2026-12-27',
      orders_tomorrow: [
        { status: 'DRAFT', n: 1 },
        { status: 'SUBMITTED', n: 2 },
      ],
      in_transit: 1,
    };
    expect(branchChoices(state).map((b) => b.id)).toEqual(['b1']);
    expect(branchChoices({ ...state, simple: true })).toEqual([]);
    expect(branchLine(state)).toEqual({
      title: 'Branches',
      body: '2 branch orders for tomorrow · 1 still in draft · 1 transfer in transit',
      tone: 'amber',
    });
    expect(branchLine({ ...state, orders_tomorrow: [], in_transit: 0 })).toBeNull();
  });
});

describe('dispatch and delivery notes', () => {
  it('prints one line per product on 80 mm and a table on A4, escaped, with both signatures', () => {
    const roll = dispatchNote(transfer, '80');
    expect(roll).toContain('size:80mm auto');
    expect(roll).toContain('Dispatch note BT-000001');
    expect(roll).toContain('Maharagama &lt;shop&gt;');
    expect(roll).toContain('BAKE-7 ×40');
    expect(roll).toContain('short 2, damaged 0: Two missing');
    expect(roll).not.toContain('<table>');
    const a4 = dispatchNote(transfer, 'A4');
    expect(a4).toContain('size:A4');
    expect(a4).toContain('<table>');
    expect(a4).toContain('Received by');
    expect(noteHtml({ ...dispatchNoteInput(), lines: [] }, 'A4')).toContain('Delivered by');
  });
});

const dispatchNoteInput = () => ({
  title: 'Delivery note',
  number: 'DN-1',
  company: 'Choice Of Collection',
  from: { name: 'Nugegoda' },
  to: { name: 'Sunrise Supermarket' },
  day: '2026-12-26',
  lines: [],
  signatures: ['Delivered by', 'Received by'],
});

describe('wholesale', () => {
  const list = {
    lines: [
      { id: '1', item_id: 'bun', sku: 'B', name: 'Tea bun', uom: 'pcs', min_quantity: '1', unit_price: '85' },
      {
        id: '2',
        item_id: 'bun',
        sku: 'B',
        name: 'Tea bun',
        uom: 'pcs',
        min_quantity: '50',
        unit_price: '80',
      },
      {
        id: '3',
        item_id: 'bun',
        sku: 'B',
        name: 'Tea bun',
        uom: 'pcs',
        min_quantity: '100',
        unit_price: '75',
      },
    ],
  };

  it('prices a quantity at the highest break at or under it', () => {
    expect(breakPrice(list, 'bun', 10)).toBe(85);
    expect(breakPrice(list, 'bun', 50)).toBe(80);
    expect(breakPrice(list, 'bun', 240)).toBe(75);
    expect(breakPrice(list, 'cake', 5)).toBeNull();
  });

  it('describes delivery days and the credit position', () => {
    expect(weekdaysText([1, 2, 3, 4, 5, 6, 7])).toBe('Every day');
    expect(weekdaysText([5, 1, 2, 3, 4])).toBe('Weekdays');
    expect(weekdaysText([1, 3, 5])).toBe('Mon, Wed, Fri');
    expect(
      creditText({ limit: 150000, exposure: 162000, over_limit: true, on_hold: false, hold_level: null }),
    ).toEqual({
      text: 'Rs. 162,000 of Rs. 150,000',
      over: true,
    });
    expect(
      creditText({ limit: 0, exposure: 10, over_limit: false, on_hold: false, hold_level: null }).text,
    ).toBe('No credit limit');
    // Without the sales-price fields (a warehouse user) only the flag shows.
    expect(creditText({ over_limit: true, on_hold: false, hold_level: null }).text).toBe(
      'Over the credit limit',
    );
  });

  it('refuses a price list with two prices from the same quantity', () => {
    const row = (min: string, price: string) => ({
      key: min + price,
      item_id: 'bun',
      name: 'Tea bun',
      min,
      price,
    });
    expect(priceLines([row('1', '85'), row('50', '80')])).toEqual([
      { itemId: 'bun', minQuantity: '1', unitPrice: '85' },
      { itemId: 'bun', minQuantity: '50', unitPrice: '80' },
    ]);
    expect(() => priceLines([row('50', '85'), row('50', '80')])).toThrow('Tea bun has two prices from 50.');
    expect(() => priceLines([row('0', '85')])).toThrow('minimum quantity');
  });

  it("lists the day's orders with the held one and its delivery note", () => {
    workspace.role = 'SALES';
    const html = render(<WholesaleOrders data={wholesaleDay} day="2026-12-26" onDay={() => undefined} />);
    expect(html).toContain('New wholesale order');
    expect(html).toContain('on hold');
    expect(html).toContain('DN-000001');
    expect(html).toContain('INV-1');
  });
});

describe('branches and wholesale in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  const shop = (id: string, name: string, kind: 'SHOP' | 'CENTRAL', supplied: string | null) => ({
    id,
    code: id.toUpperCase(),
    name,
    kind,
    site_id: 's',
    company_id: 'c',
    address: null,
    phone: null,
    opening_hours: null,
    receipt_prefix: null,
    stock_warehouse_id: null,
    supplied_by: supplied,
    supplied_by_name: supplied ? 'Nugegoda' : null,
    is_default: kind === 'CENTRAL',
    active: true,
    registers: [],
  });
  const branches = {
    branches: [shop('b1', 'Nugegoda', 'CENTRAL', null), shop('b2', 'Maharagama', 'SHOP', 'b1')],
    simple: false,
    kinds: ['SHOP', 'CENTRAL'],
    departments: [],
    cost_centres: [],
  };
  const day = new Date(`${today()}T12:00:00Z`);
  day.setUTCDate(day.getUTCDate() + 1);
  const tomorrow = day.toISOString().substring(0, 10);
  const orders = [
    {
      id: 'o',
      number: 'BO-000001',
      branch_id: 'b2',
      branch_name: 'Maharagama',
      supplier_branch_id: 'b1',
      supplier_name: 'Nugegoda',
      delivery_date: tomorrow,
      status: 'SUBMITTED',
      notes: null,
      lines: 2,
      transfer_id: null,
    },
  ];
  const demand = {
    date: tomorrow,
    centrals: [
      {
        branch_id: 'b1',
        branch_name: 'Nugegoda',
        stock_warehouse_id: null,
        orders: [],
        lines: [
          {
            item_id: 'bun',
            sku: 'PS-BUN',
            name: 'Tea bun',
            uom: 'pcs',
            branch_name: 'Maharagama',
            quantity: '40',
          },
        ],
      },
    ],
  };
  const stock = [
    {
      branch_id: 'b2',
      branch_name: 'Maharagama',
      item_id: 'bun',
      sku: 'PS-BUN',
      name: 'Tea bun',
      uom: 'pcs',
      on_hand: '12',
      in_transit: '40',
      stock_value: '480',
      next_expiry: '2026-12-27',
    },
  ];
  const receiving = {
    ...transfer,
    status: 'DISPATCHED' as const,
    can: { dispatch: false, receive: true, cancel: false },
  };
  const wholesaleOrder = {
    ...wholesaleDay.orders[1],
    customer_reference: 'PO-77',
    phone: null,
    delivery_address: '12 Station Road',
    delivery_notes: null,
    payment_days: 30,
    branch_address: null,
    branch_phone: null,
    company_name: 'Choice Of Collection',
    delivered_by: 'Owner',
    override_by: null,
    lines: [],
    deliveries: [
      {
        id: 'd',
        reference: 'DN-000001',
        sku: 'PS-BUN',
        name: 'Tea bun',
        uom: 'pcs',
        lot_number: 'BAKE-7',
        expiry_date: '2026-12-27',
        quantity: '40',
      },
    ],
  } as unknown as OrderDetail;

  it.each(SHOP_LOCALES)(
    '%s: branch orders, transfers, stock and wholesale orders have no English left',
    async (locale) => {
      workspace.role = 'ADMIN';
      const data = [branches, orders, demand, stock, transfer, wholesaleDay];
      await expectTranslated(
        locale,
        <OrdersTab onTransfer={() => undefined} />,
        (node) =>
          render(node, (c) => {
            c.setQueryData([BRANCHES, 'list'], branches);
            c.setQueryData([BRANCHES, 'orders', 'open', ''], { orders });
            c.setQueryData([BRANCHES, 'demand', tomorrow], demand);
          }),
        data,
      );
      await expectTranslated(
        locale,
        <TransfersTab focus="t" onFocus={() => undefined} />,
        (node) =>
          render(node, (c) => {
            c.setQueryData([BRANCHES, 'list'], branches);
            c.setQueryData([BRANCHES, 'transfers', 'open', ''], { transfers: [receiving] });
            c.setQueryData([BRANCHES, 'transfer', 't'], receiving);
          }),
        data,
      );
      await expectTranslated(
        locale,
        <StockTab />,
        (node) =>
          render(node, (c) => {
            c.setQueryData([BRANCHES, 'list'], branches);
            c.setQueryData([BRANCHES, 'stock', ''], { rows: stock });
          }),
        data,
      );
      workspace.role = 'SALES';
      await expectTranslated(
        locale,
        <WholesaleOrders data={wholesaleDay} day="2026-12-26" onDay={() => undefined} />,
        (node) => render(node),
        data,
      );
    },
  );

  it.each(SHOP_LOCALES)('%s: the dispatch and delivery notes print in the language', (locale) => {
    const t = (key: Parameters<typeof translate>[1], values?: Record<string, string | number>) =>
      translate(locale, key, values);
    for (const paper of ['80', 'A4'] as const) {
      const dispatch = dispatchNote(transfer, paper, t, locale);
      expect(englishLeft(dispatch, transfer)).toEqual([]);
      expect(dispatch).toContain(`lang="${locale.slice(0, 2)}"`);
      expect(englishLeft(deliveryNote(wholesaleOrder, paper, t, locale), wholesaleOrder)).toEqual([]);
    }
    expect(englishLeft(dispatchNote(transfer, 'A4'), transfer)).not.toEqual([]);
  });
});
