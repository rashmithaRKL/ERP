import { useDeferredValue, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Search } from 'lucide-react';
import { Badge, Empty, Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { serverCents } from '../receivables/money';
import { POS, qs, useRegisters } from './api';
import { posCents } from './money';
import { Money } from './shared';

const filters = [
  { value: 'OPEN', label: 'Open' },
  { value: 'TODAY', label: 'Due today' },
  { value: 'OVERDUE', label: 'Overdue' },
  { value: 'COLLECTED', label: 'Collected' },
  { value: 'CANCELLED', label: 'Cancelled' },
  { value: 'ALL', label: 'All pickups' },
];
const pageSize = 30;
type MonitorResult = { items: Row[]; next: string; counts: { open: number; today: number; overdue: number } };
const pickupTime = (row: Row) => text(row.pickup_at).replace('T', ' ');
const orderType = (row: Row) => (row.kind === 'CAKE' ? 'Cake order' : 'Reservation');

function PickupStatus({ row }: { row: Row }) {
  if (row.overdue)
    return (
      <span className="badge amber">
        <i /> Overdue
      </span>
    );
  return <Badge value={row.status} />;
}

export function PosPickupMonitor() {
  const [status, setStatus] = useState('OPEN');
  const [registerId, setRegisterId] = useState('');
  const [kind, setKind] = useState('');
  const [query, setQuery] = useState('');
  const [cursors, setCursors] = useState(['']);
  const [selected, setSelected] = useState<Row | null>(null);
  const search = useDeferredValue(query.trim());
  const after = cursors[cursors.length - 1];
  const registers = useRegisters();
  const monitor = useQuery({
    queryKey: [POS, 'pickup-monitor', status, registerId, kind, search, after],
    queryFn: ({ signal }) =>
      request<MonitorResult>(
        '/pos/pickups/monitor' + qs({ status, registerId, kind, q: search, after, limit: pageSize }),
        undefined,
        undefined,
        { signal },
      ),
    refetchInterval: 15_000,
  });
  const counts = monitor.data?.counts;
  const totals: Record<string, number | undefined> = {
    OPEN: counts?.open,
    TODAY: counts?.today,
    OVERDUE: counts?.overdue,
  };

  return (
    <>
      <Tabs
        label="Pickup status"
        items={filters.map((filter) => ({ ...filter, count: totals[filter.value] }))}
        value={status}
        onChange={(value) => {
          setStatus(value);
          setCursors(['']);
        }}
      />
      <section className="pos-pane-body" aria-label="Pickup monitor">
        <div className="pos-toolbar">
          <label className="search-input pos-receipt-search">
            <Search size={16} aria-hidden="true" />
            <input
              type="search"
              aria-label="Search pickup number or customer"
              placeholder="Search pickup number or customer"
              maxLength={100}
              value={query}
              onChange={(event) => {
                setQuery(event.target.value);
                setCursors(['']);
              }}
            />
          </label>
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
              {registers.data?.items.map((register) => (
                <option key={register.id} value={register.id}>
                  {text(register.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="pos-register-filter">
            Type
            <select
              value={kind}
              onChange={(event) => {
                setKind(event.target.value);
                setCursors(['']);
              }}
            >
              <option value="">All pickup types</option>
              <option value="CAKE">Cake order</option>
              <option value="RESERVATION">Reservation</option>
            </select>
          </label>
          <span className="pos-spacer" />
          <button
            type="button"
            className="button secondary small"
            disabled={monitor.isFetching}
            onClick={() => void monitor.refetch()}
          >
            Refresh pickups
          </button>
        </div>
        {registers.isError && (
          <p role="alert" className="form-error">
            Register choices could not be loaded.
          </p>
        )}
        {monitor.isPending && <p role="status">Loading pickups…</p>}
        {monitor.isError && (
          <p role="alert" className="form-error">
            {monitor.error.message}
          </p>
        )}
        {monitor.data &&
          (monitor.data.items.length ? (
            <Table
              compact
              label="Pickup schedule"
              pageSize={pageSize}
              rows={monitor.data.items}
              onRow={setSelected}
              columns={[
                {
                  label: 'Pickup',
                  render: (row) => (
                    <button
                      type="button"
                      className="text-button order-number"
                      onClick={(event) => {
                        event.stopPropagation();
                        setSelected(row);
                      }}
                    >
                      {text(row.number)}
                    </button>
                  ),
                },
                { label: 'Scheduled', render: pickupTime },
                { label: 'Register', render: (row) => text(row.register_name) },
                { label: 'Customer', render: (row) => text(row.customer) },
                { label: 'Type', render: orderType },
                { label: 'Status', render: (row) => <PickupStatus row={row} /> },
                { label: 'Advance', render: (row) => <Money value={row.advance_amount} /> },
              ]}
            />
          ) : (
            <Empty title="No matching pickups" body="Choose a different register, order type or status." />
          ))}
        {(cursors.length > 1 || monitor.data?.next) && (
          <div className="pos-toolbar">
            <button
              type="button"
              className="button secondary"
              disabled={cursors.length === 1 || monitor.isFetching}
              onClick={() => setCursors(cursors.slice(0, -1))}
            >
              Previous page
            </button>
            <button
              type="button"
              className="button secondary"
              disabled={!monitor.data?.next || monitor.isFetching}
              onClick={() => {
                if (monitor.data?.next) setCursors([...cursors, monitor.data.next]);
              }}
            >
              Next page
            </button>
          </div>
        )}
      </section>
      {selected && <PickupSummary row={selected} onClose={() => setSelected(null)} />}
    </>
  );
}

function PickupSummary({ row, onClose }: { row: Row; onClose: () => void }) {
  return (
    <Overlay title={text(row.number)} subtitle={orderType(row)} onClose={onClose}>
      <div className="pos-form">
        <PickupStatus row={row} />
        <dl className="pos-shift-facts">
          <div>
            <dt>Scheduled pickup</dt>
            <dd>{pickupTime(row)}</dd>
          </div>
          <div>
            <dt>Register</dt>
            <dd>{text(row.register_name)}</dd>
          </div>
          <div>
            <dt>Customer</dt>
            <dd>{text(row.customer)}</dd>
          </div>
          <div>
            <dt>Booked total</dt>
            <dd>
              <Money value={row.quoted_total} />
            </dd>
          </div>
          <div>
            <dt>Advance</dt>
            <dd>
              <Money value={row.advance_amount} />
            </dd>
          </div>
          {row.status === 'OPEN' && (
            <div>
              <dt>Booked balance</dt>
              <dd>{posCents(serverCents(row.quoted_total) - serverCents(row.advance_amount))}</dd>
            </div>
          )}
        </dl>
        {row.instructions && <p className="pos-order-note">{text(row.instructions)}</p>}
        {row.cancellation_reason && (
          <p className="pos-order-note">Cancellation reason — {text(row.cancellation_reason)}</p>
        )}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" onClick={onClose}>
          Done
        </button>
      </div>
    </Overlay>
  );
}
