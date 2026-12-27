/**
 * V123: the offline unlock code. While signed in online, a cashier sets a 6–12 digit code on this device; the device
 * keeps only a salted PBKDF2-SHA-256 hash of it with an expiry (the end of the offline pack's life) and counts wrong
 * attempts. It opens the offline till when the app starts without the network; it never leaves the device and is not
 * the account password. Five wrong codes, or the expiry, lock it until the cashier signs in online again.
 */

import { englishText } from '../../i18n/catalog';
import type { Translate } from '../../i18n/LocaleProvider';

export const UNLOCK_ATTEMPTS = 5;
export const UNLOCK_ITERATIONS = 150_000;

export type Unlock = {
  tenantId: string;
  userId: string;
  name: string;
  tenantName: string;
  registerId: string;
  salt: string;
  iterations: number;
  hash: string;
  expiresAt: string;
  failures: number;
};

export type UnlockResult = 'ok' | 'wrong' | 'locked' | 'expired';

const hex = (bytes: ArrayBuffer | Uint8Array) =>
  Array.from(new Uint8Array(bytes), (b) => b.toString(16).padStart(2, '0')).join('');

const unhex = (value: string) => new Uint8Array(value.match(/../g)?.map((b) => parseInt(b, 16)) ?? []);

/** Whether this browser can keep an unlock code (WebCrypto needs HTTPS or localhost). */
export const unlockSupported = () => typeof globalThis.crypto?.subtle?.importKey === 'function';

async function derive(pin: string, salt: Uint8Array, iterations: number): Promise<string> {
  const key = await globalThis.crypto.subtle.importKey(
    'raw',
    new TextEncoder().encode(pin),
    'PBKDF2',
    false,
    ['deriveBits'],
  );
  const bits = await globalThis.crypto.subtle.deriveBits(
    { name: 'PBKDF2', hash: 'SHA-256', salt: salt as BufferSource, iterations },
    key,
    256,
  );
  return hex(bits);
}

/** Why this code cannot be the unlock code (empty when it can). */
export function unlockCodeProblem(pin: string, t: Translate = englishText): string {
  if (!/^[0-9]{6,12}$/.test(pin)) return t('Use 6 to 12 digits.');
  if (/^(\d)\1+$/.test(pin)) return t('Choose a code that is not one repeated digit.');
  if ('01234567890123'.includes(pin) || '98765432109876'.includes(pin))
    return t('Choose a code that is not a sequence.');
  return '';
}

export async function makeUnlock(
  pin: string,
  owner: Omit<Unlock, 'salt' | 'iterations' | 'hash' | 'failures'>,
  iterations = UNLOCK_ITERATIONS,
): Promise<Unlock> {
  const salt = globalThis.crypto.getRandomValues(new Uint8Array(16));
  return { ...owner, salt: hex(salt), iterations, hash: await derive(pin, salt, iterations), failures: 0 };
}

/** Checks a code; the returned unlock (with its failure count) replaces the stored one. */
export async function checkUnlock(
  unlock: Unlock,
  pin: string,
  now = Date.now(),
): Promise<{ result: UnlockResult; unlock: Unlock }> {
  if (Date.parse(unlock.expiresAt) <= now) return { result: 'expired', unlock };
  if (unlock.failures >= UNLOCK_ATTEMPTS) return { result: 'locked', unlock };
  const hash = await derive(pin, unhex(unlock.salt), unlock.iterations);
  let same = hash.length === unlock.hash.length;
  for (let i = 0; i < hash.length; i++) same = hash[i] === unlock.hash[i] && same;
  if (same) return { result: 'ok', unlock: { ...unlock, failures: 0 } };
  const next = { ...unlock, failures: unlock.failures + 1 };
  return { result: next.failures >= UNLOCK_ATTEMPTS ? 'locked' : 'wrong', unlock: next };
}
