/**
 * V123: the offline till's storage on this device (IndexedDB database `dexlanka-offline-till`, one key-value store).
 * Every key but the device id starts with its owner (`kind|tenant|user|…`), so one account's pack, unlock code and
 * waiting sales are never read for another account or workspace on the same browser. The pack and the queue are not
 * removed at sign-out: a sale taken offline is cleared only after the server confirmed it.
 */

export type OfflineOwner = { tenantId: string; userId: string };

export interface OfflineTillStore {
  get<T>(key: string): Promise<T | undefined>;
  put(key: string, value: unknown): Promise<void>;
  remove(key: string): Promise<void>;
  /** The values whose key starts with `prefix`, in key order. */
  list<T>(prefix: string): Promise<T[]>;
}

const part = (value: string | number) => encodeURIComponent(String(value));

function owned(kind: string, owner: OfflineOwner, ...rest: (string | number)[]) {
  if (!owner?.tenantId || !owner.userId)
    throw new Error('Offline till storage needs a workspace and a user.');
  return [kind, owner.tenantId, owner.userId, ...rest].map(part).join('|');
}

/** The storage keys of the offline till. */
export const tillKeys = {
  device: 'device',
  pack: (owner: OfflineOwner, register: string) => owned('pack', owner, register),
  counter: (owner: OfflineOwner, register: string) => owned('counter', owner, register),
  unlock: (owner: OfflineOwner) => owned('unlock', owner),
  soldUnits: (owner: OfflineOwner, register: string) => owned('units', owner, register),
  /** Waiting sales sort by their offline number (zero-padded). */
  sale: (owner: OfflineOwner, register: string, offlineNo: number) =>
    owned('sale', owner, register, String(offlineNo).padStart(12, '0')),
  sales: (owner: OfflineOwner, register: string) => owned('sale', owner, register) + '|',
  /** Every owner with an unlock code on this device (the offline start screen lists them). */
  unlocks: 'unlock|',
};

/** A store in memory: the tests, and a browser without IndexedDB (nothing survives a reload there). */
export function memoryTillStore(): OfflineTillStore {
  const data = new Map<string, string>();
  return {
    async get<T>(key: string) {
      const raw = data.get(key);
      return raw === undefined ? undefined : (JSON.parse(raw) as T);
    },
    async put(key, value) {
      data.set(key, JSON.stringify(value));
    },
    async remove(key) {
      data.delete(key);
    },
    async list<T>(prefix: string) {
      return [...data.keys()]
        .filter((k) => k.startsWith(prefix))
        .sort()
        .map((k) => JSON.parse(data.get(k)!) as T);
    },
  };
}

const DATABASE = 'dexlanka-offline-till';
const RECORDS = 'records';

function open(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    let request: IDBOpenDBRequest;
    try {
      request = globalThis.indexedDB.open(DATABASE, 1);
    } catch (cause) {
      reject(cause);
      return;
    }
    request.onupgradeneeded = () => request.result.createObjectStore(RECORDS);
    request.onerror = () => reject(request.error);
    request.onblocked = () => reject(new Error('Another tab is upgrading the offline till storage.'));
    request.onsuccess = () => {
      request.result.onversionchange = () => request.result.close();
      resolve(request.result);
    };
  });
}

async function run<T>(
  mode: IDBTransactionMode,
  work: (records: IDBObjectStore) => IDBRequest | null,
  read?: (request: IDBRequest) => T,
): Promise<T> {
  const database = await open();
  try {
    return await new Promise<T>((resolve, reject) => {
      const tx = database.transaction(RECORDS, mode, {
        durability: mode === 'readwrite' ? 'strict' : 'default',
      });
      const request = work(tx.objectStore(RECORDS));
      tx.oncomplete = () => resolve(read && request ? read(request) : (undefined as T));
      tx.onabort = () => reject(tx.error);
      tx.onerror = () => reject(tx.error);
    });
  } finally {
    database.close();
  }
}

/** The browser's IndexedDB store; operations fail (and the till stays online-only) when the browser blocks it. */
export const idbTillStore: OfflineTillStore = {
  get<T>(key: string) {
    return run<T | undefined>(
      'readonly',
      (records) => records.get(key),
      (request) => request.result as T | undefined,
    );
  },
  put(key, value) {
    return run<void>('readwrite', (records) => records.put(value, key));
  },
  remove(key) {
    return run<void>('readwrite', (records) => records.delete(key));
  },
  list<T>(prefix: string) {
    return run<T[]>(
      'readonly',
      (records) => records.getAll(IDBKeyRange.bound(prefix, prefix + '\uffff')),
      (request) => request.result as T[],
    );
  },
};

/** IndexedDB when the browser has it, else memory. */
export function deviceTillStore(): OfflineTillStore {
  return typeof globalThis.indexedDB === 'undefined' ? memoryTillStore() : idbTillStore;
}

/** Whether a cashier set an offline unlock code on this device (the could-not-connect screen offers the till). */
export async function hasOfflineTill(store: OfflineTillStore = deviceTillStore()): Promise<boolean> {
  try {
    return (await store.list(tillKeys.unlocks)).length > 0;
  } catch {
    return false;
  }
}
