import { useRef, useState } from 'react';
import type { Row } from '../../lib/api';
import { request } from '../../lib/api';
import { text } from '../../lib/format';
import {
  colomboInput,
  defaultPromise,
  planBody,
  planProblem,
  remainingTotal,
  useCouriers,
  useRemainingQuote,
} from './cod';
import { serverCents } from '../receivables/money';
import { Money, PosDialog, str } from './shared';

/**
 * V116: send an open cake order or reservation out as cash on delivery. The delivery takes the whole order: the pickup
 * leaves the till's list and appears on the Deliveries board. When the courier is at the counter the same dialog also
 * records the handover (`POST /deliveries/{id}/dispatch`); otherwise the courier is assigned on the board later.
 */
export function CodPlanDialog({
  order,
  registerId,
  onClose,
  onBooked,
  now = Date.now(),
}: {
  order: Row;
  /** The till's register: the remainder of the booking is quoted on it. */
  registerId?: string;
  onClose: () => void;
  onBooked: (message: string) => Promise<unknown> | void;
  now?: number;
}) {
  const couriers = useCouriers(true);
  const [courierId, setCourierId] = useState('');
  const handover = useRef('');
  const quote = useRemainingQuote(registerId, order.id);
  const remaining = remainingTotal(order, quote.data);
  const partial = serverCents(order.collected_total) > 0n;
  return (
    <PosDialog
      title={'Deliver ' + text(order.number) + ' (cash on delivery)'}
      subtitle="Booking a delivery records no payment, stock movement or drawer cash."
      submit={courierId ? 'Book and hand to courier' : 'Book delivery'}
      disabled={quote.isFetching || remaining === null}
      wide
      onClose={onClose}
      run={async (form, key) => {
        const input = {
          pickupId: order.id,
          recipient: str(form, 'recipient'),
          phone: str(form, 'phone'),
          address: str(form, 'address'),
          instructions: str(form, 'instructions'),
          promisedAt: str(form, 'promisedAt'),
          expectedTotal: remaining,
        };
        if (remaining === null) throw new Error('The remaining goods could not be priced. Try again.');
        const problem = planProblem(input);
        if (problem) throw new Error(problem);
        const tracking = str(form, 'tracking');
        if (courierId && !tracking) throw new Error('Enter the courier’s tracking or job reference.');
        const booked = await request<{ id: string }>('/pos/deliveries', planBody(input), key);
        if (!courierId) {
          await onBooked(
            `Delivery for ${text(order.number)} booked. Assign the courier on the Deliveries board at handover.`,
          );
          return;
        }
        // One handover time per opening, so a retry replays the same dispatch.
        handover.current ||= colomboInput();
        try {
          await request(
            `/pos/deliveries/${encodeURIComponent(booked.id)}/dispatch`,
            { courierId, tracking, handedOverAt: handover.current },
            key + '-handover',
          );
        } catch (problem) {
          await onBooked(
            `Delivery for ${text(order.number)} booked, but the handover was not recorded: ${
              (problem as Error).message
            } Record it on the Deliveries board.`,
          );
          return;
        }
        await onBooked(`Delivery for ${text(order.number)} booked and handed to the courier.`);
      }}
    >
      <dl className="pos-shift-facts">
        <div>
          <dt>Customer</dt>
          <dd>{text(order.customer) || '—'}</dd>
        </div>
        <div>
          <dt>Order total</dt>
          <dd>
            <Money value={order.quoted_total} />
          </dd>
        </div>
        <div>
          <dt>{partial ? 'Remaining to deliver' : 'To deliver (today’s prices)'}</dt>
          <dd>{quote.isFetching ? 'Pricing…' : remaining === null ? '—' : <Money value={remaining} />}</dd>
        </div>
        <div>
          <dt>Advance still held</dt>
          <dd>
            <Money value={order.advance_remaining ?? order.advance_amount} />
          </dd>
        </div>
      </dl>
      {partial && (
        <p className="pos-muted">
          Part of this booking was already collected at the till. The delivery takes everything that remains.
        </p>
      )}
      {remaining === null && !quote.isFetching && (
        <p className="form-error" role="alert">
          {quote.error?.message ?? 'The remaining goods could not be priced.'}
        </p>
      )}
      <div className="pos-row">
        <label>
          Recipient
          <input
            name="recipient"
            required
            maxLength={120}
            autoComplete="name"
            defaultValue={text(order.customer)}
          />
        </label>
        <label>
          Phone
          <input name="phone" type="tel" required maxLength={40} autoComplete="tel" inputMode="tel" />
        </label>
      </div>
      <label>
        Delivery address
        <textarea name="address" required maxLength={500} autoComplete="street-address" />
      </label>
      <label>
        Delivery slot (promised by)
        <input
          name="promisedAt"
          type="datetime-local"
          required
          min={colomboInput(now)}
          defaultValue={defaultPromise(order.pickup_at, now)}
        />
      </label>
      <div className="pos-row">
        <label>
          Courier
          <select
            name="courierId"
            value={courierId}
            disabled={!couriers.data}
            onChange={(event) => setCourierId(event.target.value)}
          >
            <option value="">Assign at handover later</option>
            {couriers.data?.map((courier) => (
              <option key={courier.id} value={courier.id}>
                {text(courier.name)}
              </option>
            ))}
          </select>
        </label>
        {courierId && (
          <label>
            Tracking or job reference
            <input name="tracking" required maxLength={120} autoComplete="off" />
          </label>
        )}
      </div>
      {couriers.isPending && <p className="pos-muted">Loading couriers…</p>}
      {couriers.isError && (
        <p className="pos-muted" role="status">
          Couriers could not be loaded. Book now and assign the courier on the Deliveries board.
        </p>
      )}
      {couriers.data?.length === 0 && (
        <p className="pos-muted">No couriers yet. An administrator adds them on the Deliveries board.</p>
      )}
      <label>
        Instructions for the courier (optional)
        <textarea name="instructions" maxLength={500} />
      </label>
    </PosDialog>
  );
}
