/**
 * MB-0i operator session timing. The server ends an operator session after `idleTimeoutSeconds` without a request
 * and at `absoluteExpiresAt` whatever the activity. The console mirrors the idle clock from the last answered
 * operator request (`touchOperatorSession`), warns one minute before the earlier deadline and signs out when it passes.
 * Kept in memory only: nothing about the operator session is written to browser storage.
 */

export const WARNING_MS = 60_000;
/** Used until the server reports its own idle timeout. */
export const DEFAULT_IDLE_SECONDS = 15 * 60;

let lastContact = Date.now();
const listeners = new Set<() => void>();

export function touchOperatorSession(at = Date.now()) {
  lastContact = at;
  listeners.forEach((listener) => listener());
}

export function lastOperatorContact() {
  return lastContact;
}

export function onOperatorContact(listener: () => void) {
  listeners.add(listener);
  return () => void listeners.delete(listener);
}

export type IdlePhase = 'active' | 'warning' | 'expired';

export type IdleState = {
  phase: IdlePhase;
  secondsLeft: number;
  /** The absolute session end comes first, so "stay signed in" cannot extend it. */
  absolute: boolean;
};

export function idleState(
  now: number,
  contact: number,
  idleSeconds: number,
  absoluteExpiresAt: number | null,
  warningMs = WARNING_MS,
): IdleState {
  const idleDeadline = contact + idleSeconds * 1000;
  const absolute = absoluteExpiresAt !== null && absoluteExpiresAt <= idleDeadline;
  const deadline = absolute ? absoluteExpiresAt : idleDeadline;
  const left = deadline - now;
  return {
    phase: left <= 0 ? 'expired' : left <= warningMs ? 'warning' : 'active',
    secondsLeft: Math.max(0, Math.ceil(left / 1000)),
    absolute,
  };
}
