import { renderToStaticMarkup } from 'react-dom/server';
import { beforeAll, describe, expect, it } from 'vitest';
import { MotionProvider } from '../../motion/motion';
import { emptyCart } from './cart';
import { completionFailure, loadTill, savePending, shiftRecoveryRequired } from './offline';
import { panelDialog } from './sale';
import { recoveryLink, recoveryReasonProblem, reportActions, shiftBlock } from './shiftRecovery';
import { CloseSession } from './TillActions';
import { SessionReportView } from './PosHistory';
import type { SessionReport } from './api';
import { SHOP_LOCALES, expectTranslated, loadShopLanguages } from '../i18n/shopTesting';

const stale = {
  session: { id: 's1', number: 'FC-S00007', business_date: '2026-12-17', cashier: 'Nimali' },
  session_stale: true,
  register_recovery_pending: false,
};

describe('earlier-day shift gating (TillView and My shift)', () => {
  it('sends a manager to recover another cashier’s shift', () => {
    expect(shiftBlock({ ...stale, session_is_mine: false }, true)).toEqual({
      title: 'Earlier-day shift',
      body: 'FC-S00007 from 2026-12-17 belongs to Nimali. Recover it before this register opens a new shift.',
      recover: true,
    });
  });

  it('never offers a manager the recovery of their own shift', () => {
    const block = shiftBlock({ ...stale, session_is_mine: true }, true);
    expect(block?.recover).toBe(false);
    expect(block?.body).toContain('Ask another POS manager');
  });

  it('tells a cashier to ask a manager', () => {
    const block = shiftBlock({ ...stale, session_is_mine: true }, false);
    expect(block).toMatchObject({ recover: false, title: 'Earlier-day shift' });
    expect(block?.body).toBe(
      'Ask a POS manager to recover FC-S00007 from 2026-12-17. The shift belongs to Nimali.',
    );
  });

  it('blocks opening while a recovery count awaits review, and says nothing otherwise', () => {
    const waiting = {
      session: null,
      session_is_mine: false,
      session_stale: false,
      register_recovery_pending: true,
    };
    expect(shiftBlock(waiting, true)).toMatchObject({ title: 'Recovery awaiting review', recover: false });
    expect(
      shiftBlock(
        { ...stale, session_stale: false, session_is_mine: false, register_recovery_pending: false },
        true,
      ),
    ).toBeNull();
  });

  it('keeps the till panels closed with their own reason while blocked', () => {
    expect(panelDialog('parked', { maySell: false, hasSession: true, blocked: true })).toEqual({
      problem: 'Selling stays paused until the shift is recovered.',
    });
    expect(panelDialog('shift', { maySell: false, hasSession: true, blocked: true })).toEqual({
      dialog: 'shift',
    });
  });

  it('links to the register’s earlier-day shifts with the shift open', () => {
    expect(recoveryLink('r1', 's1')).toEqual({
      tab: 'sessions',
      panel: null,
      shiftFilter: 'stale',
      shiftRegister: 'r1',
      shift: 's1',
    });
  });
});

describe('session history actions (PosHistory)', () => {
  const open = { session: { status: 'OPEN' } };

  it('offers recovery or review only when the server allows it', () => {
    expect(reportActions({ ...open, stale: true, can_recover: true, can_review: false }, true)).toEqual({
      recover: true,
      review: false,
      notice: null,
    });
    expect(reportActions({ session: { status: 'REVIEW' }, can_review: true }, true)).toEqual({
      recover: false,
      review: true,
      notice: null,
    });
  });

  it('explains to a manager why their own shift or count needs someone else', () => {
    expect(reportActions({ ...open, stale: true, can_recover: false, can_review: false }, true).notice).toBe(
      'Another manager must recover this shift.',
    );
    expect(reportActions({ session: { status: 'REVIEW' }, can_review: false }, true).notice).toBe(
      'Another manager must review this count.',
    );
    expect(
      reportActions({ ...open, stale: true, can_recover: false, can_review: false }, false).notice,
    ).toBeNull();
  });
});

describe('recovery count (TillActions)', () => {
  it('counts the reason in characters after trimming, as the server does', () => {
    expect(recoveryReasonProblem('   ')).toBe('Enter a recovery reason of at least five characters.');
    expect(recoveryReasonProblem(' late ')).toBe('Enter a recovery reason of at least five characters.');
    expect(recoveryReasonProblem('😀😀😀')).toBe('Enter a recovery reason of at least five characters.');
    expect(recoveryReasonProblem('😀😀😀😀😀')).toBeNull();
    expect(recoveryReasonProblem('Left open overnight')).toBeNull();
    expect(recoveryReasonProblem('x'.repeat(401))).toBe('Keep the recovery reason to 400 characters.');
  });

  it('asks for a recovery reason and shows no expected amount', () => {
    const html = renderToStaticMarkup(
      <MotionProvider>
        <CloseSession
          recovery
          sessionId="s1"
          methods={[
            { id: 'cash', type: 'CASH', name: 'Cash' },
            { id: 'card', type: 'CARD', name: 'Card' },
          ]}
          onClose={() => {}}
          onDone={() => {}}
        />
      </MotionProvider>,
    );
    expect(html).toContain('Recover earlier-day shift');
    expect(html).toContain('Recovery reason');
    expect(html).not.toContain('Expected');
  });
});

describe('midnight cut-over (offline completion)', () => {
  const stale409 = Object.assign(new Error('This shift belongs to a different business date.'), {
    status: 409,
    code: 'SHIFT_RECOVERY_REQUIRED',
  });

  it('recognises the stale-shift refusal so the till keeps the pending completion and cart', () => {
    expect(shiftRecoveryRequired(stale409)).toBe(true);
    expect(completionFailure(stale409)).toBe('recovery');
    const data = new Map<string, string>();
    const storage = {
      getItem: (k: string) => data.get(k) ?? null,
      setItem: (k: string, v: string) => void data.set(k, v),
    } as Storage;
    const pending = {
      key: 'k1',
      body: { sessionId: 's1' },
      total: '60.00',
      startedAt: '2026-12-17T23:59:00Z',
    };
    savePending('till', emptyCart(), pending, storage);
    // The till leaves storage untouched on 'recovery' (it clears the pending entry only on 'refused').
    expect(loadTill('till', storage).pending).toEqual(pending);
  });

  it('treats other refusals and network failures as before', () => {
    expect(shiftRecoveryRequired(Object.assign(new Error('Prices changed'), { status: 409 }))).toBe(false);
    expect(
      shiftRecoveryRequired(Object.assign(new Error('x'), { status: 400, code: 'SHIFT_RECOVERY_REQUIRED' })),
    ).toBe(false);
    expect(shiftRecoveryRequired(new TypeError('Failed to fetch'))).toBe(false);
    expect(completionFailure(new TypeError('Failed to fetch'))).toBe('uncertain');
    expect(completionFailure(Object.assign(new Error('Prices changed'), { status: 409 }))).toBe('refused');
  });
});

describe('closing a shift in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  const methods = [
    { id: 'cash', type: 'CASH', name: 'Cash' },
    { id: 'card', type: 'CARD', name: 'Card' },
  ];

  const report = (kind: 'X' | 'Z'): SessionReport => ({
    kind,
    blind: kind === 'X',
    can_review: true,
    session: {
      business_date: '2026-12-26',
      status: kind === 'X' ? 'OPEN' : 'REVIEW',
      cashier: 'Nadeesha',
      opening_float: 5000,
      expected_cash: 25000,
      counted_cash: 24900,
      variance: -100,
      close_note: 'Counted twice',
      review_note: null,
      recovery_reason: null,
      close_posting_date: '2026-12-26',
      handover_from_number: 'FC-S0006',
      counted_by_name: 'Nadeesha',
      reviewed_by_name: null,
    },
    sales: {
      completed: 42,
      total_amount: 52000,
      discount_total: 800,
      tax_amount: 0,
      voided: 1,
      voided_amount: 450,
      cost_amount: 30000,
    },
    returns: { returns: 1, returned_amount: 118 },
    cash: { cash_in: 0, cash_out: 1000, no_sales: 1 },
    voids: { events: 2, amount: 300 },
    parked: 1,
    offline: { sales: 3, amount: 1800, settled_after_count: 1, waiting: 0, held: 0, to_review: 1 },
    methods: [
      {
        name: 'Cash',
        taken: 40000,
        refunded: 118,
        net: 39882,
        expected: 25000,
        counted: 24900,
        variance: -100,
      },
    ],
    tax: [{ code: 'VAT-STD', net_amount: 1000, tax_amount: 180 }],
    overrides: [{ action: 'NO_SALE', used: 1 }],
  });

  it.each(SHOP_LOCALES)('%s: the X and Z reports have no English left', async (locale) => {
    for (const kind of ['X', 'Z'] as const)
      await expectTranslated(
        locale,
        <SessionReportView report={report(kind)} />,
        (node) => renderToStaticMarkup(<MotionProvider>{node}</MotionProvider>),
        report(kind),
      );
  });

  it.each(SHOP_LOCALES)('%s: the close and the recovery count have no English left', async (locale) => {
    for (const recovery of [false, true])
      await expectTranslated(
        locale,
        <CloseSession
          recovery={recovery}
          sessionId="s1"
          methods={methods}
          onClose={() => {}}
          onDone={() => {}}
        />,
        (node) => renderToStaticMarkup(<MotionProvider>{node}</MotionProvider>),
        methods,
      );
  });
});
