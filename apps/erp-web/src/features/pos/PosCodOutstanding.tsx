import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { MANAGERS, POS, qs, useRegisters } from './api';
import {
  AGE_BUCKETS,
  BOARD_TABS,
  ageLabel,
  codSwitchedOff,
  colomboToday,
  instantTime,
  localTime,
  outstandingPath,
  useCouriers,
} from './cod';
import type { Outstanding } from './cod';
import { CodSwitchedOff, CodTotals, DeliveryBadge, DeliveryPanel } from './PosDeliveries';
import { Money, Variance } from './shared';
import './pos-cod.css';

const pageSize = 50;
const VIEWS = [
  { value: 'outstanding', label: 'Outstanding' },
  { value: 'remittances', label: 'Courier remittances' },
];

/**
 * V116 cash-on-delivery reports (SALES, FINANCE and ADMIN): outstanding deliveries by courier and by how late the
 * promise is, and the cash couriers handed in at the tills with fees and differences.
 */
export function PosCodOutstanding() {
  const [view, setView] = useState('outstanding');
  return (
    <>
      <Tabs label="Cash on delivery report" items={VIEWS} value={view} onChange={setView} />
      {view === 'outstanding' ? <OutstandingReport /> : <RemittanceReport />}
    </>
  );
}

function CourierFilter({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  const couriers = useCouriers(true);
  return (
    <label className="pos-register-filter">
      Courier
      <select value={value} onChange={(event) => onChange(event.target.value)}>
        <option value="">All couriers</option>
        {couriers.data?.map((courier) => (
          <option key={courier.id} value={courier.id}>
            {text(courier.name)}
          </option>
        ))}
      </select>
    </label>
  );
}

function Pager({
  cursors,
  next,
  busy,
  onChange,
}: {
  cursors: string[];
  next?: string;
  busy: boolean;
  onChange: (cursors: string[]) => void;
}) {
  if (cursors.length === 1 && !next) return null;
  return (
    <div className="pos-toolbar">
      <button
        type="button"
        className="button secondary"
        disabled={cursors.length === 1 || busy}
        onClick={() => onChange(cursors.slice(0, -1))}
      >
        Previous page
      </button>
      <button
        type="button"
        className="button secondary"
        disabled={!next || busy}
        onClick={() => {
          if (next) onChange([...cursors, next]);
        }}
      >
        Next page
      </button>
    </div>
  );
}

function OutstandingReport() {
  const { can } = useWorkspace();
  const manager = can(...MANAGERS);
  const [status, setStatus] = useState('OPEN');
  const [courierId, setCourierId] = useState('');
  const [registerId, setRegisterId] = useState('');
  const [age, setAge] = useState('');
  const [cursors, setCursors] = useState(['']);
  const [selected, setSelected] = useState<string | null>(null);
  const after = cursors[cursors.length - 1];
  const today = colomboToday();
  const registers = useRegisters();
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
        <CourierFilter value={courierId} onChange={filter(setCourierId)} />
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
      {totals && <CodTotals totals={totals} label="Report totals" />}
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
              { label: 'Order value', render: (row) => <Money value={row.quoted_total} /> },
              { label: 'Customer owes', render: (row) => <Money value={row.customer_due} /> },
              { label: 'With courier', render: (row) => <Money value={row.with_courier} /> },
            ]}
          />
        ) : (
          <Empty title="Nothing outstanding" body="No deliveries match this courier, age and stage." />
        ))}
      {report.data && (
        <p className="pos-muted">
          Ages count from the promised delivery date. “Customer owes” is due on delivered orders until the
          courier collects it; “With courier” is collected cash not yet handed in at a till.
        </p>
      )}
      <Pager cursors={cursors} next={report.data?.next} busy={report.isFetching} onChange={setCursors} />
      {selected && <DeliveryPanel id={selected} onClose={() => setSelected(null)} />}
    </section>
  );
}

type Remittances = { items: Row[]; next: string; totals?: Record<string, Value> };

function RemittanceReport() {
  const [courierId, setCourierId] = useState('');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [cursors, setCursors] = useState(['']);
  const [selected, setSelected] = useState<Row | null>(null);
  const after = cursors[cursors.length - 1];
  const registers = useRegisters();
  const list = useQuery({
    queryKey: [POS, 'cod', 'remittances', courierId, from, to, after],
    queryFn: ({ signal }) =>
      request<Remittances>(
        '/pos/cod-remittances' + qs({ courierId, from, to, after, limit: pageSize }),
        undefined,
        undefined,
        { signal },
      ),
    enabled: !from || !to || from <= to,
    retry: (count, error) => !codSwitchedOff(error) && count < 2,
  });
  const registerName = (id: Value) =>
    text(registers.data?.items.find((register) => register.id === id)?.name) || text(id);
  const filter = (set: (value: string) => void) => (value: string) => {
    set(value);
    setCursors(['']);
  };

  if (list.isError && codSwitchedOff(list.error)) return <CodSwitchedOff />;
  const totals = list.data?.totals;

  return (
    <section className="pos-pane-body" aria-label="Courier remittances">
      <div className="pos-toolbar cod-filters">
        <CourierFilter value={courierId} onChange={filter(setCourierId)} />
        <label className="pos-register-filter">
          From
          <input
            type="date"
            value={from}
            max={to || undefined}
            onChange={(e) => filter(setFrom)(e.target.value)}
          />
        </label>
        <label className="pos-register-filter">
          To
          <input
            type="date"
            value={to}
            min={from || undefined}
            onChange={(e) => filter(setTo)(e.target.value)}
          />
        </label>
      </div>
      {from && to && from > to && (
        <p role="alert" className="form-error">
          Choose dates in order.
        </p>
      )}
      {totals && (
        <dl className="pos-shift-facts cod-totals" aria-label="Remittance totals">
          <div>
            <dt>Collections settled</dt>
            <dd>
              <Money value={totals.gross} />
            </dd>
          </div>
          <div>
            <dt>Courier fees</dt>
            <dd>
              <Money value={totals.fee} />
            </dd>
          </div>
          <div>
            <dt>Cash received</dt>
            <dd>
              <Money value={totals.received} />
            </dd>
          </div>
          <div>
            <dt>Over / short</dt>
            <dd>
              <Variance value={totals.variance} />
            </dd>
          </div>
        </dl>
      )}
      {list.isPending && list.fetchStatus !== 'idle' && <p role="status">Loading remittances…</p>}
      {list.isError && (
        <p role="alert" className="form-error">
          {list.error.message}
        </p>
      )}
      {list.data &&
        (list.data.items.length ? (
          <Table
            compact
            label="Courier remittances"
            pageSize={pageSize}
            rows={list.data.items}
            onRow={setSelected}
            columns={[
              { label: 'Remittance', render: (row) => text(row.number) },
              { label: 'Business date', render: (row) => text(row.business_date) },
              { label: 'Courier', render: (row) => text(row.courier) },
              { label: 'Register', render: (row) => text(row.register) || registerName(row.register_id) },
              { label: 'Reference', render: (row) => text(row.reference) },
              { label: 'Settled', render: (row) => <Money value={row.gross} /> },
              { label: 'Fee', render: (row) => <Money value={row.fee} /> },
              { label: 'Received', render: (row) => <Money value={row.received} /> },
              { label: 'Over / short', render: (row) => <Variance value={row.variance} /> },
              { label: 'Reason', render: (row) => text(row.variance_reason) || '—' },
            ]}
          />
        ) : (
          <Empty
            title="No remittances"
            body="Cash couriers hand in at a till (Courier cash-in) appears here."
          />
        ))}
      <Pager cursors={cursors} next={list.data?.next} busy={list.isFetching} onChange={setCursors} />
      {selected && <RemittanceDetail row={selected} onClose={() => setSelected(null)} />}
    </section>
  );
}

function RemittanceDetail({ row, onClose }: { row: Row; onClose: () => void }) {
  const detail = useQuery({
    queryKey: [POS, 'cod', 'remittance', row.id],
    queryFn: ({ signal }) =>
      request<{ remittance: Row; allocations: Row[] }>(
        `/pos/cod-remittances/${encodeURIComponent(row.id)}`,
        undefined,
        undefined,
        { signal },
      ),
  });
  const remittance = detail.data?.remittance ?? row;
  return (
    <Overlay title={'Remittance ' + text(row.number)} subtitle={text(row.courier)} wide onClose={onClose}>
      <div className="pos-form">
        <dl className="pos-shift-facts cod-money">
          <div>
            <dt>Business date</dt>
            <dd>{text(remittance.business_date)}</dd>
          </div>
          <div>
            <dt>Reference</dt>
            <dd>{text(remittance.reference)}</dd>
          </div>
          <div>
            <dt>Collections settled</dt>
            <dd>
              <Money value={remittance.gross} />
            </dd>
          </div>
          <div>
            <dt>Courier fee</dt>
            <dd>
              <Money value={remittance.fee} />
            </dd>
          </div>
          <div>
            <dt>Cash received</dt>
            <dd>
              <Money value={remittance.received} />
            </dd>
          </div>
          <div>
            <dt>Over / short</dt>
            <dd>
              <Variance value={remittance.variance} />
            </dd>
          </div>
        </dl>
        {remittance.variance_reason && (
          <p className="pos-order-note">Reason for fee or difference: {text(remittance.variance_reason)}</p>
        )}
        <p className="pos-muted">
          Recorded {instantTime(remittance.created_at)}
          {remittance.register && ' at ' + text(remittance.register)}
          {remittance.session_number && ', shift ' + text(remittance.session_number)}
        </p>
        {detail.isPending && <p role="status">Loading collections…</p>}
        {detail.isError && (
          <p role="alert" className="form-error">
            {detail.error.message}
          </p>
        )}
        {detail.data && (
          <Table
            compact
            label="Collections settled"
            rows={detail.data.allocations.map((allocation, index) => ({
              ...allocation,
              id: text(allocation.collection_id) || String(index),
            }))}
            columns={[
              { label: 'Collection', render: (allocation) => text(allocation.number) },
              { label: 'Order', render: (allocation) => text(allocation.pickup_number) },
              { label: 'Amount', render: (allocation) => <Money value={allocation.amount} /> },
            ]}
          />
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
