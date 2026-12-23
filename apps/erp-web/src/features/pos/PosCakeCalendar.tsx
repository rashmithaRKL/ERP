import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Empty } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, text, today } from '../../lib/format';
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

export type { CakePickup } from './cakeOrders';

const PAGE = 100;
const STAGE_FILTERS = ['AWAITING_PRODUCTION', 'IN_PRODUCTION', 'READY', 'COLLECTED', 'RELEASED'];

/** V115: cake production and pickups by day or week (`GET /pos/pickups/production`), with the stage actions. */
export function PosCakeCalendar() {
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
        label="Calendar view"
        items={[
          { value: 'day', label: 'Day' },
          { value: 'week', label: 'Week' },
        ]}
        value={view}
        onChange={reset((value: string) => setView(value as CalendarView))}
      />
      <section className="pos-pane-body pos-cake-calendar" aria-label="Cake production calendar">
        <div className="pos-toolbar">
          <button
            type="button"
            className="button secondary small"
            onClick={() => moveTo(addDays(anchor, -step))}
          >
            {view === 'week' ? 'Previous week' : 'Previous day'}
          </button>
          <label className="pos-register-filter">
            <span className="sr-only">{view === 'week' ? 'Week of' : 'Day'} (Sri Lanka)</span>
            <input type="date" value={anchor} onChange={(event) => moveTo(event.target.value)} />
          </label>
          <button
            type="button"
            className="button secondary small"
            onClick={() => moveTo(addDays(anchor, step))}
          >
            {view === 'week' ? 'Next week' : 'Next day'}
          </button>
          <button type="button" className="button secondary small" onClick={() => moveTo(today())}>
            Today
          </button>
          <span className="pos-spacer" />
          <label className="pos-register-filter">
            Register
            <select value={registerId} onChange={(event) => reset(setRegisterId)(event.target.value)}>
              <option value="">All registers</option>
              {registers.data?.items.map((register) => (
                <option key={register.id} value={register.id}>
                  {text(register.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="pos-register-filter">
            Maker
            <select value={makerId} onChange={(event) => reset(setMakerId)(event.target.value)}>
              <option value="">All makers</option>
              {makers.map((user) => (
                <option key={text(user.id)} value={text(user.id)}>
                  {text(user.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="pos-register-filter">
            Stage
            <select value={stage} onChange={(event) => reset(setStage)(event.target.value)}>
              <option value="">All stages</option>
              {STAGE_FILTERS.map((code) => (
                <option key={code} value={code}>
                  {FULFILMENT_STATUS[code].label}
                </option>
              ))}
            </select>
          </label>
        </div>
        {registers.isError && (
          <p role="alert" className="form-error">
            Register and maker choices could not be loaded.
          </p>
        )}
        {error && (
          <p role="alert" className="form-error">
            {error}
          </p>
        )}
        {schedule.isPending && <p role="status">Loading cake production…</p>}
        {schedule.isError && (
          <p role="alert" className="form-error">
            {schedule.error.message}
          </p>
        )}
        {schedule.data && !items.length && (
          <Empty
            title={view === 'week' ? 'No cake orders this week' : 'No cake orders on this day'}
            body="Cakes appear on their production day, or on their pickup day until production is scheduled."
          />
        )}
        {schedule.data && !!items.length && (
          <div className={`pos-cake-days ${view}`}>
            {groupByDay(range.days, items).map(({ day, items: orders }) => (
              <section key={day} className="pos-cake-day" aria-label={date(day)}>
                <h3>
                  {new Date(day + 'T12:00:00Z').toLocaleDateString('en-GB', {
                    weekday: 'short',
                    timeZone: 'UTC',
                  })}{' '}
                  {date(day)}
                  {day === today() && <span className="badge blue">today</span>}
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
                  <p className="pos-muted">No cakes</p>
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
              Previous page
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
              Next page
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
  const cake = pickup.cake;
  const maker = makerName(cake, makers);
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
        {cake?.production_at && <span>Production {localTime(cake.production_at).split(' ').at(-1)}</span>}
        <span>Pickup {localTime(pickup.pickup_at)}</span>
        <span>{maker ? 'Maker ' + maker : 'No maker'}</span>
        {cake?.event && <span>{cake.event}</span>}
        {cake?.size && <span>{cake.size}</span>}
      </div>
      {cake?.allergens && <p className="pos-cake-allergens">Allergens: {cake.allergens}</p>}
      {payments && (
        <div className="pos-order-money">
          <span>
            Deposit{' '}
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
  if (!day) return null;
  return (
    <p className="pos-cake-summary">
      {daySummary(day)}
      {payments && day.balance_due > 0 && (
        <>
          {' · Balance due '}
          <Money value={day.balance_due} />
        </>
      )}
    </p>
  );
}
