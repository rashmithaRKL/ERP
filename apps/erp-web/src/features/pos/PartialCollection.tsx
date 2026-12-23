import { useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { POS, qs } from './api';
import { PaymentFacts } from './CakeOrderParts';
import { pickupSelection } from './cakeOrders';
import type { PickupLine, PickupSelection } from './cakeOrders';

type Detail = Row & { lines?: PickupLine[]; collections?: Row[] };

/** The lines table of a partial collection: what was booked, what is collected, what remains, and the take-now field. */
export function PickupLinesTable({
  lines,
  typed,
  onType,
}: {
  lines: PickupLine[];
  typed: Record<number, string>;
  onType: (lineId: number, value: string) => void;
}) {
  return (
    <div className="pos-cake-lines" role="group" aria-label="Quantities to collect now">
      <table className="pos-cake-table">
        <thead>
          <tr>
            <th scope="col">Item</th>
            <th scope="col">Booked</th>
            <th scope="col">Collected</th>
            <th scope="col">Remaining</th>
            <th scope="col">Take now</th>
          </tr>
        </thead>
        <tbody>
          {lines.map((line) => {
            const open = line.kind === 'ITEM' && Number(line.remaining_quantity) > 0;
            return (
              <tr key={line.line_id}>
                <th scope="row">
                  {line.name}
                  {line.kind === 'CHARGE' && <small> · with the last items</small>}
                </th>
                <td>{line.booked_quantity}</td>
                <td>{line.collected_quantity}</td>
                <td>
                  {line.remaining_quantity} {text(line.unit)}
                </td>
                <td>
                  {open ? (
                    <input
                      type="number"
                      inputMode="decimal"
                      min="0"
                      max={line.remaining_quantity}
                      step="any"
                      aria-label={`Take now: ${line.name}`}
                      value={typed[line.line_id] ?? ''}
                      onChange={(event) => onType(line.line_id, event.target.value)}
                    />
                  ) : (
                    '—'
                  )}
                </td>
              </tr>
            );
          })}
        </tbody>
      </table>
    </div>
  );
}

/**
 * V115: collect part of a reservation. Loads the booking's lines (`GET /pos/pickups/{id}`), takes the quantity the
 * customer collects now per item line, and hands the selection to the till, which quotes it and opens the payment.
 */
export function PartialCollection({
  pickupId,
  registerId,
  payments,
  onCollect,
  onClose,
}: {
  pickupId: string;
  registerId: string;
  payments: boolean;
  onCollect: (selection: PickupSelection[]) => Promise<void>;
  onClose: () => void;
}) {
  const [typed, setTyped] = useState<Record<number, string>>({});
  const [error, setError] = useState('');
  const [pending, setPending] = useState(false);
  const detail = useQuery({
    queryKey: [POS, 'pickup-detail', registerId, pickupId],
    queryFn: ({ signal }) =>
      request<Detail>(
        `/pos/pickups/${encodeURIComponent(pickupId)}` + qs({ registerId }),
        undefined,
        undefined,
        {
          signal,
        },
      ),
  });
  const lines = detail.data?.lines ?? [];

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const { selection, error: problem } = pickupSelection(lines, typed);
    setError(problem);
    if (problem) return;
    setPending(true);
    try {
      await onCollect(selection);
    } catch (failure) {
      setError((failure as Error).message);
    } finally {
      setPending(false);
    }
  }

  return (
    <Overlay
      title={'Collect part of ' + text(detail.data?.number || 'reservation')}
      subtitle={detail.data ? text(detail.data.customer) : undefined}
      wide
      onClose={() => !pending && onClose()}
    >
      <form onSubmit={submit}>
        <div className="pos-form">
          {detail.isPending && <p role="status">Loading the reservation…</p>}
          {detail.isError && (
            <p role="alert" className="form-error">
              {detail.error.message}
            </p>
          )}
          {detail.data && !lines.length && (
            <p className="pos-muted">This reservation has no lines left to collect.</p>
          )}
          {!!lines.length && (
            <PickupLinesTable
              lines={lines}
              typed={typed}
              onType={(lineId, value) => setTyped((current) => ({ ...current, [lineId]: value }))}
            />
          )}
          {detail.data && payments && <PaymentFacts row={detail.data} />}
          <p className="pos-muted">
            The deposit is applied first. Whatever is not taken now stays reserved for the customer.
          </p>
          {error && (
            <p role="alert" className="form-error">
              {error}
            </p>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={pending} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={pending || !lines.length}>
            {pending && <LoaderCircle className="spin" size={15} />}
            Review part collection
          </button>
        </div>
      </form>
    </Overlay>
  );
}
