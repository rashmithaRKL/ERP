import type { Session } from './api';

/**
 * MB-1f: every key the app writes to browser storage is named here, so that one account's data never shows for
 * another account or workspace on the same browser and nothing outlives the sign-in it belongs to.
 *
 * - **Device preferences** (`DEVICE_KEYS`): display choices that also apply to the sign-in screen and hold no
 *   workspace or user data. They are shared by every account, and sign-out keeps them.
 * - **Scoped families** (`SCOPED_FAMILIES`): data that belongs to one account in one workspace. The key is
 *   `<prefix>:<tenant>:<user>[:<suffix>]`. Sign-out, a forced sign-out (401), a workspace or persona switch and the
 *   next sign-in of anyone else remove it, except the families that `survivesSignOut`: the point-of-sale till and its
 *   register pointer, which keep a sale whose answer was never received until the same account signs in again.
 * - **Session caches** (`SESSION_KEYS`): a copy of the signed-in workspace's data read before `/api/auth/me` answers
 *   (the V110 theme, so a reload does not flash the default look). The key is fixed because the reader has no owner
 *   yet; the value carries its owner, and the cache lives only as long as that account's session: sign-out, a forced
 *   sign-out and any other account or workspace remove it, so the sign-in page never shows another workspace's look.
 *
 * This helper opens browser storage for the app and POS till. The offline write queue uses its owner-indexed
 * IndexedDB store (`features/offline/store.ts`), and the V123 offline till its owner-keyed one
 * (`features/pos/offlineTill/store.ts`: pack, receipt counter, unlock code and the sales waiting to sync, kept at
 * sign-out until the server confirmed them). `browserStorage.test.ts` checks those access points.
 */

/** One account in one workspace. */
export type StorageOwner = { tenantId: string; userId: string };

/** Display preferences needed before anyone signs in: unscoped, kept at sign-out. */
export const DEVICE_KEYS = {
  theme: 'dex-theme',
  locale: 'dex-locale',
  motion: 'dex-motion',
  appStyle: 'dex-app-style',
  /** The label size picked last (the printer attached to this device). */
  labelSize: 'dex-label-size',
  /** The tested receipt printer attached to this till. No receipt data. */
  receiptPrinter: 'dex-receipt-printer',
} as const;
export type DeviceKey = keyof typeof DEVICE_KEYS;

/** Copies of the signed-in workspace's data for the moment before the session is known: see `readSessionCache`. */
export const SESSION_KEYS = {
  workspaceTheme: 'dex-workspace-theme',
} as const;
export type SessionKey = keyof typeof SESSION_KEYS;

type Family = {
  prefix: string;
  /** The unscoped key written before MB-1f, dropped because it has no provable owner. */
  legacy?: string;
  /** The same for a family whose unscoped keys carried a suffix (`<legacyPrefix><suffix>`). */
  legacyPrefix?: string;
  /** Pending point-of-sale work: bound to its owner and kept when that owner signs out. */
  survivesSignOut: boolean;
};

export const SCOPED_FAMILIES = {
  favorites: { prefix: 'dex-favorites', legacy: 'dex-favorites', survivesSignOut: false },
  workCenter: {
    prefix: 'dex-shopfloor-work-center',
    legacy: 'dex-shopfloor-work-center',
    survivesSignOut: false,
  },
  importMapping: {
    prefix: 'dex-import-mapping',
    legacyPrefix: 'erp.imports.mapping.',
    survivesSignOut: false,
  },
  posRegister: { prefix: 'dex-pos-register', survivesSignOut: true },
  posTill: { prefix: 'dex-pos-till', survivesSignOut: true },
} as const satisfies Record<string, Family>;
export type ScopedFamily = keyof typeof SCOPED_FAMILIES;

const families = Object.values<Family>(SCOPED_FAMILIES);

export function getBrowserStorage(): Storage | undefined {
  try {
    return globalThis.localStorage;
  } catch {
    return undefined;
  }
}

/** Percent-encoded so that a `:` inside an ID can never shift the tenant/user boundary of a key. */
const segment = (value: string) => encodeURIComponent(value);

/** The key of one scoped record. The suffix (a till's register) is appended as it is. */
export function scopedKey(family: ScopedFamily, owner: StorageOwner, suffix?: string): string {
  if (!owner?.tenantId || !owner.userId) throw new Error('Browser storage needs a workspace and a user.');
  const base = `${SCOPED_FAMILIES[family].prefix}:${segment(owner.tenantId)}:${segment(owner.userId)}`;
  return suffix === undefined ? base : `${base}:${suffix}`;
}

/** The scoped record (of one `suffix`, such as an import type), or `null`. Earlier unscoped values are never read. */
export function readScoped(
  family: ScopedFamily,
  owner: StorageOwner,
  storage: Pick<Storage, 'getItem'> | undefined = getBrowserStorage(),
  suffix?: string,
): string | null {
  try {
    return storage?.getItem(scopedKey(family, owner, suffix)) ?? null;
  } catch {
    return null;
  }
}

export function writeScoped(
  family: ScopedFamily,
  owner: StorageOwner,
  value: string,
  storage: Pick<Storage, 'setItem'> | undefined = getBrowserStorage(),
  suffix?: string,
) {
  attempt(() => storage?.setItem(scopedKey(family, owner, suffix), value));
}

type SessionRecord = { tenant: string; user: string; value: string };

function sessionRecord(raw: string | null): SessionRecord | null {
  try {
    const parsed = raw ? (JSON.parse(raw) as Partial<SessionRecord> | null) : null;
    return parsed &&
      typeof parsed.tenant === 'string' &&
      typeof parsed.user === 'string' &&
      typeof parsed.value === 'string'
      ? (parsed as SessionRecord)
      : null;
  } catch {
    return null;
  }
}

/**
 * The cached copy, whoever wrote it, or `null`. Only for the moment before `/api/auth/me` answers: once it has,
 * `reconcileStorageOwner` has already removed a copy that belongs to anyone but the signed-in account.
 */
export function readSessionCache(name: SessionKey, storage = getBrowserStorage()): string | null {
  try {
    return sessionRecord(storage?.getItem(SESSION_KEYS[name]) ?? null)?.value ?? null;
  } catch {
    return null;
  }
}

/** Stores the signed-in account's copy; `null` (or no owner) removes it. */
export function writeSessionCache(
  name: SessionKey,
  owner: StorageOwner | null,
  value: string | null,
  storage = getBrowserStorage(),
) {
  attempt(() => {
    if (owner?.tenantId && owner.userId && value !== null) {
      const record: SessionRecord = { tenant: owner.tenantId, user: owner.userId, value };
      storage?.setItem(SESSION_KEYS[name], JSON.stringify(record));
    } else storage?.removeItem(SESSION_KEYS[name]);
  });
}

export function readDevice(name: DeviceKey, storage = getBrowserStorage()): string | null {
  try {
    return storage?.getItem(DEVICE_KEYS[name]) ?? null;
  } catch {
    return null;
  }
}

export function writeDevice(name: DeviceKey, value: string, storage = getBrowserStorage()) {
  attempt(() => storage?.setItem(DEVICE_KEYS[name], value));
}

/** The storage owner of a session: none for a platform operator (no workspace) or an unusable session. */
export function storageOwner(user: Session | null | undefined): StorageOwner | null {
  if (!user || user.kind === 'OPERATOR') return null;
  const tenantId = user.tenant?.id;
  return typeof tenantId === 'string' && tenantId && user.id ? { tenantId, userId: user.id } : null;
}

/**
 * Sign-out: removes this owner's data, every session cache (the sign-in page that follows has no owner) and any
 * legacy unscoped value from the browser.
 */
export function clearOwnerData(owner: StorageOwner, storage: Storage | undefined = getBrowserStorage()) {
  const doomed = (key: string) => isLegacy(key) || (isSignOutData(key) && belongsTo(key, owner));
  removeWhere(storage, doomed);
  clearSessionCaches(storage, null);
}

/**
 * Called whenever `/api/auth/me` has been answered. Only the signed-in account may keep scoped data: everyone
 * else's is removed (an expired or forced sign-out found on the next load, a different account or workspace, a
 * closed browser). `null` means nobody is signed in. Legacy unscoped values have no owner and are always removed.
 */
export function reconcileStorageOwner(
  owner: StorageOwner | null,
  storage: Storage | undefined = getBrowserStorage(),
) {
  const doomed = (key: string) => isLegacy(key) || (isSignOutData(key) && !(owner && belongsTo(key, owner)));
  removeWhere(storage, doomed);
  clearSessionCaches(storage, owner);
}

/** Removes every session cache that is not `keep`'s (all of them for `null`, and any without a readable owner). */
function clearSessionCaches(storage: Storage | undefined, keep: StorageOwner | null) {
  if (!storage) return;
  for (const key of Object.values(SESSION_KEYS)) {
    attempt(() => {
      const raw = storage.getItem(key);
      if (raw === null) return;
      const record = sessionRecord(raw);
      if (!keep || record?.tenant !== keep.tenantId || record.user !== keep.userId) storage.removeItem(key);
    });
  }
}

/** The explicit sign-out of a session (the server session ended or is ending): see `clearOwnerData`. */
export function endBrowserSession(user: Session | null | undefined, storage?: Storage) {
  const owner = storageOwner(user);
  if (owner) clearOwnerData(owner, storage);
  else reconcileStorageOwner(null, storage);
}

function attempt(action: () => unknown) {
  try {
    action();
  } catch {
    // Storage full, blocked or partial: the app keeps working without it.
  }
}

function keysOf(storage: Storage): string[] {
  const keys: string[] = [];
  try {
    for (let index = 0; index < storage.length; index++) {
      const key = storage.key(index);
      if (key !== null) keys.push(key);
    }
  } catch {
    // Unreadable storage holds nothing to remove.
  }
  return keys;
}

function removeWhere(storage: Storage | undefined, doomed: (key: string) => boolean) {
  if (!storage) return;
  for (const key of keysOf(storage).filter(doomed)) attempt(() => storage.removeItem(key));
}

function isLegacy(key: string) {
  return families.some(
    (family) =>
      family.legacy === key || (family.legacyPrefix !== undefined && key.startsWith(family.legacyPrefix)),
  );
}

/** A scoped key of a family that sign-out removes (the owner segments are checked by `belongsTo`). */
function isSignOutData(key: string) {
  return families.some((family) => !family.survivesSignOut && key.startsWith(`${family.prefix}:`));
}

function belongsTo(key: string, owner: StorageOwner) {
  const family = families.find((candidate) => key.startsWith(`${candidate.prefix}:`));
  if (!family) return false;
  const [tenant, user] = key.slice(family.prefix.length + 1).split(':');
  return tenant === segment(owner.tenantId) && user === segment(owner.userId);
}
