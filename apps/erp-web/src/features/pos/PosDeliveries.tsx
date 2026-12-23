import { useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Value } from '../../lib/api';
import { num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { POS, usePosRefresh, useRegisters } from './api';
import {
  BOARD_TABS,
  codSwitchedOff,
  colomboInput,
  colomboToday,
  ageLabel,
  deliveryActions,
  deliveryStatus,
  localTime,
  outcomeBody,
  outstandingPath,
  timeline,
  useCouriers,
} from './cod';
import type { DeliveryAction, DeliveryDetail, Outstanding } from './cod';
import { Money, PosDialog, str } from './shared';
import './pos-cod.css';

const pageSize = 30;

export function DeliveryBadge({ status }: { status: Value }) {
  const s = deliveryStatus(status);
  return (
    <span className={`badge ${s.tone}`}>
      <i />
      {s.label}
    </span>
  );
}

/** Shown in place of a COD view while the server has `app.pos.cod-operations` off. */
export function CodSwitchedOff() {
  return (
    <Empty
      title="Cash on delivery is switched off"
      body="This installation does not record courier deliveries yet. An administrator can enable it once the pickup checks are approved."
    />
  );
}

/**
 * V116 Deliveries board (SALES and ADMIN): every cash-on-delivery order by stage — to dispatch, out with courier,
 * failed or refused, returned and cancelled — with its timeline and the next permitted step.
 */
export function PosDeliveries() {
  const { user } = useWorkspace();
  const [status, setStatus] = useState<string>('OPEN');
  const [registerId, setRegisterId] = useState('');
  const [courierId, setCourierId] = useState('');
  const [cursors, setCursors] = useState(['']);
  const [selected, setSelected] = useState<string | null>(null);
  const [addCourier, setAddCourier] = useState(false);
  const after = cursors[cursors.length - 1];
  const today = colomboToday();
  const registers = useRegisters();
  const couriers = useCouriers(true);
  const board = useQuery({
    queryKey: [POS, 'cod', 'board', status, registerId, courierId, after],
    queryFn: ({ signal }) =>
      request<Outstanding>(
        outstandingPath({ status, registerId, courierId }, today, after, pageSize),
        undefined,
        undefined,
        { signal },
      ),
    refetchInterval: 30_000,
    retry: (count, error) => !codSwitchedOff(error) && count < 2,
  });
  const reset = () => setCursors(['']);
  const registerName = (id: Value) =>
    text(registers.data?.items.find((register) => register.id === id)?.name) || text(id);

  if (board.isError && codSwitchedOff(board.error)) return <CodSwitchedOff />;
  const totals = board.data?.totals;

  return (
    <>
      <Tabs
        label="Delivery stage"
        items={BOARD_TABS.map((tab) => ({
          ...tab,
          count: tab.value === status && totals ? num(totals.deliveries) : undefined,
        }))}
        value={status}
        onChange={(value) => {
          setStatus(value);
          reset();
        }}
      />
      <section className="pos-pane-body" aria-label="Deliveries">
        <div className="pos-toolbar">
          <label className="pos-register-filter">
            Register
            <select
              value={registerId}
              onChange={(event) => {
                setRegisterId(event.target.value);
                reset();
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
            Courier
            <select
              value={courierId}
              onChange={(event) => {
                setCourierId(event.target.value);
                reset();
              }}
            >
              <option value="">All couriers</option>
              {couriers.data?.map((courier) => (
                <option key={courier.id} value={courier.id}>
                  {text(courier.name)}
                </option>
              ))}
            </select>
          </label>
          <span className="pos-spacer" />
          {user.role === 'ADMIN' && (
            <button type="button" className="button secondary small" onClick={() => setAddCourier(true)}>
              Add courier
            </button>
          )}
          <button
            type="button"
            className="button secondary small"
            disabled={board.isFetching}
            onClick={() => void board.refetch()}
          >
            Refresh deliveries
          </button>
        </div>
        {totals && (
          <dl className="pos-shift-facts cod-totals" aria-label="Delivery totals">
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
        {board.isPending && <p role="status">Loading deliveries…</p>}
        {board.isError && (
          <p role="alert" className="form-error">
            {board.error.message}
          </p>
        )}
        {board.data &&
          (board.data.items.length ? (
            <Table
              compact
              label="Deliveries"
              pageSize={pageSize}
              rows={board.data.items}
              onRow={(row) => setSelected(row.id)}
              columns={[
                {
                  label: 'Order',
                  render: (row) => (
                    <button
                      type="button"
                      className="text-button order-number"
                      onClick={(event) => {
                        event.stopPropagation();
                        setSelected(row.id);
                      }}
                    >
                      {text(row.pickup_number)}
                    </button>
                  ),
                },
                { label: 'Promised', render: (row) => localTime(row.promised_at) },
                { label: 'Age', render: (row) => ageLabel(row.promised_at, today, row.status) },
                { label: 'Stage', render: (row) => <DeliveryBadge status={row.status} /> },
                { label: 'Courier', render: (row) => text(row.courier) || 'Not assigned' },
                { label: 'Register', render: (row) => registerName(row.register_id) },
                { label: 'Order value', render: (row) => <Money value={row.quoted_total} /> },
              ]}
            />
          ) : (
            <Empty
              title="No deliveries here"
              body="Book a delivery from an open cake order or reservation at the till, or choose another stage."
            />
          ))}
        {board.data && (
          <p className="pos-muted">
            Order values are booked totals, not customer or courier balances. Cash handed in by couriers is
            not recorded on this board.
          </p>
        )}
        {(cursors.length > 1 || board.data?.next) && (
          <div className="pos-toolbar">
            <button
              type="button"
              className="button secondary"
              disabled={cursors.length === 1 || board.isFetching}
              onClick={() => setCursors(cursors.slice(0, -1))}
            >
              Previous page
            </button>
            <button
              type="button"
              className="button secondary"
              disabled={!board.data?.next || board.isFetching}
              onClick={() => {
                if (board.data?.next) setCursors([...cursors, board.data.next]);
              }}
            >
              Next page
            </button>
          </div>
        )}
      </section>
      {selected && <DeliveryPanel id={selected} onClose={() => setSelected(null)} />}
      {addCourier && <AddCourierDialog onClose={() => setAddCourier(false)} />}
    </>
  );
}

function AddCourierDialog({ onClose }: { onClose: () => void }) {
  const refresh = usePosRefresh();
  return (
    <PosDialog
      title="Add courier"
      subtitle="A courier company or rider who carries cash-on-delivery orders."
      submit="Add courier"
      onClose={onClose}
      run={async (form, key) => {
        await request('/pos/cod-couriers', { name: str(form, 'name') }, key);
        await refresh();
      }}
    >
      <label>
        Courier name
        <input name="name" required maxLength={120} autoComplete="off" />
      </label>
    </PosDialog>
  );
}

const ACTION_LABEL: Record<DeliveryAction, string> = {
  dispatch: 'Hand to courier',
  cancel: 'Cancel delivery',
  fail: 'Record failed attempt',
  refuse: 'Record refusal',
  retry: 'Retry with same courier',
  return: 'Goods back at shop',
};

/** A delivery's facts, timeline, handed-over goods and the next steps the stage allows. */
export function DeliveryPanel({ id, onClose }: { id: string; onClose: () => void }) {
  const [action, setAction] = useState<DeliveryAction | null>(null);
  const registers = useRegisters();
  const detail = useQuery({
    queryKey: [POS, 'cod', 'delivery', id],
    queryFn: ({ signal }) =>
      request<DeliveryDetail>(`/pos/deliveries/${encodeURIComponent(id)}`, undefined, undefined, { signal }),
  });
  const userName = (userId: string) =>
    text(registers.data?.users.find((u) => u.id === userId)?.name) || userId;

  if (action && detail.data)
    return <DeliveryActionDialog action={action} detail={detail.data} onClose={() => setAction(null)} />;

  const delivery = detail.data?.delivery;
  return (
    <Overlay
      title={delivery ? 'Delivery for ' + text(delivery.pickup_number) : 'Delivery'}
      subtitle="Cash on delivery"
      wide
      onClose={onClose}
    >
      <div className="pos-form">
        {detail.isPending && <p role="status">Loading delivery…</p>}
        {detail.isError && (
          <p role="alert" className="form-error">
            {detail.error.message}
          </p>
        )}
        {detail.data && delivery && (
          <>
            <DeliveryBadge status={delivery.status} />
            <dl className="pos-shift-facts">
              <div>
                <dt>Recipient</dt>
                <dd>{text(delivery.recipient)}</dd>
              </div>
              <div>
                <dt>Phone</dt>
                <dd>
                  <a href={'tel:' + text(delivery.phone).replace(/\s/g, '')}>{text(delivery.phone)}</a>
                </dd>
              </div>
              <div>
                <dt>Promised by</dt>
                <dd>{localTime(delivery.promised_at)}</dd>
              </div>
              <div>
                <dt>Courier</dt>
                <dd>{text(delivery.courier) || 'Not assigned'}</dd>
              </div>
              <div>
                <dt>Order value</dt>
                <dd>
                  <Money value={delivery.quoted_total} />
                </dd>
              </div>
              <div>
                <dt>Goods with courier</dt>
                <dd>{delivery.in_courier_custody ? 'Yes' : 'No'}</dd>
              </div>
            </dl>
            <p className="pos-order-note">{text(delivery.address)}</p>
            {delivery.instructions && (
              <p className="pos-muted">Instructions: {text(delivery.instructions)}</p>
            )}
            <h4 className="cod-heading">Timeline</h4>
            <ol className="cod-timeline" aria-label="Delivery timeline">
              {timeline(detail.data, text(delivery.courier)).map((entry) => (
                <li key={entry.key} className={'cod-event cod-' + entry.status.toLowerCase()}>
                  <span className="cod-dot" aria-hidden="true" />
                  <div>
                    <strong>{entry.label}</strong>
                    <span className="pos-muted">
                      {entry.at}
                      {entry.by && ' · ' + userName(entry.by)}
                    </span>
                    {entry.reason && <p>{entry.reason}</p>}
                  </div>
                </li>
              ))}
            </ol>
            {detail.data.lines.length > 0 && (
              <p className="pos-muted">
                Handed over: {detail.data.lines.length} order line
                {detail.data.lines.length === 1 ? '' : 's'}
                {detail.data.custody.length > 0 &&
                  `, from ${detail.data.custody.length} stock lot${detail.data.custody.length === 1 ? '' : 's'}`}
                .
              </p>
            )}
          </>
        )}
      </div>
      <div className="dialog-footer cod-actions">
        {delivery &&
          deliveryActions(delivery.status).map((next) => (
            <button
              key={next}
              type="button"
              className={'button ' + (next === 'dispatch' || next === 'retry' ? 'primary' : 'secondary')}
              onClick={() => setAction(next)}
            >
              {ACTION_LABEL[next]}
            </button>
          ))}
        <button type="button" className="button secondary" onClick={onClose}>
          Done
        </button>
      </div>
    </Overlay>
  );
}

function DeliveryActionDialog({
  action,
  detail,
  onClose,
}: {
  action: DeliveryAction;
  detail: DeliveryDetail;
  onClose: () => void;
}) {
  const refresh = usePosRefresh();
  const couriers = useCouriers(action === 'dispatch');
  const time = useRef(colomboInput());
  const delivery = detail.delivery;
  const path = `/pos/deliveries/${encodeURIComponent(delivery.id)}`;
  const number = text(delivery.pickup_number);
  const needsReason = action !== 'dispatch' && action !== 'retry';
  const needsTime = action === 'dispatch' || action === 'fail' || action === 'refuse' || action === 'retry';
  const subtitle: Record<DeliveryAction, string> = {
    dispatch: 'The courier and tracking reference are fixed at the first handover.',
    cancel: 'Only before handover. The order returns to the till as an open pickup.',
    fail: 'The goods stay with the courier until they come back or are retried.',
    refuse: 'The goods stay with the courier until they come back or are retried.',
    retry: 'Another attempt by the same courier.',
    return: 'Confirm every handed-over item is back. The order returns to the till as an open pickup.',
  };

  return (
    <PosDialog
      title={ACTION_LABEL[action] + ' · ' + number}
      subtitle={subtitle[action]}
      submit={ACTION_LABEL[action]}
      onClose={onClose}
      run={async (form, key) => {
        const occurredAt = str(form, 'occurredAt') || time.current;
        const reason = str(form, 'reason');
        if (action === 'dispatch')
          await request(
            path + '/dispatch',
            { courierId: str(form, 'courierId'), tracking: str(form, 'tracking'), handedOverAt: occurredAt },
            key,
          );
        else if (action === 'cancel') await request(path + '/cancel', { reason }, key);
        else if (action === 'return')
          await request(
            path + '/returns',
            { reason, allCustodyConfirmed: form.get('allCustodyConfirmed') === 'on' },
            key,
          );
        else await request(path + '/outcomes', outcomeBody(action, occurredAt, reason), key);
        await refresh();
      }}
    >
      {action === 'dispatch' && (
        <div className="pos-row">
          <label>
            Courier
            <select name="courierId" required defaultValue="">
              <option value="" disabled>
                {couriers.isPending ? 'Loading couriers…' : 'Choose a courier'}
              </option>
              {couriers.data?.map((courier) => (
                <option key={courier.id} value={courier.id}>
                  {text(courier.name)}
                </option>
              ))}
            </select>
          </label>
          <label>
            Tracking or job reference
            <input name="tracking" required maxLength={120} autoComplete="off" />
          </label>
        </div>
      )}
      {action === 'dispatch' && couriers.data?.length === 0 && (
        <p className="pos-muted">No couriers yet. An administrator adds them on the Deliveries board.</p>
      )}
      {needsTime && (
        <label>
          {action === 'dispatch' ? 'Handed over at' : 'Happened at'}
          <input
            name="occurredAt"
            type="datetime-local"
            required
            max={time.current}
            defaultValue={time.current}
          />
        </label>
      )}
      {needsReason && (
        <label>
          Reason
          <textarea name="reason" required minLength={3} maxLength={400} />
        </label>
      )}
      {action === 'return' && (
        <label className="pos-check">
          <input type="checkbox" name="allCustodyConfirmed" required />
          Every handed-over item and lot is back in the shop
        </label>
      )}
    </PosDialog>
  );
}
