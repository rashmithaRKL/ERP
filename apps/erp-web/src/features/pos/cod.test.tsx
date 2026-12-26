import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { WorkspaceProvider } from '../../app/workspace';
import type { Workspace } from '../../app/workspace';
import { request } from '../../lib/api';
import { MotionProvider } from '../../motion/motion';
import { POS, posViews } from './api';
import {
  ageLabel,
  ageRange,
  handoverSummary,
  colomboInput,
  colomboToday,
  collectionProblem,
  collectionRemitted,
  damagedProblem,
  defaultPromise,
  deliveryActions,
  outcomeBody,
  outstandingPath,
  planBody,
  planProblem,
  remittanceBody,
  remittanceProblem,
  remittanceRequirement,
  remittanceTotals,
  remainingTotal,
  returnMessage,
  returnBody,
  timeline,
} from './cod';
import type { DeliveryDetail, Outstanding } from './cod';
import { CodPlanDialog } from './CodPlanDialog';
import { withApproval } from './controls';
import { CourierRemittance } from './CourierRemittance';
import { PosCodOutstanding } from './PosCodOutstanding';
import { CodSwitchedOff, DeliveryPanel, PosDeliveries } from './PosDeliveries';
import { posNavItems } from './shellNav';

const as =
  (role: string) =>
  (...roles: string[]) =>
    role === 'ADMIN' || roles.includes(role);

// 2026-12-23 10:00 in Colombo (04:30 UTC).
const NOW = Date.parse('2026-12-23T04:30:00Z');

afterEach(() => vi.unstubAllGlobals());

describe('COD views per role (V116)', () => {
  it('adds the Deliveries board for SALES and ADMIN and the report for SALES, FINANCE and ADMIN', () => {
    expect(posViews(as('SALES'), true)).toEqual([
      'till',
      'sessions',
      'pickup-monitor',
      'cake-calendar',
      'online-cakes',
      'deliveries',
      'cod-outstanding',
      'bank-transfers',
      'online-payments',
      'card-settlements',
      'receipts',
      'prices',
      'setup',
      'reports',
    ]);
    expect(posViews(as('ADMIN'), true)).toContain('deliveries');
    expect(posViews(as('FINANCE'), true)).toEqual([
      'sessions',
      'online-cakes',
      'cod-outstanding',
      'bank-transfers',
      'online-payments',
      'card-settlements',
      'receipts',
      'prices',
      'setup',
      'reports',
    ]);
  });

  it('keeps cashiers on the till and adds Courier cash-in to their sections', () => {
    expect(posViews(as('CASHIER'), true)).toEqual(['till', 'bank-transfers', 'receipts']);
    const keys = posNavItems(posViews(as('CASHIER'), true), true).map((item) => item.key);
    expect(keys).toContain('courier');
    expect(posNavItems(posViews(as('FINANCE'), true), true).map((item) => item.key)).not.toContain('courier');
  });

  it('shows nothing COD while the server does not record it', () => {
    expect(posViews(as('SALES'))).not.toContain('deliveries');
    expect(posViews(as('SALES'))).not.toContain('cod-outstanding');
    expect(posNavItems(posViews(as('CASHIER'))).map((item) => item.key)).not.toContain('courier');
  });

  it('explains a switched-off COD in user terms, without version numbers', () => {
    const html = renderToStaticMarkup(<CodSwitchedOff />);
    expect(html).toContain('Cash on delivery is not available');
    expect(html).toContain('Ask your system administrator');
    expect(html).not.toMatch(/V1\d\d|\bAPI\b/);
  });
});

describe('delivery transitions', () => {
  it('follows the server transition table', () => {
    expect(deliveryActions('PLANNED')).toEqual(['dispatch', 'cancel']);
    expect(deliveryActions('DISPATCHED')).toEqual(['deliver', 'fail', 'refuse']);
    expect(deliveryActions('FAILED')).toEqual(['retry', 'return']);
    expect(deliveryActions('REFUSED')).toEqual(['retry', 'return']);
    expect(deliveryActions('RETURNED')).toEqual([]);
    expect(deliveryActions('CANCELLED')).toEqual([]);
  });

  it('offers a collection only while the customer still owes money', () => {
    expect(deliveryActions('DELIVERED', '1250.00')).toEqual(['collect']);
    expect(deliveryActions('DELIVERED', '0.00')).toEqual([]);
    expect(deliveryActions('DELIVERED', '0.004')).toEqual([]);
  });

  it('builds outcome bodies: delivered with optional proof, failures with a reason, a retry without', () => {
    expect(outcomeBody('deliver', '2026-12-23T10:00', 'ignored', ' OTP 4411 ')).toEqual({
      status: 'DELIVERED',
      occurredAt: '2026-12-23T10:00',
      reason: null,
      proof: 'OTP 4411',
    });
    expect(outcomeBody('deliver', 't', '', '')).toMatchObject({ proof: null });
    expect(outcomeBody('fail', 't', ' Nobody home ')).toEqual({
      status: 'FAILED',
      occurredAt: 't',
      reason: 'Nobody home',
    });
    expect(outcomeBody('refuse', 't', 'Wrong cake')).toMatchObject({ status: 'REFUSED' });
    expect(outcomeBody('retry', 't', 'x')).toEqual({ status: 'DISPATCHED', occurredAt: 't', reason: null });
  });

  it('returns goods keeping the pickup open, or releases stock with damaged units to quarantine', () => {
    expect(returnBody(' Back ', false, { L1: '2' })).toEqual({
      reason: 'Back',
      allCustodyConfirmed: true,
      releaseStock: false,
    });
    expect(returnBody('Back', true, { L1: '2', L2: '', L3: '0' })).toEqual({
      reason: 'Back',
      allCustodyConfirmed: true,
      releaseStock: true,
      quarantine: [{ lotId: 'L1', quantity: '2' }],
    });
    const custody = [{ id: 'c', lot_id: 'L1', quantity: '3' }];
    expect(damagedProblem(custody, { L1: '3' })).toBe('');
    expect(damagedProblem(custody, { L1: '4' })).toMatch(/more than the courier carried/);
    expect(damagedProblem(custody, { L1: '-1' })).toMatch(/positive/);
  });

  it('checks a collection against what the customer owes', () => {
    expect(collectionProblem('1000', '1250.00')).toBe('');
    expect(collectionProblem('1250.00', '1250')).toBe('');
    expect(collectionProblem('1250.01', '1250')).toMatch(/more than the customer owes/);
    expect(collectionProblem('0', '1250')).toMatch(/Enter the amount/);
    expect(collectionProblem('abc', '1250')).toMatch(/Enter the amount/);
  });
});

describe('partial collections and returns (V115 with V116)', () => {
  it('plans what remains: the till quote, else the booked total while nothing was collected', () => {
    const order = { id: 'p1', quoted_total: '4500.00', collected_total: '0.00' };
    expect(remainingTotal(order, { total_amount: '3000.00' })).toBe('3000.00');
    expect(remainingTotal(order, null)).toBe('4500.00');
    expect(remainingTotal({ ...order, collected_total: '1500.00' }, undefined)).toBeNull();
    expect(remainingTotal({ ...order, collected_total: '1500.00' }, { total_amount: '3000' })).toBe('3000');
  });

  it('names handed-over lines by the booking’s line numbers', () => {
    expect(
      handoverSummary([
        { id: 'a', pickup_line_id: '2', quantity: '4.000000' },
        { id: 'b', pickup_line_id: '3', quantity: '1' },
      ]),
    ).toBe('line 2 × 4, line 3 × 1');
  });

  it('tells the manager what a handback did with the advance', () => {
    expect(returnMessage('PU-1', {})).toMatch(/open again with its stock held/);
    const released = returnMessage('PU-1', {
      pickupCancelled: true,
      advanceAvailableAsCredit: '500.00',
      quarantineLotIds: ['q1'],
    });
    expect(released).toMatch(/cancelled; its stock is released/);
    expect(released).toMatch(/500\.00 of the advance is available to the customer as store credit/);
    expect(released).toMatch(/1 quarantine lot created/);
    expect(returnMessage('PU-1', { pickupCancelled: true, advanceAvailableAsCredit: '0' })).toMatch(
      /No advance is left/,
    );
  });
});

describe('collections', () => {
  it('derives what was handed in when the detail read omits it', () => {
    expect(collectionRemitted({ id: 'k', amount: '2000', with_courier: '500.00' })).toBe(150000n);
    expect(collectionRemitted({ id: 'k', amount: '2000', with_courier: '0', remitted: '1999.99' })).toBe(
      199999n,
    );
  });
});

describe('Colombo time and promise age', () => {
  it('formats Colombo local times for the commands', () => {
    expect(colomboInput(NOW)).toBe('2026-12-23T10:00');
    expect(colomboToday(Date.parse('2026-12-23T19:00:00Z'))).toBe('2026-12-24');
  });

  it('defaults the delivery slot to the pickup time, or the next whole hour two hours on', () => {
    expect(defaultPromise('2026-12-23T15:00', NOW)).toBe('2026-12-23T15:00');
    expect(defaultPromise('2026-12-23T10:15', NOW)).toBe('2026-12-23T13:00');
    expect(defaultPromise(null, NOW)).toBe('2026-12-23T13:00');
  });

  it('maps age buckets to inclusive promised-date ranges', () => {
    const today = '2026-12-23';
    expect(ageRange('', today)).toEqual({});
    expect(ageRange('UPCOMING', today)).toEqual({ from: '2026-12-24' });
    expect(ageRange('TODAY', today)).toEqual({ from: today, to: today });
    expect(ageRange('LATE_1_2', today)).toEqual({ from: '2026-12-21', to: '2026-12-22' });
    expect(ageRange('LATE_3_7', today)).toEqual({ from: '2026-12-16', to: '2026-12-20' });
    expect(ageRange('LATE_8', today)).toEqual({ to: '2026-12-15' });
    expect(ageRange('LATE_1_2', '2027-01-01')).toEqual({ from: '2026-12-30', to: '2026-12-31' });
  });

  it('labels each delivery’s age, and none for closed ones', () => {
    const today = '2026-12-23';
    expect(ageLabel('2026-12-23T18:00:00', today)).toBe('Due today');
    expect(ageLabel('2026-12-24T09:00:00', today)).toBe('Due in 1 day');
    expect(ageLabel('2026-12-20T09:00:00', today, 'DISPATCHED')).toBe('3 days late');
    expect(ageLabel('2026-12-22T09:00:00', today, 'DELIVERED')).toBe('1 day since promise');
    expect(ageLabel('2026-12-20T09:00:00', today, 'RETURNED')).toBe('—');
  });

  it('builds the outstanding query, omitting the status for all open deliveries', () => {
    expect(outstandingPath({ status: 'OPEN' }, '2026-12-23', '', 30)).toBe(
      '/pos/deliveries/outstanding?limit=30',
    );
    expect(
      outstandingPath({ status: 'DELIVERED', courierId: 'c1', age: 'LATE_3_7' }, '2026-12-23', 'd9', 50),
    ).toBe(
      '/pos/deliveries/outstanding?status=DELIVERED&courierId=c1&from=2026-12-16&to=2026-12-20&after=d9&limit=50',
    );
  });
});

describe('booking a delivery at the till', () => {
  const input = {
    pickupId: 'p1',
    recipient: ' Nadeesha ',
    phone: '077 123 4567',
    address: ' 12 Galle Road, Colombo 03 ',
    instructions: ' ',
    promisedAt: '2026-12-23T15:00',
    expectedTotal: '4500.00',
  };

  it('sends a zero charge and the booked total before advances', () => {
    expect(planBody(input)).toEqual({
      pickupId: 'p1',
      recipient: 'Nadeesha',
      phone: '077 123 4567',
      address: '12 Galle Road, Colombo 03',
      instructions: null,
      promisedAt: '2026-12-23T15:00',
      deliveryCharge: '0.00',
      expectedTotal: '4500.00',
    });
  });

  it('asks for a phone, an address and a future slot', () => {
    expect(planProblem(input, NOW)).toBe('');
    expect(planProblem({ ...input, phone: 'call me' }, NOW)).toMatch(/phone/);
    expect(planProblem({ ...input, address: ' ' }, NOW)).toMatch(/address/);
    expect(planProblem({ ...input, promisedAt: '2026-12-23T09:59' }, NOW)).toMatch(/future/);
  });
});

describe('courier remittance (count against expected, variance, approval)', () => {
  const collections = [
    { id: 'k1', number: 'COL-1', with_courier: '3000.00' },
    { id: 'k2', number: 'COL-2', with_courier: '1500.00' },
  ];
  const allocations = [
    { collectionId: 'k1', amount: '3000' },
    { collectionId: 'k2', amount: '1000.50' },
  ];

  it('computes expected cash, the variance and the amount a manager approves', () => {
    const exact = remittanceTotals(allocations, '', '4000.50');
    expect(exact).toMatchObject({ gross: 400050n, expected: 400050n, variance: 0n, approval: 0n });
    expect(remittanceRequirement('c1', 'SLIP-9', exact, '')).toBeNull();

    const short = remittanceTotals(allocations, '150', '3800');
    expect(short).toMatchObject({ fee: 15000n, expected: 385050n, variance: -5050n, approval: 20050n });
    expect(remittanceRequirement('c1', ' SLIP-9 ', short, 'Rider kept the fuel fee')).toEqual({
      action: 'COD_REMITTANCE',
      subject: 'c1:SLIP-9',
      amount: '200.50',
      reason: 'Rider kept the fuel fee',
    });
    expect(remittanceTotals(allocations, '0', '4100.50').variance).toBe(10000n);
  });

  it('rejects what the server would refuse', () => {
    const base = { courierId: 'c1', reference: 'SLIP-9', fee: '', received: '4000.50' };
    expect(remittanceProblem(collections, allocations, base)).toBe('');
    expect(remittanceProblem(collections, allocations, { ...base, courierId: '' })).toMatch(/courier/);
    expect(remittanceProblem(collections, allocations, { ...base, reference: ' ' })).toMatch(/reference/);
    expect(remittanceProblem(collections, [], base)).toMatch(/at least one/);
    expect(remittanceProblem(collections, [{ collectionId: 'k2', amount: '1600' }], base)).toMatch(
      /COL-2 has only 1500.00/,
    );
    expect(remittanceProblem(collections, allocations, { ...base, fee: '5000' })).toMatch(/fee cannot/);
    expect(remittanceProblem(collections, allocations, { ...base, received: '' })).toMatch(/cash counted/);
  });

  it('sends two-decimal amounts and the approval id', () => {
    expect(remittanceBody('s1', 'c1', ' SLIP-9 ', '', '3800', allocations, 'ov1', ' Rider short ')).toEqual({
      sessionId: 's1',
      courierId: 'c1',
      reference: 'SLIP-9',
      received: '3800.00',
      fee: '0.00',
      allocations: [
        { collectionId: 'k1', amount: '3000.00' },
        { collectionId: 'k2', amount: '1000.50' },
      ],
      overrideId: 'ov1',
      varianceReason: 'Rider short',
    });
    expect(remittanceBody('s1', 'c1', 'R', '', '1', [])).not.toHaveProperty('overrideId');
  });

  it('sends the variance reason only with a fee or an over/short', () => {
    const exact = remittanceBody('s1', 'c1', 'R', '', '4000.50', allocations, undefined, 'ignored');
    expect(exact).not.toHaveProperty('varianceReason');
    const fee = remittanceBody('s1', 'c1', 'R', '100', '3900.50', allocations, 'ov2', ' Fuel fee ');
    expect(fee).toMatchObject({ varianceReason: 'Fuel fee', fee: '100.00', overrideId: 'ov2' });
  });

  it('asks the manager before sending a remittance with a fee or variance', async () => {
    const sent: Record<string, unknown>[] = [];
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        if (url === '/api/auth/csrf')
          return new Response(JSON.stringify({ headerName: 'X-CSRF', token: 't' }), { status: 200 });
        sent.push(JSON.parse(String(init?.body)));
        return new Response(JSON.stringify({ id: 'r1', number: 'REM-1' }), { status: 200 });
      }),
    );
    const totals = remittanceTotals(allocations, '150', '3800');
    const requirement = remittanceRequirement('c1', 'SLIP-9', totals, 'Fuel')!;
    const asked: unknown[] = [];
    const result = await withApproval(
      (overrideId) =>
        request(
          '/pos/cod-remittances',
          remittanceBody('s1', 'c1', 'SLIP-9', '150', '3800', allocations, overrideId),
        ),
      requirement,
      async (r) => {
        asked.push(r);
        return { id: 'ov7', action: r.action, subject: r.subject, amount: String(r.amount) };
      },
      true,
    );
    expect(asked).toEqual([requirement]);
    expect(result).toEqual({ result: { id: 'r1', number: 'REM-1' } });
    expect(sent).toHaveLength(1);
    expect(sent[0]).toMatchObject({ overrideId: 'ov7', fee: '150.00', received: '3800.00' });
  });
});

const detail: DeliveryDetail = {
  delivery: {
    id: 'd1',
    pickup_number: 'PU-0042',
    status: 'DELIVERED',
    recipient: 'Nadeesha',
    phone: '077 123 4567',
    address: '12 Galle Road',
    instructions: 'Ring twice',
    promised_at: '2026-12-23T15:00:00',
    courier: 'Speedy Riders',
    in_courier_custody: false,
    quoted_total: '4500.00',
    created_at: '2026-12-23T03:00:00Z',
    created_by: 'u1',
  },
  events: [
    {
      id: 'e1',
      event_no: 1,
      status: 'DISPATCHED',
      tracking: 'SR-77',
      occurred_at: '2026-12-23T11:00:00',
      recorded_by: 'u1',
    },
    {
      id: 'e2',
      event_no: 2,
      status: 'FAILED',
      reason: 'Nobody home',
      occurred_at: '2026-12-23T12:00:00',
      recorded_by: 'u1',
    },
    { id: 'e3', event_no: 3, status: 'DISPATCHED', occurred_at: '2026-12-23T13:00:00', recorded_by: 'u1' },
    {
      id: 'e4',
      event_no: 4,
      status: 'DELIVERED',
      proof: 'OTP 4411',
      occurred_at: '2026-12-23T14:00:00',
      recorded_by: 'u1',
    },
  ],
  lines: [{ id: 'l1', pickup_line_id: '1', quantity: '1' }],
  custody: [{ id: 'c1', pickup_line_id: '1', lot_id: 'LOT-1', item_id: 'i1', quantity: '1' }],
  sale: { id: 's1', number: 'R-0100' },
  collections: [
    {
      id: 'k1',
      number: 'COL-1',
      amount: '2000.00',
      remitted: '0.00',
      with_courier: '2000.00',
      collected_at: '2026-12-23T08:40:00Z',
      status: 'ACTIVE',
    },
  ],
  balances: {
    cod_amount: '4000.00',
    collected: '2000.00',
    customer_due: '2000.00',
    with_courier: '2000.00',
    remitted: '0.00',
  },
  balancesAvailable: true,
};

describe('delivery timeline', () => {
  it('lists the booking, the first handover, the failure, the retry and the delivery', () => {
    const entries = timeline(detail, 'Speedy Riders');
    expect(entries.map((entry) => entry.label)).toEqual([
      'Delivery booked',
      'Handed to courier',
      'Delivery attempt failed',
      'Retried with the same courier',
      'Delivered to the customer',
    ]);
    expect(entries[0]).toMatchObject({ at: '2026-12-23 08:30', reason: 'Promised for 2026-12-23 15:00' });
    expect(entries[1].reason).toBe('Speedy Riders · tracking SR-77');
    expect(entries[2].reason).toBe('Nobody home');
    expect(entries[4].reason).toBe('Proof OTP 4411');
  });
});

// ------------------------------------------------------------------ rendering (server markup, no browser)

function workspace(role: string): Workspace {
  return {
    user: { role, tenant: { id: 't1' } },
    can: as(role),
  } as unknown as Workspace;
}

function render(node: ReactNode, role: string, seed: (qc: QueryClient) => void = () => {}) {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  qc.setQueryData([POS, 'registers'], {
    items: [{ id: 'r1', name: 'Front counter' }],
    users: [{ id: 'u1', name: 'Dilini' }],
    warehouses: [],
  });
  qc.setQueryData([POS, 'cod', 'couriers'], [{ id: 'c1', name: 'Speedy Riders', with_courier: '2000.00' }]);
  seed(qc);
  return renderToStaticMarkup(
    <QueryClientProvider client={qc}>
      <MotionProvider>
        <WorkspaceProvider value={workspace(role)}>{node}</WorkspaceProvider>
      </MotionProvider>
    </QueryClientProvider>,
  );
}

const board: Outstanding = {
  items: [
    {
      id: 'd1',
      pickup_number: 'PU-0042',
      promised_at: '2026-12-20T15:00:00',
      status: 'DISPATCHED',
      courier: 'Speedy Riders',
      register_id: 'r1',
      quoted_total: '4500.00',
      customer_due: '0.00',
      with_courier: '0.00',
    },
  ],
  next: '',
  totals: {
    deliveries: 1,
    with_courier: '0.00',
    exceptions: 0,
    quoted_total: '4500.00',
    delivery_charge: '0.00',
    customer_due: '0.00',
  },
  balancesAvailable: true,
};

describe('COD screens', () => {
  it('shows the board with stages, totals and the delivery row', () => {
    const html = render(<PosDeliveries />, 'SALES', (qc) =>
      qc.setQueryData([POS, 'cod', 'board', 'OPEN', '', '', ''], board),
    );
    expect(html).toContain('With courier');
    expect(html).toContain('Delivered');
    expect(html).toContain('PU-0042');
    expect(html).toContain('Speedy Riders');
    expect(html).toContain('Front counter');
    expect(html).toContain('Customers still owe');
    expect(html).not.toContain('Add courier');
    expect(render(<PosDeliveries />, 'ADMIN')).toContain('Add courier');
  });

  it('shows the loading and empty states of the board', () => {
    expect(render(<PosDeliveries />, 'SALES')).toContain('Loading deliveries…');
    const empty = render(<PosDeliveries />, 'SALES', (qc) =>
      qc.setQueryData([POS, 'cod', 'board', 'OPEN', '', '', ''], { ...board, items: [] }),
    );
    expect(empty).toContain('No deliveries here');
  });

  it('shows a delivered order’s money, timeline and the collection step to a manager', () => {
    const seed = (qc: QueryClient) => qc.setQueryData([POS, 'cod', 'delivery', 'd1'], detail);
    const html = render(<DeliveryPanel id="d1" onClose={() => {}} />, 'SALES', seed);
    expect(html).toContain('Sale receipt R-0100');
    expect(html).toContain('Customer owes');
    expect(html).toContain('Delivery timeline');
    expect(html).toContain('Retried with the same courier');
    expect(html).toContain('Courier collected');
    expect(html).toContain('Record collection');
    expect(html).toContain('Reverse COL-1');
    expect(html).toContain('Dilini');
    const finance = render(<DeliveryPanel id="d1" onClose={() => {}} />, 'FINANCE', seed);
    expect(finance).not.toContain('Record collection');
    expect(finance).not.toContain('Reverse COL-1');
  });

  it('opens the outstanding report with courier and age filters', () => {
    const html = render(<PosCodOutstanding />, 'FINANCE');
    expect(html).toContain('Courier remittances');
    expect(html).toContain('Over 7 days late');
    expect(html).toContain('Speedy Riders');
    expect(html).toContain('Loading outstanding deliveries…');
  });

  it('offers couriers with the cash they hold at the till', () => {
    const html = render(<CourierRemittance registerId="r1" sessionId="s1" online />, 'CASHIER');
    expect(html).toContain('Courier cash-in');
    expect(html).toContain('Speedy Riders — holds');
    expect(html).toContain('Cash counted');
    expect(html).toContain('Expected cash');
  });

  it('books a delivery with recipient, phone, address, slot and an optional courier', () => {
    const order = {
      id: 'p1',
      number: 'PU-0042',
      customer: 'Nadeesha',
      quoted_total: '4500.00',
      advance_amount: '500.00',
      pickup_at: '2026-12-23T15:00',
    };
    const html = render(
      <CodPlanDialog order={order} onClose={() => {}} onBooked={() => {}} now={NOW} />,
      'SALES',
    );
    for (const field of [
      'name="recipient"',
      'name="phone"',
      'name="address"',
      'name="promisedAt"',
      'name="courierId"',
    ])
      expect(html).toContain(field);
    expect(html).toContain('value="2026-12-23T15:00"');
    expect(html).toContain('Assign at handover later');
    expect(html).toContain('Speedy Riders');
  });
});
