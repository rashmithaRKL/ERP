import { describe, expect, it } from 'vitest';
import { addToCart, emptyCart } from '../cart';
import type { Cart, TenderDraft } from '../cart';
import { receiptHtml } from '../receipt';
import {
  lastUsedNumber,
  needsBlock,
  nextOfflineNumber,
  offlineCartProblem,
  offlineLookup,
  offlineMethods,
  offlineQuote,
  offlineReceipt,
  offlineTenderProblem,
  packAge,
  packProblem,
  remainingNumbers,
  searchPack,
} from './core';
import type { OfflineBlock, OfflinePack, QueuedSale } from './core';
import { checkUnlock, makeUnlock, unlockCodeProblem } from './pin';
import { memoryTillStore, tillKeys } from './store';
import {
  connected,
  failureEvent,
  nextConnectivity,
  queuedSales,
  retryRejected,
  syncMessage,
  syncQueue,
  unreachable,
  withTimeout,
} from './sync';
import type { ImportResult } from './sync';

const NOW = Date.parse('2026-12-25T10:00:00Z');
const block: OfflineBlock = { id: 'b1', first_no: 201, last_no: 400, last_used_no: null, prefix: 'FC-O-' };

function pack(overrides: Partial<OfflinePack> = {}): OfflinePack {
  return {
    version: 'v1',
    generated_at: '2026-12-25T09:58:00Z',
    expires_at: '2026-12-26T09:58:00Z',
    saved_at: '2026-12-25T09:58:00Z',
    cashier: { id: 'u1', name: 'Nimali' },
    register: {
      id: 'r1',
      code: 'FC',
      name: 'Front counter',
      prices_include_tax: true,
      max_discount_pct: '10',
    },
    session: { id: 's1', number: 'S-1' },
    business_date: '2026-12-25',
    methods: [
      { id: 'm-cash', type: 'CASH', name: 'Cash' },
      { id: 'm-card', type: 'CARD', name: 'Card' },
      { id: 'm-bank', type: 'BANK', name: 'Bank transfer' },
    ],
    items: [
      {
        id: 'bun',
        item_id: 'bun',
        unit: 'pcs',
        sku: 'BUN',
        name: 'Fish bun',
        unit_price: '120.00',
        tax_code: 'VAT',
        tax_rate: '18.0000',
        availability: 'AVAILABLE',
        barcodes: [{ barcode: '4790001', unit: 'pcs' }] as never,
      },
      {
        id: 'cake',
        item_id: 'cake',
        unit: 'pcs',
        sku: 'CAKE',
        name: 'Wedding cake',
        unit_price: '9000',
        availability: 'MADE_TO_ORDER',
      },
      {
        id: 'gateau',
        item_id: 'gateau',
        unit: 'pcs',
        sku: 'GT',
        name: 'Gateau',
        unit_price: '3000',
        tax_rate: '0',
      },
    ],
    units: [
      { item_id: 'gateau', serial: '2900000000017' },
      { item_id: 'gateau', serial: '2900000000024' },
    ],
    block,
    block_size: 200,
    ...overrides,
  };
}

const bun = {
  itemId: 'bun',
  chargeCode: null,
  unit: 'pcs',
  description: 'Fish bun',
  sku: 'BUN',
  unitPrice: '120.00',
  openPrice: false,
};

function cartOf(quantity = '3'): Cart {
  return addToCart(emptyCart(), bun, quantity);
}

function tender(type: string, amount: string, approvalCode = ''): TenderDraft {
  return {
    key: type,
    methodId: `m-${type.toLowerCase()}`,
    type: type as TenderDraft['type'],
    name: type,
    referenceRequired: false,
    amount,
    reference: '',
    cardLast4: '',
    approvalCode,
  };
}

function queued(no: number, key = `key-${no}`): QueuedSale {
  return {
    key,
    offlineNo: no,
    number: `FC-O-${String(no).padStart(6, '0')}`,
    total: '360.00',
    soldAt: '2026-12-25T10:00:00Z',
    state: 'queued',
    body: { offlineNo: no } as never,
    receipt: {} as never,
  };
}

const alice = { tenantId: 'cakerbakers', userId: 'alice' };
const bob = { tenantId: 'cakerbakers', userId: 'bob' };

describe('offline pack', () => {
  it('says how old the pack is', () => {
    expect(packAge('2026-12-25T09:59:40Z', NOW)).toBe('updated just now');
    expect(packAge('2026-12-25T09:58:00Z', NOW)).toBe('updated 2 min ago');
    expect(packAge('2026-12-25T07:00:00Z', NOW)).toBe('updated 3 h ago');
    expect(packAge(undefined, NOW)).toBe('not downloaded');
  });

  it('sells offline only on a fresh pack of the same shift with numbers left', () => {
    expect(packProblem(pack(), 's1', 200, NOW)).toBe('');
    expect(packProblem(null, 's1', 0, NOW)).toMatch(/no offline pack/);
    expect(packProblem(pack(), 's2', 200, NOW)).toMatch(/another shift/);
    expect(packProblem(pack({ expires_at: '2026-12-25T09:00:00Z' }), 's1', 200, NOW)).toMatch(/expired/);
    expect(packProblem(pack({ block: null }), 's1', 0, NOW)).toMatch(/No offline receipt numbers/);
    expect(packProblem(pack(), 's1', 400, NOW)).toMatch(/used all its offline receipt numbers/);
  });
});

describe('offline receipt numbers', () => {
  it('numbers from the block in order and stops when it is used up', () => {
    expect(nextOfflineNumber(block, lastUsedNumber(block, 0))).toEqual({ no: 201, number: 'FC-O-000201' });
    expect(nextOfflineNumber(block, 201)).toEqual({ no: 202, number: 'FC-O-000202' });
    expect(nextOfflineNumber(block, 399)?.number).toBe('FC-O-000400');
    expect(nextOfflineNumber(block, 400)).toBeNull();
  });

  it('continues after the last number the server recorded, never reusing one', () => {
    const reported = { ...block, last_used_no: 230 };
    expect(lastUsedNumber(reported, 0)).toBe(230);
    expect(lastUsedNumber(reported, 240)).toBe(240);
    expect(nextOfflineNumber(reported, lastUsedNumber(reported, 0))?.no).toBe(231);
  });

  it('asks for a new block when none is left or fewer than 50 numbers remain', () => {
    expect(needsBlock(null, 0)).toBe(true);
    expect(remainingNumbers(block, 200)).toBe(200);
    expect(needsBlock(block, 300)).toBe(false);
    expect(needsBlock(block, 351)).toBe(true);
  });
});

describe('what works offline', () => {
  it('takes cash, and card only with the terminal approval code', () => {
    expect(offlineMethods(pack().methods).map((m) => m.type)).toEqual(['CASH', 'CARD']);
    expect(offlineTenderProblem([tender('CASH', '400')])).toBe('');
    expect(offlineTenderProblem([tender('CARD', '360')])).toMatch(/approval code/);
    expect(offlineTenderProblem([tender('CARD', '360', 'AB12')])).toBe('');
    expect(offlineTenderProblem([tender('BANK', '360')])).toMatch(/cash or card only/);
    expect(offlineTenderProblem([tender('ON_ACCOUNT', '360')])).toMatch(/cash or card only/);
  });

  it('refuses named customers, cake orders, overrides and discounts above the limit', () => {
    const p = pack();
    expect(offlineCartProblem(cartOf(), p)).toBe('');
    expect(offlineCartProblem({ ...cartOf(), customerId: 'c1' }, p)).toMatch(/walk-in/);
    expect(offlineCartProblem({ ...cartOf(), exchangeReturnId: 'r1' }, p)).toMatch(/Exchanges/);
    const cake = addToCart(emptyCart(), { ...bun, itemId: 'cake', sku: 'CAKE', description: 'Wedding cake' });
    expect(offlineCartProblem(cake, p)).toMatch(/made to order/);
    const override = cartOf();
    override.lines[0] = { ...override.lines[0], unitPrice: '100.00' };
    expect(offlineCartProblem(override, p)).toMatch(/supervisor/);
    const within = cartOf();
    within.lines[0] = { ...within.lines[0], discountPct: '10' };
    expect(offlineCartProblem(within, p)).toBe('');
    const above = cartOf();
    above.lines[0] = { ...above.lines[0], discountPct: '15' };
    expect(offlineCartProblem(above, p)).toMatch(/above 10.00%/);
    expect(offlineCartProblem({ ...cartOf(), saleDiscountAmount: '100' }, p)).toMatch(/supervisor/);
  });
});

describe('offline price', () => {
  it('charges the estimate where prices include tax and adds the tax where they do not', () => {
    const inclusive = offlineQuote(cartOf(), pack());
    expect(inclusive.total).toBe(36000n);
    expect(inclusive.lines[0]).toMatchObject({ price: '120.00', taxCode: 'VAT' });
    const exclusive = offlineQuote(
      cartOf(),
      pack({ register: { ...pack().register, prices_include_tax: false } }),
    );
    expect(exclusive.tax).toBe(6480n);
    expect(exclusive.total).toBe(42480n);
  });

  it('finds items by barcode, SKU and unit code, and sells each unit code once per device', () => {
    const p = pack();
    expect(offlineLookup(p, '4790001', [])).toMatchObject({ row: { item_id: 'bun' } });
    expect(offlineLookup(p, 'bun', [])).toMatchObject({ row: { item_id: 'bun' } });
    expect(offlineLookup(p, '2900000000017', [])).toMatchObject({ unitSerial: '2900000000017' });
    expect(offlineLookup(p, '2900000000017', ['2900000000017'])).toMatchObject({ status: 409 });
    expect(offlineLookup(p, 'nothing', [])).toMatchObject({ status: 404 });
    expect(searchPack(p.items, 'gat').map((i) => i.item_id)).toEqual(['gateau']);
  });

  it('prints an offline receipt marked to sync', () => {
    const cart = cartOf();
    const receipt = offlineReceipt(
      pack(),
      cart,
      offlineQuote(cart, pack()),
      [tender('CASH', '400')],
      'FC-O-000201',
      '2026-12-25T10:00:00Z',
    );
    expect(receipt.sale.change_amount).toBe('40.00');
    const html = receiptHtml(receipt);
    expect(html).toContain('OFFLINE SALE · WILL SYNC');
    expect(html).toContain('FC-O-000201');
  });
});

describe('switching to offline', () => {
  it('goes offline when the browser does or when the server stops answering', () => {
    let state = { browserOnline: true, serverReachable: true };
    expect(connected(state)).toBe(true);
    state = nextConnectivity(state, 'fail');
    expect(connected(state)).toBe(false);
    state = nextConnectivity(state, 'reached');
    expect(connected(state)).toBe(true);
    state = nextConnectivity(state, 'offline');
    expect(connected(state)).toBe(false);
    expect(connected(nextConnectivity(state, 'online'))).toBe(true);
  });

  it('treats a failed fetch, a gateway failure and a timeout as unreachable, not a refusal', async () => {
    expect(unreachable(new TypeError('Failed to fetch'))).toBe(true);
    expect(unreachable({ status: 503 })).toBe(true);
    expect(unreachable({ status: 409 })).toBe(false);
    const timedOut = await withTimeout(new Promise(() => undefined), 5).catch((e: unknown) => e);
    expect(unreachable(timedOut)).toBe(true);
  });
});

describe('V126 selling through a shop server', () => {
  it('stays offline while the shop server answers for its unreachable cloud', () => {
    let state = nextConnectivity({ browserOnline: true, serverReachable: true }, 'shop');
    expect(connected(state)).toBe(false);
    expect(state.shop).toBe(true);
    // The shop server's own 503 means "cloud away", not "nobody there".
    expect(failureEvent({ status: 503, code: 'CLOUD_UNREACHABLE' })).toBe('shop');
    expect(failureEvent({ status: 503 })).toBe('fail');
    expect(failureEvent(new TypeError('Failed to fetch'))).toBe('fail');
    expect(failureEvent({ status: 409, code: 'UNIT_TAKEN' })).toBe('reached');
    state = nextConnectivity(state, 'fail');
    expect(state.shop).toBe(false);
    state = nextConnectivity(nextConnectivity(state, 'shop'), 'reached');
    expect(connected(state)).toBe(true);
    expect(state.shop).toBe(false);
  });

  it('counts sales the shop server took as handed over, in offline-number order', async () => {
    const store = memoryTillStore();
    for (const no of [202, 201]) await store.put(tillKeys.sale(alice, 'r1', no), queued(no));
    const sent: number[] = [];
    const summary = await syncQueue(store, alice, 'r1', async (sale) => {
      sent.push(sale.offlineNo);
      return { id: String(sale.offlineNo), status: 'QUEUED', review_status: 'NONE', number: sale.number };
    });
    expect(sent).toEqual([201, 202]);
    expect(summary).toEqual({ posted: 0, flagged: 0, held: 0, rejected: 0, handed: 2, stopped: false });
    expect(await queuedSales(store, alice, 'r1')).toEqual([]);
    expect(syncMessage(summary)).toBe('2 offline sales handed to the shop server');
  });
});

describe('the waiting sales', () => {
  it('survive a reload, stay with their owner and sync in offline-number order', async () => {
    const store = memoryTillStore();
    for (const no of [203, 201, 202]) await store.put(tillKeys.sale(alice, 'r1', no), queued(no));
    // A reload opens the same store: the queue is still there, for alice only.
    expect((await queuedSales(store, alice, 'r1')).map((s) => s.offlineNo)).toEqual([201, 202, 203]);
    expect(await queuedSales(store, bob, 'r1')).toEqual([]);
    expect(await queuedSales(store, { ...alice, tenantId: 'other' }, 'r1')).toEqual([]);

    const sent: number[] = [];
    const summary = await syncQueue(store, alice, 'r1', async (sale) => {
      sent.push(sale.offlineNo);
      return {
        id: String(sale.offlineNo),
        status: 'POSTED',
        review_status: sale.offlineNo === 202 ? 'OPEN' : 'NONE',
        number: sale.number,
      } as ImportResult;
    });
    expect(sent).toEqual([201, 202, 203]);
    expect(summary).toEqual({ posted: 2, flagged: 1, held: 0, rejected: 0, handed: 0, stopped: false });
    expect(await queuedSales(store, alice, 'r1')).toEqual([]);
    expect(syncMessage(summary)).toBe('3 offline sales synced · 1 flagged for the manager');
  });

  it('stops on a network failure, keeps refused sales for the manager and resends with the same key', async () => {
    const store = memoryTillStore();
    for (const no of [1, 2, 3]) await store.put(tillKeys.sale(alice, 'r1', no), queued(no));
    const keys: string[] = [];
    let first = await syncQueue(store, alice, 'r1', async (sale) => {
      keys.push(sale.key);
      if (sale.offlineNo === 1)
        throw Object.assign(new Error('Offline receipt FC-O-000001 was already received'), { status: 409 });
      if (sale.offlineNo === 2) throw new TypeError('Failed to fetch');
      return { status: 'POSTED', review_status: 'NONE' } as ImportResult;
    });
    expect(first).toMatchObject({ rejected: 1, stopped: true, posted: 0 });
    let left = await queuedSales(store, alice, 'r1');
    expect(left.map((s) => [s.offlineNo, s.state])).toEqual([
      [1, 'rejected'],
      [2, 'queued'],
      [3, 'queued'],
    ]);
    expect(left[0].failure).toMatch(/already received/);

    const signedOut = await syncQueue(store, alice, 'r1', async () => {
      throw Object.assign(new Error('Sign in again'), { status: 401 });
    });
    expect(signedOut).toMatchObject({ rejected: 0, stopped: true });

    first = await syncQueue(store, alice, 'r1', async (sale) => {
      keys.push(sale.key);
      return { status: sale.offlineNo === 3 ? 'HELD' : 'POSTED', review_status: 'OPEN' } as ImportResult;
    });
    expect(first).toMatchObject({ flagged: 1, held: 1, rejected: 0, stopped: false });
    expect(keys).toEqual(['key-1', 'key-2', 'key-2', 'key-3']);
    left = await queuedSales(store, alice, 'r1');
    expect(left.map((s) => s.offlineNo)).toEqual([1]);
    await retryRejected(store, alice, 'r1', 1);
    expect((await queuedSales(store, alice, 'r1'))[0].state).toBe('queued');
  });
});

describe('offline unlock code', () => {
  const owner = {
    tenantId: 't1',
    userId: 'u1',
    name: 'Nimali',
    tenantName: 'Choice Of Collection',
    registerId: 'r1',
    expiresAt: '2026-12-26T10:00:00Z',
  };

  it('keeps only a salted hash, locks after five wrong codes and expires', async () => {
    expect(unlockCodeProblem('12345')).toMatch(/6 to 12/);
    expect(unlockCodeProblem('111111')).toMatch(/repeated/);
    expect(unlockCodeProblem('123456')).toMatch(/sequence/);
    expect(unlockCodeProblem('482916')).toBe('');
    let unlock = await makeUnlock('482916', owner, 1000);
    expect(JSON.stringify(unlock)).not.toContain('482916');
    expect((await checkUnlock(unlock, '482916', NOW)).result).toBe('ok');
    for (let attempt = 1; attempt <= 5; attempt++) {
      const checked = await checkUnlock(unlock, '000000', NOW);
      unlock = checked.unlock;
      expect(checked.result).toBe(attempt < 5 ? 'wrong' : 'locked');
    }
    expect((await checkUnlock(unlock, '482916', NOW)).result).toBe('locked');
    const fresh = await makeUnlock('482916', owner, 1000);
    expect((await checkUnlock(fresh, '482916', Date.parse('2026-12-27T00:00:00Z'))).result).toBe('expired');
  });
});

describe('the offline sync review', () => {
  it('explains each conflict to the manager', async () => {
    const { conflictText } = await import('../OfflineSyncReview');
    expect(conflictText({ code: 'STOCK_SHORT', detail: 'BUN short by 2' })).toBe(
      'Not enough stock on record: count and adjust the item: BUN short by 2',
    );
    expect(conflictText({ code: 'SOMETHING_NEW' })).toBe('SOMETHING_NEW');
  });
});
