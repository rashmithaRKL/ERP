import { useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { num, text } from '../../lib/format';
import { MANAGERS, POS, useRegisters } from './api';
import {
  AGE_BUCKETS,
  BOARD_TABS,
  ageLabel,
  codSwitchedOff,
  colomboToday,
  couriersFromRows,
  localTime,
  outstandingPath,
  useCouriers,
} from './cod';
import type { Outstanding } from './cod';
import { CodSwitchedOff, DeliveryBadge, DeliveryPanel } from './PosDeliveries';
import { Money } from './shared';
import './pos-cod.css';

const pageSize = 50;

/**
 * V116 outstanding cash-on-delivery report (SALES, FINANCE and ADMIN): open deliveries by courier and by how late the
 * promise is, with totals across every matching row. Managers open a delivery from a row; finance reads only.
 */
export function PosCodOutstanding() {
  const { can } = useWorkspace();
  const manager = can(...MANAGERS);
  const [status, setStatus] = useState('OPEN');
  const [courierId, setCourierId] = useState('');
  const [registerId, setRegisterId] = useState('');
  const [age, setAge] = useState('');
  const [cursors, setCursors] = useState(['']);
  const [selected, setSelected] = useState<string | null>(null);
  const seen = useRef(new Map<string, Row>());
  const after = cursors[cursors.length - 1];
  const today = colomboToday();
  const registers = useRegisters();
  const couriers = useCouriers(manager);
  const report = useQuery({
    queryKey: [POS, 'cod', 'outstanding', status, courierId, registerId, age, today, after],
    queryFn: ({ signal }) =>
      request<Outstanding>(
        outstandingPath({ status, courierId, registerId, age }, today, after, pageSize),
        undefined,
        undefined,
        { signal },
      ),
    retry: (count, error) => !codSwitchedOff(error) && count < 2,
  });
  // FINANCE cannot list couriers: offer the ones the report has shown so far.
  for (const courier of couriersFromRows(report.data?.items ?? [])) seen.current.set(courier.id, courier);
  const courierOptions = manager && couriers.data ? couriers.data : [...seen.current.values()];
  const registerName = (id: Value) =>
    text(registers.data?.items.find((register) => register.id === id)?.name) || text(id);
  const filter = (set: (value: string) => void) => (value: string) => {
    set(value);
    setCursors(['']);
  };

  if (report.isError && codSwitchedOff(report.error)) return <CodSwitchedOff />;
  const totals = report.data?.totals;

  return (
    <section className="pos-pane-body" aria-label="Outstanding cash on delivery">
      <div className="pos-toolbar cod-filters">
        <label className="pos-register-filter">
          Stage
          <select value={status} onChange={(event) => filter(setStatus)(event.target.value)}>
            {BOARD_TABS.map((tab) => (
              <option key={tab.value} value={tab.value}>
                {tab.label}
              </option>
            ))}
          </select>
        </label>
        <label className="pos-register-filter">
          Courier
          <select value={courierId} onChange={(event) => filter(setCourierId)(event.target.value)}>
            <option value="">All couriers</option>
            {courierOptions.map((courier) => (
              <option key={courier.id} value={courier.id}>
                {text(courier.name)}
              </option>
            ))}
          </select>
        </label>
        <label className="pos-register-filter">
          Age
          <select value={age} onChange={(event) => filter(setAge)(event.target.value)}>
            {AGE_BUCKETS.map((bucket) => (
              <option key={bucket.value} value={bucket.value}>
                {bucket.label}
              </option>
            ))}
          </select>
        </label>
        <label className="pos-register-filter">
          Register
          <select value={registerId} onChange={(event) => filter(setRegisterId)(event.target.value)}>
            <option value="">All registers</option>
            {registers.data?.items.map((register) => (
              <option key={register.id} value={register.id}>
                {text(register.name)}
              </option>
            ))}
          </select>
        </label>
        <span className="pos-spacer" />
        <button
          type="button"
          className="button secondary small"
          disabled={report.isFetching}
          onClick={() => void report.refetch()}
        >
          Refresh report
        </button>
      </div>
      {totals && (
        <dl className="pos-shift-facts cod-totals" aria-label="Report totals">
          <div>
            <dt>Deliveries</dt>
            <dd>{num(totals.deliveries)}</dd>
          </div>
          <div>
            <dt>Goods with couriers</dt>
            <dd>{num(totals.with_courier)}</dd>
          </div>
          <div>
            <dt>Failed or refused</dt>
            <dd>{num(totals.exceptions)}</dd>
          </div>
          <div>
            <dt>Order value</dt>
            <dd>
              <Money value={totals.quoted_total} />
            </dd>
          </div>
        </dl>
      )}
      {report.isPending && <p role="status">Loading outstanding deliveries…</p>}
      {report.isError && (
        <p role="alert" className="form-error">
          {report.error.message}
        </p>
      )}
      {report.data &&
        (report.data.items.length ? (
          <Table
            compact
            label="Outstanding deliveries"
            pageSize={pageSize}
            rows={report.data.items}
            onRow={manager ? (row) => setSelected(row.id) : undefined}
            columns={[
              { label: 'Order', render: (row) => text(row.pickup_number) },
              { label: 'Promised', render: (row) => localTime(row.promised_at) },
              { label: 'Age', render: (row) => ageLabel(row.promised_at, today, row.status) },
              { label: 'Stage', render: (row) => <DeliveryBadge status={row.status} /> },
              { label: 'Courier', render: (row) => text(row.courier) || 'Not assigned' },
              { label: 'Register', render: (row) => registerName(row.register_id) },
              { label: 'Goods', render: (row) => <Money value={row.goods_total} /> },
              { label: 'Order value', render: (row) => <Money value={row.quoted_total} /> },
            ]}
          />
        ) : (
          <Empty title="Nothing outstanding" body="No deliveries match this courier, age and stage." />
        ))}
      {report.data && (
        <p className="pos-muted">
          Ages count from the promised delivery date. Order values are booked totals: no customer or courier
          balance is posted until collection and remittance are recorded.
        </p>
      )}
      {(cursors.length > 1 || report.data?.next) && (
        <div className="pos-toolbar">
          <button
            type="button"
            className="button secondary"
            disabled={cursors.length === 1 || report.isFetching}
            onClick={() => setCursors(cursors.slice(0, -1))}
          >
            Previous page
          </button>
          <button
            type="button"
            className="button secondary"
            disabled={!report.data?.next || report.isFetching}
            onClick={() => {
              if (report.data?.next) setCursors([...cursors, report.data.next]);
            }}
          >
            Next page
          </button>
        </div>
      )}
      {selected && <DeliveryPanel id={selected} onClose={() => setSelected(null)} />}
    </section>
  );
}
