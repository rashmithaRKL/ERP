import { describe, expect, it } from 'vitest';
import { addToCart, emptyCart } from './cart';
import { clearPending, clearTill, loadTill, saveCart, savePending, tillKey, uncertain } from './offline';

/** An in-memory `Storage` (the tests run without a browser). */
function memory(): Storage & { data: Map<string, string> } {
  const data = new Map<string, string>();
  return {
    data,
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

const bottle = {
  itemId: 'bottle',
  chargeCode: null,
  unit: 'pcs',
  description: 'PET bottle 1L',
  sku: 'BT-1',
  unitPrice: 32,
  openPrice: false,
};

describe('offline till persistence (V84)', () => {
  it('keeps the cart per workspace, user and register across a reload', () => {
    const storage = memory();
    const key = tillKey('t1', 'cashier', 'FC');
    expect(key).toBe('dex-pos-till:t1:cashier:FC');
    const cart = { ...addToCart(emptyCart(), bottle, '3'), customerId: 'c1', customerName: 'Island Foods' };
    saveCart(key, cart, storage);
    expect(loadTill(key, storage).cart).toEqual(cart);
    const other = loadTill(tillKey('t1', 'other', 'FC'), storage);
    expect(other).toEqual({ cart: { ...emptyCart(), cartId: other.cart.cartId }, pending: null });
    expect(other.cart.cartId).not.toBe(cart.cartId);
    // An empty cart removes the entry.
    saveCart(key, emptyCart(), storage);
    expect(storage.data.size).toBe(0);
  });

  it('keeps a pending completion until the answer arrives, then clears it', () => {
    const storage = memory();
    const key = tillKey('t1', 'cashier', 'FC');
    const cart = addToCart(emptyCart(), bottle);
    const pending = {
      key: 'pay-123',
      body: { sessionId: 's1' },
      total: '32.00',
      startedAt: '2026-12-12T08:00:00Z',
    };
    savePending(key, cart, pending, storage);
    // Editing nothing else, a reload sees the same key to resend.
    saveCart(key, cart, storage);
    expect(loadTill(key, storage).pending).toEqual(pending);
    clearPending(key, storage);
    expect(loadTill(key, storage)).toEqual({ cart, pending: null });
    savePending(key, cart, pending, storage);
    clearTill(key, storage);
    expect(storage.data.size).toBe(0);
  });

  it('ignores damaged entries and tells uncertain failures from refusals', () => {
    const storage = memory();
    storage.setItem('dex-pos-till:t1:u:r', '{not json');
    expect(loadTill('dex-pos-till:t1:u:r', storage).cart).toEqual({
      ...emptyCart(),
      cartId: expect.any(String),
    });
    storage.setItem('dex-pos-till:t1:u:r', JSON.stringify({ cart: { lines: 'x' } }));
    expect(loadTill('dex-pos-till:t1:u:r', storage).cart).toEqual({
      ...emptyCart(),
      cartId: expect.any(String),
    });
    expect(uncertain(new TypeError('Failed to fetch'))).toBe(true);
    expect(uncertain(Object.assign(new Error('Server response failed'), { status: 500 }))).toBe(true);
    expect(uncertain(Object.assign(new Error('Bad gateway'), { status: 504 }))).toBe(true);
    expect(uncertain(Object.assign(new Error('Prices changed'), { status: 409 }))).toBe(false);
    expect(uncertain(Object.assign(new Error('Forbidden'), { status: 403 }))).toBe(false);
  });
});
