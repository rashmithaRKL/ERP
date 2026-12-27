import type { ReactNode } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { beforeAll, describe, expect, it } from 'vitest';
import { WorkspaceProvider } from '../../app/workspace';
import type { Workspace } from '../../app/workspace';
import { MotionProvider } from '../../motion/motion';
import { POS } from '../pos/api';
import { SHOP_LOCALES, expectTranslated, loadShopLanguages } from '../i18n/shopTesting';
import { ONLINE_CAKES } from './api';
import type { RequestDetail, RequestRow } from './api';
import type { State } from '../../lib/api';
import { buildAttention } from '../attention/attention';
import { posViews } from '../pos/api';
import { posNavItems } from '../pos/shellNav';
import type { PortalProduct, ShopPage, StatusPage } from './api';
import {
  CakeChoice,
  DesignStep,
  DetailsStep,
  EMPTY_DRAFT,
  pricing,
  ReviewStep,
  StepProgress,
  stepProblem,
  submission,
  translator,
} from './CakeBuilder';
import type { Draft } from './CakeBuilder';
import { StatusView } from './CakeStatus';
import { optionsText, parseOptions, posterHtml, PosOnlineCakes, RequestDrawer } from './OnlineCakes';
import { isCakePortalPath, parseSlug, parseToken } from './paths';
import { dataUrlBytes, fitWithin } from './photos';
import { deposit, mobile, pickupDays, quote, slots, weekday } from './price';
import type { Options, Rules } from './price';
import { STRINGS, translate } from './strings';

const as =
  (role: string) =>
  (...roles: string[]) =>
    role === 'ADMIN' || roles.includes(role);

const OPTIONS: Options = {
  sizes: [
    { code: '1KG', label: '1 kg', price: '4500.00' },
    { code: '2KG', label: '2 kg', price: '8200.00' },
  ],
  shapes: [
    { code: 'ROUND', label: 'Round', extra: '0.00' },
    { code: 'HEART', label: 'Heart', extra: '500.00' },
  ],
  flavours: [{ code: 'CHOC', label: 'Chocolate', extra: '0.00' }],
  fillings: [],
  icings: [{ code: 'PINK', label: 'Pink', extra: '250.00', colour: '#f4a6c1' }],
};

// Saturday 2026-12-26 at 14:05 in Colombo; the shop opens every day but Monday, 09:00 to 19:00.
const RULES: Rules = {
  today: '2026-12-26',
  now: '2026-12-26T14:05',
  lead_days: 0,
  max_days_ahead: 10,
  open_days: '234567',
  opens_at: '09:00',
  closes_at: '19:00',
  slot_minutes: 30,
  min_hours: 2,
  full_days: ['2026-12-30'],
};

const PRODUCT: PortalProduct = {
  id: 'p1',
  code: 'CHOC-FUDGE',
  name: 'Chocolate fudge',
  description: 'Rich fudge',
  lead_days: 2,
  options: OPTIONS,
  earliest: '2026-12-29',
  image: null,
};

const PAGE: ShopPage = {
  shop: { name: 'Choice Of Collection' },
  products: [PRODUCT],
  rules: RULES,
  message: { max: 40, price: '250.00' },
  deposit: { kind: 'PERCENT', percent: '50.00', fixed: null },
  payments: { payhere: true, bank_transfer: { bank: 'BOC ··1234' } },
  ticket: 'ticket',
  currency: 'LKR',
};

const DRAFT: Draft = {
  ...EMPTY_DRAFT,
  productId: 'p1',
  choice: { sizes: '1KG', shapes: 'HEART', flavours: 'CHOC', icings: 'PINK', message: 'Happy birthday Amma' },
  date: '2026-12-29',
  time: '10:00',
  name: 'Nimali Perera',
  mobile: '077 123 4567',
};

const html = (node: ReactNode) => renderToStaticMarkup(<>{node}</>);

describe('cake price (V131, the server formula)', () => {
  it('adds the size price, the extras and the message price', () => {
    const priced = quote(OPTIONS, DRAFT.choice, '250.00', 40);
    expect(priced.problem).toBeNull();
    expect(priced.quote?.parts.map((p) => [p.group, p.code, p.amount])).toEqual([
      ['sizes', '1KG', 4500],
      ['shapes', 'HEART', 500],
      ['flavours', 'CHOC', 0],
      ['icings', 'PINK', 250],
    ]);
    expect(priced.quote?.message).toBe(250);
    expect(priced.quote?.total).toBe(5500);
    expect(quote(OPTIONS, { ...DRAFT.choice, message: '  ' }, '250.00', 40).quote?.total).toBe(5250);
  });

  it('refuses a missing or unknown choice and a long message, in the server words', () => {
    expect(quote(OPTIONS, { sizes: '1KG' }, 0, 40).problem).toBe('Choose the shape');
    expect(quote(OPTIONS, { ...DRAFT.choice, sizes: '5KG' }, 0, 40).problem).toBe(
      'That size is not on the price list',
    );
    expect(quote(OPTIONS, { ...DRAFT.choice, message: 'x'.repeat(41) }, 0, 40).problem).toBe(
      'The message can be at most 40 characters',
    );
    // Code points, as the server counts: a Sinhala word with combining marks and an emoji.
    expect(quote(OPTIONS, { ...DRAFT.choice, message: '🎂'.repeat(40) }, 0, 40).problem).toBeNull();
    expect(quote(OPTIONS, { ...DRAFT.choice, message: 'hi' }, 0, 0).problem).toBe(
      'This shop does not write messages on cakes',
    );
  });

  it('takes the deposit as a percentage rounded half up, or a fixed amount, never above the price', () => {
    expect(deposit(5500, 'PERCENT', '50.00', null)).toBe(2750);
    expect(deposit(4875, 'PERCENT', '33.33', null)).toBe(1624.84);
    expect(deposit(0.5, 'PERCENT', '10', null)).toBe(0.5);
    expect(deposit(3, 'PERCENT', '10', null)).toBe(1);
    expect(deposit(5500, 'FIXED', null, '2000')).toBe(2000);
    expect(deposit(1500, 'FIXED', null, '2000')).toBe(1500);
  });
});

describe('pickup dates (V131, the server rules)', () => {
  it('offers slots at least two hours ahead on the grid', () => {
    expect(slots(RULES, '2026-12-26')).toEqual(['16:30', '17:00', '17:30', '18:00', '18:30', '19:00']);
    expect(slots(RULES, '2026-12-27')[0]).toBe('09:00');
    expect(slots(RULES, '2026-12-27')).toHaveLength(21);
  });

  it('keeps to the notice, the opening days, the booked-out days and the range', () => {
    expect(weekday('2026-12-28')).toBe(1);
    const days = pickupDays(RULES, 2);
    expect(days[0]).toBe('2026-12-29');
    expect(days).not.toContain('2026-12-28');
    expect(days).not.toContain('2026-12-30');
    expect(days.at(-1)).toBe('2027-01-05');
    expect(pickupDays(RULES, 0)[0]).toBe('2026-12-26');
    expect(pickupDays({ ...RULES, now: '2026-12-26T17:30' }, 0)[0]).toBe('2026-12-27');
  });
});

describe('the customer details and links', () => {
  it('takes Sri Lankan mobile numbers only', () => {
    expect(mobile('077 123 4567')).toBe('+94771234567');
    expect(mobile('+94 77 123-4567')).toBe('+94771234567');
    expect(mobile('0094771234567')).toBe('+94771234567');
    expect(mobile('011 234 5678')).toBeNull();
    expect(mobile('12345')).toBeNull();
  });

  it('reads the shop slug from the path and tokens from the fragment only', () => {
    expect(parseSlug('/order/choice-of-collection')).toBe('choice-of-collection');
    expect(parseSlug('/order/Choice')).toBeNull();
    expect(parseSlug('/order/a/b')).toBeNull();
    expect(parseToken('#' + 'a'.repeat(43))).toBe('a'.repeat(43));
    expect(parseToken('#short')).toBeNull();
    expect(['/order', '/order/choice-of-collection', '/cake-order'].every(isCakePortalPath)).toBe(true);
    expect(['/pos', '/orders', '/order/x'].some(isCakePortalPath)).toBe(false);
  });

  it('keeps photos within 300 KB as the server counts them', () => {
    expect(dataUrlBytes('data:image/jpeg;base64,' + 'A'.repeat(400))).toBe(300);
    expect(dataUrlBytes('data:image/jpeg;base64,QQ==')).toBe(1);
    expect(fitWithin(4000, 3000, 1600)).toEqual({ width: 1600, height: 1200 });
    expect(fitWithin(800, 600, 1600)).toEqual({ width: 800, height: 600 });
  });
});

describe('the cake builder', () => {
  const t = translator('en');

  it('stops at each step until it is complete', () => {
    expect(stepProblem(0, EMPTY_DRAFT, PAGE, t, 'en')).toBe('Choose your cake');
    expect(stepProblem(1, { ...DRAFT, choice: { sizes: '1KG' } }, PAGE, t, 'en')).toBe('Choose the shape');
    expect(
      stepProblem(1, { ...DRAFT, choice: { ...DRAFT.choice, message: 'x'.repeat(41) } }, PAGE, t, 'en'),
    ).toBe('The message can be at most 40 characters.');
    expect(stepProblem(2, { ...DRAFT, date: '2026-12-28' }, PAGE, t, 'en')).toBe('Choose a date');
    expect(stepProblem(2, { ...DRAFT, time: '08:00' }, PAGE, t, 'en')).toBe('Choose a time');
    expect(stepProblem(3, { ...DRAFT, mobile: '011 234 5678' }, PAGE, t, 'en')).toBe(
      'Enter a mobile number such as 077 123 4567.',
    );
    expect(stepProblem(3, { ...DRAFT, email: 'not-mail' }, PAGE, t, 'en')).toBe(
      'Enter a valid e-mail address or leave it empty.',
    );
    for (const step of [0, 1, 2, 3, 4]) expect(stepProblem(step, DRAFT, PAGE, t, 'en')).toBeNull();
    expect(stepProblem(1, { ...DRAFT, choice: {} }, PAGE, translator('si'), 'si')).toBe('ප්‍රමාණය තෝරන්න');
  });

  it('sends the choice as the server takes it, with the price the page showed', () => {
    const price = pricing(PAGE, PRODUCT, DRAFT.choice);
    expect(price).toMatchObject({ total: 5500, deposit: 2750, balance: 2750 });
    expect(submission(PAGE, { slug: 'choice-of-collection' }, DRAFT, 'si', 5500, 'retry-key-1')).toEqual({
      shop: { slug: 'choice-of-collection' },
      ticket: 'ticket',
      website: '',
      productId: 'p1',
      size: '1KG',
      shape: 'HEART',
      flavour: 'CHOC',
      icing: 'PINK',
      message: 'Happy birthday Amma',
      notes: '',
      pickupDate: '2026-12-29',
      pickupTime: '10:00',
      name: 'Nimali Perera',
      mobile: '+94771234567',
      email: '',
      language: 'si',
      expectedTotal: 5500,
      photos: [],
      key: 'retry-key-1',
    });
  });

  it('renders each step in the chosen language, with the hidden spam field out of reach', () => {
    const update = () => undefined;
    const si = translator('si');
    expect(html(<StepProgress step={1} t={si} />)).toContain('aria-current="step"');
    expect(html(<CakeChoice page={PAGE} selected="p1" t={si} language="si" onSelect={update} />)).toContain(
      'ඔබේ කේක් එක තෝරන්න',
    );
    const design = html(<DesignStep page={PAGE} product={PRODUCT} draft={DRAFT} update={update} t={t} />);
    expect(design).toContain('Heart');
    expect(design).toContain('+ Rs. 500.00');
    expect(design).toContain('19 of 40 characters');
    const details = html(<DetailsStep draft={DRAFT} update={update} t={translator('ta')} />);
    expect(details).toContain('கைபேசி எண்');
    expect(details).toMatch(/class="cake-hp" aria-hidden="true">.*tabindex="-1"/);
    const price = pricing(PAGE, PRODUCT, DRAFT.choice)!;
    const review = html(
      <ReviewStep page={PAGE} product={PRODUCT} draft={DRAFT} price={price} t={t} language="en" />,
    );
    expect(review).toContain('Rs. 5,500.00');
    expect(review).toContain('Rs. 2,750.00');
  });
});

const STATUS: StatusPage = {
  shop: { name: 'Choice Of Collection' },
  currency: 'LKR',
  number: 'CR-2026-000123',
  status: 'AWAITING_DEPOSIT',
  product_name: 'Chocolate fudge',
  selection: { parts: [{ group: 'sizes', label: '1 kg', amount: '4500.00' }] },
  message: 'Happy birthday',
  pickup_at: '2026-12-29T10:00',
  customer_name: 'Nimali Perera',
  customer_mobile: '+94 77 *** **67',
  language: 'en',
  price: '5500.00',
  deposit_amount: '2750.00',
  order: null,
  paid: '0.00',
  balance: '5500.00',
  proposal: null,
  decision_note: null,
  payments: { payhere: true, bank_transfer: { bank: 'BOC ··1234', reference: 'CR-2026-000123' } },
  timeline: [{ kind: 'SUBMITTED', created_at: '2026-12-26T08:35:00Z' }],
  photos: [],
};

describe('the customer status page', () => {
  const actions = {
    busy: '',
    onRespond: () => undefined,
    onPay: () => undefined,
    onTransfer: () => undefined,
  };
  const render = (view: StatusPage, language: 'en' | 'si' | 'ta' = 'en') =>
    html(<StatusView view={view} t={translator(language)} language={language} actions={actions} />);

  it('asks for the deposit online or by transfer with the request as the reference', () => {
    const page = render(STATUS);
    expect(page).toContain('Pay online with PayHere');
    expect(page).toContain('Use reference CR-2026-000123');
    expect(page).toContain('+94 77 *** **67');
    expect(page).not.toContain('Accept the change');
  });

  it('shows a proposed change with its answers, and the cake stage once booked', () => {
    const proposed = render({
      ...STATUS,
      status: 'CHANGE_PROPOSED',
      payments: null,
      proposal: { price: '8000.00', pickup_at: '2026-12-31T15:00', note: 'Three tiers need more time' },
    });
    expect(proposed).toContain('Accept the change');
    expect(proposed).toContain('Rs. 8,000.00');
    expect(proposed).not.toContain('Pay online with PayHere');
    const ready = render(
      {
        ...STATUS,
        status: 'CONFIRMED',
        payments: null,
        order: { number: 'PU-1', status: 'OPEN', stage: 'READY' },
      },
      'ta',
    );
    expect(ready).toContain('பெறத் தயார்');
    expect(ready).toContain('PU-1');
  });
});

describe('strings in three languages', () => {
  it('has every key with the same placeholders in Sinhala and Tamil', () => {
    const holes = (s: string) => [...s.matchAll(/\{(\w+)}/g)].map((m) => m[1]).sort();
    for (const key of Object.keys(STRINGS.en) as (keyof typeof STRINGS.en)[]) {
      expect(holes(STRINGS.si[key]), key).toEqual(holes(STRINGS.en[key]));
      expect(holes(STRINGS.ta[key]), key).toEqual(holes(STRINGS.en[key]));
    }
    expect(translate('en', 'stepOf', { n: 2, total: 5 })).toBe('Step 2 of 5');
  });
});

describe('the shop side', () => {
  it('opens Online cakes to sales managers, Finance and administrators, not cashiers', () => {
    expect(posViews(as('SALES'))).toContain('online-cakes');
    expect(posViews(as('FINANCE'))).toContain('online-cakes');
    expect(posViews(as('ADMIN'))).toContain('online-cakes');
    expect(posViews(as('CASHIER'))).not.toContain('online-cakes');
    expect(posNavItems(posViews(as('FINANCE'))).map((i) => i.key)).toContain('online-cakes');
  });

  it('edits options one per line and keeps them', () => {
    const text = optionsText(OPTIONS, 'icings');
    expect(text).toBe('PINK | Pink | 250.00 | #f4a6c1');
    expect(parseOptions(text, 'icings')).toEqual([
      { code: 'PINK', label: 'Pink', extra: '250.00', colour: '#f4a6c1' },
    ]);
    expect(parseOptions('1kg | 1 kg | 4500\n\n', 'sizes')).toEqual([
      { code: '1KG', label: '1 kg', price: '4500' },
    ]);
    // A size's quantity of the linked item (what the bake plan counts) round-trips as the fourth field.
    const sizes = parseOptions('2KG | 2 kg | 9000 | 2', 'sizes');
    expect(sizes).toEqual([{ code: '2KG', label: '2 kg', price: '9000', quantity: '2' }]);
    expect(optionsText({ sizes }, 'sizes')).toBe('2KG | 2 kg | 9000 | 2');
  });

  it('prints a QR poster with the shop name escaped', () => {
    const poster = posterHtml('Cakes <&> Co', 'https://shop.example/order/choice-of-collection');
    expect(poster).toContain('Cakes &lt;&amp;&gt; Co');
    expect(poster).toContain('<svg viewBox=');
    expect(poster).toContain('ඔබේ කේක් එක ඔන්ලයින් ඇණවුම් කරන්න');
  });

  it('lists new requests for sales and reported transfers for Finance', () => {
    const data = {
      company: { id: 't' },
      factories: [],
      warehouses: [],
      partners: [],
      machines: [],
      items: [],
      orders: [],
      boms: [],
      bomLines: [],
      sales: [],
      purchases: [],
      lots: [],
      inspections: [],
      mrp: [],
      trend: [],
      metrics: { id: 'metrics', overdue: 0, pending_qc: 0 },
      sync: { id: 'sync' },
      cake_portal: {
        enabled: true,
        requested: 2,
        change_proposed: 1,
        awaiting_deposit: 3,
        transfers_reported: 1,
        oldest_requested: '2026-12-25T09:00:00Z',
      },
    } as unknown as State;
    const keys = (role: string) =>
      buildAttention({
        data,
        user: { id: 'u', role },
        today: '2026-12-26',
        purchaseApprovers: [],
        canOpen: () => true,
      })
        .groups.map((g) => g.key)
        .filter((k) => k.startsWith('cake-portal'));
    expect(keys('SALES')).toEqual(['cake-portal-requests']);
    expect(keys('FINANCE')).toEqual(['cake-portal-transfers']);
    expect(keys('ADMIN')).toEqual(['cake-portal-requests', 'cake-portal-transfers']);
  });
});

describe('online cakes at the shop in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  const row: RequestRow = {
    id: 'q1',
    number: 'OC-000001',
    status: 'AWAITING_DEPOSIT',
    product_name: 'Chocolate fudge',
    customer_name: 'Nadeesha Silva',
    customer_phone: '+94771234567',
    pickup_at: '2026-12-30T10:00:00Z',
    proposed_pickup_at: '2026-12-30T12:00:00Z',
    price: '6500',
    proposed_price: null,
    deposit_amount: '2000',
    created_at: '2026-12-26T09:00:00Z',
    transfer_reported_at: '2026-12-26T10:00:00Z',
    paid_via: null,
    order_number: null,
    photos: 2,
  };
  const detail: RequestDetail = {
    ...row,
    product_code: 'FUDGE',
    selection: { parts: [{ group: 'size', label: '1 kg', amount: '6500' }] },
    message: 'Happy birthday',
    notes: null,
    customer_email: null,
    language: 'si',
    quoted_total: '6500',
    proposal_note: null,
    decision_note: null,
    transfer_reference: 'OC-000001',
    bank_reference: 'OC-000001',
    status_url: 'https://shop.example/s',
    photos: [],
    events: [{ kind: 'REQUESTED', created_at: '2026-12-26T09:00:00Z', actor: null }],
    payments: [
      { id: 'p', number: 'PAY-1', status: 'CREATED', amount: '2000', created_at: '2026-12-26T09:05:00Z' },
    ],
    order: null,
    transfer_method_id: null,
  } as unknown as RequestDetail;
  const render = (node: ReactNode, role: string) => {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
    client.setQueryData([POS, ONLINE_CAKES, 'requests', 'REQUESTED', ''], {
      items: [row],
      next: '',
      counts: { REQUESTED: 1 },
    });
    client.setQueryData([POS, ONLINE_CAKES, 'request', 'q1'], detail);
    const workspace = {
      can: (...roles: string[]) => role === 'ADMIN' || roles.includes(role),
      user: { role, id: 'u1', name: 'Test' },
      notify: () => undefined,
    } as unknown as Workspace;
    return renderToStaticMarkup(
      <QueryClientProvider client={client}>
        <MotionProvider>
          <WorkspaceProvider value={workspace}>{node}</WorkspaceProvider>
        </MotionProvider>
      </QueryClientProvider>,
    );
  };

  it.each(SHOP_LOCALES)('%s: the request list and a request have no English left', async (locale) => {
    const data = [row, detail];
    const list = await expectTranslated(locale, <PosOnlineCakes />, (node) => render(node, 'SALES'), data);
    expect(list).toContain('Nadeesha Silva');
    const sales = await expectTranslated(
      locale,
      <RequestDrawer id="q1" onClose={() => undefined} />,
      (node) => render(node, 'SALES'),
      data,
    );
    expect(sales).toContain('OC-000001');
    expect(sales).toContain('Happy birthday');
    await expectTranslated(
      locale,
      <RequestDrawer id="q1" onClose={() => undefined} />,
      (node) => render(node, 'FINANCE'),
      data,
    );
  });
});
