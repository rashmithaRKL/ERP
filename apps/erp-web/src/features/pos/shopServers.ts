import { useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import { fmt } from '../../lib/format';
import { ago } from '../backups/backupStatus';
import { POS } from './api';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';

/**
 * V126 shop servers: the owner's view of each paired shop PC (`GET /pos/shop-servers`, `/api/state` key
 * `shop_servers`). The texts here are shared by the Setup card, the attention center and the business overview badge,
 * so all three say the same thing.
 */

export type ShopServerSync = {
  id?: string;
  status?: string;
  started_at?: string;
  finished_at: string | null;
  offline_since: string | null;
  sent: number;
  posted: number;
  flagged: number;
  held: number;
  refused: number;
};

export type ShopServer = {
  id: string;
  name: string;
  site_id: string;
  site_name: string;
  status: 'PENDING' | 'PAIRED' | 'REVOKED';
  connectivity: 'UNKNOWN' | 'ONLINE' | 'OFFLINE';
  offline_since: string | null;
  last_heartbeat_at: string | null;
  last_address?: string | null;
  paired_host?: string | null;
  paired_at?: string | null;
  pairing_expires_at?: string | null;
  version: string | null;
  queue_length: number;
  oldest_queued_at?: string | null;
  cloud_offline_since?: string | null;
  revoked_at?: string | null;
  revoke_reason?: string | null;
  created_by_name?: string;
  silent: boolean;
  update_required: boolean;
  min_version: string;
  last_sync: ShopServerSync | null;
  /** Only in the answer that created the shop server or issued a new code; null on a replay. */
  pairing_code?: string | null;
};

export type ShopServerDetail = ShopServer & {
  syncs: ShopServerSync[];
  blocks: {
    id: string;
    register_code: string;
    register_name: string;
    first_no: number;
    last_no: number;
    last_used_no: number | null;
    status: string;
    receipt_prefix: string;
  }[];
};

export type ShopServers = { items: ShopServer[]; min_version: string; silent_after_seconds: number };

export const SHOP_SERVER_PATH = '/pos?tab=setup';
/** Offline sync review sits on the Sessions view. */
export const OFFLINE_REVIEW_PATH = '/pos?tab=sessions';
/** A sync with sales to review stays in the attention center for a day. */
const RECENT_SYNC_MS = 24 * 3600 * 1000;

export function useShopServers(enabled = true) {
  return useQuery({
    queryKey: [POS, 'shop-servers'],
    queryFn: () => request<ShopServers>('/pos/shop-servers'),
    enabled,
    refetchInterval: 30_000,
  });
}

export function useShopServer(id: string | null) {
  return useQuery({
    queryKey: [POS, 'shop-servers', id],
    queryFn: () => request<ShopServerDetail>(`/pos/shop-servers/${id}`),
    enabled: !!id,
  });
}

/** Business clock time (Asia/Colombo) of an instant: "10:42". */
export function clock(iso: string | null | undefined): string {
  if (!iso) return '';
  const at = new Date(iso);
  if (Number.isNaN(at.getTime())) return '';
  return at.toLocaleTimeString('en-GB', {
    timeZone: 'Asia/Colombo',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false,
  });
}

const sales = (n: number, t: Translate = englishText) =>
  n === 1 ? t('1 sale') : t('{count} sales', { count: fmt(n) });

/** Whether the owner should treat the shop server as offline now (the watch marked it, or it fell silent). */
export function isOffline(row: ShopServer): boolean {
  return row.status === 'PAIRED' && (row.connectivity === 'OFFLINE' || row.silent);
}

/** "Front shop server offline since 10:42 · 37 sales waiting". */
export function offlineText(row: ShopServer, t: Translate = englishText): string {
  const since = clock(row.offline_since ?? row.last_heartbeat_at);
  const waiting =
    row.queue_length > 0 ? ` · ${t('{sales} waiting', { sales: sales(row.queue_length, t) })}` : '';
  const offline = since
    ? t('{name} offline since {time}', { name: row.name, time: since })
    : t('{name} offline', { name: row.name });
  return `${offline}${waiting}`;
}

/** "37 offline sales synced, 2 need review" (as the cloud's SHOP_SERVER_SYNCED audit says it). */
export function syncText(sync: ShopServerSync | null | undefined, t: Translate = englishText): string {
  if (!sync) return t('No offline sales forwarded yet');
  const synced = sync.posted + sync.flagged + sync.held;
  const review = sync.flagged + sync.held;
  const already = Math.max(0, sync.sent - synced - sync.refused);
  let out =
    synced === 0 && already > 0
      ? already === 1
        ? t('1 offline sale already synced')
        : t('{count} offline sales already synced', { count: fmt(already) })
      : (synced === 1
          ? t('1 offline sale synced')
          : t('{count} offline sales synced', { count: fmt(synced) })) +
        (already > 0 ? `, ${t('{count} already synced', { count: fmt(already) })}` : '');
  if (review > 0)
    out += `, ${review === 1 ? t('1 needs review') : t('{count} need review', { count: fmt(review) })}`;
  if (sync.refused > 0) out += `, ${t('{count} refused', { count: fmt(sync.refused) })}`;
  return out;
}

/** The connectivity badge of a shop server on the Setup card. */
export function statusBadge(row: ShopServer, now: Date): { tone: string; label: string } {
  if (row.status === 'REVOKED') return { tone: 'gray', label: 'Revoked' };
  if (row.status === 'PENDING') return { tone: 'blue', label: 'Waiting for pairing' };
  if (isOffline(row))
    return { tone: 'red', label: `Offline since ${clock(row.offline_since ?? row.last_heartbeat_at)}` };
  if (row.cloud_offline_since) return { tone: 'amber', label: 'Online · catching up' };
  return { tone: 'teal', label: `Online · heard ${ago(row.last_heartbeat_at, now)}` };
}

export type ShopServerNotice = {
  key: string;
  tone: 'red' | 'amber' | 'blue';
  title: string;
  body: string;
};

/**
 * Attention notices: a shop server offline (red), a recent forwarding run with sales to review (amber), a shop server
 * older than the cloud needs (blue: it keeps selling, the shop installs the update when it suits them).
 */
export function shopServerNotices(rows: ShopServer[] | undefined, now: Date): ShopServerNotice[] {
  const out: ShopServerNotice[] = [];
  for (const row of rows ?? []) {
    if (row.status !== 'PAIRED') continue;
    if (isOffline(row))
      out.push({
        key: `shop-offline:${row.id}`,
        tone: 'red',
        title: offlineText(row),
        body: `${row.site_name}: the tills keep selling through the shop server; its sales sync when it reaches the cloud again. Last heard ${ago(row.last_heartbeat_at, now)}.`,
      });
    const sync = row.last_sync;
    const review = sync ? sync.flagged + sync.held : 0;
    const finished = sync?.finished_at ? Date.parse(sync.finished_at) : NaN;
    if (sync && review > 0 && now.getTime() - finished < RECENT_SYNC_MS)
      out.push({
        key: `shop-synced:${row.id}:${sync.finished_at}`,
        tone: 'amber',
        title: syncText(sync),
        body: `${row.name}, ${clock(sync.finished_at)}: open Offline sync review to check the flagged and held sales.`,
      });
    if (row.update_required)
      out.push({
        key: `shop-update:${row.id}`,
        tone: 'blue',
        title: `Update shop server ${row.name}`,
        body: `It runs ${row.version ?? 'an older version'}; the cloud needs ${row.min_version} or newer. It keeps selling until you install the update.`,
      });
  }
  return out;
}

/** The business overview badge: the worst shop server state in one line, or null when every shop server is fine. */
export function shopServerBadge(
  rows: ShopServer[] | undefined,
  t: Translate = englishText,
): { tone: 'red' | 'amber'; label: string } | null {
  const paired = (rows ?? []).filter((r) => r.status === 'PAIRED');
  const offline = paired.filter(isOffline);
  if (offline.length === 1) return { tone: 'red', label: offlineText(offline[0], t) };
  if (offline.length > 1) {
    const waiting = offline.reduce((sum, r) => sum + r.queue_length, 0);
    return {
      tone: 'red',
      label: t('{count} shop servers offline · {sales} waiting', {
        count: offline.length,
        sales: sales(waiting, t),
      }),
    };
  }
  const updates = paired.filter((r) => r.update_required);
  if (updates.length)
    return { tone: 'amber', label: t('Update shop server {name}', { name: updates[0].name }) };
  return null;
}
