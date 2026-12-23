import { useEffect, useState } from 'react';
import { getBrowserStorage, scopedKey } from '../../lib/browserStorage';
import { emptyCart } from './cart';
import type { Cart } from './cart';

/**
 * LAN resilience of the till (V84). A sale is never completed offline: the server is the only place stock, the receipt
 * counter and the ledger move. What survives a dropped network or a reloaded browser is the cart being rung up and,
 * once Pay was pressed, the pending completion (its idempotency key and body): resending it after reconnecting either
 * completes the sale once or returns the receipt the server already made.
 */

/** A completion sent (or about to be sent) whose answer was not received. */
export type PendingCompletion = { key: string; body: unknown; total: string; startedAt: string };

type Saved = { cart: Cart; pending: PendingCompletion | null; savedAt: string };

/**
 * The till key includes the register and workspace account. It survives sign-out so that account can reopen
 * the cart or retry a pending completion.
 */
export const tillKey = (tenant: string, user: string, register: string) =>
  scopedKey('posTill', { tenantId: tenant, userId: user }, register);

function read(storage: Storage | undefined, key: string): Saved | null {
  try {
    const raw = storage?.getItem(key);
    if (!raw) return null;
    const saved = JSON.parse(raw) as Saved;
    if (!saved || typeof saved !== 'object' || !saved.cart || !Array.isArray(saved.cart.lines)) return null;
    return {
      cart: { ...emptyCart(), ...saved.cart },
      pending: saved.pending ?? null,
      savedAt: saved.savedAt,
    };
  } catch {
    return null;
  }
}

function write(storage: Storage | undefined, key: string, saved: Saved | null) {
  try {
    if (
      !saved ||
      (!saved.cart.lines.length && !saved.cart.customerId && !saved.cart.exchangeReturnId && !saved.pending)
    )
      storage?.removeItem(key);
    else storage?.setItem(key, JSON.stringify(saved));
  } catch {
    // Storage full or blocked (private mode): the cart still works in memory.
  }
}

/** The saved cart and pending completion of a till, or an empty cart. */
export function loadTill(
  key: string,
  storage = getBrowserStorage(),
): { cart: Cart; pending: PendingCompletion | null } {
  const saved = read(storage, key);
  return saved ? { cart: saved.cart, pending: saved.pending } : { cart: emptyCart(), pending: null };
}

/** Saves the cart (keeps the pending completion). An empty cart without a pending completion clears the entry. */
export function saveCart(key: string, cart: Cart, storage = getBrowserStorage()) {
  const pending = read(storage, key)?.pending ?? null;
  write(storage, key, { cart, pending, savedAt: new Date().toISOString() });
}

/** Records the completion about to be sent, before the request leaves, so a reload can resend the same key. */
export function savePending(
  key: string,
  cart: Cart,
  pending: PendingCompletion,
  storage = getBrowserStorage(),
) {
  write(storage, key, { cart, pending, savedAt: new Date().toISOString() });
}

/** The sale was completed (or definitely refused): forget the pending completion and start an empty cart. */
export function clearTill(key: string, storage = getBrowserStorage()) {
  write(storage, key, null);
}

/** Forgets only the pending completion (the server refused it: the cashier fixes the cart and pays again). */
export function clearPending(key: string, storage = getBrowserStorage()) {
  const saved = read(storage, key);
  if (saved) write(storage, key, { ...saved, pending: null });
}

/**
 * Whether a failed request may have reached the server: a network failure (no HTTP answer) or a gateway timeout. Such
 * a completion stays pending and is resent with the same key; a refusal with a status (409 prices changed, 400, 403)
 * is final.
 */
export function uncertain(error: unknown): boolean {
  const status = (error as { status?: number } | null)?.status;
  return status === undefined || status === 0 || status >= 500;
}

/**
 * V101: the server refused a session-bound command because the shift belongs to an earlier business date (409
 * `SHIFT_RECOVERY_REQUIRED`). A sale it refused this way was not recorded (a recorded one replays from its key first),
 * but the till keeps the pending completion and the cart: the cashier asks a manager to recover the shift.
 */
export function shiftRecoveryRequired(error: unknown): boolean {
  const failure = error as { status?: number; code?: string } | null;
  return failure?.status === 409 && failure.code === 'SHIFT_RECOVERY_REQUIRED';
}

/**
 * What a failed completion leaves on this device: `uncertain` keeps the pending completion to resend with its key,
 * `recovery` keeps it and the cart until a manager recovers the shift (V101), `refused` forgets the pending completion
 * and keeps the cart to pay again.
 */
export function completionFailure(error: unknown, replay = false): 'uncertain' | 'recovery' | 'refused' {
  const status = (error as { status?: number } | null)?.status;
  const replayAccessDenied = replay && (status === 401 || status === 403 || status === 404);
  if (replayAccessDenied || uncertain(error)) return 'uncertain';
  return shiftRecoveryRequired(error) ? 'recovery' : 'refused';
}

/** The browser's network state; the till disables Pay and shows a banner while offline. */
export function useOnline(): boolean {
  const [online, setOnline] = useState(() => (typeof navigator === 'undefined' ? true : navigator.onLine));
  useEffect(() => {
    const on = () => setOnline(true);
    const off = () => setOnline(false);
    window.addEventListener('online', on);
    window.addEventListener('offline', off);
    return () => {
      window.removeEventListener('online', on);
      window.removeEventListener('offline', off);
    };
  }, []);
  return online;
}

/**
 * The completion Pay sends now (Bakery POS Phase 2 double-submission guard): nothing while one is already in flight (a
 * double click, a double Enter or a key repeat), the saved pending completion with its original idempotency key when
 * one awaits an answer, and only otherwise a new one. The server replays a key it has seen, so however often the
 * same attempt is sent, at most one sale is recorded.
 */
export function completionAttempt(
  inFlight: boolean,
  pending: PendingCompletion | null,
  create: () => PendingCompletion,
): PendingCompletion | null {
  if (inFlight) return null;
  return pending ?? create();
}

/**
 * Whether the till resends its pending completion by itself: the network just came back (offline → online), an answer
 * is still owed, and nothing is in flight. The resend uses the saved key, so it completes the sale once or returns the
 * receipt already made.
 */
export function resendOnReconnect(
  wasOnline: boolean,
  online: boolean,
  pending: PendingCompletion | null,
  inFlight: boolean,
): boolean {
  return !wasOnline && online && !!pending && !inFlight;
}
