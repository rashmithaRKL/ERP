import { renderToStaticMarkup } from 'react-dom/server';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import { request } from '../../lib/api';
import { MotionProvider } from '../../motion/motion';
import { OVERRIDE_LABELS } from './api';
import { addToCart, emptyCart, updateLine } from './cart';
import type { CartLine, Entry } from './cart';
import {
  CART_LINE_KEY,
  noSaleRequirement,
  noSaleNeedsApproval,
  pendingReturnApproval,
  quantityCommit,
  quantityReduction,
  registerControls,
  returnBody,
  submitReturn,
  tenderRequirement,
  voidBody,
  voidLimit,
  voidRequirement,
  withApproval,
} from './controls';
import type { Ask, ReturnQuote } from './controls';
import { VoidDialog } from './VoidDialog';
import { SHOP_LOCALES, expectTranslated, loadShopLanguages } from '../i18n/shopTesting';

const line = (quantity: string): CartLine => ({
  key: 'l1',
  itemId: 'item-1',
  chargeCode: null,
  unit: 'pcs',
  description: 'Tea bun',
  sku: 'BUN',
  quantity,
  listPrice: '100.00',
  unitPrice: null,
  openPrice: false,
  minPrice: null,
  maxPrice: null,
  discountPct: null,
  discountAmount: null,
});

const entry: Entry = {
  itemId: 'item-1',
  chargeCode: null,
  unit: 'pcs',
  description: 'Tea bun',
  sku: 'BUN',
  unitPrice: '100.00',
  openPrice: false,
};

/** A fake API: the CSRF token, then one response per write, recording each write's body. */
function fakeApi(...responses: { status: number; body: unknown }[]) {
  const writes: { url: string; body: Record<string, unknown>; key: string }[] = [];
  const fetch = vi.fn(async (url: string, init?: RequestInit) => {
    if (url === '/api/auth/csrf')
      return new Response(JSON.stringify({ headerName: 'X-CSRF', token: 't' }), { status: 200 });
    const headers = init?.headers as Record<string, string>;
    writes.push({ url, body: JSON.parse(String(init?.body)), key: headers['Idempotency-Key'] });
    const next = responses.shift() ?? { status: 200, body: {} };
    return new Response(JSON.stringify(next.body), { status: next.status });
  });
  vi.stubGlobal('fetch', fetch);
  return writes;
}

const overrideRequired = {
  status: 409,
  body: { code: 'OVERRIDE_REQUIRED', message: 'A supervisor must approve this void.' },
};

afterEach(() => vi.unstubAllGlobals());

describe('quantity reductions are voids (V99)', () => {
  it('logs a reduction below the line quantity and lets an increase through', () => {
    expect(quantityCommit('3', '2')).toEqual({ kind: 'REDUCE', quantity: '2' });
    expect(quantityCommit('2', '3')).toEqual({ kind: 'INCREASE', quantity: '3' });
    expect(quantityCommit('3', '3.000')).toEqual({ kind: 'NONE' });
    expect(quantityCommit('3', '0')).toEqual({ kind: 'REMOVE' });
    expect(quantityCommit('3', '')).toEqual({ kind: 'NONE' });
    expect(quantityCommit('3', '1.2345678')).toEqual({ kind: 'NONE' });
  });

  it('measures every reduction from the committed quantity, so increasing back is free but lowering again logs again', () => {
    let quantity = '3';
    const voids: string[] = [];
    for (const typed of ['2', '3', '2', '2.5']) {
      const next = quantityCommit(quantity, typed);
      if (next.kind === 'REDUCE') voids.push(quantityReduction(quantity, next.quantity, 0n)!.removed);
      if (next.kind === 'REDUCE' || next.kind === 'INCREASE') quantity = next.quantity;
    }
    expect(voids).toEqual(['1', '1']);
    expect(quantity).toBe('2.5');
  });

  it('values the units removed as their share of the line, rounded half up', () => {
    expect(quantityReduction('3', '2', 30000n)).toEqual({ removed: '1', amount: '100.00' });
    expect(quantityReduction('3', '1', 10000n)).toEqual({ removed: '2', amount: '66.67' });
    expect(quantityReduction('1.5', '0.25', 15000n)).toEqual({ removed: '1.25', amount: '125.00' });
    expect(quantityReduction('2', '3', 20000n)).toBeNull();
  });

  it('sends QUANTITY with the units removed, LINE with the whole line and CART for the sale', () => {
    expect(
      voidBody(
        's1',
        'c1',
        { kind: 'QUANTITY', line: line('3'), quantity: '1' },
        '200.00',
        'Scanned too many',
      ),
    ).toEqual({
      sessionId: 's1',
      cartId: 'c1',
      lineKey: 'l1',
      kind: 'QUANTITY',
      description: 'Tea bun',
      quantity: '2',
      amount: '200.00',
      reason: 'Scanned too many',
    });
    expect(voidBody('s1', 'c1', { kind: 'LINE', line: line('3') }, '300.00', 'Damaged item')).toMatchObject({
      cartId: 'c1',
      lineKey: 'l1',
      kind: 'LINE',
      quantity: '3',
    });
    expect(voidBody('s1', 'c1', { kind: 'CART' }, '900.00', 'Customer left')).toMatchObject({
      cartId: 'c1',
      lineKey: CART_LINE_KEY,
      kind: 'CART',
      quantity: null,
    });
  });

  it('shows what is removed and one-tap reasons in the void dialog', () => {
    const html = renderToStaticMarkup(
      <MotionProvider>
        <VoidDialog
          draft={{ kind: 'QUANTITY', line: line('3'), quantity: '1' }}
          sessionId="s1"
          cartId="c1"
          registerId="r1"
          amount="200.00"
          limit="500.00"
          onClose={() => {}}
          onDone={() => {}}
        />
      </MotionProvider>,
    );
    expect(html).toContain('Lower Tea bun to 1');
    expect(html).toContain('2 pcs removed');
    expect(html).toContain('Rs. 200.00');
    expect(html).toContain('Voids of Rs. 500.00 or more');
    expect(html).toContain('<legend>Reason</legend>');
    expect(html).toContain('Scanned too many');
    expect(html).toContain('Keep item');
  });
});

describe('void approval (V99)', () => {
  it('asks for VOID_LINE after a 409, retries with overrideId and changes the cart only after the void is logged', async () => {
    const writes = fakeApi(overrideRequired, { status: 200, body: { id: 'v1' } });
    const body = voidBody('s1', 'c1', { kind: 'LINE', line: line('3') }, '750.00', 'Damaged item');
    const asked: unknown[] = [];
    let cartChanged = false;
    const ask: Ask = async (requirement) => {
      asked.push(requirement);
      expect(cartChanged).toBe(false);
      return { id: 'ov-1', action: requirement.action, subject: requirement.subject, amount: '750.00' };
    };
    const sent = await withApproval(
      (overrideId) =>
        request(
          '/pos/voids',
          overrideId ? { ...body, overrideId } : body,
          overrideId ? 'retry-key-1' : 'first-key-1',
        ),
      voidRequirement('s1', 'c1', 'l1', '750.00'),
      ask,
    );
    if (sent) cartChanged = true;
    expect(asked).toEqual([
      expect.objectContaining({ action: 'VOID_LINE', subject: 's1:c1:l1', amount: '750.00' }),
    ]);
    expect(writes).toHaveLength(2);
    expect(writes[0].body.overrideId).toBeUndefined();
    expect(writes[1].body).toMatchObject({ kind: 'LINE', amount: '750.00', overrideId: 'ov-1' });
    expect(writes[1].key).toBe('retry-key-1');
    expect(cartChanged).toBe(true);
  });

  it('changes nothing when the supervisor approval is cancelled', async () => {
    const writes = fakeApi(overrideRequired);
    const sent = await withApproval(
      (overrideId) => request('/pos/voids', { kind: 'CART', overrideId }, 'first-key-1'),
      voidRequirement('s1', 'c1', '*', '900.00'),
      async () => null,
    );
    expect(sent).toBeNull();
    expect(writes).toHaveLength(1);
  });

  it('passes any other refusal through without asking', async () => {
    fakeApi({ status: 409, body: { code: 'CONFLICT', message: 'The session is closed.' } });
    const ask = vi.fn<Ask>();
    await expect(
      withApproval(
        () => request('/pos/voids', {}, 'first-key-1'),
        voidRequirement('s1', 'c1', 'l1', '1.00'),
        ask,
      ),
    ).rejects.toThrow('The session is closed.');
    expect(ask).not.toHaveBeenCalled();
  });
});

describe('void approval bound to the server subject (V99)', () => {
  it('asks with exactly the server subject and amount of the 409 and retries with the overrideId', async () => {
    const writes = fakeApi(
      {
        status: 409,
        body: {
          code: 'OVERRIDE_REQUIRED',
          message: 'Approval needed',
          action: 'VOID_LINE',
          subject: 's1:c1:l1',
          amount: '640.00',
        },
      },
      { status: 200, body: { id: 'v1' } },
    );
    const body = voidBody('s1', 'c1', { kind: 'QUANTITY', line: line('3'), quantity: '2' }, '100.00', 'Oops');
    const ask = vi.fn<Ask>(async (r) => ({
      id: 'ov-9',
      action: r.action,
      subject: r.subject,
      amount: '640.00',
    }));
    await withApproval(
      (overrideId) => request('/pos/voids', overrideId ? { ...body, overrideId } : body, 'k'),
      voidRequirement('s1', 'c1', 'l1', '100.00'),
      ask,
    );
    expect(ask).toHaveBeenCalledWith(
      expect.objectContaining({ action: 'VOID_LINE', subject: 's1:c1:l1', amount: '640.00' }),
    );
    expect(writes[1].body).toMatchObject({ cartId: 'c1', lineKey: 'l1', overrideId: 'ov-9' });
  });
});

describe('cart id and line key (V99)', () => {
  it('creates one cartId per cart, keeps it across edits and renews it for each new cart', () => {
    const first = emptyCart();
    expect(first.cartId).toMatch(/^[A-Za-z0-9:_*-]{1,64}$/);
    const edited = updateLine(addToCart(first, entry), first.lines[0]?.key ?? '', {});
    expect(edited.cartId).toBe(first.cartId);
    expect(emptyCart().cartId).not.toBe(first.cartId);
  });

  it('keeps a line key stable when the quantity changes', () => {
    const cart = addToCart(emptyCart(), entry);
    const key = cart.lines[0].key;
    const again = addToCart(cart, entry, '2');
    const lowered = updateLine(again, key, { quantity: '1' });
    expect(again.lines[0].key).toBe(key);
    expect(lowered.lines[0].key).toBe(key);
    expect(key).toMatch(/^[A-Za-z0-9:_*-]{1,64}$/);
  });
});

describe('no-sale approval (V99)', () => {
  const noSale = (upfront: boolean, ask: Ask) =>
    withApproval(
      (overrideId) =>
        request(
          '/pos/sessions/s1/cash',
          { kind: 'NO_SALE', amount: '0', reason: 'Change for float', overrideId },
          'no-sale-key',
        ),
      noSaleRequirement('s1'),
      ask,
      upfront,
    );

  it('asks for NO_SALE before posting when the register requires it', async () => {
    const writes = fakeApi({ status: 200, body: { number: 'NS-1' } });
    const ask = vi.fn<Ask>(async (r) => {
      expect(writes).toHaveLength(0);
      return { id: 'ov-ns', action: r.action, subject: r.subject, amount: '0' };
    });
    const register = { no_sale_requires_approval: true };
    const sent = await noSale(noSaleNeedsApproval(register), ask);
    expect(ask).toHaveBeenCalledWith(
      expect.objectContaining({ action: 'NO_SALE', subject: 's1:NO_SALE', amount: '0' }),
    );
    expect(writes).toHaveLength(1);
    expect(writes[0].body.overrideId).toBe('ov-ns');
    expect(sent?.result).toEqual({ number: 'NS-1' });
  });

  it('does not prompt when the register lets cashiers open the drawer', async () => {
    const writes = fakeApi({ status: 200, body: { number: 'NS-2' } });
    const ask = vi.fn<Ask>();
    await noSale(noSaleNeedsApproval({ no_sale_requires_approval: false }), ask);
    expect(ask).not.toHaveBeenCalled();
    expect(writes[0].body.overrideId).toBeUndefined();
  });

  it('asks after a 409 when the setting changed since the till loaded', async () => {
    const writes = fakeApi(overrideRequired, { status: 200, body: { number: 'NS-3' } });
    const ask = vi.fn<Ask>(async (r) => ({
      id: 'ov-late',
      action: r.action,
      subject: r.subject,
      amount: '0',
    }));
    const sent = await noSale(false, ask);
    expect(ask).toHaveBeenCalledTimes(1);
    expect(writes.map((w) => w.body.overrideId)).toEqual([undefined, 'ov-late']);
    expect(sent?.result).toEqual({ number: 'NS-3' });
  });

  it('treats a register without the setting as needing a supervisor (the default)', () => {
    expect(noSaleNeedsApproval({})).toBe(true);
    expect(noSaleNeedsApproval(null)).toBe(true);
  });
});

describe('returns above the cash taken (V99)', () => {
  const approvalReq = {
    action: 'RETURN_WITH_RECEIPT',
    subject: 'sale-1',
    amount: '1500.00',
    reason: 'Refund approval',
  };
  const tenderReq = (amount: string) => ({
    action: 'REFUND_TENDER_CHANGE',
    subject: 'sale-1',
    amount,
    reason: 'a cash refund is more than the receipt can still refund in cash',
  });
  const draft = { sessionId: 's1', saleId: 'sale-1', reason: 'Wrong size', lines: [{ saleLineId: 'l1' }] };
  const granted = (id: string, action: string, amount: string) => ({ id, action, subject: 'sale-1', amount });
  const submit = (
    refunds: { methodId: string; amount: string }[],
    ask: Ask,
    tenderApproval: ReturnType<typeof granted> | null = null,
  ) =>
    submitReturn({
      draft,
      refunds,
      approval: granted('ov-1', 'RETURN_WITH_RECEIPT', '1500.00'),
      tenderApproval,
      quote: (body) => request<ReturnQuote>('/pos/returns/quote', body),
      post: (body) => request('/pos/returns', body, 'return-key-1'),
      ask,
    });

  it('asks only for the refund approval before the refund is chosen', () => {
    // The first quote has no refunds, so the server assumes all cash; the cash approval waits for the real refunds.
    const quote: ReturnQuote = {
      total_amount: '1500.00',
      cash_refundable: '1000.00',
      approval: approvalReq,
      tender_approval: tenderReq('500.00'),
    };
    expect(pendingReturnApproval(quote, null)).toEqual(approvalReq);
    expect(pendingReturnApproval(quote, granted('ov-1', 'RETURN_WITH_RECEIPT', '1500.00'))).toBeNull();
    expect(
      pendingReturnApproval({ total_amount: '400.00', tender_approval: tenderReq('1.00') }, null),
    ).toBeNull();
  });

  it('quotes the chosen refunds again and asks for exactly the cash above the cash taken', async () => {
    const writes = fakeApi(
      {
        status: 200,
        body: { total_amount: '1500.00', cash_refundable: '1000.00', tender_approval: tenderReq('200.00') },
      },
      { status: 200, body: { return: { id: 'r1' } } },
    );
    const ask = vi.fn<Ask>(async (r) => granted('ov-2', r.action, '200.00'));
    const refunds = [
      { methodId: 'cash', amount: '1200.00' },
      { methodId: 'card', amount: '300.00' },
    ];
    const sent = await submit(refunds, ask);
    expect(writes[0]).toMatchObject({
      url: '/api/pos/returns/quote',
      body: { sessionId: 's1', saleId: 'sale-1', lines: [{ saleLineId: 'l1' }], refunds },
    });
    expect(writes[0].body.reason).toBeUndefined();
    expect(ask).toHaveBeenCalledWith(
      expect.objectContaining({ action: 'REFUND_TENDER_CHANGE', amount: '200.00' }),
    );
    expect(writes[1].body).toMatchObject({ overrideId: 'ov-1', tenderOverrideId: 'ov-2', refunds });
    expect(sent?.result).toEqual({ return: { id: 'r1' } });
  });

  it('needs no cash approval when the refund goes back to the card', async () => {
    const writes = fakeApi(
      { status: 200, body: { total_amount: '1500.00', cash_refundable: '0.00' } },
      { status: 200, body: { return: { id: 'r2' } } },
    );
    const ask = vi.fn<Ask>();
    await submit([{ methodId: 'card', amount: '1500.00' }], ask);
    expect(ask).not.toHaveBeenCalled();
    expect(writes[1].body.tenderOverrideId).toBeUndefined();
  });

  it('reuses a granted cash approval that still matches, and asks again when the cash changed', async () => {
    const ask = vi.fn<Ask>();
    const writes = fakeApi(
      { status: 200, body: { total_amount: '1500.00', tender_approval: tenderReq('500.00') } },
      { status: 200, body: {} },
    );
    await submit(
      [{ methodId: 'cash', amount: '1500.00' }],
      ask,
      granted('ov-2', 'REFUND_TENDER_CHANGE', '500.00'),
    );
    expect(ask).not.toHaveBeenCalled();
    expect(writes[1].body.tenderOverrideId).toBe('ov-2');

    fakeApi({ status: 200, body: { total_amount: '1500.00', tender_approval: tenderReq('300.00') } });
    const cancel = vi.fn<Ask>(async () => null);
    const sent = await submit(
      [{ methodId: 'cash', amount: '1300.00' }],
      cancel,
      granted('ov-2', 'REFUND_TENDER_CHANGE', '500.00'),
    );
    expect(cancel).toHaveBeenCalledWith(expect.objectContaining({ amount: '300.00' }));
    expect(sent).toBeNull();
  });

  it('posts a return without a receipt with no second quote', async () => {
    const writes = fakeApi({ status: 200, body: {} });
    await submitReturn({
      draft: { sessionId: 's1', lines: [] },
      refunds: [{ methodId: 'cash', amount: '100.00' }],
      approval: null,
      tenderApproval: null,
      quote: (body) => request<ReturnQuote>('/pos/returns/quote', body),
      post: (body) => request('/pos/returns', body, 'return-key-2'),
      ask: vi.fn<Ask>(),
    });
    expect(writes.map((w) => w.url)).toEqual(['/api/pos/returns']);
  });

  it('fills the contract action and subject when the server leaves them out', () => {
    expect(
      tenderRequirement({ total_amount: '400.00', tender_approval: { amount: '150.00' } as never }, 'sale-9'),
    ).toEqual(
      expect.objectContaining({ action: 'REFUND_TENDER_CHANGE', subject: 'sale-9', amount: '150.00' }),
    );
    expect(tenderRequirement({ total_amount: '400.00' }, 'sale-9')).toBeNull();
  });

  it('sends overrideId and tenderOverrideId with the refunds', () => {
    const body = returnBody(
      draft,
      [{ methodId: 'cash', amount: '1500.00', reference: null }],
      granted('ov-1', 'RETURN_WITH_RECEIPT', '1500.00'),
      granted('ov-2', 'REFUND_TENDER_CHANGE', '500.00'),
    );
    expect(body).toMatchObject({ overrideId: 'ov-1', tenderOverrideId: 'ov-2', saleId: 'sale-1' });
    expect(body.refunds).toHaveLength(1);
  });
});

describe('register control settings (V99)', () => {
  it('always sends voidApprovalAmount: the current value when untouched', () => {
    const form = new FormData();
    form.set('voidApproval', '2500.00');
    expect(registerControls(form)).toHaveProperty('voidApprovalAmount', '2500.00');
  });

  it('maps the void approval amount and the no-sale switch', () => {
    const form = new FormData();
    form.set('voidApproval', ' 500.00 ');
    form.set('noSaleApproval', 'on');
    expect(registerControls(form)).toEqual({ voidApprovalAmount: '500.00', noSaleRequiresApproval: true });
  });

  it('sends null for an empty amount (never) and false for an unticked switch', () => {
    const form = new FormData();
    form.set('voidApproval', '');
    expect(registerControls(form)).toEqual({ voidApprovalAmount: null, noSaleRequiresApproval: false });
  });

  it('reads the current values from the register row', () => {
    expect(voidLimit({ void_approval_amount: 2500 })).toBe('2500.00');
    expect(voidLimit({ void_approval_amount: null })).toBe('');
  });

  it('names the new approvals wherever approvals are listed', () => {
    expect(OVERRIDE_LABELS.VOID_LINE).toBe('Line void');
    expect(OVERRIDE_LABELS.NO_SALE).toBe('No-sale');
    expect(OVERRIDE_LABELS.REFUND_TENDER_CHANGE).toBe('Cash refund above cash taken');
  });
});

describe('the void dialog in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  it.each(SHOP_LOCALES)(
    '%s: what is removed, the reasons and the approval have no English left',
    async (locale) => {
      for (const draft of [
        { kind: 'QUANTITY' as const, line: line('3'), quantity: '1' },
        { kind: 'LINE' as const, line: line('3') },
        { kind: 'CART' as const },
      ])
        await expectTranslated(
          locale,
          <VoidDialog
            draft={draft}
            sessionId="s1"
            cartId="c1"
            registerId="r1"
            amount="200.00"
            limit="100.00"
            onClose={() => {}}
            onDone={() => {}}
          />,
          (node) => renderToStaticMarkup(<MotionProvider>{node}</MotionProvider>),
          line('3'),
        );
    },
  );
});
