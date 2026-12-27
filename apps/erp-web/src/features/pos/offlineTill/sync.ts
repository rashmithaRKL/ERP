import { uncertain } from '../offline';
import { tillKeys } from './store';
import type { OfflineOwner, OfflineTillStore } from './store';
import type { QueuedSale } from './core';
import { englishText } from '../../i18n/catalog';
import type { Translate } from '../../i18n/LocaleProvider';

/**
 * V123: sending the sales taken offline, oldest offline number first, each with the idempotency key it was saved
 * with. A confirmed sale (posted, flagged or held by the server: all recorded) leaves the device; a network failure or
 * server fault stops the run and keeps the rest for the next attempt; a refusal (4xx) keeps the sale on the device as
 * rejected, for a manager, and the run goes on with the next one.
 */

export type ImportResult = {
  id: string;
  /** V126: QUEUED when a shop server took the sale while the cloud is unreachable (it forwards it later). */
  status: 'POSTED' | 'HELD' | 'QUEUED';
  review_status: 'NONE' | 'OPEN';
  number: string;
};

export type SyncSummary = {
  posted: number;
  flagged: number;
  held: number;
  rejected: number;
  /** V126: taken by the shop server, which forwards them to the cloud in order. */
  handed: number;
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
  const summary: SyncSummary = { posted: 0, flagged: 0, held: 0, rejected: 0, handed: 0, stopped: false };
  const waiting = (await queuedSales(store, owner, register)).sort((a, b) => a.offlineNo - b.offlineNo);
  for (const sale of waiting) {
    if (sale.state !== 'queued') continue;
    const key = tillKeys.sale(owner, register, sale.offlineNo);
    try {
      const result = await send(sale);
      await store.remove(key);
      if (result.status === 'QUEUED') summary.handed++;
      else if (result.status === 'HELD') summary.held++;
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
export function syncMessage(summary: SyncSummary, t: Translate = englishText): string {
  const parts: string[] = [];
  const sent = summary.posted + summary.flagged + summary.held;
  if (sent)
    parts.push(sent === 1 ? t('1 offline sale synced') : t('{count} offline sales synced', { count: sent }));
  if (summary.handed)
    parts.push(
      summary.handed === 1
        ? t('1 offline sale handed to the shop server')
        : t('{count} offline sales handed to the shop server', { count: summary.handed }),
    );
  if (summary.flagged) parts.push(t('{count} flagged for the manager', { count: summary.flagged }));
  if (summary.held) parts.push(t('{count} held for the manager', { count: summary.held }));
  if (summary.rejected) parts.push(t('{count} refused (kept on this device)', { count: summary.rejected }));
  return parts.join(' · ');
}

// ------------------------------------------------------------------ connectivity

export type Connectivity = {
  browserOnline: boolean;
  serverReachable: boolean;
  /** V126: the shop server answers while the cloud behind it does not (the till sells offline through it). */
  shop?: boolean;
};

/**
 * The till sells offline when the browser says it is offline, or when the server stopped answering (a failed fetch or
 * a timeout while the browser still reports a network): `fail` marks it unreachable until a request succeeds again.
 * `shop` (V126): the till's address is a shop server that answers, but its cloud does not; the till sells offline and
 * hands its sales to the shop server.
 */
export function nextConnectivity(
  state: Connectivity,
  event: 'online' | 'offline' | 'fail' | 'reached' | 'shop',
): Connectivity {
  switch (event) {
    case 'online':
      return { ...state, browserOnline: true };
    case 'offline':
      return { ...state, browserOnline: false, shop: false };
    case 'fail':
      return { ...state, serverReachable: false, shop: false };
    case 'reached':
      return { browserOnline: true, serverReachable: true, shop: false };
    case 'shop':
      return { browserOnline: true, serverReachable: false, shop: true };
  }
}

export const connected = (state: Connectivity) => state.browserOnline && state.serverReachable;

/** V126: the shop server answered for its cloud, which it cannot reach (the till's address is a shop server). */
export function shopAnswered(error: unknown): boolean {
  const code = (error as { code?: string } | null)?.code;
  return code === 'CLOUD_UNREACHABLE' || code === 'SHOP_SERVER_REVOKED' || code === 'SHOP_SERVER_NOT_PAIRED';
}

/** The event a failed request means: no answer, the shop server answering for its cloud, or an answer. */
export function failureEvent(error: unknown): 'fail' | 'shop' | 'reached' {
  if (shopAnswered(error)) return 'shop';
  return unreachable(error) ? 'fail' : 'reached';
}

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
