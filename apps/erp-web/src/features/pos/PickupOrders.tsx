import { useDeferredValue, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { text } from '../../lib/format';
import { centsToDecimal } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import { BACK_OFFICE, MANAGERS, POS, qs, TILL_ROLES, usePosRefresh } from './api';
import type { Quote } from './api';
import { cartBody } from './cart';
import { useCodEnabled } from './cod';
import { CodPlanDialog } from './CodPlanDialog';
import type { Approval, Cart } from './cart';
import { OverrideDialog } from './OverrideDialog';
import { OrderBadges, PaymentFacts } from './CakeOrderParts';
import { awaitsProduction, canCollectInParts, canSeePayments, depositBalance, localTime } from './cakeOrders';
import type { CakePickup, PickupSelection } from './cakeOrders';
import { PartialCollection } from './PartialCollection';
import { posCents } from './money';
import { Money, PosDialog, ReasonDialog, str } from './shared';
import { PaymentLinkButton } from '../payments/shared';
import { useOnlineLinks } from '../payments/api';
import './pos-cakes.css';

export type SavedPickup = {
  id: string;
  number: string;
  cart: ReturnType<typeof cartBody>;
  quoted_total: Value;
  /** V115: the booking version; a partial collection sends it back as `expectedVersion`. */
  version?: number;
  /** V115: the lines a partial collection takes (absent: everything that remains). */
  selection?: PickupSelection[];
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
  const [advance, setAdvance] = useState('0');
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
        <fieldset className="pos-cake-fields">
          <legend>Cake details</legend>
          <label>
            Event
            <input name="event" maxLength={120} placeholder="Birthday, wedding…" />
          </label>
          <label>
            Production date and time (Sri Lanka)
            <input name="productionAt" type="datetime-local" max={pickupAt || undefined} />
          </label>
          <label>
            Flavour
            <input name="flavour" maxLength={120} />
          </label>
          <label>
            Size
            <input name="size" maxLength={120} placeholder="1 kg, two tiers…" />
          </label>
          <label className="wide">
            Design
            <textarea name="design" rows={2} maxLength={1000} />
          </label>
          <label className="wide">
            Allergens and dietary needs
            <textarea name="allergens" rows={2} maxLength={1000} />
          </label>
        </fieldset>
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
        {kind === 'CAKE' ? 'Deposit received in cash' : 'Cash advance received'}
        <input
          name="advance"
          type="number"
          min="0"
          max={total}
          step="0.01"
          value={advance}
          onChange={(event) => setAdvance(event.target.value)}
          required
        />
      </label>
      <p className="pos-cake-deposit" aria-live="polite">
        <span>
          Balance due at pickup <b>{posCents(depositBalance(quote.total_amount, advance))}</b>
        </span>
      </p>
    </PosDialog>
  );
}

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
  /** V115: `lines` collects part of a reservation; without it everything that remains is collected. */
  onCollect: (id: string, lines?: PickupSelection[]) => Promise<void>;
  onClose: () => void;
}) {
  const { user, can } = useWorkspace();
  const payments = canSeePayments(can);
  const codEnabled = useCodEnabled(can(...BACK_OFFICE, ...TILL_ROLES));
  // V116: SALES and ADMIN book cash-on-delivery; cashiers collect at the counter only.
  const canDeliver = codEnabled && can(...MANAGERS);
  const payLinks = useOnlineLinks(can(...TILL_ROLES));
  const [delivering, setDelivering] = useState<Row | null>(null);
  const [notice, setNotice] = useState('');
  const [query, setQuery] = useState('');
  const [openOnly, setOpenOnly] = useState(true);
  const [cancel, setCancel] = useState<Row | null>(null);
  const [approval, setApproval] = useState<Approval | null>(null);
  const [reviewing, setReviewing] = useState('');
  const [partial, setPartial] = useState<Row | null>(null);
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
          amount: cancel.advance_remaining ?? cancel.advance_amount,
          reason: 'Cancel pickup ' + text(cancel.number),
        }}
        onClose={closeCancellation}
        onGranted={setApproval}
      />
    ) : (
      <ReasonDialog
        title={'Cancel pickup ' + text(cancel.number)}
        subtitle="Stock still reserved is released; anything already collected stays sold. Any deposit left becomes customer credit."
        submit="Cancel pickup order"
        onClose={closeCancellation}
        run={async (reason, key) => {
          await request(
            '/pos/pickups/' + encodeURIComponent(cancel.id) + '/cancel',
            { sessionId, reason, overrideId: approval?.id, expectedVersion: cancel.version ?? undefined },
            key,
          );
          await refresh();
        }}
      />
    ));

  const partCollection = partial && (
    <PartialCollection
      pickupId={text(partial.id)}
      registerId={registerId}
      payments={payments}
      onClose={() => setPartial(null)}
      onCollect={async (lines) => {
        await onCollect(text(partial.id), lines);
        setPartial(null);
      }}
    />
  );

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
            const cake = (order as CakePickup).cake;
            const waiting = awaitsProduction(order);
            return (
              <li className="pos-order" key={order.id} aria-label={'Pickup ' + text(order.number)}>
                <div className="pos-order-top">
                  <strong>{text(order.number)}</strong>
                  <OrderBadges row={order} payments={payments} />
                  {!kind && (
                    <span className="badge violet">
                      {order.kind === 'CAKE' ? 'Custom cake' : 'Reservation'}
                    </span>
                  )}
                </div>
                <div className="pos-order-meta">
                  <span>{text(order.customer)}</span>
                  <span>Pickup {localTime(order.pickup_at)}</span>
                  {order.expires_at && <span>Expires {localTime(order.expires_at)}</span>}
                  {order.customer_reference && <span>Ref {text(order.customer_reference)}</span>}
                  {cake?.event && <span>{cake.event}</span>}
                  {cake?.flavour && <span>{cake.flavour}</span>}
                  {cake?.size && <span>{cake.size}</span>}
                  {order.advance_receipt && <span>Advance receipt {text(order.advance_receipt)}</span>}
                  {order.sale_number && <span>Sale receipt {text(order.sale_number)}</span>}
                </div>
                {cake?.allergens && <p className="pos-cake-allergens">Allergens: {cake.allergens}</p>}
                {order.instructions && <p className="pos-order-note">{text(order.instructions)}</p>}
                {payments && <PaymentFacts row={order} />}
                {waiting && (
                  <p className="pos-muted" role="note">
                    Collect once production marks this cake ready.
                  </p>
                )}
                {order.status === 'OPEN' && (
                  <div className="pos-actions">
                    <button
                      type="button"
                      className="button primary"
                      disabled={!online || !canCollect || !sessionId || !!reviewing || waiting}
                      onClick={() => void review(order.id)}
                    >
                      {reviewing === order.id ? 'Loading…' : 'Review collection'}
                    </button>
                    {canCollectInParts(order) && (
                      <button
                        type="button"
                        className="button secondary"
                        disabled={!online || !canCollect || !sessionId || !!reviewing}
                        onClick={() => setPartial(order)}
                      >
                        Collect part
                      </button>
                    )}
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
                    {/* V127: a PayHere link for the deposit (the whole total for a cash-on-delivery order). */}
                    {payLinks && serverCents(order.advance_amount) === 0n && (
                      <PaymentLinkButton
                        kind="deposit"
                        id={text(order.id)}
                        label={order.cod_delivery_id ? 'Pay online' : 'Pay deposit online'}
                        disabled={!online}
                      />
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
        {partCollection}
        {delivery}
      </>
    );
  return (
    cancellation ||
    partCollection ||
    delivery || (
      <Overlay title={title} wide onClose={() => !reviewing && onClose()}>
        {content}
      </Overlay>
    )
  );
}
