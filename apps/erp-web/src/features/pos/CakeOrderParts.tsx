import { useState } from 'react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { text } from '../../lib/format';
import { serverCents } from '../receivables/money';
import { posCents } from './money';
import { usePosRefresh } from './api';
import {
  FULFILMENT_STATUS,
  ORDER_STATUS,
  PAYMENT_STATUS,
  PRODUCTION_STAGES,
  STAGE_ACTION,
  balanceDueCents,
  canChangeProduction,
  fulfilmentStatus,
  hasProductionChange,
  localTime,
  makerName,
  nextStage,
  orderStatus,
  paymentStatus,
  productionBody,
  statusOf,
} from './cakeOrders';
import type { CakePickup } from './cakeOrders';
import { Money, PosDialog, str } from './shared';
import { useLocale } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

const PILL_TITLES = {
  Order: 'Order status',
  Fulfilment: 'Fulfilment status',
  Payment: 'Payment status',
} as const;

function StatusPill({ kind, code }: { kind: 'Order' | 'Fulfilment' | 'Payment'; code: string }) {
  const { known, t } = useLocale();
  const map = kind === 'Order' ? ORDER_STATUS : kind === 'Fulfilment' ? FULFILMENT_STATUS : PAYMENT_STATUS;
  const status = statusOf(map, code);
  return (
    <span className={`badge ${status.tone}`} title={t(PILL_TITLES[kind])}>
      <i />
      <span className="sr-only">{t(kind)}: </span>
      {known(status.label) ?? status.label}
    </span>
  );
}

/** V115: the order, fulfilment and (for those who may see it) payment status of one booking, side by side. */
export function OrderBadges({ row, payments }: { row: Row; payments: boolean }) {
  return (
    <span className="pos-cake-badges">
      <StatusPill kind="Order" code={orderStatus(row)} />
      <StatusPill kind="Fulfilment" code={fulfilmentStatus(row)} />
      {payments && <StatusPill kind="Payment" code={paymentStatus(row)} />}
    </span>
  );
}

const has = (value: unknown) => value !== null && value !== undefined && value !== '';

/** Booked total, deposit, balance due and (from V115 reads) paid, collected, refunded and credit figures. */
export function PaymentFacts({ row }: { row: Row }) {
  const { t } = useLocale();
  const open = orderStatus(row) === 'OPEN';
  return (
    <div className="pos-order-money">
      <span>
        {t('Booked')}{' '}
        <b>
          <Money value={row.quoted_total} />
        </b>
      </span>
      <span>
        {t('Deposit')}{' '}
        <b>
          <Money value={row.advance_amount} />
        </b>
      </span>
      {open && (
        <span>
          {t('Balance due')} <b className="pos-cake-balance">{posCents(balanceDueCents(row))}</b>
        </span>
      )}
      {has(row.paid_total) && (
        <span>
          {t('Paid')}{' '}
          <b>
            <Money value={row.paid_total} />
          </b>
        </span>
      )}
      {has(row.collected_total) && serverCents(row.collected_total) > 0n && (
        <span>
          {t('Collected sales')}{' '}
          <b>
            <Money value={row.collected_total} />
          </b>
        </span>
      )}
      {has(row.refunded_total) && serverCents(row.refunded_total) > 0n && (
        <span>
          {t('Refunded')}{' '}
          <b>
            <Money value={row.refunded_total} />
          </b>
        </span>
      )}
      {!open && (has(row.advance_remaining) || has(row.advance_available_as_credit)) && (
        <span>
          {t('Deposit as credit')}{' '}
          <b>
            <Money
              value={has(row.advance_remaining) ? row.advance_remaining : row.advance_available_as_credit}
            />
          </b>
        </span>
      )}
    </div>
  );
}

/** The structured cake details (event, design, flavour, size, allergens) as a definition list. */
export function CakeFacts({ pickup, makers }: { pickup: CakePickup; makers?: Row[] }) {
  const { locale, t } = useLocale();
  const cake = pickup.cake;
  if (!cake) return null;
  const facts: [ShopText, string][] = [
    ['Event', text(cake.event)],
    ['Production', localTime(cake.production_at, locale)],
    ['Maker', makerName(cake, makers, t)],
    ['Flavour', text(cake.flavour)],
    ['Size', text(cake.size)],
  ];
  return (
    <>
      <dl className="pos-shift-facts">
        {facts.map(([label, value]) => (
          <div key={label}>
            <dt>{t(label)}</dt>
            <dd>{value || '—'}</dd>
          </div>
        ))}
      </dl>
      {cake.design && (
        <p className="pos-order-note">
          {t('Design')} — {cake.design}
        </p>
      )}
      {cake.allergens && (
        <p className="pos-order-note pos-cake-allergens">
          <strong>{t('Allergens')}</strong> — {cake.allergens}
        </p>
      )}
    </>
  );
}

/** One-click move to the next production stage (`Start production`, `Mark ready`). */
export function NextStageButton({
  pickup,
  onError,
}: {
  pickup: CakePickup;
  onError: (message: string) => void;
}) {
  const { t } = useLocale();
  const refresh = usePosRefresh();
  const [pending, setPending] = useState(false);
  const next = canChangeProduction(pickup) ? nextStage(fulfilmentStatus(pickup)) : null;
  if (!next) return null;
  async function move() {
    setPending(true);
    onError('');
    try {
      await request(
        '/pos/pickups/' + encodeURIComponent(text(pickup.id)) + '/production',
        productionBody(pickup, { stage: next ?? undefined }),
        // One key per click: expectedVersion already stops a repeated move, and a stale one needs a fresh command.
        newRequestKey(),
      );
      await refresh();
    } catch (problem) {
      onError((problem as Error).message);
      void refresh();
    } finally {
      setPending(false);
    }
  }
  return (
    <button type="button" className="button primary small" disabled={pending} onClick={() => void move()}>
      {pending ? t('Saving…') : t(STAGE_ACTION[next])}
      <span className="sr-only"> {t('for {number}', { number: text(pickup.number) })}</span>
    </button>
  );
}

/** Stage, schedule and maker of one open cake (`POST /pos/pickups/{id}/production`). */
export function ProductionDialog({
  pickup,
  makers,
  onClose,
}: {
  pickup: CakePickup;
  makers: Row[];
  onClose: () => void;
}) {
  const { known, locale, t } = useLocale();
  const refresh = usePosRefresh();
  const current = fulfilmentStatus(pickup);
  const next = nextStage(current);
  const stages = PRODUCTION_STAGES.filter((stage) => stage === current || stage === next);
  return (
    <PosDialog
      title={t('Production — {number}', { number: text(pickup.number) })}
      subtitle={text(pickup.customer)}
      submit={t('Save production')}
      onClose={onClose}
      run={async (form, key) => {
        const body = productionBody(pickup, {
          stage: str(form, 'stage'),
          productionAt: str(form, 'productionAt'),
          makerId: str(form, 'makerId'),
          reason: str(form, 'reason'),
        });
        if (!hasProductionChange(body))
          throw new Error(t('Change the stage, the production time or the maker.'));
        await request('/pos/pickups/' + encodeURIComponent(text(pickup.id)) + '/production', body, key);
        await refresh();
      }}
    >
      <label>
        {t('Production stage')}
        <select name="stage" defaultValue={current}>
          {stages.map((stage) => (
            <option key={stage} value={stage}>
              {known(statusOf(FULFILMENT_STATUS, stage).label) ?? statusOf(FULFILMENT_STATUS, stage).label}
            </option>
          ))}
        </select>
      </label>
      <label>
        {t('Production date and time (Sri Lanka)')}
        <input
          name="productionAt"
          type="datetime-local"
          defaultValue={pickup.cake?.production_at ?? ''}
          max={text(pickup.pickup_at) || undefined}
        />
      </label>
      <label>
        {t('Maker')}
        <select name="makerId" defaultValue={pickup.cake?.maker_id ?? ''}>
          <option value="">{t('Not assigned')}</option>
          {makers.map((user) => (
            <option key={text(user.id)} value={text(user.id)}>
              {text(user.name)}
            </option>
          ))}
        </select>
      </label>
      <label>
        {t('Note (optional)')}
        <input name="reason" maxLength={200} autoComplete="off" />
      </label>
      <p className="pos-muted">
        {t('Pickup {time}. A cake moves one stage at a time.', { time: localTime(pickup.pickup_at, locale) })}
      </p>
    </PosDialog>
  );
}

/** A booking's details for the calendar: statuses, cake facts, money and the production actions. */
export function CakeOrderDetail({
  pickup,
  makers,
  payments,
  production,
  onClose,
}: {
  pickup: CakePickup;
  makers: Row[];
  payments: boolean;
  production: boolean;
  onClose: () => void;
}) {
  const { locale, t } = useLocale();
  const [editing, setEditing] = useState(false);
  const [error, setError] = useState('');
  if (editing) return <ProductionDialog pickup={pickup} makers={makers} onClose={() => setEditing(false)} />;
  return (
    <Overlay title={text(pickup.number)} subtitle={text(pickup.customer)} onClose={onClose}>
      <div className="pos-form">
        <OrderBadges row={pickup} payments={payments} />
        <p className="pos-muted">
          {t('Pickup {time}', { time: localTime(pickup.pickup_at, locale) })} · {text(pickup.register_name)}
          {pickup.customer_reference
            ? ` · ${t('Ref {reference}', { reference: text(pickup.customer_reference) })}`
            : ''}
        </p>
        <CakeFacts pickup={pickup} makers={makers} />
        {pickup.instructions && <p className="pos-order-note">{text(pickup.instructions)}</p>}
        {payments && <PaymentFacts row={pickup} />}
        {pickup.sale_number && (
          <p className="pos-muted">{t('Sale receipt {number}', { number: text(pickup.sale_number) })}</p>
        )}
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
      </div>
      <div className="dialog-footer">
        <button type="button" className="button secondary" onClick={onClose}>
          {t('Done')}
        </button>
        {production && canChangeProduction(pickup) && (
          <>
            <button type="button" className="button secondary" onClick={() => setEditing(true)}>
              {t('Schedule and maker')}
            </button>
            <NextStageButton pickup={pickup} onError={setError} />
          </>
        )}
      </div>
    </Overlay>
  );
}
