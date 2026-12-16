import { request, token as refreshCsrfToken } from '../../lib/api';
import type { RequestError } from '../../lib/api';
import type { Locale } from '../i18n/locale';

/**
 * V97 (MB-0g): a provisioned workspace's first administrator sets their own password through a single-use activation
 * link (`/activate#token=…`) instead of a temporary password shown to the operator. The token travels in the fragment,
 * so it is never sent to the server in a request line or a `Referer` header.
 */
export const ACTIVATE_PATH = '/activate';
export const ACTIVATION_INVALID = 'ACTIVATION_INVALID';
const TOKEN_MAX = 512;

/** An issued activation link: `path` is `/activate#token=<token>`, `expiresAt` an ISO instant. */
export type Activation = { path: string; expiresAt: string };
/** `POST /api/auth/activation/check`. */
export type ActivationDetails = { email: string; workspaceName: string; expiresAt: string };

export const SESSION_EXPIRED_MESSAGE =
  'Your browser session expired while this page was open, and it could not be renewed. The activation link may still work: reopen the original link from your message to try again.';

export const RATE_LIMITED_MESSAGE =
  'Too many attempts from this browser. Wait a few minutes, then open the activation link again.';

/** The token in a `#token=<token>` fragment (other `&`-separated parameters are ignored), or null. */
export function parseActivationHash(hash: string): string | null {
  const fragment = hash.startsWith('#') ? hash.slice(1) : hash;
  const part = fragment.split('&').find((entry) => entry.startsWith('token='));
  if (part === undefined) return null;
  let value: string;
  try {
    value = decodeURIComponent(part.slice('token='.length));
  } catch {
    return null;
  }
  return value && value.length <= TOKEN_MAX && !/\s/.test(value) ? value : null;
}

/** Removes the fragment, and with it the token, from the address bar and the current history entry. */
export function clearActivationHash(
  location: Pick<Location, 'hash' | 'pathname' | 'search'> = window.location,
  history: Pick<History, 'replaceState' | 'state'> = window.history,
) {
  if (!location.hash) return;
  history.replaceState(history.state, '', `${location.pathname}${location.search}`);
}

/** The absolute link to hand over, or null when `path` would leave this origin. */
export function activationUrl(path: string, origin: string): string | null {
  if (!path.startsWith('/') || path.startsWith('//')) return null;
  try {
    const url = new URL(path, origin);
    return url.origin === new URL(origin).origin ? url.href : null;
  } catch {
    return null;
  }
}

/** An instant in the viewer's own time zone, e.g. `17 Dec 2026, 10:30 am`. */
export function formatExpiry(locale: Locale, iso: string, timeZone?: string): string {
  const date = new Date(iso);
  if (!iso || Number.isNaN(date.getTime())) return '—';
  return date.toLocaleString(locale, { dateStyle: 'medium', timeStyle: 'short', timeZone });
}

function problem(error: unknown): 'invalid' | 'rate-limited' | 'session-expired' | null {
  const { status, code } = (error ?? {}) as RequestError;
  if (status === 429) return 'rate-limited';
  if (code === ACTIVATION_INVALID) return 'invalid';
  if (status === 403) return 'session-expired';
  return null;
}

/** A 403 without a code is an expired CSRF token (30-minute idle session): renew it and repeat the call once. */
async function retryExpiredToken<T>(call: () => Promise<T>, signal?: AbortSignal): Promise<T> {
  try {
    return await call();
  } catch (error) {
    if (signal?.aborted || problem(error) !== 'session-expired') throw error;
    await refreshCsrfToken(signal);
    return call();
  }
}

export type CheckOutcome =
  | { kind: 'ready'; details: ActivationDetails }
  | { kind: 'invalid' }
  | { kind: 'rate-limited' }
  | { kind: 'session-expired' }
  | { kind: 'error'; message: string };

/** Looks the link up without using it. Aborting rethrows, so a cancelled check changes nothing. */
export async function checkActivation(token: string, signal?: AbortSignal): Promise<CheckOutcome> {
  try {
    const details = await retryExpiredToken(
      () =>
        request<ActivationDetails>('/auth/activation/check', { token }, undefined, {
          signal,
          refreshSessionOnError: false,
        }),
      signal,
    );
    return { kind: 'ready', details };
  } catch (error) {
    if (signal?.aborted) throw error;
    const kind = problem(error);
    return kind ? { kind } : { kind: 'error', message: (error as Error).message };
  }
}

/** What `/activate` shows: the check runs first, `ready` shows the form, `done` follows a successful submission. */
export type ActivationPhase =
  | { name: 'checking' }
  | { name: 'ready'; details: ActivationDetails }
  | { name: 'done'; details: ActivationDetails }
  | { name: 'invalid' }
  | { name: 'rate-limited' }
  | { name: 'session-expired' }
  | { name: 'unavailable'; message: string };

export function phaseAfterCheck(outcome: CheckOutcome): ActivationPhase {
  switch (outcome.kind) {
    case 'ready':
      return { name: 'ready', details: outcome.details };
    case 'error':
      return { name: 'unavailable', message: outcome.message };
    default:
      return { name: outcome.kind };
  }
}

export type SubmitOutcome =
  { kind: 'done' } | { kind: 'invalid' } | { kind: 'rate-limited' } | { kind: 'rejected'; message: string };

/** Sets the password and uses the link. A refused password (policy) leaves the link usable. */
export async function submitActivation(token: string, password: string): Promise<SubmitOutcome> {
  try {
    await retryExpiredToken(() =>
      request<void>('/auth/activation', { token, password }, undefined, { refreshSessionOnError: false }),
    );
    return { kind: 'done' };
  } catch (error) {
    const kind = problem(error);
    if (kind === 'session-expired') return { kind: 'rejected', message: SESSION_EXPIRED_MESSAGE };
    return kind ? { kind } : { kind: 'rejected', message: (error as Error).message };
  }
}
