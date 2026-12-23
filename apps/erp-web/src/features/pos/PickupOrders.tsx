import { useDeferredValue, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { codeLabel, text } from '../../lib/format';
import { centsToDecimal } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import { BACK_OFFICE, MANAGERS, POS, qs, TILL_ROLES, usePosRefresh } from './api';
import type { Quote } from './api';
import { cartBody } from './cart';
import { useCodEnabled } from './cod';
import { CodPlanDialog } from './CodPlanDialog';
import type { Approval, Cart } from './cart';
import { OverrideDialog } from './OverrideDialog';
import { Money, PosDialog, ReasonDialog, str } from './shared';

export type SavedPickup = {
  id: string;
  number: string;
  cart: ReturnType<typeof cartBody>;
  quoted_total: Value;
};

type Booked = {
  number: string;
  advance_receipt: string | null;
};

export function BookPickup({
  cart,
  quote,
  sessionId,
  online,
  initialKind = 'RESERVATION',
  onBooked,
  onClose,
}: {
  cart: Cart;
  quote: Quote;
  sessionId: string;
  online: boolean;
  /** V90: the Custom cake order quick action opens the dialog on a cake order. */
  initialKind?: PickupKind;
  onBooked: (result: Booked) => void;
  onClose: () => void;
}) {
  const [kind, setKind] = useState<string>(initialKind);
  const [pickupAt, setPickupAt] = useState('');
  const total = centsToDecimal(serverCents(quote.total_amount));
  return (
    <PosDialog
      title="Book pickup"
      submit="Save pickup order"
      disabled={!online}
      onClose={onClose}
      run={async (form, key) => {
        const result = await request<Booked>(
          '/pos/pickups',
          {
            kind,
            sessionId,
            pickupAt: str(form, 'pickupAt'),
            instructions: str(form, 'instructions'),
            advance: str(form, 'advance') || '0',
            expectedTotal: total,
            customerReference: str(form, 'customerReference').trim() || undefined,
            expiresAt: kind === 'RESERVATION' ? str(form, 'expiresAt') || undefined : undefined,
            cake:
              kind === 'CAKE'
                ? {
                    event: str(form, 'event').trim() || undefined,
                    productionAt: str(form, 'productionAt') || undefined,
                    design: str(form, 'design').trim() || undefined,
                    flavour: str(form, 'flavour').trim() || undefined,
                    size: str(form, 'size').trim() || undefined,
                    allergens: str(form, 'allergens').trim() || undefined,
                  }
                : undefined,
            cart: cartBody(cart),
          },
          key,
        );
        onBooked(result);
      }}
    >
      <div>
        <strong>{cart.customerName}</strong>
        <p>
          Order total <Money value={quote.total_amount} />
        </p>
      </div>
      <label>
        Order type
        <select value={kind} onChange={(event) => setKind(event.target.value)}>
          <option value="RESERVATION">Product reservation</option>
          <option value="CAKE">Custom cake order</option>
        </select>
      </label>
      <p className="pos-muted">
        {kind === 'CAKE'
          ? 'The production team must mark this cake ready before collection.'
          : 'An expiry date releases any stock still held when the reservation closes.'}
      </p>
      <label>
        Pickup date and time (Sri Lanka)
        <input
          name="pickupAt"
          type="datetime-local"
          value={pickupAt}
          onChange={(event) => setPickupAt(event.target.value)}
          required
        />
      </label>
      <label>
        Customer reference
        <input name="customerReference" maxLength={120} />
      </label>
      {kind === 'CAKE' ? (
        <>
          <label>
            Production date and time (Sri Lanka)
            <input name="productionAt" type="datetime-local" max={pickupAt || undefined} />
          </label>
          <label>
            Event
            <input name="event" maxLength={120} />
          </label>
          <label>
            Design
            <textarea name="design" rows={2} maxLength={1000} />
          </label>
          <label>
            Flavour
            <input name="flavour" maxLength={120} />
          </label>
          <label>
            Size
            <input name="size" maxLength={120} />
          </label>
          <label>
            Allergens and dietary instructions
            <textarea name="allergens" rows={2} maxLength={1000} />
          </label>
        </>
      ) : (
        <label>
          Reservation expiry (optional, Sri Lanka)
          <input name="expiresAt" type="datetime-local" min={pickupAt || undefined} />
        </label>
      )}
      <label>
        {kind === 'CAKE' ? 'Cake instructions' : 'Pickup notes'}
        <textarea name="instructions" rows={3} maxLength={1000} required={kind === 'CAKE'} />
      </label>
      <label>
        Cash advance received
        <input name="advance" type="number" min="0" max={total} step="0.01" defaultValue="0" required />
      </label>
    </PosDialog>
  );
}

const statuses: Record<string, { label: string; tone: string }> = {
  OPEN: { label: 'open', tone: 'blue' },
  COLLECTED: { label: 'collected', tone: 'teal' },
  CANCELLED: { label: 'cancelled', tone: 'gray' },
  EXPIRED: { label: 'expired', tone: 'amber' },
};

export type PickupKind = 'CAKE' | 'RESERVATION';

const titles: Record<PickupKind | 'ALL', string> = {
  CAKE: 'Cake orders',
  RESERVATION: 'Reservations',
  ALL: 'Pickup orders',
};

export function PickupOrders({
  registerId,
  sessionId,
  canCollect,
  online,
  kind,
  embedded,
  onBook,
  onCollect,
  onClose,
}: {
  registerId: string;
  sessionId: string;
  canCollect: boolean;
  online: boolean;
  /** V90: only custom cake orders or only product reservations (the terminal navigation's two entries). */
  kind?: PickupKind;
  embedded?: boolean;
  onBook?: () => void;
  onCollect: (id: string) => Promise<void>;
  onClose: () => void;
}) {
  const { user, can } = useWorkspace();
  const codEnabled = useCodEnabled(can(...BACK_OFFICE, ...TILL_ROLES));
  // V116: SALES and ADMIN book cash-on-delivery; cashiers collect at the counter only.
  const canDeliver = codEnabled && can(...MANAGERS);
  const [delivering, setDelivering] = useState<Row | null>(null);
  const [notice, setNotice] = useState('');
  const [query, setQuery] = useState('');
  const [openOnly, setOpenOnly] = useState(true);
  const [cancel, setCancel] = useState<Row | null>(null);
  const [approval, setApproval] = useState<Approval | null>(null);
  const [reviewing, setReviewing] = useState('');
  const [error, setError] = useState('');
  const refresh = usePosRefresh();
  const search = useDeferredValue(query.trim());
  const pickups = useQuery({
    queryKey: [POS, 'pickups', registerId, openOnly, search, kind],
    queryFn: ({ signal }) =>
      request<{ items: Row[] }>(
        '/pos/pickups' + qs({ registerId, openOnly: String(openOnly), q: search, kind }),
        undefined,
        undefined,
        { signal },
      ),
    enabled: online,
  });
  const orders = pickups.data?.items;
  const title = titles[kind ?? 'ALL'];

  function closeCancellation() {
    setCancel(null);
    setApproval(null);
  }

  const cancellation =
    cancel &&
    (user.role === 'CASHIER' && !approval ? (
      <OverrideDialog
        registerId={registerId}
        closeOnGrant={false}
        requirement={{
          action: 'CANCEL_PICKUP',
          subject: cancel.id,
          amount: cancel.advance_amount,
          reason: 'Cancel pickup ' + text(cancel.number),
        }}
        onClose={closeCancellation}
        onGranted={setApproval}
      />
    ) : (
      <ReasonDialog
        title={'Cancel pickup ' + text(cancel.number)}
        subtitle="Reserved stock is released. Any cash advance becomes available as customer credit."
        submit="Cancel pickup order"
        onClose={closeCancellation}
        run={async (reason, key) => {
          await request(
            '/pos/pickups/' + encodeURIComponent(cancel.id) + '/cancel',
            { sessionId, reason, overrideId: approval?.id },
            key,
          );
          await refresh();
        }}
      />
    ));

  async function review(id: string) {
    setReviewing(id);
    setError('');
    try {
      await onCollect(id);
    } catch (problem) {
      setError((problem as Error).message);
    } finally {
      setReviewing('');
    }
  }

  const content = (
    <div className="pos-form">
      <div className="pos-dialog-filters">
        <label>
          Find by pickup number or customer
          <input value={query} onChange={(event) => setQuery(event.target.value)} maxLength={100} />
        </label>
        <label className="pos-check">
          <input
            type="checkbox"
            checked={!openOnly}
            onChange={(event) => setOpenOnly(!event.target.checked)}
          />
          Include closed pickups
        </label>
        {onBook && (
          <button className="button primary" disabled={!online || !sessionId || !!reviewing} onClick={onBook}>
            {kind === 'CAKE' ? 'Book cake order' : 'Book reservation'}
          </button>
        )}
      </div>
      {!canCollect && (
        <p className="pos-muted">Finish or clear the current sale before collecting a pickup.</p>
      )}
      {!online && <p role="status">Reconnect to load or collect pickups.</p>}
      {online && pickups.isPending && <p role="status">Loading {title.toLowerCase()}…</p>}
      {orders?.length === 0 && <p className="pos-muted">No matching {title.toLowerCase()}.</p>}
      {notice && (
        <p className="pos-muted" role="status">
          {notice}
        </p>
      )}
      {(error || pickups.error) && (
        <p className="form-error" role="alert">
          {error || pickups.error?.message}
        </p>
      )}
      {!!orders?.length && (
        <ul className="pos-orders">
          {orders.map((order) => {
            const code = text(order.order_status === 'EXPIRED' ? 'EXPIRED' : order.status);
            const status = statuses[code] ?? { label: codeLabel(code), tone: 'gray' };
            return (
              <li className="pos-order" key={order.id} aria-label={'Pickup ' + text(order.number)}>
                <div className="pos-order-top">
                  <strong>{text(order.number)}</strong>
                  <span className={`badge ${status.tone}`}>
                    <i />
                    {status.label}
                  </span>
                  {!kind && (
                    <span className="badge violet">
                      {order.kind === 'CAKE' ? 'Custom cake' : 'Reservation'}
                    </span>
                  )}
                </div>
                <div className="pos-order-meta">
                  <span>{text(order.customer)}</span>
                  <span>Pickup {text(order.pickup_at).replace('T', ' ')}</span>
                  {order.expires_at && <span>Expires {text(order.expires_at).replace('T', ' ')}</span>}
                  {order.kind === 'CAKE' && order.status === 'OPEN' && order.fulfilment_status && (
                    <span>{codeLabel(order.fulfilment_status)}</span>
                  )}
                  {order.advance_receipt && <span>Advance receipt {text(order.advance_receipt)}</span>}
                  {order.sale_number && <span>Sale receipt {text(order.sale_number)}</span>}
                </div>
                {order.instructions && <p className="pos-order-note">{text(order.instructions)}</p>}
                <div className="pos-order-money">
                  <span>
                    Booked{' '}
                    <b>
                      <Money value={order.quoted_total} />
                    </b>
                  </span>
                  <span>
                    Advance{' '}
                    <b>
                      <Money value={order.advance_amount} />
                    </b>
                  </span>
                </div>
                {order.status === 'OPEN' && (
                  <div className="pos-actions">
                    <button
                      type="button"
                      className="button primary"
                      disabled={!online || !canCollect || !sessionId || !!reviewing}
                      onClick={() => void review(order.id)}
                    >
                      {reviewing === order.id ? 'Loading…' : 'Review collection'}
                    </button>
                    <button
                      type="button"
                      className="button secondary"
                      disabled={!online || !sessionId || !!reviewing}
                      onClick={() => setCancel(order)}
                    >
                      Cancel pickup
                    </button>
                    {canDeliver && (
                      <button
                        type="button"
                        className="button secondary"
                        disabled={!online || !!reviewing}
                        onClick={() => {
                          setNotice('');
                          setDelivering(order);
                        }}
                      >
                        Deliver (COD)
                      </button>
                    )}
                  </div>
                )}
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );
  const delivery = delivering && (
    <CodPlanDialog
      order={delivering}
      registerId={registerId}
      onClose={() => setDelivering(null)}
      onBooked={async (message) => {
        setNotice(message);
        await refresh();
      }}
    />
  );
  if (embedded)
    return (
      <>
        {content}
        {cancellation}
        {delivery}
      </>
    );
  return (
    cancellation ||
    delivery || (
      <Overlay title={title} wide onClose={() => !reviewing && onClose()}>
        {content}
      </Overlay>
    )
  );
}
