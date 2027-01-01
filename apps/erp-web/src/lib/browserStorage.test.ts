/// <reference types="vite/client" />
import { afterEach, describe, expect, it, vi } from 'vitest';
import { lastRegister, rememberRegister } from '../features/pos/api';
import { emptyCart } from '../features/pos/cart';
import { clearPending, clearTill, loadTill, saveCart, savePending, tillKey } from '../features/pos/offline';
import { session } from './api';
import type { OperatorUser, User } from './api';
import {
  DEVICE_KEYS,
  SCOPED_FAMILIES,
  SESSION_KEYS,
  clearOwnerData,
  endBrowserSession,
  readDevice,
  readScoped,
  readSessionCache,
  reconcileStorageOwner,
  scopedKey,
  storageOwner,
  writeDevice,
  writeScoped,
  writeSessionCache,
} from './browserStorage';

/** An in-memory `Storage` (the tests run without a browser). */
function memory(): Storage & { data: Map<string, string> } {
  const data = new Map<string, string>();
  return {
    data,
    get length() {
      return data.size;
    },
    clear: () => data.clear(),
    getItem: (key) => data.get(key) ?? null,
    key: (index) => [...data.keys()][index] ?? null,
    removeItem: (key) => void data.delete(key),
    setItem: (key, value) => void data.set(key, String(value)),
  };
}

const alice = { tenantId: 'acme', userId: 'alice' };
const bob = { tenantId: 'acme', userId: 'bob' };
const aliceElsewhere = { tenantId: 'globex', userId: 'alice' };

const tenantUser = (owner: typeof alice): User => ({
  kind: 'TENANT',
  id: owner.userId,
  name: owner.userId,
  email: `${owner.userId}@example.test`,
  role: 'ADMIN',
  tenant: { id: owner.tenantId },
});
const operator: OperatorUser = {
  kind: 'OPERATOR',
  id: 'op',
  name: 'Operator',
  email: 'op@example.test',
  role: 'PLATFORM_OPERATOR',
  tenant: { id: null, name: 'the DexLanka platform', currency: null, demo: false },
};

afterEach(() => vi.unstubAllGlobals());

describe('browser storage keys (MB-1f)', () => {
  it('builds every scoped key from workspace and user, with the key shapes the till already stored', () => {
    expect(scopedKey('posTill', alice, 'FC')).toBe('dex-pos-till:acme:alice:FC');
    expect(tillKey('acme', 'alice', 'FC')).toBe('dex-pos-till:acme:alice:FC');
    expect(scopedKey('posRegister', alice)).toBe('dex-pos-register:acme:alice');
    expect(scopedKey('favorites', alice)).toBe('dex-favorites:acme:alice');
    expect(scopedKey('workCenter', alice)).toBe('dex-shopfloor-work-center:acme:alice');
    expect(new Set([alice, bob, aliceElsewhere].map((owner) => scopedKey('favorites', owner))).size).toBe(3);
  });

  it('cannot confuse a colon in an ID with the boundary between workspace and user', () => {
    const first = scopedKey('favorites', { tenantId: 'a:b', userId: 'c' });
    const second = scopedKey('favorites', { tenantId: 'a', userId: 'b:c' });
    expect(first).not.toBe(second);
    const storage = memory();
    writeScoped('favorites', { tenantId: 'a:b', userId: 'c' }, '["/x"]', storage);
    expect(readScoped('favorites', { tenantId: 'a', userId: 'b:c' }, storage)).toBeNull();
    clearOwnerData({ tenantId: 'a', userId: 'b:c' }, storage);
    expect(readScoped('favorites', { tenantId: 'a:b', userId: 'c' }, storage)).toBe('["/x"]');
  });

  it('refuses a key without a workspace or a user', () => {
    expect(() => scopedKey('favorites', { tenantId: '', userId: 'alice' })).toThrow();
    expect(() => scopedKey('favorites', { tenantId: 'acme', userId: '' })).toThrow();
  });

  it('keeps one account’s records away from another account and another workspace', () => {
    const storage = memory();
    writeScoped('favorites', alice, '["/orders"]', storage);
    writeScoped('workCenter', alice, 'wc-1', storage);
    expect(readScoped('favorites', alice, storage)).toBe('["/orders"]');
    expect(readScoped('favorites', bob, storage)).toBeNull();
    expect(readScoped('favorites', aliceElsewhere, storage)).toBeNull();
    expect(readScoped('workCenter', bob, storage)).toBeNull();
    expect(readScoped('workCenter', aliceElsewhere, storage)).toBeNull();
  });

  it('keeps display preferences per device under their fixed names', () => {
    const storage = memory();
    writeDevice('theme', 'dark', storage);
    writeDevice('locale', 'si-LK', storage);
    writeDevice('motion', 'reduced', storage);
    writeDevice('appStyle', 'android', storage);
    expect(Object.values(DEVICE_KEYS).sort()).toEqual([
      'dex-app-style',
      'dex-label-size',
      'dex-locale',
      'dex-motion',
      'dex-receipt-printer',
      'dex-theme',
    ]);
    expect(readDevice('theme', storage)).toBe('dark');
    expect(readDevice('locale', storage)).toBe('si-LK');
    expect(readDevice('motion', storage)).toBe('reduced');
    expect(readDevice('appStyle', storage)).toBe('android');
  });
});

describe('session caches (the V110 theme read before /auth/me answers)', () => {
  const theme = SESSION_KEYS.workspaceTheme;

  it('stores the copy under a fixed key with its owner, and an ownerless write removes it', () => {
    const storage = memory();
    writeSessionCache('workspaceTheme', alice, '{"radius":3}', storage);
    expect(JSON.parse(storage.getItem(theme) ?? '')).toEqual({
      tenant: 'acme',
      user: 'alice',
      value: '{"radius":3}',
    });
    expect(readSessionCache('workspaceTheme', storage)).toBe('{"radius":3}');
    writeSessionCache('workspaceTheme', null, '{"radius":3}', storage);
    expect(storage.getItem(theme)).toBeNull();
    writeSessionCache('workspaceTheme', alice, '{"radius":3}', storage);
    writeSessionCache('workspaceTheme', alice, null, storage);
    expect(storage.getItem(theme)).toBeNull();
  });

  it('is kept only while its own account is signed in', () => {
    const storage = memory();
    writeSessionCache('workspaceTheme', alice, '{}', storage);
    reconcileStorageOwner(alice, storage);
    expect(readSessionCache('workspaceTheme', storage)).toBe('{}');
    for (const other of [bob, aliceElsewhere]) {
      writeSessionCache('workspaceTheme', alice, '{}', storage);
      reconcileStorageOwner(other, storage);
      expect(storage.getItem(theme)).toBeNull();
    }
    writeSessionCache('workspaceTheme', alice, '{}', storage);
    reconcileStorageOwner(null, storage);
    expect(storage.getItem(theme)).toBeNull();
  });

  it.each([
    (storage: Storage) => clearOwnerData(alice, storage),
    (storage: Storage) => endBrowserSession(tenantUser(alice), storage),
    (storage: Storage) => endBrowserSession(operator, storage),
    (storage: Storage) => endBrowserSession(null, storage),
  ])('is removed at every sign-out, so the sign-in page shows no workspace’s look (%#)', (signOut) => {
    const storage = memory();
    writeSessionCache('workspaceTheme', alice, '{}', storage);
    signOut(storage);
    expect(storage.getItem(theme)).toBeNull();
  });

  it('never shows a copy without a readable owner, and removes it', () => {
    const storage = memory();
    for (const raw of ['{"radius":3}', '{not json', '{"tenant":"acme","user":"alice"}']) {
      storage.setItem(theme, raw);
      expect(readSessionCache('workspaceTheme', storage)).toBeNull();
      reconcileStorageOwner(alice, storage);
      expect(storage.getItem(theme)).toBeNull();
    }
  });
});

describe('legacy unscoped keys', () => {
  it('does not expose ownerless preferences to either account', () => {
    const storage = memory();
    storage.setItem('dex-favorites', '["/orders"]');
    storage.setItem('dex-shopfloor-work-center', 'wc-9');

    for (const owner of [alice, bob, aliceElsewhere]) {
      expect(readScoped('favorites', owner, storage)).toBeNull();
      expect(readScoped('workCenter', owner, storage)).toBeNull();
    }
  });

  it('returns the scoped value when a legacy value also exists', () => {
    const storage = memory();
    storage.setItem('dex-favorites', '["/legacy"]');
    writeScoped('favorites', alice, '["/scoped"]', storage);
    expect(readScoped('favorites', alice, storage)).toBe('["/scoped"]');
  });

  it.each([
    (storage: Storage) => reconcileStorageOwner(alice, storage),
    (storage: Storage) => reconcileStorageOwner(null, storage),
    (storage: Storage) => clearOwnerData(alice, storage),
  ])('removes ownerless preferences during session reconciliation and sign-out (%#)', (clear) => {
    const storage = memory();
    storage.setItem('dex-favorites', '["/orders"]');
    storage.setItem('dex-shopfloor-work-center', 'wc-9');
    storage.setItem('erp.imports.mapping.products', '{"itemcode":"sku"}');
    storage.setItem('dex-workspace-theme', '{"signInLayout":"CENTERED"}');
    clear(storage);
    expect(storage.getItem('dex-favorites')).toBeNull();
    expect(storage.getItem('dex-shopfloor-work-center')).toBeNull();
    expect(storage.getItem('erp.imports.mapping.products')).toBeNull();
    expect(storage.getItem('dex-workspace-theme')).toBeNull();
  });
});

function populated() {
  const storage = memory();
  for (const owner of [alice, bob, aliceElsewhere]) {
    writeScoped('favorites', owner, `["/${owner.tenantId}-${owner.userId}"]`, storage);
    writeScoped('workCenter', owner, `wc-${owner.userId}`, storage);
    writeScoped('importMapping', owner, `{"sku":"${owner.userId}"}`, storage, 'products');
    writeScoped('posRegister', owner, `register-${owner.userId}`, storage);
    saveCart(tillKey(owner.tenantId, owner.userId, 'FC'), emptyCart(), storage);
    savePending(
      tillKey(owner.tenantId, owner.userId, 'FC'),
      emptyCart(),
      {
        key: `key-${owner.tenantId}-${owner.userId}`,
        body: { total: '10.00' },
        total: '10.00',
        startedAt: '2026-12-18T09:00:00Z',
      },
      storage,
    );
  }
  writeDevice('theme', 'dark', storage);
  writeDevice('locale', 'si-LK', storage);
  writeDevice('motion', 'reduced', storage);
  return storage;
}
const has = (storage: Storage, family: keyof typeof SCOPED_FAMILIES, owner: typeof alice, suffix?: string) =>
  storage.getItem(scopedKey(family, owner, suffix)) !== null;

describe('sign-out clears scoped browser data', () => {
  it('reports a confirmed expiry before trying the demo fallback', async () => {
    const storage = populated();
    const fetch = vi
      .fn()
      .mockResolvedValueOnce(new Response(null, { status: 401 }))
      .mockImplementationOnce(async () => {
        expect(has(storage, 'favorites', alice)).toBe(false);
        expect(has(storage, 'workCenter', bob)).toBe(false);
        expect(loadTill(tillKey('acme', 'alice', 'FC'), storage).pending?.key).toBe('key-acme-alice');
        return new Response(null, { status: 503 });
      });
    vi.stubGlobal('fetch', fetch);

    await expect(session(() => reconcileStorageOwner(null, storage))).rejects.toThrow('Request failed (503)');
    expect(fetch).toHaveBeenCalledTimes(2);
  });

  it('does not report expiry after an ordinary session lookup failure', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(null, { status: 503 })));
    const onUnauthorized = vi.fn();
    await expect(session(onUnauthorized)).rejects.toThrow('Unable to load your session.');
    expect(onUnauthorized).not.toHaveBeenCalled();
  });

  it('removes the signing-out account’s records and nobody else’s', () => {
    const storage = populated();
    clearOwnerData(alice, storage);
    expect(has(storage, 'favorites', alice)).toBe(false);
    expect(has(storage, 'workCenter', alice)).toBe(false);
    expect(has(storage, 'importMapping', alice, 'products')).toBe(false);
    for (const other of [bob, aliceElsewhere]) {
      expect(has(storage, 'favorites', other)).toBe(true);
      expect(has(storage, 'workCenter', other)).toBe(true);
      expect(has(storage, 'importMapping', other, 'products')).toBe(true);
    }
  });

  it('keeps device preferences, the till (cart and pending payment) and the register pointer', () => {
    const storage = populated();
    clearOwnerData(alice, storage);
    expect(readDevice('theme', storage)).toBe('dark');
    expect(readDevice('locale', storage)).toBe('si-LK');
    expect(readDevice('motion', storage)).toBe('reduced');
    expect(has(storage, 'posRegister', alice)).toBe(true);
    expect(loadTill(tillKey('acme', 'alice', 'FC'), storage).pending?.key).toBe('key-acme-alice');
  });

  it('ends a session from the signed-in user object, and an operator session sweeps every account', () => {
    const storage = populated();
    endBrowserSession(tenantUser(bob), storage);
    expect(has(storage, 'favorites', bob)).toBe(false);
    expect(has(storage, 'favorites', alice)).toBe(true);
    endBrowserSession(operator, storage);
    expect(has(storage, 'favorites', alice)).toBe(false);
    expect(has(storage, 'workCenter', aliceElsewhere)).toBe(false);
    endBrowserSession(null, storage);
    expect(loadTill(tillKey('acme', 'bob', 'FC'), storage).pending?.key).toBe('key-acme-bob');
  });

  it('has no owner for a platform operator or an incomplete session', () => {
    expect(storageOwner(operator)).toBeNull();
    expect(storageOwner(null)).toBeNull();
    expect(storageOwner({ ...tenantUser(alice), tenant: { id: '' } })).toBeNull();
    expect(storageOwner(tenantUser(alice))).toEqual(alice);
  });

  it('keeps only the signed-in account’s data when /auth/me is answered (forced sign-out, another account or workspace)', () => {
    const storage = populated();
    reconcileStorageOwner(bob, storage);
    expect(has(storage, 'favorites', bob)).toBe(true);
    expect(has(storage, 'workCenter', bob)).toBe(true);
    expect(has(storage, 'importMapping', bob, 'products')).toBe(true);
    for (const gone of [alice, aliceElsewhere]) {
      expect(has(storage, 'favorites', gone)).toBe(false);
      expect(has(storage, 'workCenter', gone)).toBe(false);
      expect(has(storage, 'importMapping', gone, 'products')).toBe(false);
    }
    reconcileStorageOwner(null, storage);
    expect(has(storage, 'favorites', bob)).toBe(false);
    expect(readDevice('theme', storage)).toBe('dark');
  });

  it('does not touch the offline POS work, whoever signs in or out', () => {
    const storage = populated();
    const pending = (owner: typeof alice) =>
      loadTill(tillKey(owner.tenantId, owner.userId, 'FC'), storage).pending;
    clearOwnerData(alice, storage);
    reconcileStorageOwner(bob, storage);
    reconcileStorageOwner(null, storage);
    for (const owner of [alice, bob, aliceElsewhere]) {
      expect(pending(owner)?.key).toBe(`key-${owner.tenantId}-${owner.userId}`);
      expect(has(storage, 'posRegister', owner)).toBe(true);
    }
  });
});

describe('offline POS work stays bound to its account', () => {
  it('loads a pending sale only for the workspace, user and register that started it', () => {
    const storage = populated();
    expect(loadTill(tillKey('acme', 'alice', 'FC'), storage).pending?.key).toBe('key-acme-alice');
    expect(loadTill(tillKey('globex', 'alice', 'FC'), storage).pending?.key).toBe('key-globex-alice');
    expect(loadTill(tillKey('acme', 'bob', 'FC'), storage).pending?.key).toBe('key-acme-bob');
    // No other account, workspace or register finds it.
    expect(loadTill(tillKey('acme', 'carol', 'FC'), storage).pending).toBeNull();
    expect(loadTill(tillKey('initech', 'alice', 'FC'), storage).pending).toBeNull();
    expect(loadTill(tillKey('acme', 'alice', 'BK'), storage).pending).toBeNull();
  });

  it('reopens on the register a signed-out cashier was using, for that cashier only', () => {
    const storage = memory();
    vi.stubGlobal('localStorage', storage);
    rememberRegister('acme', 'alice', 'FC');
    clearOwnerData(alice, storage);
    reconcileStorageOwner(null, storage);
    expect(lastRegister('acme', 'alice')).toBe('FC');
    expect(lastRegister('acme', 'bob')).toBe('');
    expect(lastRegister('globex', 'alice')).toBe('');
  });
});

describe('unavailable or partial browser storage', () => {
  it('allows the till to open and update in memory when the storage getter throws', () => {
    vi.stubGlobal('localStorage', undefined);
    Object.defineProperty(globalThis, 'localStorage', {
      configurable: true,
      get() {
        throw new Error('blocked');
      },
    });
    const key = tillKey('acme', 'alice', 'FC');
    const cart = emptyCart();
    expect(loadTill(key)).toEqual({ cart: { ...cart, cartId: expect.any(String) }, pending: null });
    expect(() => saveCart(key, cart)).not.toThrow();
    const pending = { key: 'sale', body: {}, total: '10.00', startedAt: '2026-12-18T09:00:00Z' };
    expect(() => savePending(key, cart, pending)).not.toThrow();
    expect(() => clearPending(key)).not.toThrow();
    expect(() => clearTill(key)).not.toThrow();
  });

  it('never throws when storage is missing, blocked or only partly implemented', () => {
    const blocked = {
      getItem: () => {
        throw new Error('blocked');
      },
      setItem: () => {
        throw new Error('blocked');
      },
      removeItem: () => {
        throw new Error('blocked');
      },
      key: () => {
        throw new Error('blocked');
      },
      get length(): number {
        throw new Error('blocked');
      },
    } as unknown as Storage;
    for (const storage of [undefined, blocked, { getItem: () => null } as unknown as Storage]) {
      expect(readScoped('favorites', alice, storage)).toBeNull();
      expect(() => writeScoped('favorites', alice, '[]', storage)).not.toThrow();
      expect(readDevice('theme', storage)).toBeNull();
      expect(() => writeDevice('theme', 'dark', storage)).not.toThrow();
      expect(() => clearOwnerData(alice, storage)).not.toThrow();
      expect(() => reconcileStorageOwner(null, storage)).not.toThrow();
    }
  });
});

const sources = import.meta.glob<string>('/src/**/*.{ts,tsx}', {
  query: '?raw',
  import: 'default',
  eager: true,
});
const production = Object.entries(sources).filter(([path]) => !/\.test\.tsx?$/.test(path));
const touching = (pattern: RegExp) =>
  production
    .filter(([, source]) => pattern.test(source))
    .map(([path]) => path.replace('/src/', ''))
    .sort();

describe('key inventory (apps/erp-web/README.md, "Browser storage")', () => {
  it('reads the source tree', () => {
    expect(production.length).toBeGreaterThan(100);
  });

  it('touches localStorage and sessionStorage only in the storage helper', () => {
    expect(touching(/\b(?:localStorage|sessionStorage)\b/)).toEqual(['lib/browserStorage.ts']);
  });

  it('opens IndexedDB only in the offline write queue and the V123 offline till', () => {
    expect(touching(/\bindexedDB\b/)).toEqual([
      'features/offline/store.ts',
      'features/pos/offlineTill/store.ts',
    ]);
  });

  it('names no storage key outside the storage helper', () => {
    expect(touching(/['"`](?:dex-|erp\.)[a-z]/)).toEqual(['lib/browserStorage.ts']);
  });

  it('reads and writes a Storage only in the helper and through the till key of the POS till', () => {
    expect(touching(/\.(?:getItem|setItem|removeItem)\(/)).toEqual([
      'features/pos/offline.ts',
      'lib/browserStorage.ts',
    ]);
  });

  it('writes no cookie, and only the V123 app-shell worker uses the Cache API (never for API responses)', () => {
    expect(touching(/document\.cookie/)).toEqual([]);
    // main.tsx registers it in production builds.
    expect(touching(/\bcaches\.|serviceWorker/)).toEqual([
      'app/serviceWorker/register.ts',
      'app/serviceWorker/shell.ts',
      'main.tsx',
    ]);
  });
});
