import { useRef } from 'react';
import { RefreshCw } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty } from '../../components';
import { dateIn, fmt, money, num } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState, dateTime } from '../inventory/shared';
import { SHOP, useExpiry, useWasteCommand } from './api';
import type { ExpiringLot } from './api';
import { useLocale } from '../i18n/LocaleProvider';
import type { Translate } from '../i18n/LocaleProvider';
import { englishText } from '../i18n/catalog';

/** "expired 2 days ago", "expires today", "3 days left". */
export function daysLeft(days: number, t: Translate = englishText) {
  if (days < 0) return -days === 1 ? t('expired yesterday') : t('expired {count} days ago', { count: -days });
  if (days === 0) return t('expires today');
  return days === 1 ? t('1 day left') : t('{count} days left', { count: days });
}

/**
 * The Expiring tab of `/waste`: released stock past or inside its expiry alert window (the category's, else the
 * workspace's), soonest first, with what it is worth at cost. The morning scan raises one alert per lot and tells the
 * owner; bakery products with a recipe shelf life are on the Leftovers tab instead.
 */
export function ExpiringTab() {
  const { locale, t } = useLocale();
  const { can, notify } = useWorkspace();
  const expiry = useExpiry();
  const { run, busy } = useWasteCommand();
  const key = useRef(newRequestKey());
  const e = expiry.data;
  async function scan() {
    try {
      await run('/waste/expiry/scan', {}, t('Expiry scan done.'), key.current);
    } catch (err) {
      notify((err as Error).message);
    } finally {
      key.current = newRequestKey();
    }
  }
  return (
    <div className="waste-tab">
      <QueryState pending={expiry.isPending} error={expiry.error} retry={() => void expiry.refetch()}>
        {e && (
          <>
            <div className="summary-strip waste-strip">
              <div>
                <span>{t('Expires this week')}</span>
                <strong className={num(e.totals.week_lots) ? 'acc-attention' : undefined}>
                  {money(e.totals.week_value)}
                </strong>
              </div>
              <div>
                <span>{t('Lots this week')}</span>
                <strong>{fmt(e.totals.week_lots)}</strong>
              </div>
              <div>
                <span>{t('Already expired')}</span>
                <strong className={num(e.totals.expired_lots) ? 'acc-attention' : undefined}>
                  {money(e.totals.expired_value)}
                </strong>
              </div>
              <div>
                <span>{t('Open alerts')}</span>
                <strong>{fmt(e.alerts.open)}</strong>
              </div>
            </div>
            <div className="bake-toolbar">
              <p className="bake-note">
                {t('Alert {days} days before expiry', { days: e.default_days })}
                {e.categories.length > 0 &&
                  ` (${e.categories.map((c) => `${c.name}: ${c.days}`).join(', ')})`}
                . {t('Last alert {time}.', { time: dateTime(e.alerts.last_raised, locale) })}
              </p>
              <span className="bake-spacer" />
              {can(...SHOP) && (
                <button
                  type="button"
                  className="button secondary"
                  disabled={busy}
                  onClick={() => void scan()}
                >
                  <RefreshCw size={14} />
                  {t('Check now')}
                </button>
              )}
            </div>
            {e.items.length === 0 ? (
              <Empty
                title={t('Nothing near its expiry date')}
                body={t('Lots inside their alert window show here.')}
              />
            ) : (
              <div className="waste-list" role="list" aria-label={t('Expiring lots')}>
                {e.items.map((l) => (
                  <ExpiringRow key={l.lot_id} lot={l} />
                ))}
              </div>
            )}
          </>
        )}
      </QueryState>
    </div>
  );
}

function ExpiringRow({ lot }: { lot: ExpiringLot }) {
  const { locale, t } = useLocale();
  const tone = lot.days_left < 0 ? 'red' : lot.days_left <= 2 ? 'amber' : 'gray';
  return (
    <div className="waste-row waste-expiring" role="listitem">
      <div className="waste-row-name">
        <strong>{lot.name}</strong>
        <small>
          {lot.lot_number} · {lot.warehouse_name}
          {lot.category && ` · ${lot.category}`}
        </small>
      </div>
      <span className="n">
        {fmt(lot.quantity, 3)} {lot.uom}
        {num(lot.reserved) > 0 && (
          <small> ({t('{quantity} reserved', { quantity: fmt(lot.reserved, 3) })})</small>
        )}
      </span>
      <span className="n">{money(lot.value)}</span>
      <span>
        {dateIn(lot.expiry_date, locale)}{' '}
        <span className={`badge ${tone}`}>
          <i />
          {daysLeft(lot.days_left, t)}
        </span>
      </span>
    </div>
  );
}
