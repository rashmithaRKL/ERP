import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { LoaderCircle } from 'lucide-react';
import { Empty } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { text } from '../../lib/format';
import { centsToDecimal } from '../accounting/cents';
import { serverCents } from '../receivables/money';
import { POS, usePosRefresh } from './api';
import {
  allPages,
  codSwitchedOff,
  instantTime,
  remittanceBody,
  remittanceProblem,
  remittanceRequirement,
  remittanceTotals,
  useCouriers,
} from './cod';
import type { Allocation } from './cod';
import { withApproval } from './controls';
import { posCents } from './money';
import { useAsk } from './OverrideDialog';
import { CodSwitchedOff } from './PosDeliveries';
import { Money, Variance } from './shared';
import './pos-cod.css';

type Recorded = {
  id: string;
  number: string;
  gross: string;
  fee: string;
  received: string;
  variance: string;
  varianceReason?: string | null;
};

/**
 * V116 courier cash-in at the till (CASHIER, SALES, ADMIN on their own open shift): the courier hands over the cash it
 * collected. The cashier ticks the collections it settles, counts the cash and enters any fee the courier kept. A fee
 * or a difference between counted and expected cash needs a manager's PIN (`COD_REMITTANCE`). The cash goes into this
 * shift's drawer as a cash-in.
 */
export function CourierRemittance({
  registerId,
  sessionId,
  online,
}: {
  registerId: string;
  sessionId: string;
  online: boolean;
}) {
  const refresh = usePosRefresh();
  const approval = useAsk(registerId);
  const key = useRef(newRequestKey());
  const [courierId, setCourierId] = useState('');
  const [chosen, setChosen] = useState<Record<string, string>>({});
  const [reference, setReference] = useState('');
  const [fee, setFee] = useState('');
  const [received, setReceived] = useState('');
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [recorded, setRecorded] = useState<Recorded | null>(null);
  const couriers = useCouriers(online);
  const collections = useQuery({
    queryKey: [POS, 'cod', 'open-collections', courierId],
    queryFn: ({ signal }) => allPages('/pos/cod-collections', { courierId, open: 'true' }, signal),
    enabled: online && !!courierId,
  });

  if (couriers.isError && codSwitchedOff(couriers.error)) return <CodSwitchedOff />;

  const open = collections.data ?? [];
  const allocations: Allocation[] = Object.entries(chosen).map(([collectionId, amount]) => ({
    collectionId,
    amount,
  }));
  const totals = remittanceTotals(allocations, fee, received);
  const requirement = remittanceRequirement(courierId, reference, totals, reason);
  const courier = couriers.data?.find((row) => row.id === courierId);

  function pickCourier(id: string) {
    setCourierId(id);
    setChosen({});
    setError('');
  }

  function toggle(row: Row, on: boolean) {
    const next = { ...chosen };
    if (on) next[row.id] = centsToDecimal(serverCents(row.with_courier));
    else delete next[row.id];
    setChosen(next);
  }

  function reset() {
    key.current = newRequestKey();
    setChosen({});
    setReference('');
    setFee('');
    setReceived('');
    setReason('');
    setRecorded(null);
  }

  async function submit(event: FormEvent) {
    event.preventDefault();
    const problem = remittanceProblem(open, allocations, { courierId, reference, fee, received });
    if (problem) return setError(problem);
    if (requirement && reason.trim().length < 3)
      return setError('Explain the fee or the cash difference for the approving manager.');
    setBusy(true);
    setError('');
    try {
      const outcome = await withApproval(
        (overrideId) =>
          request<Recorded>(
            '/pos/cod-remittances',
            remittanceBody(sessionId, courierId, reference, fee, received, allocations, overrideId, reason),
            key.current,
          ),
        requirement ?? {
          action: 'COD_REMITTANCE',
          subject: `${courierId}:${reference.trim()}`,
          amount: '0.00',
          reason: reason.trim() || 'Courier remittance',
        },
        approval.ask,
        !!requirement,
      );
      if (!outcome) return;
      setRecorded(outcome.result);
      await refresh();
    } catch (problem) {
      setError((problem as Error).message);
    } finally {
      setBusy(false);
    }
  }

  if (recorded)
    return (
      <section className="pos-pane-body" aria-label="Courier cash-in recorded">
        <div className="pos-done" role="status">
          <span>Remittance {recorded.number} recorded</span>
          <strong>{posCents(serverCents(recorded.received))}</strong>
        </div>
        <dl className="pos-shift-facts cod-money">
          <div>
            <dt>Collections settled</dt>
            <dd>
              <Money value={recorded.gross} />
            </dd>
          </div>
          <div>
            <dt>Courier fee</dt>
            <dd>
              <Money value={recorded.fee} />
            </dd>
          </div>
          <div>
            <dt>Cash into drawer</dt>
            <dd>
              <Money value={recorded.received} />
            </dd>
          </div>
          <div>
            <dt>Over / short</dt>
            <dd>
              <Variance value={recorded.variance} />
            </dd>
          </div>
        </dl>
        {recorded.varianceReason && <p className="pos-order-note">Reason: {recorded.varianceReason}</p>}
        <div className="pos-toolbar">
          <button type="button" className="button primary" onClick={reset}>
            Record another courier
          </button>
        </div>
      </section>
    );

  return (
    <section className="pos-pane-body" aria-label="Courier cash-in">
      <h3 className="cod-heading">Courier cash-in</h3>
      <p className="pos-muted">
        Count the cash a courier hands in for cash-on-delivery orders. It goes into this shift’s drawer.
      </p>
      {!online && <p role="status">Reconnect to record a courier’s cash.</p>}
      {couriers.isPending && online && <p role="status">Loading couriers…</p>}
      {couriers.isError && !codSwitchedOff(couriers.error) && (
        <p role="alert" className="form-error">
          {couriers.error.message}
        </p>
      )}
      {couriers.data?.length === 0 && (
        <Empty title="No couriers yet" body="An administrator adds couriers on the Deliveries board." />
      )}
      {!!couriers.data?.length && (
        <form className="pos-form cod-remit" onSubmit={(event) => void submit(event)}>
          <label>
            Courier
            <select value={courierId} required onChange={(event) => pickCourier(event.target.value)}>
              <option value="">Choose the courier</option>
              {couriers.data.map((row) => (
                <option key={row.id} value={row.id}>
                  {text(row.name)} — holds {posCents(serverCents(row.with_courier))}
                </option>
              ))}
            </select>
          </label>
          {courierId && collections.isPending && <p role="status">Loading collections…</p>}
          {collections.isError && (
            <p role="alert" className="form-error">
              {collections.error.message}
            </p>
          )}
          {courierId && collections.data?.length === 0 && (
            <p className="pos-muted">
              {text(courier?.name)} holds no collected cash. Collections are recorded on the Deliveries board.
            </p>
          )}
          {open.length > 0 && (
            <fieldset className="cod-choice">
              <legend>Collections the courier is handing in</legend>
              <ul className="cod-collections">
                {open.map((row) => {
                  const on = row.id in chosen;
                  return (
                    <li key={row.id}>
                      <label className="pos-check">
                        <input
                          type="checkbox"
                          checked={on}
                          onChange={(event) => toggle(row, event.target.checked)}
                        />
                        <span>
                          <strong>{text(row.number)}</strong> · order {text(row.pickup_number)} ·{' '}
                          {instantTime(row.collected_at)}
                        </span>
                      </label>
                      <span className="pos-muted">
                        With courier <Money value={row.with_courier} />
                      </span>
                      <input
                        inputMode="decimal"
                        aria-label={'Amount handed in for ' + text(row.number)}
                        disabled={!on}
                        value={chosen[row.id] ?? ''}
                        onChange={(event) => setChosen({ ...chosen, [row.id]: event.target.value })}
                      />
                    </li>
                  );
                })}
              </ul>
            </fieldset>
          )}
          <div className="pos-row">
            <label>
              Remittance slip or reference
              <input
                value={reference}
                required
                maxLength={100}
                autoComplete="off"
                onChange={(event) => setReference(event.target.value)}
              />
            </label>
            <label>
              Courier fee kept
              <input
                value={fee}
                inputMode="decimal"
                placeholder="0.00"
                autoComplete="off"
                onChange={(event) => setFee(event.target.value)}
              />
            </label>
          </div>
          <label>
            Cash counted
            <input
              value={received}
              required
              inputMode="decimal"
              autoComplete="off"
              className="pos-receipt-input"
              onChange={(event) => setReceived(event.target.value)}
            />
          </label>
          <dl className="pos-shift-facts cod-money" aria-label="Remittance check" aria-live="polite">
            <div>
              <dt>Collections settled</dt>
              <dd>{posCents(totals.gross)}</dd>
            </div>
            <div>
              <dt>Expected cash</dt>
              <dd>{posCents(totals.expected)}</dd>
            </div>
            <div>
              <dt>Counted</dt>
              <dd>{posCents(totals.received)}</dd>
            </div>
            <div>
              <dt>Over / short</dt>
              <dd>
                <Variance value={centsToDecimal(totals.variance)} />
              </dd>
            </div>
          </dl>
          {requirement && (
            <label>
              Reason for the fee or difference (kept with the remittance and shown to the approving manager)
              <textarea
                value={reason}
                required
                minLength={3}
                maxLength={200}
                onChange={(event) => setReason(event.target.value)}
              />
            </label>
          )}
          {requirement && (
            <p className="pos-muted">
              A manager approves {posCents(serverCents(requirement.amount))} of fee and difference with their
              PIN.
            </p>
          )}
          {error && (
            <p className="form-error" role="alert">
              {error}
            </p>
          )}
          <div className="pos-toolbar">
            <span className="pos-spacer" />
            <button className="button primary" disabled={!online || busy || !allocations.length}>
              {busy && <LoaderCircle className="spin" size={15} />}
              Record cash-in
            </button>
          </div>
        </form>
      )}
      {approval.dialog}
    </section>
  );
}
