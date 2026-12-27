import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToStaticMarkup } from 'react-dom/server';
import { MemoryRouter } from 'react-router-dom';
import { beforeAll, describe, expect, it } from 'vitest';
import { WorkspaceProvider } from '../../app/workspace';
import type { Workspace } from '../../app/workspace';
import { MotionProvider } from '../../motion/motion';
import { SHOP_LOCALES, expectTranslated, loadShopLanguages } from '../i18n/shopTesting';
import { POS } from './api';
import { PosHistory, PosReceipts, PosReports } from './PosHistory';
import { PosPickupMonitor } from './PosPickupMonitor';
import { CashMovement, MyShift, ParkedSales } from './TillActions';
import { emptyCart } from './cart';
import type { Till } from './api';

const sales = [
  {
    id: 's1',
    number: 'FC-000042',
    business_date: '2026-12-26',
    register_code: 'FRONT',
    customer_name: 'Ruwan',
    status: 'COMPLETED',
    total_amount: 1080,
  },
  {
    id: 's2',
    number: 'FC-000043',
    business_date: '2026-12-26',
    register_code: 'FRONT',
    customer_name: null,
    status: 'VOIDED',
    total_amount: 450,
  },
];
const returns = [
  {
    id: 'r1',
    number: 'FC-R000003',
    business_date: '2026-12-26',
    register_code: 'FRONT',
    reason: 'Damaged box',
    total_amount: 118,
  },
];
const report = {
  from: '2026-12-20',
  to: '2026-12-26',
  days: [
    {
      business_date: '2026-12-26',
      register_code: 'FRONT',
      receipts: 42,
      sales_amount: 52800,
      discount_total: 800,
      tax_amount: 0,
      returns_amount: 118,
      net_sales: 51882,
    },
  ],
  methods: [{ name: 'Cash', taken: 40000, refunded: 118, net: 39882 }],
  cashiers: [{ cashier: 'Nadeesha', receipts: 42, voided: 1, total_amount: 52000 }],
  sessions: [
    {
      number: 'FC-S0007',
      business_date: '2026-12-26',
      register_code: 'FRONT',
      cashier: 'Nadeesha',
      status: 'CLOSED',
      expected_cash: 25000,
      counted_cash: 24900,
      variance: -100,
    },
  ],
  overrides: [{ action: 'NO_SALE', used: 1, amount: 0 }],
  voids: { events: 2, amount: 300 },
};
const pickups = [
  {
    id: 'p1',
    number: 'PU-000001',
    kind: 'CAKE',
    status: 'OPEN',
    overdue: true,
    customer: 'Nadeesha Silva',
    register_name: 'Front till',
    pickup_at: '2026-12-26T16:00',
    quoted_total: 5000,
    advance_amount: 1500,
    instructions: 'Write Happy 5th',
  },
  {
    id: 'p2',
    number: 'PU-000002',
    kind: 'RESERVATION',
    status: 'CANCELLED',
    overdue: false,
    customer: 'Ruwan',
    register_name: 'Front till',
    pickup_at: '2026-12-27T10:00',
    quoted_total: 2100,
    advance_amount: 0,
    cancellation_reason: 'Cancelled by the customer',
    instructions: null,
  },
];

function render(node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  client.setQueryData([POS, 'sales', '', '', undefined, undefined], { items: sales, next: 'x' });
  client.setQueryData([POS, 'returns', '', '', undefined, undefined], { items: returns, next: '' });
  client.setQueryData([POS, 'reports', { from: '', to: '' }], report);
  client.setQueryData([POS, 'registers'], { items: [{ id: 'r1', name: 'Front till' }], users: [] });
  client.setQueryData([POS, 'pickup-monitor', 'OPEN', '', '', '', ''], {
    items: pickups,
    next: '',
    counts: { open: 2, today: 1, overdue: 1 },
  });
  const workspace = {
    can: () => true,
    user: { role: 'SALES', id: 'u1', name: 'Test' },
    notify: () => undefined,
  } as unknown as Workspace;
  return renderToStaticMarkup(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <MotionProvider>
          <WorkspaceProvider value={workspace}>{node}</WorkspaceProvider>
        </MotionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe('receipts, sales reports and the pickup monitor in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  it.each(SHOP_LOCALES)('%s: the lists and the report have no English left', async (locale) => {
    const data = [sales, returns, report, pickups, 'Front till'];
    expect(await expectTranslated(locale, <PosReceipts />, render, data)).toContain('FC-000042');
    expect(await expectTranslated(locale, <PosHistory kind="returns" />, render, data)).toContain(
      'FC-R000003',
    );
    expect(await expectTranslated(locale, <PosReports />, render, data)).toContain('FC-S0007');
    expect(await expectTranslated(locale, <PosPickupMonitor />, render, data)).toContain('PU-000001');
  });
});

describe('my shift, holds and cash movements in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  const till = {
    registers: [{ id: 'r1', name: 'Front till', code: 'FRONT' }],
    denominations: [5000, 1000, 500, 100, 50, 20, 10],
    pin_set: true,
    register: { id: 'r1', name: 'Front till', code: 'FRONT' },
    session: {
      id: 's1',
      number: 'FC-S0007',
      business_date: '2026-12-26',
      cashier: 'Nadeesha',
      opened_at: '2026-12-26T02:30:00Z',
      opening_float: 5000,
    },
    session_is_mine: true,
    session_stale: false,
    register_recovery_pending: false,
    methods: [{ id: 'cash', type: 'CASH', name: 'Cash' }],
    quick_keys: [],
    parked: [
      {
        id: 'k1',
        line_count: 3,
        note: 'Blue shirt',
        parked_at: '2026-12-26T05:00:00Z',
        parked_by_name: 'Nadeesha',
        total_amount: 1200,
      },
    ],
  } as unknown as Till;
  const data = [till, 'Front till'];

  it.each(SHOP_LOCALES)(
    '%s: the shift, parked bills and a cash movement have no English left',
    async (locale) => {
      expect(
        await expectTranslated(
          locale,
          <MyShift
            till={till}
            online={false}
            canClose
            onCashMovement={() => undefined}
            onXReport={() => undefined}
            onCloseSession={() => undefined}
            onOpenSession={() => undefined}
          />,
          render,
          data,
        ),
      ).toContain('FC-S0007');
      expect(
        await expectTranslated(
          locale,
          <ParkedSales
            embedded
            till={till}
            sessionId="s1"
            registerId="r1"
            cart={emptyCart()}
            onChange={() => undefined}
            onClose={() => undefined}
            onResume={() => undefined}
          />,
          render,
          data,
        ),
      ).toContain('Blue shirt');
      await expectTranslated(
        locale,
        <CashMovement
          sessionId="s1"
          registerId="r1"
          registerName="Front till"
          receiptWidth="80"
          receiptLanguage="SI"
          limit="5000"
          noSaleApproval
          onClose={() => undefined}
          onDone={() => undefined}
        />,
        render,
        data,
      );
    },
  );
});
