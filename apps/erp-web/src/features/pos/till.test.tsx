import type { ReactNode } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { renderToStaticMarkup } from 'react-dom/server';
import { beforeAll, describe, expect, it } from 'vitest';
import { MotionProvider } from '../../motion/motion';
import { POS } from './api';
import { addToCart, emptyCart } from './cart';
import type { Cart } from './cart';
import { CurrentSale, StandbySale } from './CurrentSale';
import { DETAIL_CHUNK, chunks } from './insights';
import {
  completionAttempt,
  completionFailure,
  loadTill,
  resendOnReconnect,
  saveCart,
  savePending,
  tillKey,
} from './offline';
import type { PendingCompletion } from './offline';
import { estimateSale, tenderTiles } from './sale';
import { BrowseCatalog, SaleCatalog } from './SaleCatalog';
import { ShortcutHelp, TILL_SHORTCUTS } from './TillShortcuts';
import { SHOP_LOCALES, expectTranslated, loadShopLanguages } from '../i18n/shopTesting';

/** An in-memory `Storage` (the tests run without a browser). */
function memory(): Storage {
  const data = new Map<string, string>();
  return {
    get length() {
      return data.size;
    },
    clear: () => data.clear(),
    getItem: (k) => data.get(k) ?? null,
    key: (i) => [...data.keys()][i] ?? null,
    removeItem: (k) => void data.delete(k),
    setItem: (k, v) => void data.set(k, String(v)),
  };
}

const liners = {
  itemId: 'k1',
  chargeCode: null,
  unit: 'pcs',
  description: 'Cupcake liners',
  sku: 'CL-1',
  unitPrice: 5,
  openPrice: false,
};

// ------------------------------------------------------------------ double submission and reconnect

/**
 * A till's Pay path as TillView runs it (`completionAttempt`, a synchronous in-flight flag, the saved pending attempt)
 * against a server that replays idempotency keys, like `Store.once`.
 */
function till(storage: Storage) {
  const key = tillKey('t1', 'cashier', 'FC');
  const sales = new Map<string, string>();
  const sent: string[] = [];
  let inFlight = false;
  let attempt = 0;
  let network: 'up' | 'drop-answer' = 'up';
  const server = async (pending: PendingCompletion) => {
    sent.push(pending.key);
    await Promise.resolve();
    if (!sales.has(pending.key)) sales.set(pending.key, `FC-00000${sales.size + 1}`);
    if (network === 'drop-answer') throw new TypeError('Failed to fetch');
    return sales.get(pending.key)!;
  };
  const complete = async (pending: PendingCompletion) => {
    if (inFlight) return null;
    inFlight = true;
    savePending(key, loadTill(key, storage).cart, pending, storage);
    try {
      const receipt = await server(pending);
      saveCart(key, emptyCart(), storage);
      storage.removeItem(key);
      return receipt;
    } catch {
      return null; // uncertain: the pending attempt stays saved
    } finally {
      inFlight = false;
    }
  };
  const pay = () => {
    const pending = loadTill(key, storage).pending;
    const next = completionAttempt(inFlight, pending, () => ({
      key: `pay-${++attempt}`,
      body: { sessionId: 's1' },
      total: '60.00',
      startedAt: '2026-12-19T08:00:00Z',
    }));
    return next ? complete(next) : Promise.resolve(null);
  };
  return {
    key,
    sales,
    sent,
    pay,
    complete,
    setNetwork: (next: typeof network) => (network = next),
    inFlight: () => inFlight,
  };
}

describe('no double sale (P0.2c)', () => {
  it('keeps a pending payment when register access changes before confirmation', () => {
    for (const status of [401, 403, 404]) {
      expect(completionFailure({ status })).toBe('refused');
      expect(completionFailure({ status }, true)).toBe('uncertain');
    }
  });

  it('sends one completion for a double click or a double Enter', async () => {
    const storage = memory();
    const t = till(storage);
    saveCart(t.key, addToCart(emptyCart(), liners, '12'), storage);
    const results = await Promise.all([t.pay(), t.pay(), t.pay()]);
    expect(t.sent).toEqual(['pay-1']);
    expect(results.filter(Boolean)).toEqual(['FC-000001']);
    expect(t.sales.size).toBe(1);
  });

  it('resends the saved key after the answer was lost, and the server records one sale', async () => {
    const storage = memory();
    const t = till(storage);
    saveCart(t.key, addToCart(emptyCart(), liners, '12'), storage);
    t.setNetwork('drop-answer');
    expect(await t.pay()).toBeNull();
    const saved = loadTill(t.key, storage).pending;
    expect(saved?.key).toBe('pay-1');
    // Back online: the till resends by itself, with the same key.
    t.setNetwork('up');
    expect(resendOnReconnect(false, true, saved, t.inFlight())).toBe(true);
    expect(await t.complete(saved!)).toBe('FC-000001');
    // Pay pressed again after a reload would also reuse the saved key (none is left now: the sale completed).
    expect(t.sent).toEqual(['pay-1', 'pay-1']);
    expect(t.sales.size).toBe(1);
    expect(loadTill(t.key, storage).pending).toBeNull();
  });

  it('reuses a pending attempt instead of making a new key', () => {
    const pending = { key: 'pay-9', body: {}, total: '1.00', startedAt: '' };
    let made = 0;
    const make = () => ({ key: `new-${++made}`, body: {}, total: '1.00', startedAt: '' });
    expect(completionAttempt(false, pending, make)).toBe(pending);
    expect(completionAttempt(true, null, make)).toBeNull();
    expect(completionAttempt(false, null, make)?.key).toBe('new-1');
    expect(made).toBe(1);
  });

  it('resends only on the way back online, with something owed and nothing in flight', () => {
    const pending = { key: 'pay-1', body: {}, total: '1.00', startedAt: '' };
    expect(resendOnReconnect(true, true, pending, false)).toBe(false);
    expect(resendOnReconnect(false, false, pending, false)).toBe(false);
    expect(resendOnReconnect(false, true, null, false)).toBe(false);
    expect(resendOnReconnect(false, true, pending, true)).toBe(false);
  });
});

describe('cart recovery after a reload (P0.2c)', () => {
  it('brings back the cart, customer, discount and pending payment of this register only', () => {
    const storage = memory();
    const key = tillKey('t1', 'cashier', 'FC');
    const cart: Cart = {
      ...addToCart(addToCart(emptyCart(), liners, '6'), { ...liners, unit: 'pack', unitPrice: 220 }, '2'),
      customerId: 'c1',
      customerName: 'Walk-in regular',
      saleDiscountPct: '5',
    };
    saveCart(key, cart, storage);
    const pending = {
      key: 'pay-3',
      body: { sessionId: 's1' },
      total: '717.25',
      startedAt: '2026-12-19T08:00:00Z',
    };
    savePending(key, cart, pending, storage);
    const reloaded = loadTill(key, storage);
    expect(reloaded.cart).toEqual(cart);
    expect(reloaded.pending).toEqual(pending);
    expect(loadTill(tillKey('t1', 'cashier', 'R2'), storage).cart.lines).toEqual([]);
  });
});

// ------------------------------------------------------------------ rendering with seeded reads

const REGISTER = 'reg-1';
const catalogRows = [
  {
    id: '1',
    kind: 'ITEM',
    item_id: 'n1',
    unit: 'pcs',
    name: 'Piping nozzle 1M',
    sku: 'NZ-1M',
    unit_price: 350,
    available: 12,
  },
  {
    id: '2',
    kind: 'ITEM',
    item_id: 'k1',
    unit: 'pcs',
    name: 'Cupcake liners',
    sku: 'CL-1',
    unit_price: 5,
    available: 120,
  },
  {
    id: '3',
    kind: 'ITEM',
    item_id: 'k1',
    unit: 'pack',
    name: 'Cupcake liners',
    sku: 'CL-1',
    unit_price: 220,
    available: 120,
  },
  {
    id: '4',
    kind: 'ITEM',
    item_id: 'f1',
    unit: 'pcs',
    name: 'Cake flour 1kg',
    sku: 'FL-1',
    unit_price: 520,
    available: 6,
  },
  {
    id: '5',
    kind: 'ITEM',
    item_id: 'c1',
    unit: 'pcs',
    name: 'Number candle gold',
    sku: 'CN-7',
    unit_price: 90,
    available: 2,
  },
];
const itemDetails = [
  {
    item_id: 'c1',
    uom: 'pcs',
    sellable: '2',
    expired: '0',
    reorder_level: '5',
    category: 'Celebration',
    subcategory: 'Candles',
  },
  {
    item_id: 'f1',
    uom: 'pcs',
    sellable: '0',
    expired: '6',
    reorder_level: '0',
    category: 'Ingredients',
    subcategory: null,
  },
  {
    item_id: 'k1',
    uom: 'pcs',
    sellable: '120',
    expired: '0',
    reorder_level: '0',
    units: { pack: '50' },
    category: 'Cake tools',
    subcategory: 'Liners',
  },
  {
    item_id: 'n1',
    uom: 'pcs',
    sellable: '12',
    expired: '0',
    reorder_level: '3',
    category: 'Cake tools',
    subcategory: 'Nozzles',
  },
];

function client(withDetails = true) {
  const queries = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  queries.setQueryData([POS, 'catalog', REGISTER, '', 60], { items: catalogRows });
  queries.setQueryData([POS, 'insights', REGISTER, 12], {
    recent: [catalogRows[0]],
    frequent: [catalogRows[1]],
    frequent_days: 30,
    business_date: '2026-12-19',
  });
  if (withDetails)
    queries.setQueryData([POS, 'details', REGISTER, ['c1', 'f1', 'k1', 'n1'].join(',')], {
      items: itemDetails,
    });
  return queries;
}

const QUICK_KEYS = [{ id: 'q1', category: 'Party', label: 'Balloon pack', item_id: null, charge_code: null }];

function catalogView(query = '') {
  return (
    <SaleCatalog
      registerId={REGISTER}
      quickKeys={QUICK_KEYS}
      online
      locked={false}
      query={query}
      onQuery={() => {}}
      onScan={() => {}}
      inputRef={{ current: null }}
      onAdd={() => {}}
    />
  );
}

function catalog(query = '', withDetails = true) {
  return renderToStaticMarkup(
    <QueryClientProvider client={client(withDetails)}>
      <MotionProvider>
        <SaleCatalog
          registerId={REGISTER}
          quickKeys={[
            { id: 'q1', category: 'Party', label: 'Balloon pack', item_id: null, charge_code: null },
          ]}
          online
          locked={false}
          query={query}
          onQuery={() => {}}
          onScan={() => {}}
          inputRef={{ current: null }}
          onAdd={() => {}}
        />
      </MotionProvider>
    </QueryClientProvider>,
  );
}

describe('the sale screen catalog (P0.2a, P0.2b)', () => {
  it('lets a blocked cashier inspect products and packs without a way to add or scan', () => {
    const html = renderToStaticMarkup(
      <QueryClientProvider client={client()}>
        <MotionProvider>
          <BrowseCatalog registerId={REGISTER} quickKeys={QUICK_KEYS} />
        </MotionProvider>
      </QueryClientProvider>,
    );
    for (const label of [
      'Search products by name, SKU or brand',
      'Piping nozzle 1M',
      'Cake flour 1kg',
      'Rs. 5.00',
      'Low stock (2 pcs)',
      'Cake tools',
      '<article',
    ])
      expect(html).toContain(label);
    for (const action of [
      'pos-card-add',
      'pos-sale-scan',
      'type="submit"',
      '2 options · Pack',
      'role="combobox"',
    ])
      expect(html).not.toContain(action);
  });

  it('shows categories, Recent and Top sellers, and quick-key groups as chips', () => {
    const html = catalog();
    for (const chip of ['All', 'Recent', 'Top sellers', 'Cake tools', 'Celebration', 'Ingredients', 'Party'])
      expect(html).toContain(`</svg> ${chip}</button>`);
  });

  it('groups the single and the pack of one item into one tile, and shows live stock on tiles', () => {
    const html = catalog();
    expect(html).toContain('2 options · Pack');
    expect(html).toContain('from Rs. 5.00');
    expect(html).toContain('Low stock (2 pcs)');
    expect(html).toContain('In stock (12 pcs)');
    // Only expired lots: shown and not sellable.
    expect(html).toMatch(
      /<button type="button" id="pos-tile-\d+" class="pos-card" disabled="">.*?Cake flour 1kg.*?Expired stock only/,
    );
  });

  it('falls back to the catalog count and quick-key groups without details or V104 fields', () => {
    const html = catalog('', false);
    expect(html).not.toContain('Cake tools');
    expect(html).toContain('</svg> Party</button>');
    expect(html).toContain('In stock (6 pcs)'); // the catalog's count, expiry unknown
  });

  it('ranks search results instantly from the loaded page and keeps a quantity prefix', () => {
    const html = catalog('3*piping');
    expect(html).toContain('role="listbox"');
    expect(html).toContain('Piping nozzle 1M');
    expect(html).not.toContain('Cupcake liners');
    expect(html).toContain('× 3');
    expect(catalog('6*')).toContain('× 6');
  });
});

describe('standby register', () => {
  it('keeps the current sale column and disables payments without exposing another cart', () => {
    const html = renderToStaticMarkup(
      <StandbySale
        title="Register in use"
        message="Choose another counter."
        tiles={tenderTiles([
          { id: 'cash', type: 'CASH' },
          { id: 'card', type: 'CARD' },
        ])}
      >
        <button>Go to Cake counter</button>
      </StandbySale>,
    );
    for (const label of [
      'Current Sale',
      'Browse only',
      'Go to Cake counter',
      'Register in use',
      'Review &amp; Pay',
    ])
      expect(html).toContain(label);
    expect(html.match(/role="radio"[^>]*disabled/g)).toHaveLength(3);
    expect(html).toMatch(/pos-sale-review"[^>]*disabled/);
    expect(html).not.toContain('pos-sale-customer');
    expect(html).not.toContain('aria-keyshortcuts');
  });
});

describe('the current sale (P0.2b)', () => {
  const details = new Map(itemDetails.map((d) => [d.item_id, d]));
  function sale(cart: Cart) {
    return renderToStaticMarkup(
      <CurrentSale
        cart={cart}
        quote={null}
        quoting={false}
        estimate={estimateSale(cart)}
        sessionNumber="FC-S00001"
        locked={false}
        online
        problem=""
        missing={[]}
        tiles={tenderTiles([{ id: 'cash', type: 'CASH' }])}
        tile="CASH"
        onTile={() => {}}
        cashReceived=""
        onCashReceived={() => {}}
        onChange={() => {}}
        onVoid={() => {}}
        onReduce={() => {}}
        onCustomer={() => {}}
        onReview={() => {}}
        details={details}
        onHelp={() => {}}
      />,
    );
  }

  it('flags lines over what can be sold, expired-only stock and low stock', () => {
    const cart = addToCart(
      addToCart(
        addToCart(emptyCart(), { ...liners, unit: 'pack', unitPrice: 220 }, '3'),
        { ...liners, itemId: 'f1', description: 'Cake flour 1kg' },
        '1',
      ),
      { ...liners, itemId: 'c1', description: 'Number candle gold' },
      '1',
    );
    const html = sale(cart);
    expect(html).toContain('Only 2.4 pack can be sold');
    expect(html).toContain('Only expired stock: cannot be sold');
    expect(html).toContain('Low stock');
  });

  it('gives each quantity and the discount a shortcut target and lists the keys', () => {
    const html = sale(addToCart(emptyCart(), liners, '2'));
    expect(html).toContain('id="pos-qty-0"');
    expect(html).toContain('id="pos-sale-discount-input"');
    for (const key of ['F2', 'F3', 'F4', 'F7', 'F8', 'F9']) expect(html).toContain(`<kbd>${key}</kbd>`);
    expect(html).toContain('All keys (F1)');
  });

  it('documents every shortcut in the help', () => {
    const html = renderToStaticMarkup(
      <MotionProvider>
        <ShortcutHelp onClose={() => {}} />
      </MotionProvider>,
    );
    for (const shortcut of TILL_SHORTCUTS) expect(html).toContain(shortcut.action.replaceAll("'", '&#x27;'));
    expect(TILL_SHORTCUTS.flatMap((s) => s.keys)).toEqual(
      expect.arrayContaining(['F1', 'F2', 'F3', 'F4', 'F7', 'F8', 'F9', '*', 'Esc']),
    );
  });
});

describe('details reads stay bounded', () => {
  it('asks for at most 50 ids a request', () => {
    const ids = Array.from({ length: 120 }, (_, i) => `i${i}`);
    expect(chunks(ids, DETAIL_CHUNK).map((c) => c.length)).toEqual([50, 50, 20]);
  });
});

describe('layouts: phone (390 px), tablet and desktop, light and dark', () => {
  let till = '';
  let sale = '';
  beforeAll(async () => {
    // The stylesheets as written (Vitest turns CSS imports into empty modules); node:fs without @types/node.
    const fs = (await import(/* @vite-ignore */ 'node:' + 'fs')) as {
      readFileSync: (path: URL, encoding: 'utf8') => string;
    };
    const read = (name: string) =>
      fs.readFileSync(new URL(name, import.meta.url), 'utf8').replaceAll('\r\n', '\n');
    till = read('./pos-till.css');
    sale = read('./pos-sale.css');
  });

  it('keeps 44 px touch targets on tablets and phones', () => {
    const coarse = /@media \(pointer: coarse\) \{([\s\S]*?)\n\}/.exec(till)?.[1] ?? '';
    expect(coarse).toMatch(/\.pos-till-subcat, \.pos-till-qty \{ min-height: 44px; \}/);
    expect(coarse).toMatch(/\.pos-till-options button \{ min-height: 52px; \}/);
    expect(sale).toMatch(/@media \(pointer: coarse\)[\s\S]*\.pos-sale-chip[\s\S]*min-height: 44px/);
  });

  it('scrolls subcategories on one row at phone width instead of widening the page', () => {
    expect(till).toMatch(
      /@media \(max-width: 520px\) \{[\s\S]*\.pos-till-subcats \{ flex-wrap: nowrap; overflow-x: auto;/,
    );
    expect(sale).toMatch(/@container pos-workspace \(max-width: 730px\)/);
    expect(sale).toMatch(/@container pos-main \(max-width: 440px\)/);
  });

  it('uses theme tokens only, so dark mode follows the theme', () => {
    expect(till).not.toMatch(/#[0-9a-f]{3,8}\b/i);
    expect(till).not.toMatch(/rgb\(|hsl\(/);
  });
});

describe('the till in Sinhala and Tamil', () => {
  beforeAll(loadShopLanguages);

  const data = [catalogRows, itemDetails, QUICK_KEYS, liners];
  const withClient = (node: ReactNode) =>
    renderToStaticMarkup(
      <QueryClientProvider client={client()}>
        <MotionProvider>{node}</MotionProvider>
      </QueryClientProvider>,
    );
  const cart = addToCart(
    addToCart(
      addToCart(emptyCart(), { ...liners, unit: 'pack', unitPrice: 220 }, '3'),
      { ...liners, itemId: 'f1', description: 'Cake flour 1kg' },
      '1',
    ),
    { ...liners, itemId: 'c1', description: 'Number candle gold' },
    '1',
  );

  it.each(SHOP_LOCALES)(
    '%s: the catalog, search, the current sale and the key help have no English left',
    async (locale) => {
      await expectTranslated(locale, catalogView(), withClient, data);
      await expectTranslated(locale, catalogView('3*piping'), withClient, data);
      await expectTranslated(
        locale,
        <CurrentSale
          cart={cart}
          quote={null}
          quoting={false}
          estimate={estimateSale(cart)}
          sessionNumber="FC-S00001"
          locked={false}
          online={false}
          problem=""
          missing={[]}
          tiles={tenderTiles([
            { id: 'cash', type: 'CASH' },
            { id: 'card', type: 'CARD' },
          ])}
          tile="CASH"
          onTile={() => {}}
          cashReceived="1000"
          onCashReceived={() => {}}
          onChange={() => {}}
          onVoid={() => {}}
          onReduce={() => {}}
          onCustomer={() => {}}
          onReview={() => {}}
          details={new Map(itemDetails.map((d) => [d.item_id, d]))}
          onHelp={() => {}}
        />,
        withClient,
        data,
      );
      await expectTranslated(locale, <ShortcutHelp onClose={() => {}} />, withClient, data);
    },
  );
});
