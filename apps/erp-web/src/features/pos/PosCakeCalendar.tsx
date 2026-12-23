import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Badge, Empty } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, text, today } from '../../lib/format';
import { POS, qs } from './api';
import type { Registers } from './api';

export type CakePickup = Row & {
  cake: {
    event?: string | null;
    production_at: string | null;
    design?: string | null;
    flavour?: string | null;
    size?: string | null;
    allergens?: string | null;
    maker_id: string | null;
  } | null;
};

export const nextProductionStage: Readonly<Record<string, string>> = {
  AWAITING_PRODUCTION: 'IN_PRODUCTION',
  IN_PRODUCTION: 'READY',
};

function addDays(day: string, days: number) {
  const time = new Date(day + 'T00:00:00Z');
  time.setUTCDate(time.getUTCDate() + days);
  return time.toISOString().slice(0, 10);
}

function scheduleTime(pickup: CakePickup) {
  return pickup.cake?.production_at || text(pickup.pickup_at);
}

export function PosCakeCalendar({
  registers,
  onSelect,
}: {
  registers?: Registers;
  onSelect: (id: string) => void;
}) {
  const [start, setStart] = useState(today);
  const [registerId, setRegisterId] = useState('');
  const [stage, setStage] = useState('');
  const [cursors, setCursors] = useState(['']);
  const end = addDays(start, 7);
  const after = cursors.at(-1);
  const production = useQuery({
    queryKey: [POS, 'cake-production', start, end, registerId, stage, after],
    queryFn: ({ signal }) =>
      request<{ items: CakePickup[]; next: string }>(
        '/pos/pickups/production' +
          qs({ from: start + 'T00:00', to: end + 'T00:00', registerId, fulfilmentStatus: stage, after }),
        undefined,
        undefined,
        { signal },
      ),
  });
  const days = Array.from({ length: 7 }, (_, index) => addDays(start, index));

  function selectStart(value: string) {
    if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return;
    setStart(value);
    setCursors(['']);
  }

  return (
    <section className="pos-pane-body" aria-label="Cake production calendar">
      <div className="pos-toolbar">
        <label className="pos-register-filter">
          Week starting (Sri Lanka)
          <input type="date" value={start} onChange={(event) => selectStart(event.target.value)} />
        </label>
        <button
          type="button"
          className="button secondary small"
          onClick={() => selectStart(addDays(start, -7))}
        >
          Previous week
        </button>
        <button
          type="button"
          className="button secondary small"
          onClick={() => selectStart(addDays(start, 7))}
        >
          Next week
        </button>
        <label className="pos-register-filter">
          Register
          <select
            value={registerId}
            onChange={(event) => {
              setRegisterId(event.target.value);
              setCursors(['']);
            }}
          >
            <option value="">All registers</option>
            {registers?.items.map((register) => (
              <option key={register.id} value={register.id}>
                {text(register.name)}
              </option>
            ))}
          </select>
        </label>
        <label className="pos-register-filter">
          Stage
          <select
            value={stage}
            onChange={(event) => {
              setStage(event.target.value);
              setCursors(['']);
            }}
          >
            <option value="">All stages</option>
            <option value="AWAITING_PRODUCTION">Awaiting production</option>
            <option value="IN_PRODUCTION">In production</option>
            <option value="READY">Ready</option>
            <option value="COLLECTED">Collected</option>
            <option value="RELEASED">Released</option>
          </select>
        </label>
      </div>
      {production.isPending && <p role="status">Loading cake production…</p>}
      {production.isError && (
        <p className="form-error" role="alert">
          {production.error.message}
        </p>
      )}
      {production.data?.items.length === 0 && <Empty title="No cake orders in this week" />}
      {production.data &&
        days.map((day) => {
          const orders = production.data.items.filter((pickup) => scheduleTime(pickup).startsWith(day));
          if (!orders.length) return null;
          return (
            <section key={day} aria-label={date(day)}>
              <h3>{date(day)}</h3>
              <ul className="pos-orders">
                {orders.map((pickup) => {
                  const maker = registers?.users.find((user) => user.id === pickup.cake?.maker_id);
                  return (
                    <li className="pos-order" key={pickup.id}>
                      <div className="pos-order-top">
                        <button
                          type="button"
                          className="text-button order-number"
                          onClick={() => onSelect(pickup.id)}
                        >
                          {text(pickup.number)}
                        </button>
                        <strong>{text(pickup.customer)}</strong>
                        <Badge value={pickup.fulfilment_status} />
                      </div>
                      <div className="pos-order-meta">
                        {pickup.cake?.production_at && (
                          <span>Production {pickup.cake.production_at.slice(11)}</span>
                        )}
                        <span>Pickup {text(pickup.pickup_at).replace('T', ' ')}</span>
                        <span>{text(pickup.register_name)}</span>
                        {maker && <span>Maker {text(maker.name)}</span>}
                        {pickup.cake?.event && <span>{pickup.cake.event}</span>}
                      </div>
                    </li>
                  );
                })}
              </ul>
            </section>
          );
        })}
      {(cursors.length > 1 || production.data?.next) && (
        <div className="pos-toolbar">
          <button
            type="button"
            className="button secondary"
            disabled={cursors.length === 1 || production.isFetching}
            onClick={() => setCursors((pages) => pages.slice(0, -1))}
          >
            Previous page
          </button>
          <button
            type="button"
            className="button secondary"
            disabled={!production.data?.next || production.isFetching}
            onClick={() => {
              const next = production.data?.next;
              if (next) setCursors((pages) => [...pages, next]);
            }}
          >
            Next page
          </button>
        </div>
      )}
    </section>
  );
}
