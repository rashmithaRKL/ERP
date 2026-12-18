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
 *
 * The offline write queue is IndexedDB (`features/offline/store.ts`, owner-indexed) and is never cleared here. Code
 * outside this module and those two stores must not touch `localStorage`, `sessionStorage` or IndexedDB
 * (`browserStorage.test.ts` enforces it).
 */

/** One account in one workspace. */
export type StorageOwner = { tenantId: string; userId: string };

/** Display preferences needed before anyone signs in: unscoped, kept at sign-out. */
export const DEVICE_KEYS = {
  theme: 'dex-theme',
  locale: 'dex-locale',
  motion: 'dex-motion',
} as const;
export type DeviceKey = keyof typeof DEVICE_KEYS;

type Family = {
  prefix: string;
  /** The unscoped key written before MB-1f: adopted by the first signed-in reader, then deleted. */
  legacy?: string;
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
  posRegister: { prefix: 'dex-pos-register', survivesSignOut: true },
  posTill: { prefix: 'dex-pos-till', survivesSignOut: true },
} as const satisfies Record<string, Family>;
export type ScopedFamily = keyof typeof SCOPED_FAMILIES;

const families = Object.values<Family>(SCOPED_FAMILIES);

function defaultStorage(): Storage | undefined {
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

/** The scoped record, or `null`. The first read after MB-1f moves a legacy unscoped value into this owner's key. */
export function readScoped(
  family: ScopedFamily,
  owner: StorageOwner,
  storage: Storage | undefined = defaultStorage(),
): string | null {
  try {
    if (!storage) return null;
    const key = scopedKey(family, owner);
    const own = storage.getItem(key);
    if (own !== null) return own;
    const { legacy } = SCOPED_FAMILIES[family] as Family;
    if (!legacy) return null;
    const old = storage.getItem(legacy);
    if (old === null) return null;
    // Whoever reads first adopts the value; deleting the legacy key keeps it from ever reaching a second account.
    attempt(() => storage.setItem(key, old));
    attempt(() => storage.removeItem(legacy));
    return old;
  } catch {
    return null;
  }
}

export function writeScoped(
  family: ScopedFamily,
  owner: StorageOwner,
  value: string,
  storage: Storage | undefined = defaultStorage(),
) {
  attempt(() => storage?.setItem(scopedKey(family, owner), value));
}

export function readDevice(name: DeviceKey, storage: Storage | undefined = defaultStorage()): string | null {
  try {
    return storage?.getItem(DEVICE_KEYS[name]) ?? null;
  } catch {
    return null;
  }
}

export function writeDevice(name: DeviceKey, value: string, storage: Storage | undefined = defaultStorage()) {
  attempt(() => storage?.setItem(DEVICE_KEYS[name], value));
}

/** The storage owner of a session: none for a platform operator (no workspace) or an unusable session. */
export function storageOwner(user: Session | null | undefined): StorageOwner | null {
  if (!user || user.kind === 'OPERATOR') return null;
  const tenantId = user.tenant?.id;
  return typeof tenantId === 'string' && tenantId && user.id ? { tenantId, userId: user.id } : null;
}

/** Sign-out: removes this owner's data (and any legacy unscoped value) from the browser. */
export function clearOwnerData(owner: StorageOwner, storage: Storage | undefined = defaultStorage()) {
  const doomed = (key: string) => isLegacy(key) || (isSignOutData(key) && belongsTo(key, owner));
  removeWhere(storage, doomed);
}

/**
 * Called whenever `/api/auth/me` has been answered. Only the signed-in account may keep scoped data: everyone
 * else's is removed (an expired or forced sign-out found on the next load, a different account or workspace, a
 * closed browser). `null` means nobody is signed in, which also removes legacy unscoped values.
 */
export function reconcileStorageOwner(
  owner: StorageOwner | null,
  storage: Storage | undefined = defaultStorage(),
) {
  const doomed = (key: string) =>
    (owner === null && isLegacy(key)) || (isSignOutData(key) && !(owner && belongsTo(key, owner)));
  removeWhere(storage, doomed);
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
  return families.some((family) => family.legacy === key);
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
