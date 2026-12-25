import { RefreshCw, Server, ServerOff } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { OFFLINE_REVIEW_PATH, SHOP_SERVER_PATH, shopServerNotices } from '../pos/shopServers';
import type { ShopServer } from '../pos/shopServers';
import type { AttentionTone } from './attention';

type Group = {
  key: string;
  tone: AttentionTone;
  icon: LucideIcon;
  count: number;
  title: string;
  body: string;
  action: string;
  path: string;
  rows: { key: string; title: string; body: string; path: string }[];
  more: [string, string];
};

/**
 * V126 attention groups for shop servers (the `shop_servers` state key): one per kind, so the overview card reads
 * "Front shop server offline since 10:42 · 37 sales waiting" when one shop is down, and a count when several are.
 */
export function shopServerGroups(rows: ShopServer[] | undefined, now: Date): Group[] {
  const notices = shopServerNotices(rows, now);
  const kinds: {
    prefix: string;
    key: string;
    icon: LucideIcon;
    action: string;
    path: string;
    many: (n: number) => string;
    body: string;
    more: [string, string];
  }[] = [
    {
      prefix: 'shop-offline:',
      key: 'shop-servers-offline',
      icon: ServerOff,
      action: 'Open shop servers',
      path: SHOP_SERVER_PATH,
      many: (n) => `${n} shop servers offline`,
      body: 'The tills keep selling through them; their sales sync when they reach the cloud again.',
      more: ['shop server', 'shop servers'],
    },
    {
      prefix: 'shop-synced:',
      key: 'shop-servers-review',
      icon: RefreshCw,
      action: 'Open offline sync review',
      path: OFFLINE_REVIEW_PATH,
      many: (n) => `${n} shop server syncs have sales to review`,
      body: 'Check the flagged and held offline sales.',
      more: ['sync', 'syncs'],
    },
    {
      prefix: 'shop-update:',
      key: 'shop-servers-update',
      icon: Server,
      action: 'Open shop servers',
      path: SHOP_SERVER_PATH,
      many: (n) => `Update ${n} shop servers`,
      body: 'They keep selling until you install the update.',
      more: ['shop server', 'shop servers'],
    },
  ];
  const out: Group[] = [];
  for (const kind of kinds) {
    const mine = notices.filter((n) => n.key.startsWith(kind.prefix));
    if (!mine.length) continue;
    const one = mine.length === 1 ? mine[0] : null;
    out.push({
      key: kind.key,
      tone: mine[0].tone,
      icon: kind.icon,
      count: mine.length,
      title: one ? one.title : kind.many(mine.length),
      body: one ? one.body : kind.body,
      action: kind.action,
      path: kind.path,
      rows: mine.map((n) => ({ key: n.key, title: n.title, body: n.body, path: kind.path })),
      more: kind.more,
    });
  }
  return out;
}
