import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeAll, describe, expect, it } from 'vitest';
import { WorkspaceProvider } from '../../app/workspace';
import type { Workspace } from '../../app/workspace';
import { today } from '../../lib/format';
import { MotionProvider } from '../../motion/motion';
import { POS } from './api';
import { CakeOrderDetail, OrderBadges, PaymentFacts, ProductionDialog } from './CakeOrderParts';
import { calendarRange } from './cakeOrders';
import type { CakePickup } from './cakeOrders';
import { PartialCollection } from './PartialCollection';
import { PosCakeCalendar } from './PosCakeCalendar';
import { BookPickup, PickupOrders } from './PickupOrders';
import { emptyCart } from './cart';
import type { Quote } from './api';
import { SHOP_LOCALES, expectTranslated, loadShopLanguages } from '../i18n/shopTesting';

const REGISTER = 'r1';
const makers = [
  { id: 'u-baker', name: 'Sanduni Baker' },
  { id: 'u-2', name: 'Kamal Icing' },
];

function cake(over: Record<string, unknown> = {}): CakePickup {
  const day = today();
  return {
    id: 'p1',
    number: 'PU-000001',
    kind: 'CAKE',
    status: 'OPEN',
    order_status: 'OPEN',
    fulfilment_status: 'AWAITING_PRODUCTION',
    version: 0,
    customer: 'Nadeesha Silva',
    register_name: 'Front till',
    pickup_at: day + 'T16:00',
    quoted_total: '5000.00',
    advance_amount: '1500.00',
    instructions: 'Write Happy 5th',
    cake: {
      event: 'Birthday',
      production_at: day + 'T09:00',
      design: 'Pink roses',
      flavour: 'Chocolate',
      size: '1 kg',
      allergens: 'Contains nuts',
      maker_id: 'u-baker',
    },
    ...over,
  } as unknown as CakePickup;
}

const role =
  (name: string) =>
  (...roles: string[]) =>
    name === 'ADMIN' || roles.includes(name);

function render(node: ReactNode, name = 'SALES', seed?: (client: QueryClient) => void) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, enabled: true } } });
  seed?.(client);
  const workspace = { can: role(name), user: { role: name, id: 'u1', name: 'Test' } } as unknown as Workspace;
  return renderToStaticMarkup(
    <QueryClientProvider client={client}>
      <MotionProvider>
        <WorkspaceProvider value={workspace}>{node}</WorkspaceProvider>
      </MotionProvider>
    </QueryClientProvider>,
  );
}

function seedCalendar(items: CakePickup[]) {
  return (client: QueryClient) => {
    const week = calendarRange('week', today());
    client.setQueryData([POS, 'registers'], { items: [{ id: REGISTER, name: 'Front till' }], users: makers });
    client.setQueryData([POS, 'cake-production', week.from, week.to, '', '', '', ''], { items, next: '' });
  };
}

const reservation = {
  id: 'r1',
  number: 'PKU-000004',
  kind: 'RESERVATION',
  status: 'OPEN',
  order_status: 'OPEN',
  fulfilment_status: 'PARTIALLY_COLLECTED',
  version: 3,
  customer: 'Nadeesha Silva',
  pickup_at: today() + 'T16:00',
  quoted_total: 2100,
  advance_amount: 500,
  advance_remaining: 0,
  paid_total: 700,
  collected_total: 700,
  balance_due: 1400,
  payment_status: 'DEPOSIT_PAID',
  cake: null,
  lines: [
    {
      line_id: 1,
      kind: 'ITEM',
      name: 'Foil number balloon',
      unit: 'pcs',
      booked_quantity: 6,
      collected_quantity: 2,
      released_quantity: 0,
      remaining_quantity: 4,
    },
    {
      line_id: 2,
      kind: 'CHARGE',
      name: 'Gift wrap',
      booked_quantity: 1,
      collected_quantity: 0,
      released_quantity: 0,
      remaining_quantity: 1,
    },
  ],
};

describe('order status badges (V115)', () => {
  it('shows order, fulfilment and payment status with accessible names', () => {
    const html = render(<OrderBadges row={cake()} payments />);
    expect(html).toContain('Order: </span>open');
    expect(html).toContain('Fulfilment: </span>awaiting production');
    expect(html).toContain('Payment: </span>deposit paid');
  });

  it('hides the payment status from roles that may not see payments', () => {
    const html = render(<OrderBadges row={cake()} payments={false} />);
    expect(html).not.toContain('Payment:');
  });

  it('shows the deposit and the balance due on an open order, and the advance held as credit after expiry', () => {
    expect(render(<PaymentFacts row={cake()} />)).toMatch(/Balance due.*3,500\.00/);
    const expired = render(
      <PaymentFacts row={cake({ order_status: 'EXPIRED', advance_available_as_credit: '1500.00' })} />,
    );
    expect(expired).not.toContain('Balance due');
    expect(expired).toMatch(/Deposit as credit.*1,500\.00/);
  });
});

describe('cake calendar (V115)', () => {
  it('lists the week with day headings, cake facts and the next-stage action for a manager', () => {
    const html = render(<PosCakeCalendar />, 'SALES', seedCalendar([cake()]));
    expect(html).toContain('aria-label="Cake production calendar"');
    expect(html).toContain('Previous week');
    expect(html).toContain('PU-000001');
    expect(html).toContain('Maker Sanduni Baker');
    expect(html).toContain('Allergens: Contains nuts');
    expect(html).toContain('Start production');
    expect(html).toContain('Payment: </span>deposit paid');
    expect(html).toContain('>today<');
  });

  it('offers Mark ready for a cake in production, and no stage action once it is ready', () => {
    expect(
      render(<PosCakeCalendar />, 'SALES', seedCalendar([cake({ fulfilment_status: 'IN_PRODUCTION' })])),
    ).toContain('Mark ready');
    const ready = render(<PosCakeCalendar />, 'SALES', seedCalendar([cake({ fulfilment_status: 'READY' })]));
    expect(ready).not.toContain('Mark ready');
    expect(ready).not.toContain('Start production');
  });

  it('shows the empty state for a week without cakes', () => {
    expect(render(<PosCakeCalendar />, 'SALES', seedCalendar([]))).toContain('No cake orders this week');
  });

  it('shows a loading state before the schedule arrives', () => {
    expect(render(<PosCakeCalendar />, 'SALES')).toContain('Loading cake production');
  });
});

describe('cake order detail and production dialog (V115)', () => {
  it('shows the structured cake details, money and the production actions to a manager', () => {
    const html = render(
      <CakeOrderDetail pickup={cake()} makers={makers} payments production onClose={() => {}} />,
    );
    for (const text of ['Birthday', 'Chocolate', '1 kg', 'Sanduni Baker', 'Pink roses', 'Contains nuts'])
      expect(html).toContain(text);
    expect(html).toContain('Schedule and maker');
    expect(html).toContain('Start production');
    expect(html).toMatch(/Balance due.*3,500\.00/);
  });

  it('shows no production actions without the production role', () => {
    const html = render(
      <CakeOrderDetail
        pickup={cake()}
        makers={makers}
        payments={false}
        production={false}
        onClose={() => {}}
      />,
    );
    expect(html).not.toContain('Schedule and maker');
    expect(html).not.toContain('Start production');
    expect(html).not.toContain('Balance due');
  });

  it('offers only the current and the next stage, the makers and a schedule bounded by the pickup', () => {
    const html = render(<ProductionDialog pickup={cake()} makers={makers} onClose={() => {}} />);
    expect(html).toContain('<option value="AWAITING_PRODUCTION" selected="">awaiting production</option>');
    expect(html).toContain('<option value="IN_PRODUCTION">in production</option>');
    expect(html).not.toContain('value="READY"');
    expect(html).toContain('<option value="u-baker" selected="">Sanduni Baker</option>');
    expect(html).toContain(`max="${today()}T16:00"`);
  });
});

const quote = { total_amount: '5000.00' } as unknown as Quote;

describe('cake order form at the till (V115)', () => {
  it('asks for event, schedule, design, flavour, size, allergens, instructions and the deposit with the balance', () => {
    const cart = { ...emptyCart(), customerName: 'Nadeesha Silva' };
    const html = render(
      <BookPickup
        cart={cart}
        quote={quote}
        sessionId="s1"
        online
        initialKind="CAKE"
        onBooked={() => {}}
        onClose={() => {}}
      />,
      'CASHIER',
    );
    for (const name of [
      'event',
      'productionAt',
      'design',
      'flavour',
      'size',
      'allergens',
      'instructions',
      'advance',
    ])
      expect(html).toContain(`name="${name}"`);
    expect(html).toContain('Deposit received in cash');
    expect(html).toMatch(/Balance due at pickup.*5,000\.00/);
    expect(html).not.toContain('name="expiresAt"');
  });
});

describe('pickup screen at the till (V115)', () => {
  function pickups(items: CakePickup[]) {
    return render(
      <PickupOrders
        registerId={REGISTER}
        sessionId="s1"
        canCollect
        online
        kind="CAKE"
        embedded
        onCollect={async () => {}}
        onClose={() => {}}
      />,
      'CASHIER',
      (client) => client.setQueryData([POS, 'pickups', REGISTER, true, '', 'CAKE'], { items }),
    );
  }

  it('shows the badges, cake facts and balance due, and holds collection until the cake is ready', () => {
    const html = pickups([cake()]);
    expect(html).toContain('Fulfilment: </span>awaiting production');
    expect(html).toMatch(/Balance due.*3,500\.00/);
    expect(html).toContain('Collect once production marks this cake ready.');
    expect(html).toMatch(/<button[^>]*disabled=""[^>]*>Review collection/);
  });

  it('lets a ready cake be collected', () => {
    const html = pickups([cake({ fulfilment_status: 'READY' })]);
    expect(html).not.toContain('Collect once production');
    expect(html).toMatch(/<button type="button" class="button primary">Review collection/);
  });

  it('shows the empty state', () => {
    expect(pickups([])).toContain('No matching cake orders.');
  });
});

describe('partial collection and calendar summaries (V115 contract)', () => {
  it('offers Collect part on an open reservation, with its partly collected status and server balance', () => {
    const html = render(
      <PickupOrders
        registerId={REGISTER}
        sessionId="s1"
        canCollect
        online
        kind="RESERVATION"
        embedded
        onCollect={async () => {}}
        onClose={() => {}}
      />,
      'CASHIER',
      (client) =>
        client.setQueryData([POS, 'pickups', REGISTER, true, '', 'RESERVATION'], { items: [reservation] }),
    );
    expect(html).toContain('Collect part');
    expect(html).toContain('Fulfilment: </span>partly collected');
    expect(html).toMatch(/Balance due.*1,400\.00/);
    expect(html).toMatch(/Paid.*700\.00/);
  });

  it('lists booked, collected and remaining quantities with a take-now field for item lines only', () => {
    const html = render(
      <PartialCollection
        pickupId="r1"
        registerId={REGISTER}
        payments
        onCollect={async () => {}}
        onClose={() => {}}
      />,
      'CASHIER',
      (client) => client.setQueryData([POS, 'pickup-detail', REGISTER, 'r1'], reservation),
    );
    expect(html).toContain('Collect part of PKU-000004');
    expect(html).toContain('aria-label="Take now: Foil number balloon"');
    expect(html).toContain('max="4"');
    expect(html).not.toContain('Take now: Gift wrap');
    expect(html).toContain('with the last items');
    expect(html).toContain('Review part collection');
  });

  it('shows the day summary from the calendar read under each day heading', () => {
    const week = calendarRange('week', today());
    const html = render(<PosCakeCalendar />, 'SALES', (client) => {
      seedCalendar([cake()])(client);
      client.setQueryData([POS, 'pickup-calendar', week.days[0], week.days[6], ''], {
        days: week.days.map((date) => ({
          date,
          cakes: 1,
          reservations: 0,
          production: 1,
          awaiting_production: 1,
          in_production: 0,
          ready: 0,
          collected: 0,
          expiring: 0,
          balance_due: date === today() ? 3500 : 0,
        })),
      });
    });
    expect(html).toContain('1 cake to make · 1 cake pickup');
    expect(html).toMatch(/Balance due.*3,500\.00/);
  });
});

describe('cake orders and pickups in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  const week = calendarRange('week', today());
  const calendar = (client: QueryClient) => {
    seedCalendar([cake(), cake({ id: 'p2', fulfilment_status: 'READY' })])(client);
    client.setQueryData([POS, 'pickup-calendar', week.days[0], week.days[6], ''], {
      days: week.days.map((date) => ({
        date,
        cakes: 2,
        reservations: 1,
        production: 2,
        awaiting_production: 1,
        in_production: 0,
        ready: 1,
        collected: 0,
        expiring: 0,
        balance_due: date === today() ? 3500 : 0,
      })),
    });
  };
  const pickups = (kind: 'CAKE' | 'RESERVATION', items: unknown[]) => (node: ReactNode) =>
    render(node, 'CASHIER', (client) =>
      client.setQueryData([POS, 'pickups', REGISTER, true, '', kind], { items }),
    );
  const list = (kind: 'CAKE' | 'RESERVATION') => (
    <PickupOrders
      registerId={REGISTER}
      sessionId="s1"
      canCollect
      online
      kind={kind}
      embedded
      onCollect={async () => {}}
      onClose={() => {}}
    />
  );
  const data = [cake(), reservation, makers, 'Front till'];

  it.each(SHOP_LOCALES)(
    '%s: the cake calendar, the order form, pickups and collection have no English left',
    async (locale) => {
      await expectTranslated(locale, <PosCakeCalendar />, (node) => render(node, 'SALES', calendar), data);
      await expectTranslated(
        locale,
        <ProductionDialog pickup={cake()} makers={makers} onClose={() => {}} />,
        (node) => render(node),
        data,
      );
      await expectTranslated(
        locale,
        <BookPickup
          cart={{ ...emptyCart(), customerName: 'Nadeesha Silva' }}
          quote={quote}
          sessionId="s1"
          online
          initialKind="CAKE"
          onBooked={() => {}}
          onClose={() => {}}
        />,
        (node) => render(node, 'CASHIER'),
        data,
      );
      await expectTranslated(
        locale,
        list('CAKE'),
        pickups('CAKE', [cake(), cake({ id: 'p2', fulfilment_status: 'READY' })]),
        data,
      );
      await expectTranslated(locale, list('RESERVATION'), pickups('RESERVATION', [reservation]), data);
      await expectTranslated(
        locale,
        <PartialCollection
          pickupId="r1"
          registerId={REGISTER}
          payments
          onCollect={async () => {}}
          onClose={() => {}}
        />,
        (node) =>
          render(node, 'CASHIER', (client) =>
            client.setQueryData([POS, 'pickup-detail', REGISTER, 'r1'], reservation),
          ),
        data,
      );
      await expectTranslated(
        locale,
        <CakeOrderDetail
          pickup={cake({ fulfilment_status: 'IN_PRODUCTION' })}
          makers={makers}
          payments
          production
          onClose={() => {}}
        />,
        (node) => render(node),
        data,
      );
    },
  );
});
