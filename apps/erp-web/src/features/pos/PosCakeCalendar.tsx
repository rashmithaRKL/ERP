import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Empty } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { dateIn, dateTag, text, today } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { POS, qs, useRegisters } from './api';
import { CakeOrderDetail, NextStageButton, OrderBadges } from './CakeOrderParts';
import {
  FULFILMENT_STATUS,
  addDays,
  calendarRange,
  canChangeProduction,
  canRunProduction,
  canSeePayments,
  daySummary,
  groupByDay,
  localTime,
  makerName,
} from './cakeOrders';
import type { CakePickup, CalendarDay, CalendarView } from './cakeOrders';
import { Money } from './shared';
import './pos-cakes.css';
import { useLocale } from '../i18n/LocaleProvider';

export type { CakePickup } from './cakeOrders';

const PAGE = 100;
const STAGE_FILTERS = ['AWAITING_PRODUCTION', 'IN_PRODUCTION', 'READY', 'COLLECTED', 'RELEASED'];

/** V115: cake production and pickups by day or week (`GET /pos/pickups/production`), with the stage actions. */
export function PosCakeCalendar() {
  const { known, locale, t } = useLocale();
  const { can } = useWorkspace();
  const production = canRunProduction(can);
  const payments = canSeePayments(can);
  const [view, setView] = useState<CalendarView>('week');
  const [anchor, setAnchor] = useState(today);
  const [registerId, setRegisterId] = useState('');
  const [makerId, setMakerId] = useState('');
  const [stage, setStage] = useState('');
  const [cursors, setCursors] = useState(['']);
  const [selectedId, setSelectedId] = useState('');
  const [error, setError] = useState('');
  const registers = useRegisters();
  const makers = registers.data?.users ?? [];
  const range = calendarRange(view, anchor);
  const after = cursors.at(-1);
  const schedule = useQuery({
    queryKey: [POS, 'cake-production', range.from, range.to, registerId, makerId, stage, after],
    queryFn: ({ signal }) =>
      request<{ items: CakePickup[]; next: string }>(
        '/pos/pickups/production' +
          qs({
            from: range.from,
            to: range.to,
            registerId,
            makerId,
            fulfilmentStatus: stage,
            after,
            limit: PAGE,
          }),
        undefined,
        undefined,
        { signal },
      ),
    refetchInterval: 30_000,
  });
  const summaries = useQuery({
    queryKey: [POS, 'pickup-calendar', range.days[0], range.days.at(-1), registerId],
    queryFn: ({ signal }) =>
      request<{ days: CalendarDay[] }>(
        '/pos/pickups/calendar' +
          qs({ from: range.days[0], to: addDays(range.days.at(-1) ?? range.days[0], 1), registerId }),
        undefined,
        undefined,
        { signal },
      ),
    refetchInterval: 30_000,
  });
  const items = schedule.data?.items ?? [];
  const selected = items.find((pickup) => pickup.id === selectedId) ?? null;
  const step = view === 'week' ? 7 : 1;

  function reset<T>(set: (value: T) => void) {
    return (value: T) => {
      set(value);
      setCursors(['']);
    };
  }
  const moveTo = reset((value: string) => {
    if (/^\d{4}-\d{2}-\d{2}$/.test(value)) setAnchor(value);
  });

  return (
    <>
      <Tabs
        label={t('Calendar view')}
        items={[
          { value: 'day', label: t('Day') },
          { value: 'week', label: t('Week') },
        ]}
        value={view}
        onChange={reset((value: string) => setView(value as CalendarView))}
      />
      <section className="pos-pane-body pos-cake-calendar" aria-label={t('Cake production calendar')}>
        <div className="pos-toolbar">
          <button
            type="button"
            className="button secondary small"
            onClick={() => moveTo(addDays(anchor, -step))}
          >
            {view === 'week' ? t('Previous week') : t('Previous day')}
          </button>
          <label className="pos-register-filter">
            <span className="sr-only">
              {view === 'week' ? t('Week of (Sri Lanka)') : t('Day (Sri Lanka)')}
            </span>
            <input type="date" value={anchor} onChange={(event) => moveTo(event.target.value)} />
          </label>
          <button
            type="button"
            className="button secondary small"
            onClick={() => moveTo(addDays(anchor, step))}
          >
            {view === 'week' ? t('Next week') : t('Next day')}
          </button>
          <button type="button" className="button secondary small" onClick={() => moveTo(today())}>
            {t('Today')}
          </button>
          <span className="pos-spacer" />
          <label className="pos-register-filter">
            {t('Register')}
            <select value={registerId} onChange={(event) => reset(setRegisterId)(event.target.value)}>
              <option value="">{t('All registers')}</option>
              {registers.data?.items.map((register) => (
                <option key={register.id} value={register.id}>
                  {text(register.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="pos-register-filter">
            {t('Maker')}
            <select value={makerId} onChange={(event) => reset(setMakerId)(event.target.value)}>
              <option value="">{t('All makers')}</option>
              {makers.map((user) => (
                <option key={text(user.id)} value={text(user.id)}>
                  {text(user.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="pos-register-filter">
            {t('Stage')}
            <select value={stage} onChange={(event) => reset(setStage)(event.target.value)}>
              <option value="">{t('All stages')}</option>
              {STAGE_FILTERS.map((code) => (
                <option key={code} value={code}>
                  {known(FULFILMENT_STATUS[code].label) ?? FULFILMENT_STATUS[code].label}
                </option>
              ))}
            </select>
          </label>
        </div>
        {registers.isError && (
          <p role="alert" className="form-error">
            {t('Register and maker choices could not be loaded.')}
          </p>
        )}
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        {schedule.isPending && <p role="status">{t('Loading cake production…')}</p>}
        {schedule.isError && (
          <p role="alert" className="form-error">
            {schedule.error.message}
          </p>
        )}
        {schedule.data && !items.length && (
          <Empty
            title={view === 'week' ? t('No cake orders this week') : t('No cake orders on this day')}
            body={t(
              'Cakes appear on their production day, or on their pickup day until production is scheduled.',
            )}
          />
        )}
        {schedule.data && !!items.length && (
          <div className={`pos-cake-days ${view}`}>
            {groupByDay(range.days, items).map(({ day, items: orders }) => (
              <section key={day} className="pos-cake-day" aria-label={dateIn(day, locale)}>
                <h3>
                  {new Date(day + 'T12:00:00Z').toLocaleDateString(dateTag(locale), {
                    weekday: 'short',
                    timeZone: 'UTC',
                  })}{' '}
                  {dateIn(day, locale)}
                  {day === today() && <span className="badge blue">{t('today')}</span>}
                </h3>
                <DaySummary
                  day={summaries.data?.days.find((entry) => entry.date === day)}
                  payments={payments}
                />
                {orders.length ? (
                  <ul className="pos-orders">
                    {orders.map((pickup) => (
                      <CakeCard
                        key={text(pickup.id)}
                        pickup={pickup}
                        makers={makers}
                        payments={payments}
                        production={production}
                        onOpen={() => setSelectedId(text(pickup.id))}
                        onError={setError}
                      />
                    ))}
                  </ul>
                ) : (
                  <p className="pos-muted">{t('No cakes')}</p>
                )}
              </section>
            ))}
          </div>
        )}
        {(cursors.length > 1 || schedule.data?.next) && (
          <div className="pos-toolbar">
            <button
              type="button"
              className="button secondary"
              disabled={cursors.length === 1 || schedule.isFetching}
              onClick={() => setCursors((pages) => pages.slice(0, -1))}
            >
              {t('Previous page')}
            </button>
            <button
              type="button"
              className="button secondary"
              disabled={!schedule.data?.next || schedule.isFetching}
              onClick={() => {
                const next = schedule.data?.next;
                if (next) setCursors((pages) => [...pages, next]);
              }}
            >
              {t('Next page')}
            </button>
          </div>
        )}
      </section>
      {selected && (
        <CakeOrderDetail
          pickup={selected}
          makers={makers}
          payments={payments}
          production={production}
          onClose={() => setSelectedId('')}
        />
      )}
    </>
  );
}

function CakeCard({
  pickup,
  makers,
  payments,
  production,
  onOpen,
  onError,
}: {
  pickup: CakePickup;
  makers: Row[];
  payments: boolean;
  production: boolean;
  onOpen: () => void;
  onError: (message: string) => void;
}) {
  const { locale, t } = useLocale();
  const cake = pickup.cake;
  const maker = makerName(cake, makers, t);
  return (
    <li className="pos-order pos-cake-card">
      <div className="pos-order-top">
        <button type="button" className="text-button order-number" onClick={onOpen}>
          {text(pickup.number)}
        </button>
        <strong>{text(pickup.customer)}</strong>
      </div>
      <OrderBadges row={pickup} payments={payments} />
      <div className="pos-order-meta">
        {cake?.production_at && (
          <span>
            {t('Production {time}', { time: localTime(cake.production_at, locale).split(' ').at(-1) ?? '' })}
          </span>
        )}
        <span>{t('Pickup {time}', { time: localTime(pickup.pickup_at, locale) })}</span>
        <span>{maker ? t('Maker {name}', { name: maker }) : t('No maker')}</span>
        {cake?.event && <span>{cake.event}</span>}
        {cake?.size && <span>{cake.size}</span>}
      </div>
      {cake?.allergens && (
        <p className="pos-cake-allergens">
          {t('Allergens')}: {cake.allergens}
        </p>
      )}
      {payments && (
        <div className="pos-order-money">
          <span>
            {t('Deposit')}{' '}
            <b>
              <Money value={pickup.advance_amount} />
            </b>
          </span>
        </div>
      )}
      {production && canChangeProduction(pickup) && (
        <div className="pos-actions">
          <NextStageButton pickup={pickup} onError={onError} />
        </div>
      )}
    </li>
  );
}

function DaySummary({ day, payments }: { day: CalendarDay | undefined; payments: boolean }) {
  const { t } = useLocale();
  if (!day) return null;
  return (
    <p className="pos-cake-summary">
      {daySummary(day, t)}
      {payments && day.balance_due > 0 && (
        <>
          {' · '}
          {t('Balance due')} <Money value={day.balance_due} />
        </>
      )}
    </p>
  );
}
