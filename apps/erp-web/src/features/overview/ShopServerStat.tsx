import { Server } from 'lucide-react';
import { useStateData } from '../../app/workspace';
import { Stat } from '../../components';
import { isOffline, shopServerBadge, syncText } from '../pos/shopServers';
import { useLocale } from '../i18n/LocaleProvider';
import './shop-server-stat.css';

/**
 * V126 business overview badge: shop servers online, or "Front shop server offline since 10:42 · 37 sales waiting".
 * Shown only when the workspace has a shop server (the `shop_servers` state key: ADMIN, SALES, FINANCE).
 */
export function ShopServerStat() {
  const { t } = useLocale();
  const rows = useStateData().shop_servers?.filter((row) => row.status !== 'REVOKED');
  if (!rows?.length) return null;
  const badge = shopServerBadge(rows, t);
  const paired = rows.filter((row) => row.status === 'PAIRED');
  const offline = paired.filter(isOffline).length;
  const latest = paired
    .map((row) => row.last_sync)
    .filter((sync) => sync?.finished_at)
    .sort((a, b) => String(b!.finished_at).localeCompare(String(a!.finished_at)))[0];
  return (
    <Stat
      label={t('Shop servers')}
      value={
        offline ? t('{count} offline', { count: offline }) : t('{count} online', { count: paired.length })
      }
      icon={Server}
      note={
        badge?.label ??
        (paired.length ? t('Last sync: {sync}', { sync: syncText(latest, t) }) : t('Waiting for pairing'))
      }
      tone={badge ? (badge.tone === 'red' ? 'red' : 'amber') : 'green'}
    />
  );
}
