import { useRef } from 'react';
import { RefreshCw } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty } from '../../components';
import { date, fmt, money, num } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState, dateTime } from '../inventory/shared';
import { SHOP, useExpiry, useWasteCommand } from './api';
import type { ExpiringLot } from './api';

/** "expired 2 days ago", "expires today", "3 days left". */
export function daysLeft(days: number) {
  if (days < 0) return `expired ${-days === 1 ? 'yesterday' : `${-days} days ago`}`;
  if (days === 0) return 'expires today';
  return `${days} ${days === 1 ? 'day' : 'days'} left`;
}

/**
 * The Expiring tab of `/waste`: released stock past or inside its expiry alert window (the category's, else the
 * workspace's), soonest first, with what it is worth at cost. The morning scan raises one alert per lot and tells the
 * owner; bakery products with a recipe shelf life are on the Leftovers tab instead.
 */
export function ExpiringTab() {
  const { can, notify } = useWorkspace();
  const expiry = useExpiry();
  const { run, busy } = useWasteCommand();
  const key = useRef(newRequestKey());
  const e = expiry.data;
  async function scan() {
    try {
      await run('/waste/expiry/scan', {}, 'Expiry scan done.', key.current);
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
                <span>Expires this week</span>
                <strong className={num(e.totals.week_lots) ? 'acc-attention' : undefined}>
                  {money(e.totals.week_value)}
                </strong>
              </div>
              <div>
                <span>Lots this week</span>
                <strong>{fmt(e.totals.week_lots)}</strong>
              </div>
              <div>
                <span>Already expired</span>
                <strong className={num(e.totals.expired_lots) ? 'acc-attention' : undefined}>
                  {money(e.totals.expired_value)}
                </strong>
              </div>
              <div>
                <span>Open alerts</span>
                <strong>{fmt(e.alerts.open)}</strong>
              </div>
            </div>
            <div className="bake-toolbar">
              <p className="bake-note">
                Alert {e.default_days} days before expiry
                {e.categories.length > 0 &&
                  ` (${e.categories.map((c) => `${c.name}: ${c.days}`).join(', ')})`}
                . Last alert {dateTime(e.alerts.last_raised)}.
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
                  Check now
                </button>
              )}
            </div>
            {e.items.length === 0 ? (
              <Empty title="Nothing near its expiry date" body="Lots inside their alert window show here." />
            ) : (
              <div className="waste-list" role="list" aria-label="Expiring lots">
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
        {num(lot.reserved) > 0 && <small> ({fmt(lot.reserved, 3)} reserved)</small>}
      </span>
      <span className="n">{money(lot.value)}</span>
      <span>
        {date(lot.expiry_date)}{' '}
        <span className={`badge ${tone}`}>
          <i />
          {daysLeft(lot.days_left)}
        </span>
      </span>
    </div>
  );
}
