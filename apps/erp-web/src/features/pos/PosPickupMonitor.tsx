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
import { useLocale } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

const filters: { value: string; label: ShopText }[] = [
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
const orderType = (row: Row): ShopText => (row.kind === 'CAKE' ? 'Cake order' : 'Reservation');

function PickupStatus({ row }: { row: Row }) {
  const { t } = useLocale();
  if (row.overdue)
    return (
      <span className="badge amber">
        <i /> {t('Overdue')}
      </span>
    );
  return <Badge value={row.status} />;
}

export function PosPickupMonitor() {
  const { t } = useLocale();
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
        label={t('Pickup status')}
        items={filters.map((filter) => ({ ...filter, label: t(filter.label), count: totals[filter.value] }))}
        value={status}
        onChange={(value) => {
          setStatus(value);
          setCursors(['']);
        }}
      />
      <section className="pos-pane-body" aria-label={t('Pickup monitor')}>
        <div className="pos-toolbar">
          <label className="search-input pos-receipt-search">
            <Search size={16} aria-hidden="true" />
            <input
              type="search"
              aria-label={t('Search pickup number or customer')}
              placeholder={t('Search pickup number or customer')}
              maxLength={100}
              value={query}
              onChange={(event) => {
                setQuery(event.target.value);
                setCursors(['']);
              }}
            />
          </label>
          <label className="pos-register-filter">
            {t('Register')}
            <select
              value={registerId}
              onChange={(event) => {
                setRegisterId(event.target.value);
                setCursors(['']);
              }}
            >
              <option value="">{t('All registers')}</option>
              {registers.data?.items.map((register) => (
                <option key={register.id} value={register.id}>
                  {text(register.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="pos-register-filter">
            {t('Type')}
            <select
              value={kind}
              onChange={(event) => {
                setKind(event.target.value);
                setCursors(['']);
              }}
            >
              <option value="">{t('All pickup types')}</option>
              <option value="CAKE">{t('Cake order')}</option>
              <option value="RESERVATION">{t('Reservation')}</option>
            </select>
          </label>
          <span className="pos-spacer" />
          <button
            type="button"
            className="button secondary small"
            disabled={monitor.isFetching}
            onClick={() => void monitor.refetch()}
          >
            {t('Refresh pickups')}
          </button>
        </div>
        {registers.isError && (
          <p role="alert" className="form-error">
            {t('Register choices could not be loaded.')}
          </p>
        )}
        {monitor.isPending && <p role="status">{t('Loading pickups…')}</p>}
        {monitor.isError && (
          <p role="alert" className="form-error">
            {monitor.error.message}
          </p>
        )}
        {monitor.data &&
          (monitor.data.items.length ? (
            <Table
              compact
              label={t('Pickup schedule')}
              pageSize={pageSize}
              rows={monitor.data.items}
              onRow={setSelected}
              columns={[
                {
                  label: t('Pickup'),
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
                { label: t('Scheduled'), render: pickupTime },
                { label: t('Register'), render: (row) => text(row.register_name) },
                { label: t('Customer'), render: (row) => text(row.customer) },
                { label: t('Type'), render: (row) => t(orderType(row)) },
                { label: t('Status'), render: (row) => <PickupStatus row={row} /> },
                { label: t('Advance'), render: (row) => <Money value={row.advance_amount} /> },
              ]}
            />
          ) : (
            <Empty
              title={t('No matching pickups')}
              body={t('Choose a different register, order type or status.')}
            />
          ))}
        {(cursors.length > 1 || monitor.data?.next) && (
          <div className="pos-toolbar">
            <button
              type="button"
              className="button secondary"
              disabled={cursors.length === 1 || monitor.isFetching}
              onClick={() => setCursors(cursors.slice(0, -1))}
            >
              {t('Previous page')}
            </button>
            <button
              type="button"
              className="button secondary"
              disabled={!monitor.data?.next || monitor.isFetching}
              onClick={() => {
                if (monitor.data?.next) setCursors([...cursors, monitor.data.next]);
              }}
            >
              {t('Next page')}
            </button>
          </div>
        )}
      </section>
      {selected && <PickupSummary row={selected} onClose={() => setSelected(null)} />}
    </>
  );
}

function PickupSummary({ row, onClose }: { row: Row; onClose: () => void }) {
  const { t } = useLocale();
  return (
    <Overlay title={text(row.number)} subtitle={t(orderType(row))} onClose={onClose}>
      <div className="pos-form">
        <PickupStatus row={row} />
        <dl className="pos-shift-facts">
          <div>
            <dt>{t('Scheduled pickup')}</dt>
            <dd>{pickupTime(row)}</dd>
          </div>
          <div>
            <dt>{t('Register')}</dt>
            <dd>{text(row.register_name)}</dd>
          </div>
          <div>
            <dt>{t('Customer')}</dt>
            <dd>{text(row.customer)}</dd>
          </div>
          <div>
            <dt>{t('Booked total')}</dt>
            <dd>
              <Money value={row.quoted_total} />
            </dd>
          </div>
          <div>
            <dt>{t('Advance')}</dt>
            <dd>
              <Money value={row.advance_amount} />
            </dd>
          </div>
          {row.status === 'OPEN' && (
            <div>
              <dt>{t('Booked balance')}</dt>
              <dd>{posCents(serverCents(row.quoted_total) - serverCents(row.advance_amount))}</dd>
            </div>
          )}
        </dl>
        {row.instructions && <p className="pos-order-note">{text(row.instructions)}</p>}
        {row.cancellation_reason && (
          <p className="pos-order-note">
            {t('Cancellation reason')} — {text(row.cancellation_reason)}
          </p>
        )}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" onClick={onClose}>
          {t('Done')}
        </button>
      </div>
    </Overlay>
  );
}
