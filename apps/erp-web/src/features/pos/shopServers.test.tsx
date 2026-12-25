import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import { shopServerGroups } from '../attention/shopServerAttention';
import { ShopServerList } from './ShopServerCard';
import {
  clock,
  isOffline,
  offlineText,
  shopServerBadge,
  shopServerNotices,
  statusBadge,
  syncText,
} from './shopServers';
import type { ShopServer, ShopServerSync } from './shopServers';

const NOW = new Date('2026-12-25T06:00:00Z');
const minutesAgo = (m: number) => new Date(NOW.getTime() - m * 60_000).toISOString();
const noop = () => undefined;

const sync = (over: Partial<ShopServerSync> = {}): ShopServerSync => ({
  finished_at: minutesAgo(30),
  offline_since: '2026-12-25T05:12:00Z',
  sent: 37,
  posted: 35,
  flagged: 2,
  held: 0,
  refused: 0,
  ...over,
});

const server = (over: Partial<ShopServer> = {}): ShopServer => ({
  id: 'ss-1',
  name: 'Front shop server',
  site_id: 'site-1',
  site_name: 'Colombo shop',
  status: 'PAIRED',
  connectivity: 'ONLINE',
  offline_since: null,
  last_heartbeat_at: minutesAgo(0.5),
  paired_host: 'FRONT-COUNTER-PC',
  last_address: '192.168.1.20',
  version: '0.1.0',
  queue_length: 0,
  silent: false,
  update_required: false,
  min_version: '0.1.0',
  last_sync: null,
  ...over,
});

// 05:12 UTC is 10:42 in Colombo (UTC+05:30).
const offline = server({
  connectivity: 'OFFLINE',
  offline_since: '2026-12-25T05:12:00Z',
  last_heartbeat_at: '2026-12-25T05:12:00Z',
  queue_length: 37,
  silent: true,
});

describe('V126 shop server texts', () => {
  it('says when a shop server went offline in business time and how many sales wait', () => {
    expect(clock('2026-12-25T05:12:00Z')).toBe('10:42');
    expect(offlineText(offline)).toBe('Front shop server offline since 10:42 · 37 sales waiting');
    expect(offlineText({ ...offline, queue_length: 1 })).toBe(
      'Front shop server offline since 10:42 · 1 sale waiting',
    );
    expect(offlineText({ ...offline, queue_length: 0 })).toBe('Front shop server offline since 10:42');
    expect(isOffline(offline)).toBe(true);
    // Silent without the watch's verdict yet still counts; a pending or revoked one never does.
    expect(isOffline(server({ silent: true }))).toBe(true);
    expect(isOffline(server({ status: 'PENDING', connectivity: 'UNKNOWN', silent: false }))).toBe(false);
    expect(isOffline(server({ status: 'REVOKED', connectivity: 'OFFLINE' }))).toBe(false);
  });

  it('summarises a forwarding run as the cloud audits it', () => {
    expect(syncText(sync())).toBe('37 offline sales synced, 2 need review');
    expect(syncText(sync({ sent: 6, posted: 6, flagged: 0 }))).toBe('6 offline sales synced');
    expect(syncText(sync({ sent: 2, posted: 0, flagged: 0 }))).toBe('2 offline sales already synced');
    expect(syncText(sync({ sent: 3, posted: 1, flagged: 0, held: 1, refused: 1 }))).toBe(
      '2 offline sales synced, 1 needs review, 1 refused',
    );
    expect(syncText(null)).toBe('No offline sales forwarded yet');
  });

  it('badges each state on the setup card', () => {
    expect(statusBadge(server(), NOW)).toEqual({ tone: 'teal', label: 'Online · heard just now' });
    expect(statusBadge(offline, NOW)).toEqual({ tone: 'red', label: 'Offline since 10:42' });
    expect(statusBadge(server({ cloud_offline_since: minutesAgo(5) }), NOW).tone).toBe('amber');
    expect(statusBadge(server({ status: 'PENDING' }), NOW).label).toBe('Waiting for pairing');
    expect(statusBadge(server({ status: 'REVOKED' }), NOW).label).toBe('Revoked');
  });
});

describe('V126 owner attention', () => {
  it('raises an offline shop server, a recent sync with sales to review and an old version', () => {
    const notices = shopServerNotices(
      [
        offline,
        server({ id: 'ss-2', name: 'Back shop server', last_sync: sync() }),
        server({ id: 'ss-3', name: 'Kandy shop server', update_required: true, version: '0.0.9' }),
        server({ id: 'ss-4', status: 'REVOKED', connectivity: 'OFFLINE', silent: true }),
      ],
      NOW,
    );
    expect(notices.map((n) => [n.tone, n.title])).toEqual([
      ['red', 'Front shop server offline since 10:42 · 37 sales waiting'],
      ['amber', '37 offline sales synced, 2 need review'],
      ['blue', 'Update shop server Kandy shop server'],
    ]);
    // A day-old sync no longer asks for attention; a clean one never did.
    expect(
      shopServerNotices([server({ last_sync: sync({ finished_at: minutesAgo(25 * 60) }) })], NOW),
    ).toEqual([]);
    expect(shopServerNotices([server({ last_sync: sync({ flagged: 0, posted: 37 }) })], NOW)).toEqual([]);
  });

  it('groups them for the attention center: one shop server by name, several by count', () => {
    const one = shopServerGroups([offline], NOW);
    expect(one).toHaveLength(1);
    expect(one[0]).toMatchObject({
      key: 'shop-servers-offline',
      tone: 'red',
      count: 1,
      title: 'Front shop server offline since 10:42 · 37 sales waiting',
      path: '/pos?tab=setup',
    });
    const two = shopServerGroups([offline, { ...offline, id: 'ss-2', name: 'Back shop server' }], NOW);
    expect(two[0]).toMatchObject({ count: 2, title: '2 shop servers offline' });
    expect(two[0].rows).toHaveLength(2);
    const review = shopServerGroups([server({ last_sync: sync() })], NOW);
    expect(review[0]).toMatchObject({ key: 'shop-servers-review', path: '/pos?tab=sessions' });
    expect(shopServerGroups(undefined, NOW)).toEqual([]);
  });

  it('puts the worst state on the business overview badge', () => {
    expect(shopServerBadge([server()])).toBeNull();
    expect(shopServerBadge([offline, server({ id: 'ss-2' })])).toEqual({
      tone: 'red',
      label: 'Front shop server offline since 10:42 · 37 sales waiting',
    });
    expect(shopServerBadge([offline, { ...offline, id: 'ss-2', queue_length: 3 }])).toEqual({
      tone: 'red',
      label: '2 shop servers offline · 40 sales waiting',
    });
    expect(shopServerBadge([server({ update_required: true })])).toEqual({
      tone: 'amber',
      label: 'Update shop server Front shop server',
    });
  });
});

describe('V126 shop servers card', () => {
  it('lists status, queue and last sync, with administrator actions only for administrators', () => {
    const rows = [
      { ...offline, last_sync: sync() },
      server({ id: 'ss-2', name: 'Kandy shop server', status: 'PENDING', connectivity: 'UNKNOWN' }),
      server({
        id: 'ss-3',
        name: 'Old PC',
        status: 'REVOKED',
        revoke_reason: 'PC replaced',
        revoked_at: minutesAgo(90),
      }),
    ];
    const html = renderToStaticMarkup(<ShopServerList items={rows} admin now={NOW} onAction={noop} />);
    expect(html).toContain('Offline since 10:42');
    expect(html).toContain('37 offline sales waiting to sync');
    expect(html).toContain('37 offline sales synced, 2 need review');
    expect(html).toContain('FRONT-COUNTER-PC');
    expect(html).toContain('New pairing code');
    expect(html).toContain('PC replaced');
    expect(html.match(/>Revoke</g)).toHaveLength(2);
    const reader = renderToStaticMarkup(
      <ShopServerList items={rows} admin={false} now={NOW} onAction={noop} />,
    );
    expect(reader).not.toContain('New pairing code');
    expect(reader).not.toContain('>Revoke<');
    expect(reader).toContain('Sync history');
  });

  it('shows "Update shop server" when the cloud needs a newer version', () => {
    const html = renderToStaticMarkup(
      <ShopServerList items={[server({ update_required: true })]} admin now={NOW} onAction={noop} />,
    );
    expect(html).toContain('Update shop server');
  });
});
