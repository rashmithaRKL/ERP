import { uncertain } from '../offline';
import { tillKeys } from './store';
import type { OfflineOwner, OfflineTillStore } from './store';
import type { QueuedSale } from './core';

/**
 * V123: sending the sales taken offline, oldest offline number first, each with the idempotency key it was saved
 * with. A confirmed sale (posted, flagged or held by the server: all recorded) leaves the device; a network failure or
 * server fault stops the run and keeps the rest for the next attempt; a refusal (4xx) keeps the sale on the device as
 * rejected, for a manager, and the run goes on with the next one.
 */

export type ImportResult = {
  id: string;
  status: 'POSTED' | 'HELD';
  review_status: 'NONE' | 'OPEN';
  number: string;
};

export type SyncSummary = {
  posted: number;
  flagged: number;
  held: number;
  rejected: number;
  /** The run stopped on a network failure; the remaining sales wait. */
  stopped: boolean;
};

/**
 * Failures that are not the sale's fault: no answer, a server fault, an expired sign-in (401), a refused session or
 * CSRF token (403), a timeout (408) or a rate limit (429). The sale waits for the next run.
 */
export function retryLater(error: unknown): boolean {
  const status = (error as { status?: number } | null)?.status;
  return uncertain(error) || status === 401 || status === 403 || status === 408 || status === 429;
}

export async function queuedSales(store: OfflineTillStore, owner: OfflineOwner, register: string) {
  return store.list<QueuedSale>(tillKeys.sales(owner, register));
}

export async function syncQueue(
  store: OfflineTillStore,
  owner: OfflineOwner,
  register: string,
  send: (sale: QueuedSale) => Promise<ImportResult>,
): Promise<SyncSummary> {
  const summary: SyncSummary = { posted: 0, flagged: 0, held: 0, rejected: 0, stopped: false };
  const waiting = (await queuedSales(store, owner, register)).sort((a, b) => a.offlineNo - b.offlineNo);
  for (const sale of waiting) {
    if (sale.state !== 'queued') continue;
    const key = tillKeys.sale(owner, register, sale.offlineNo);
    try {
      const result = await send(sale);
      await store.remove(key);
      if (result.status === 'HELD') summary.held++;
      else if (result.review_status === 'OPEN') summary.flagged++;
      else summary.posted++;
    } catch (error) {
      if (retryLater(error)) {
        summary.stopped = true;
        break;
      }
      await store.put(key, { ...sale, state: 'rejected', failure: (error as Error).message });
      summary.rejected++;
    }
  }
  return summary;
}

/** Puts a rejected sale back in the queue (after the manager fixed the cause). */
export async function retryRejected(
  store: OfflineTillStore,
  owner: OfflineOwner,
  register: string,
  offlineNo: number,
) {
  const key = tillKeys.sale(owner, register, offlineNo);
  const sale = await store.get<QueuedSale>(key);
  if (sale?.state === 'rejected') await store.put(key, { ...sale, state: 'queued', failure: undefined });
}

/** What the till shows after a sync run (empty when nothing was sent). */
export function syncMessage(summary: SyncSummary): string {
  const parts: string[] = [];
  const sent = summary.posted + summary.flagged + summary.held;
  if (sent) parts.push(`${sent} offline ${sent === 1 ? 'sale' : 'sales'} synced`);
  if (summary.flagged) parts.push(`${summary.flagged} flagged for the manager`);
  if (summary.held) parts.push(`${summary.held} held for the manager`);
  if (summary.rejected) parts.push(`${summary.rejected} refused (kept on this device)`);
  return parts.join(' · ');
}

// ------------------------------------------------------------------ connectivity

export type Connectivity = { browserOnline: boolean; serverReachable: boolean };

/**
 * The till sells offline when the browser says it is offline, or when the server stopped answering (a failed fetch or
 * a timeout while the browser still reports a network): `fail` marks it unreachable until a request succeeds again.
 */
export function nextConnectivity(
  state: Connectivity,
  event: 'online' | 'offline' | 'fail' | 'reached',
): Connectivity {
  switch (event) {
    case 'online':
      return { ...state, browserOnline: true };
    case 'offline':
      return { ...state, browserOnline: false };
    case 'fail':
      return { ...state, serverReachable: false };
    case 'reached':
      return { browserOnline: true, serverReachable: true };
  }
}

export const connected = (state: Connectivity) => state.browserOnline && state.serverReachable;

/** A request failure that means the server could not be reached (no HTTP answer, a gateway failure or a timeout). */
export function unreachable(error: unknown): boolean {
  const status = (error as { status?: number } | null)?.status;
  return status === undefined || status === 0 || status === 502 || status === 503 || status === 504;
}

/** Rejects with a status-less error after `ms` (a hung network counts as a failed fetch). */
export function withTimeout<T>(promise: Promise<T>, ms: number, abort?: AbortController): Promise<T> {
  return new Promise<T>((resolve, reject) => {
    const timer = setTimeout(() => {
      abort?.abort();
      reject(new Error('The server did not answer in time.'));
    }, ms);
    promise.then(
      (value) => {
        clearTimeout(timer);
        resolve(value);
      },
      (error) => {
        clearTimeout(timer);
        reject(error);
      },
    );
  });
}
