import { useRef, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { centsToDecimal } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import { MANAGERS, POS, usePosRefresh, useRegisters } from './api';
import {
  BOARD_TABS,
  ageLabel,
  codSwitchedOff,
  collectionProblem,
  colomboInput,
  colomboToday,
  collectionRemitted,
  damagedProblem,
  handoverSummary,
  deliveryActions,
  deliveryStatus,
  instantTime,
  localTime,
  outcomeBody,
  outstandingPath,
  returnBody,
  returnMessage,
  timeline,
  useCouriers,
} from './cod';
import type { DeliveryAction, DeliveryDetail, Outstanding, ReturnResult } from './cod';
import { posCents } from './money';
import { Money, PosDialog, ReasonDialog, str } from './shared';
import { useOnlineLinks } from '../payments/api';
import { PaymentLinkButton } from '../payments/shared';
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

/** Shown in place of a COD view on an API from before V116 (the routes answer 404). */
export function CodSwitchedOff() {
  return (
    <Empty
      title="Cash on delivery is not available"
      body="Courier deliveries are not switched on for this workspace yet. Ask your system administrator to update the ERP."
    />
  );
}

/** Totals over every matching row (`totals` of the outstanding read). */
export function CodTotals({ totals, label }: { totals: Outstanding['totals']; label: string }) {
  return (
    <dl className="pos-shift-facts cod-totals" aria-label={label}>
      <div>
        <dt>Deliveries</dt>
        <dd>{num(totals.deliveries)}</dd>
      </div>
      <div>
        <dt>Failed or refused</dt>
        <dd>{num(totals.exceptions)}</dd>
      </div>
      <div>
        <dt>Customers still owe</dt>
        <dd>
          <Money value={totals.customer_due ?? 0} />
        </dd>
      </div>
      <div>
        <dt>Cash with couriers</dt>
        <dd>
          <Money value={totals.with_courier} />
        </dd>
      </div>
    </dl>
  );
}

/**
 * V116 Deliveries board (SALES and ADMIN): every cash-on-delivery order by stage — to dispatch, out with courier,
 * delivered with money outstanding, failed or refused, returned and cancelled — with its timeline and next step.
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
        <div className="pos-toolbar cod-filters">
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
        {totals && <CodTotals totals={totals} label="Delivery totals" />}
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
                { label: 'Customer owes', render: (row) => <Money value={row.customer_due} /> },
              ]}
            />
          ) : (
            <Empty
              title="No deliveries here"
              body="Book a delivery from an open cake order or reservation at the till, or choose another stage."
            />
          ))}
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
  deliver: 'Mark delivered',
  fail: 'Record failed attempt',
  refuse: 'Record refusal',
  retry: 'Retry with same courier',
  return: 'Goods back at shop',
  collect: 'Record collection',
};

const PRIMARY: DeliveryAction[] = ['dispatch', 'deliver', 'retry', 'collect'];

/**
 * A delivery's facts, money, timeline, collections and handed-over goods, with the next steps the stage allows. Only
 * SALES and ADMIN open it (the detail read is theirs); FINANCE reads the report rows.
 */
export function DeliveryPanel({ id, onClose }: { id: string; onClose: () => void }) {
  const { can } = useWorkspace();
  const [action, setAction] = useState<DeliveryAction | null>(null);
  const [reversing, setReversing] = useState<Row | null>(null);
  const [notice, setNotice] = useState('');
  const refresh = usePosRefresh();
  const registers = useRegisters();
  const detail = useQuery({
    queryKey: [POS, 'cod', 'delivery', id],
    queryFn: ({ signal }) =>
      request<DeliveryDetail>(`/pos/deliveries/${encodeURIComponent(id)}`, undefined, undefined, {
        signal,
      }),
  });
  const userName = (userId: string) =>
    text(registers.data?.users.find((u) => u.id === userId)?.name) || userId;
  const manager = can(...MANAGERS);
  const payLinks = useOnlineLinks(manager);

  if (action && detail.data)
    return (
      <DeliveryActionDialog
        action={action}
        detail={detail.data}
        onClose={() => setAction(null)}
        onDone={setNotice}
      />
    );
  if (reversing)
    return (
      <ReasonDialog
        title={'Reverse collection ' + text(reversing.number)}
        subtitle="Only for a collection entered by mistake that no remittance has settled. The customer owes it again."
        submit="Reverse collection"
        onClose={() => setReversing(null)}
        run={async (reason, key) => {
          await request(`/pos/cod-collections/${encodeURIComponent(reversing.id)}/reverse`, { reason }, key);
          await refresh();
        }}
      />
    );

  const delivery = detail.data?.delivery;
  const balances = detail.data?.balances;
  const collections = detail.data?.collections ?? [];
  return (
    <Overlay
      title={delivery ? 'Delivery for ' + text(delivery.pickup_number) : 'Delivery'}
      subtitle="Cash on delivery"
      wide
      onClose={onClose}
    >
      <div className="pos-form">
        {notice && (
          <p className="pos-done" role="status">
            {notice}
          </p>
        )}
        {detail.isPending && <p role="status">Loading delivery…</p>}
        {detail.isError && (
          <p role="alert" className="form-error">
            {detail.error.message}
          </p>
        )}
        {detail.data && delivery && (
          <>
            <div className="pos-order-top">
              <DeliveryBadge status={delivery.status} />
              {detail.data.sale && <span className="pos-muted">Sale receipt {detail.data.sale.number}</span>}
            </div>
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
            {balances && (
              <>
                <h4 className="cod-heading">Money</h4>
                <dl className="pos-shift-facts cod-money" aria-label="Delivery money">
                  <div>
                    <dt>Cash on delivery</dt>
                    <dd>
                      <Money value={balances.cod_amount} />
                    </dd>
                  </div>
                  <div>
                    <dt>Customer owes</dt>
                    <dd>
                      <Money value={balances.customer_due} />
                    </dd>
                  </div>
                  <div>
                    <dt>Collected</dt>
                    <dd>
                      <Money value={balances.collected} />
                    </dd>
                  </div>
                  <div>
                    <dt>Still with courier</dt>
                    <dd>
                      <Money value={balances.with_courier} />
                    </dd>
                  </div>
                  <div>
                    <dt>Handed in at the till</dt>
                    <dd>
                      <Money value={balances.remitted} />
                    </dd>
                  </div>
                </dl>
              </>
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
              {collections.map((collection) => (
                <li key={'collection-' + collection.id} className="cod-event cod-collection">
                  <span className="cod-dot" aria-hidden="true" />
                  <div>
                    <strong>
                      {collection.status === 'REVERSED' ? 'Collection reversed' : 'Courier collected'}{' '}
                      {posCents(serverCents(collection.amount))}
                    </strong>
                    <span className="pos-muted">
                      {text(collection.number)} · {instantTime(collection.collected_at)}
                      {collection.reference && ' · ref ' + text(collection.reference)}
                    </span>
                    {collection.status !== 'REVERSED' && (
                      <p>
                        Handed in {posCents(collectionRemitted(collection))}, still with courier{' '}
                        {posCents(serverCents(collection.with_courier))}
                      </p>
                    )}
                    {manager && collection.status !== 'REVERSED' && collectionRemitted(collection) === 0n && (
                      <button type="button" className="text-button" onClick={() => setReversing(collection)}>
                        Reverse {text(collection.number)}
                      </button>
                    )}
                  </div>
                </li>
              ))}
            </ol>
            {detail.data.lines.length > 0 && (
              <p className="pos-muted">
                Handed over: {handoverSummary(detail.data.lines)}
                {detail.data.custody.length > 0 &&
                  ` from ${detail.data.custody.length} stock lot${detail.data.custody.length === 1 ? '' : 's'}`}
                .
              </p>
            )}
          </>
        )}
      </div>
      <div className="dialog-footer cod-actions">
        {/* V127: the whole order paid online before dispatch (the courier then collects nothing). */}
        {delivery && manager && payLinks && text(delivery.status) === 'PLANNED' && (
          <PaymentLinkButton kind="deposit" id={text(delivery.pickup_id)} label="Pay online" />
        )}
        {delivery &&
          manager &&
          deliveryActions(delivery.status, balances?.customer_due).map((next) => (
            <button
              key={next}
              type="button"
              className={'button ' + (PRIMARY.includes(next) ? 'primary' : 'secondary')}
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

const SUBTITLE: Record<DeliveryAction, string> = {
  dispatch: 'The courier and tracking reference are fixed at the first handover. A cake must be ready.',
  cancel: 'Only before handover. The order returns to the till as an open pickup.',
  deliver:
    'Records the sale of the whole order in the open shift of its register. The customer’s balance stays due until the courier collects it.',
  fail: 'The goods stay with the courier until they come back or are retried.',
  refuse: 'The goods stay with the courier until they come back or are retried.',
  retry: 'Another attempt by the same courier with the same goods.',
  return: 'Confirm every handed-over item is back at the shop.',
  collect: 'The customer paid the courier. Part payments are recorded one by one.',
};

function DeliveryActionDialog({
  action,
  detail,
  onClose,
  onDone,
}: {
  action: DeliveryAction;
  detail: DeliveryDetail;
  onClose: () => void;
  onDone: (message: string) => void;
}) {
  const refresh = usePosRefresh();
  const couriers = useCouriers(action === 'dispatch');
  const time = useRef(colomboInput());
  const [releaseStock, setReleaseStock] = useState(false);
  const [damaged, setDamaged] = useState<Record<string, string>>({});
  const delivery = detail.delivery;
  const due = detail.balances?.customer_due ?? 0;
  const path = `/pos/deliveries/${encodeURIComponent(delivery.id)}`;
  const number = text(delivery.pickup_number);
  const needsReason = action === 'cancel' || action === 'fail' || action === 'refuse' || action === 'return';
  const needsTime = ['dispatch', 'deliver', 'fail', 'refuse', 'retry', 'collect'].includes(action);

  return (
    <PosDialog
      title={ACTION_LABEL[action] + ' · ' + number}
      subtitle={SUBTITLE[action]}
      submit={ACTION_LABEL[action]}
      wide={action === 'return'}
      onClose={onClose}
      run={async (form, key) => {
        const occurredAt = str(form, 'occurredAt') || time.current;
        const reason = str(form, 'reason');
        if (action === 'dispatch')
          await request(
            path + '/dispatch',
            {
              courierId: str(form, 'courierId'),
              tracking: str(form, 'tracking'),
              handedOverAt: occurredAt,
            },
            key,
          );
        else if (action === 'cancel') await request(path + '/cancel', { reason }, key);
        else if (action === 'return') {
          const problem = damagedProblem(detail.custody, damaged);
          if (problem) throw new Error(problem);
          const result = await request<ReturnResult>(
            path + '/returns',
            returnBody(reason, releaseStock, damaged),
            key,
          );
          onDone(returnMessage(number, result));
        } else if (action === 'collect') {
          const amount = str(form, 'amount');
          const problem = collectionProblem(amount, due);
          if (problem) throw new Error(problem);
          const result = await request<{ number?: string; customerDue?: Value }>(
            path + '/collections',
            { collectedAt: occurredAt, amount, reference: str(form, 'reference') || null },
            key,
          );
          onDone(
            `Collection ${text(result.number)} recorded. The customer still owes ${posCents(serverCents(result.customerDue))}.`,
          );
        } else
          await request(path + '/outcomes', outcomeBody(action, occurredAt, reason, str(form, 'proof')), key);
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
      {action === 'collect' && (
        <>
          <p className="pos-muted">
            Customer owes <Money value={due} />.
          </p>
          <div className="pos-row">
            <label>
              Amount collected
              <input
                name="amount"
                required
                inputMode="decimal"
                autoComplete="off"
                defaultValue={centsToDecimal(serverCents(due))}
              />
            </label>
            <label>
              Courier reference (optional)
              <input name="reference" maxLength={120} autoComplete="off" />
            </label>
          </div>
        </>
      )}
      {action === 'deliver' && (
        <label>
          Proof of delivery (optional)
          <input
            name="proof"
            maxLength={120}
            autoComplete="off"
            placeholder="Signature, OTP or photo reference"
          />
        </label>
      )}
      {needsTime && (
        <label>
          {action === 'dispatch'
            ? 'Handed over at'
            : action === 'collect'
              ? 'Collected at'
              : action === 'deliver'
                ? 'Delivered at'
                : 'Happened at'}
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
        <>
          <label className="pos-check">
            <input type="checkbox" name="allCustodyConfirmed" required />
            Every handed-over item and lot is back in the shop
          </label>
          <fieldset className="cod-choice">
            <legend>What happens to the order</legend>
            <label className="pos-check">
              <input
                type="radio"
                name="releaseStock"
                checked={!releaseStock}
                onChange={() => setReleaseStock(false)}
              />
              Keep it open: collect at the shop or deliver again
            </label>
            <label className="pos-check">
              <input
                type="radio"
                name="releaseStock"
                checked={releaseStock}
                onChange={() => setReleaseStock(true)}
              />
              Cancel it: release the stock; the advance stays as customer credit
            </label>
          </fieldset>
          {releaseStock && detail.custody.length > 0 && (
            <fieldset className="cod-choice">
              <legend>Damaged units go to quarantine (base units, optional)</legend>
              {detail.custody.map((lot) => (
                <label key={text(lot.lot_id)} className="cod-damaged">
                  <span>
                    Lot {text(lot.lot_id).slice(0, 8)} · carried {num(lot.quantity)}
                  </span>
                  <input
                    inputMode="decimal"
                    aria-label={'Damaged units of lot ' + text(lot.lot_id)}
                    value={damaged[text(lot.lot_id)] ?? ''}
                    onChange={(event) => setDamaged({ ...damaged, [text(lot.lot_id)]: event.target.value })}
                  />
                </label>
              ))}
            </fieldset>
          )}
        </>
      )}
    </PosDialog>
  );
}
