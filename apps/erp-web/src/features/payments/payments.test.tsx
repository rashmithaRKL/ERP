import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { WorkspaceProvider } from '../../app/workspace';
import type { Workspace } from '../../app/workspace';
import { qrEncode } from '../../lib/qr';
import { MotionProvider } from '../../motion/motion';
import { PayDetails } from '../../pages/PayPage';
import type { PayView } from '../../pages/PayPage';
import { POS, posViews } from '../pos/api';
import { checkTenders, tenderBody } from '../pos/cart';
import type { MethodType, TenderDraft } from '../pos/cart';
import { DeliveryPanel } from '../pos/PosDeliveries';
import { posNavItems } from '../pos/shellNav';
import { batchProblem, lankaQrProblem, parsePayToken, PAYMENTS } from './api';
import type { IntentPage, SettingsView } from './api';
import { CardSettlementsView } from './CardSettlementsView';
import { LankaQrTender } from './LankaQrTender';
import { OnlinePayments } from './OnlinePayments';
import { PaymentsSettingsTab } from './PaymentsSettingsTab';
import { QrCode } from './QrCode';
import { PaymentLinkButton } from './shared';

const as =
  (role: string) =>
  (...roles: string[]) =>
    role === 'ADMIN' || roles.includes(role);

const workspace = (role: string) =>
  ({ user: { role, tenant: { id: 't1' } }, can: as(role), notify: () => undefined }) as unknown as Workspace;

function render(node: ReactNode, role: string, seed: (qc: QueryClient) => void = () => {}) {
  const qc = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: Infinity } } });
  seed(qc);
  return renderToStaticMarkup(
    <QueryClientProvider client={qc}>
      <MotionProvider>
        <WorkspaceProvider value={workspace(role)}>{node}</WorkspaceProvider>
      </MotionProvider>
    </QueryClientProvider>,
  );
}

const key = (...parts: unknown[]) => [POS, PAYMENTS, ...parts];

// A LankaQR payload as the server builds it (the CRC is the server's; the web only draws the text).
const PAYLOAD =
  '0002010102122636001412345678901234560210LKR-DEMO-1520454625303144540724500005802LK5924Choice Of Collection Ltd' +
  '6007Colombo62170113FC-261224-0046304B1C2';

const tender = (type: MethodType, amount: string, extra: Partial<TenderDraft> = {}): TenderDraft => ({
  key: `${type}-${amount}`,
  methodId: type.toLowerCase(),
  type,
  name: type === 'CARD' ? 'Card' : type,
  referenceRequired: false,
  amount,
  reference: '',
  cardLast4: '',
  approvalCode: '',
  ...extra,
});

afterEach(() => vi.useRealTimers());

describe('card tenders (V127)', () => {
  it('sends the brand and terminal ID of a card payment only when given', () => {
    const [card, cash] = tenderBody([
      tender('CARD', '1500', { approvalCode: 'A1B2', cardBrand: 'VISA', terminalId: ' TID-01 ' }),
      tender('CASH', '500', { cardBrand: 'VISA', terminalId: 'X' }),
    ]);
    expect(card).toMatchObject({ cardBrand: 'VISA', terminalId: 'TID-01', approvalCode: 'A1B2' });
    expect(cash).not.toHaveProperty('cardBrand');
    expect(cash).not.toHaveProperty('terminalId');
    expect(tenderBody([tender('CARD', '10')])[0]).not.toHaveProperty('cardBrand');
  });

  it('refuses a terminal ID the server would refuse', () => {
    expect(checkTenders(150000n, [tender('CARD', '1500', { terminalId: 'TID 01' })], false).problem).toBe(
      'The terminal ID is letters, digits, dashes (up to 20).',
    );
    expect(checkTenders(150000n, [tender('CARD', '1500', { terminalId: 'TID-01' })], false).problem).toBe('');
  });
});

describe('QR code rendering (V127)', () => {
  it('draws the LankaQR payload as an SVG with our own encoder', () => {
    const html = renderToStaticMarkup(<QrCode value={PAYLOAD} label="LankaQR code" />);
    expect(html).toContain('<svg');
    expect(html).toContain('aria-label="LankaQR code"');
    const { size, version } = qrEncode(PAYLOAD);
    expect(version).toBe(8);
    // 49 modules plus a 4-module quiet zone on each side
    expect(html).toContain(`viewBox="0 0 ${size + 8} ${size + 8}"`);
    expect(html).toMatch(/<path d="(M\d+ \d+h\d+v1h-\d+z)+"/);
  });

  it('says so instead of drawing a payload too long for the code', () => {
    expect(renderToStaticMarkup(<QrCode value={'x'.repeat(2000)} label="code" />)).toContain('too long');
  });
});

describe('LankaQR at the till (V127)', () => {
  const seed = (qc: QueryClient) => {
    qc.setQueryData(key('lankaqr', 's1', '', ''), {
      enabled: true,
      method_id: 'm-qr',
      merchant_name: 'Choice Of Collection Ltd',
      merchant_city: 'Colombo',
      static_only: false,
    });
    qc.setQueryData(key('lankaqr', 's1', '2450.00', 'FC-261224-004'), {
      enabled: true,
      method_id: 'm-qr',
      payload: PAYLOAD,
      dynamic: true,
    });
  };
  const tenderFor = (methodId: string, reference: string, confirmed = false) => (
    <LankaQrTender
      sessionId="s1"
      methodId={methodId}
      amount={245000n}
      reference={reference}
      confirmed={confirmed}
      onConfirm={() => undefined}
    />
  );

  it('shows the code for the amount and asks the cashier to confirm with the reference', () => {
    const html = render(tenderFor('m-qr', 'FC-261224-004'), 'CASHIER', seed);
    expect(html).toContain('aria-label="LankaQR code for Rs. 2,450.00"');
    expect(html).toContain('Scan to pay Rs. 2,450.00.');
    expect(html).toContain('Paid: the customer&#x27;s app shows success for reference FC-261224-004');
    expect(html).toContain('stays pending until Finance matches the bank credit');
    expect(html).not.toMatch(/<input type="checkbox"[^>]*disabled/);
  });

  it('keeps the confirmation off until the reference is typed', () => {
    const html = render(tenderFor('m-qr', ''), 'CASHIER', seed);
    expect(html).toMatch(/<input type="checkbox"[^>]*disabled/);
  });

  it('shows nothing for another bank method', () => {
    expect(render(tenderFor('m-bank', 'FC-1'), 'CASHIER', seed)).toBe('');
  });
});

describe('payment views per role (V127)', () => {
  it('adds Online payments and Card settlements for SALES and FINANCE, not for cashiers', () => {
    expect(posViews(as('SALES'))).toEqual(expect.arrayContaining(['online-payments', 'card-settlements']));
    expect(posViews(as('FINANCE'))).toEqual(expect.arrayContaining(['online-payments', 'card-settlements']));
    expect(posViews(as('CASHIER'))).not.toContain('online-payments');
    const keys = posNavItems(posViews(as('FINANCE'))).map((item) => item.key);
    expect(keys).toEqual(expect.arrayContaining(['online-payments', 'card-settlements']));
  });

  it('offers invoice links to SALES and FINANCE only, and a deposit link at the till', () => {
    expect(render(<PaymentLinkButton kind="invoice" id="inv-1" />, 'CASHIER')).toBe('');
    expect(render(<PaymentLinkButton kind="invoice" id="inv-1" />, 'FINANCE')).toContain('Payment link');
    expect(render(<PaymentLinkButton kind="deposit" id="pu-1" />, 'CASHIER')).toContain('Pay deposit online');
    expect(render(<PaymentLinkButton kind="deposit" id="pu-1" />, 'PRODUCTION')).toBe('');
  });
});

const settings: SettingsView = {
  settings: {
    lankaqr_enabled: true,
    lankaqr_method_id: 'm-qr',
    lankaqr_account_tag: '26',
    lankaqr_gui: 'lk.lankapay.demo',
    lankaqr_merchant_id: 'CRB-0001',
    lankaqr_merchant_name: 'Choice Of Collection Ltd',
    lankaqr_merchant_city: 'Colombo',
    lankaqr_mcc: '5462',
    lankaqr_static_only: false,
    online_enabled: true,
    deposit_percent: '50.00',
    link_valid_hours: 72,
  },
  currency: 'LKR',
  providers: [
    {
      provider: 'PAYHERE',
      name: 'PayHere',
      configured: true,
      mode: 'sandbox',
      merchant: '1211149',
      checkout_url: 'https://sandbox.payhere.lk/pay/checkout',
      simulated: false,
    },
  ],
  lankaqr_methods: [
    { id: 'm-qr', code: 'LANKAQR', name: 'LankaQR', bank_name: 'Commercial Bank', account_last4: '6789' },
  ],
  methods: [
    { id: 'm-cash', code: 'CASH', name: 'Cash', type: 'CASH', active: true },
    { id: 'm-card', code: 'CARD', name: 'Card', type: 'CARD', active: true },
    { id: 'm-qr', code: 'LANKAQR', name: 'LankaQR', type: 'BANK', active: true },
  ],
  registers: [{ id: 'r1', code: 'FC', name: 'Front counter', method_ids: ['m-cash', 'm-card'] }],
};

describe('pay-by-link for a cash-on-delivery order (V127)', () => {
  const planned = {
    delivery: {
      id: 'd1',
      pickup_id: 'pu-7',
      pickup_number: 'PU-0077',
      status: 'PLANNED',
      recipient: 'Ayesha',
      phone: '0771234567',
      promised_at: '2026-12-26T15:00:00',
      quoted_total: '9000.00',
      address: '12 Temple Road, Nugegoda',
      created_at: '2026-12-24T04:30:00Z',
    },
    events: [],
    lines: [],
    custody: [],
    balancesAvailable: true,
  };
  const seed = (links: boolean) => (qc: QueryClient) => {
    qc.setQueryData([POS, 'cod', 'delivery', 'd1'], planned);
    qc.setQueryData(key('lankaqr', 'links'), { enabled: false, online_links: links });
  };

  it('offers Pay online on a planned delivery when links are on, to managers only', () => {
    expect(render(<DeliveryPanel id="d1" onClose={() => {}} />, 'SALES', seed(true))).toContain('Pay online');
    expect(render(<DeliveryPanel id="d1" onClose={() => {}} />, 'SALES', seed(false))).not.toContain(
      'Pay online',
    );
    expect(render(<DeliveryPanel id="d1" onClose={() => {}} />, 'FINANCE', seed(true))).not.toContain(
      'Pay online',
    );
  });
});

describe('Administration → Payments (V127)', () => {
  it('shows the provider status and merchant, never a secret, and the LankaQR merchant data', () => {
    const html = render(<PaymentsSettingsTab />, 'ADMIN', (qc) => qc.setQueryData(key('settings'), settings));
    expect(html).toContain('PayHere');
    expect(html).toContain('Sandbox');
    expect(html).toContain('1211149');
    expect(html).not.toMatch(/secret"?\s*value/i);
    expect(html).toContain('value="lk.lankapay.demo"');
    expect(html).toContain('LankaQR · Commercial Bank ····6789');
    expect(html).toContain('FC · Front counter');
    expect(html).toContain('2 methods');
    expect(html).toContain('needs the merchant data your bank issues');
  });

  it('checks the LankaQR merchant data like the server', () => {
    const ok = {
      enabled: true,
      methodId: 'm-qr',
      gui: 'lk.lankapay.demo',
      merchantId: 'CRB-0001',
      name: 'Choice Of Collection Ltd',
      city: 'Colombo',
      mcc: '5462',
      accountTag: '26',
    };
    expect(lankaQrProblem(ok)).toBe('');
    expect(lankaQrProblem({ ...ok, accountTag: '25' })).toContain('26 to 51');
    expect(lankaQrProblem({ ...ok, name: 'A name far too long for the code' })).toContain('25');
    expect(lankaQrProblem({ ...ok, mcc: '54' })).toContain('4 digits');
    expect(lankaQrProblem({ ...ok, merchantId: '' })).toContain('before turning it on');
    expect(lankaQrProblem({ ...ok, enabled: false, merchantId: '' })).toBe('');
  });
});

describe('payments log and card settlements (V127)', () => {
  const page: IntentPage = {
    items: [
      {
        id: 'pi-1',
        number: 'PAY-000001',
        provider: 'PAYHERE',
        purpose: 'DEPOSIT',
        amount: '4500.00',
        currency: 'LKR',
        status: 'SUCCEEDED',
        attention: null,
        reference: 'PU-0042',
        created_at: '2026-12-23T04:30:00Z',
        customer: 'Nimali Perera',
      },
      {
        id: 'pi-2',
        number: 'PAY-000002',
        provider: 'LANKAQR',
        purpose: 'POS_SALE',
        amount: '2450.00',
        currency: 'LKR',
        status: 'PENDING',
        attention: 'AMOUNT_MISMATCH',
        reference: 'FC-261224-004',
        created_at: '2026-12-24T04:30:00Z',
      },
    ],
    totals: { succeeded: '4500.00', awaiting_payout: '4500.00' },
  };
  const filter = { status: '', provider: '', purpose: '', attention: false, from: '', to: '', q: '' };

  it('lists payments with their state, totals and attention notes', () => {
    const html = render(<OnlinePayments />, 'FINANCE', (qc) => {
      qc.setQueryData(key('intents', filter), page);
      qc.setQueryData(key('payouts'), { items: [] });
    });
    expect(html).toContain('PAY-000001');
    expect(html).toContain('Order deposit PU-0042');
    expect(html).toContain('Paid');
    expect(html).toContain('Pending');
    expect(html).toContain('A notification reported another amount');
    expect(html).toContain('awaiting payout Rs. 4,500.00');
    expect(html).toContain('Record payout');
  });

  it('keeps payouts to Finance', () => {
    const html = render(<OnlinePayments />, 'SALES', (qc) => qc.setQueryData(key('intents', filter), page));
    expect(html).not.toContain('Record payout');
  });

  it("shows the till's card total for the day beside the batch form", () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-12-24T04:30:00Z'));
    const html = render(<CardSettlementsView />, 'FINANCE', (qc) => {
      qc.setQueryData([POS, 'registers'], { items: [{ id: 'r1', code: 'FC', name: 'Front counter' }] });
      qc.setQueryData(key('card-preview', 'r1', '2026-12-24'), {
        register: { id: 'r1', code: 'FC', name: 'Front counter' },
        business_date: '2026-12-24',
        till_total: '12500.00',
        till_count: 4,
        terminals: ['TID1'],
        current: null,
      });
      qc.setQueryData(key('cards', 'r1'), {
        items: [
          {
            id: 'c1',
            number: 'CS-000001',
            register_code: 'FC',
            register_name: 'Front counter',
            business_date: '2026-12-23',
            terminal_id: 'TID1',
            batch_number: 'B0007',
            batch_total: '8000.00',
            batch_count: 3,
            till_total: '8000.00',
            till_count: 3,
            difference: '0.00',
            status: 'MATCHED',
            recorded_at: '2026-12-23T16:00:00Z',
          },
        ],
      });
    });
    expect(html).toContain(
      'Till card payments: <strong>Rs. 12,500.00</strong> in 4 payments · terminals TID1',
    );
    expect(html).toContain('TID1 · B0007');
    expect(html).toContain('Matched');
    expect(html).toContain('Record batch');
  });

  it('checks a batch like the server and asks for a note on a difference', () => {
    const ok = {
      terminalId: 'TID1',
      batchNumber: 'B0008',
      total: '12500.00',
      count: '4',
      differs: false,
      note: '',
    };
    expect(batchProblem(ok)).toBe('');
    expect(batchProblem({ ...ok, terminalId: '' })).toContain('terminal ID');
    expect(batchProblem({ ...ok, total: '12,500' })).toContain('batch total');
    expect(batchProblem({ ...ok, differs: true })).toContain('note');
    expect(batchProblem({ ...ok, differs: true, note: 'Refund on terminal' })).toBe('');
  });
});

describe('the public payment page (V127)', () => {
  const view: PayView = {
    business: 'Choice Of Collection',
    description: 'Deposit for order PU-0042',
    payment_number: 'PAY-000001',
    order_id: 'pi-1',
    amount: '4500.00',
    currency: 'LKR',
    status: 'CREATED',
    expires_at: null,
    payable: true,
    sandbox: true,
    simulated: false,
    checkout_url: 'https://sandbox.payhere.lk/pay/checkout',
    fields: { merchant_id: '1211149', order_id: 'pi-1', amount: '4500.00', currency: 'LKR', hash: 'ABC' },
    payer_fields: ['first_name', 'email', 'country'],
  };
  const page = (v: PayView) =>
    renderToStaticMarkup(<PayDetails view={v} busy={false} onSimulate={() => {}} onPay={() => {}} />);

  it('reads only a well-formed token from the address fragment', () => {
    const token = 'a'.repeat(43);
    expect(parsePayToken(`#${token}`)).toBe(token);
    expect(parsePayToken('#short')).toBeNull();
    expect(parsePayToken('#' + 'a'.repeat(42) + '%27')).toBeNull();
    expect(parsePayToken('')).toBeNull();
  });

  it('posts the signed fields to PayHere with the payer details typed by the customer', () => {
    const html = page(view);
    expect(html).toContain('action="https://sandbox.payhere.lk/pay/checkout"');
    expect(html).toContain('name="hash" value="ABC"');
    expect(html).toContain('name="email"');
    expect(html).toContain('value="Sri Lanka"');
    expect(html).toContain('Test payment: no real money moves');
    expect(html).toContain('LKR 4,500.00');
    expect(html).not.toContain('card number');
  });

  it('offers simulated answers in the demo and says when the payment is closed', () => {
    const demo = page({ ...view, simulated: true, checkout_url: undefined, fields: undefined });
    expect(demo).toContain('Simulate a successful payment');
    expect(demo).not.toContain('<form');
    expect(page({ ...view, payable: false, status: 'SUCCEEDED' })).toContain(
      'This payment has been received',
    );
    expect(page({ ...view, payable: false, status: 'EXPIRED' })).toContain('Ask the shop for a new one');
  });
});
