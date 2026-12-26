import { useState } from 'react';
import { CreditCard, Landmark, LoaderCircle } from 'lucide-react';
import type { StatusPage } from './api';
import type { T } from './CakeBuilder';
import { dayLabel, rupees } from './price';
import type { Key, Language } from './strings';
import { STRINGS } from './strings';

const OPEN = ['REQUESTED', 'CHANGE_PROPOSED', 'AWAITING_DEPOSIT'];
const STEP_OF: Record<string, number> = {
  REQUESTED: 0,
  CHANGE_PROPOSED: 0,
  AWAITING_DEPOSIT: 1,
  CONFIRMED: 2,
};

const known = (key: string): key is Key => key in STRINGS.en;

/** `2026-12-27T15:30` as `Sun 27 Dec 15:30`. */
export const pickupLabel = (at: string | null | undefined, language: Language) =>
  at ? `${dayLabel(at.slice(0, 10), language)} ${at.slice(11, 16)}` : '';

/** The words for the order's progress: the request's state, then the cake order's stage once it is booked. */
export function progressLabel(view: StatusPage, t: T) {
  if (view.status === 'CONFIRMED' && view.order) {
    const stage = view.order.status === 'COLLECTED' ? 'COLLECTED' : view.order.stage;
    if (known(stage)) return t(stage);
  }
  return t(view.status);
}

export type StatusActions = {
  busy: string;
  onRespond: (accept: boolean) => void;
  onPay: () => void;
  onTransfer: (reference: string) => void;
};

/** What the customer sees on `/cake-order#<token>`: state, cake, pickup, money and the next thing to do. */
export function StatusView({
  view,
  t,
  language,
  actions,
}: {
  view: StatusPage;
  t: T;
  language: Language;
  actions: StatusActions;
}) {
  const [reference, setReference] = useState('');
  const step = STEP_OF[view.status];
  const transfer = view.payments?.bank_transfer ?? null;
  return (
    <div className="cake-step cake-status">
      <h2>{t('statusTitle')}</h2>
      <p className="cake-status-number">
        {view.number}
        {view.order && ` · ${t('orderNumber', { number: view.order.number })}`}
      </p>
      <p
        className={`cake-status-state ${OPEN.includes(view.status) || view.status === 'CONFIRMED' ? 'open' : 'closed'}`}
      >
        {progressLabel(view, t)}
      </p>
      {step !== undefined && (
        <ol className="cake-status-track" aria-label={t('timeline')}>
          {(['SUBMITTED', 'ACCEPTED', 'CONFIRMED'] as Key[]).map((k, i) => (
            <li key={k} className={i < step ? 'done' : i === step ? 'current' : undefined}>
              {t(k)}
            </li>
          ))}
        </ol>
      )}
      {view.decision_note && (
        <p className="cake-hint">
          {t('reason')}: {view.decision_note}
        </p>
      )}

      {view.status === 'CHANGE_PROPOSED' && view.proposal && (
        <section className="cake-proposal" aria-labelledby="cake-proposal-title">
          <h3 id="cake-proposal-title">{t('proposal')}</h3>
          <p>{view.proposal.note}</p>
          <dl className="cake-totals">
            {view.proposal.price != null && (
              <>
                <dt>{t('newPrice')}</dt>
                <dd>{rupees(view.proposal.price)}</dd>
              </>
            )}
            {view.proposal.pickup_at && (
              <>
                <dt>{t('newPickup')}</dt>
                <dd>{pickupLabel(view.proposal.pickup_at, language)}</dd>
              </>
            )}
          </dl>
          <div className="cake-actions">
            <button
              type="button"
              className="cake-button"
              disabled={!!actions.busy}
              onClick={() => actions.onRespond(true)}
            >
              {actions.busy === 'accept' && <LoaderCircle className="spin" size={18} aria-hidden="true" />}
              {t('acceptChange')}
            </button>
            <button
              type="button"
              className="cake-button ghost"
              disabled={!!actions.busy}
              onClick={() => actions.onRespond(false)}
            >
              {t('rejectChange')}
            </button>
          </div>
        </section>
      )}

      {view.status === 'AWAITING_DEPOSIT' && (
        <section className="cake-pay" aria-labelledby="cake-pay-title">
          <h3 id="cake-pay-title">{t('payTitle')}</h3>
          <p className="cake-pay-amount">{rupees(view.deposit_amount)}</p>
          {view.payments?.payhere && (
            <button type="button" className="cake-button" disabled={!!actions.busy} onClick={actions.onPay}>
              {actions.busy === 'pay' ? (
                <LoaderCircle className="spin" size={18} aria-hidden="true" />
              ) : (
                <CreditCard size={18} aria-hidden="true" />
              )}{' '}
              {actions.busy === 'pay' ? t('opening2') : t('payOnline')}
            </button>
          )}
          {transfer && (
            <div className="cake-transfer">
              <h4>
                <Landmark size={16} aria-hidden="true" />{' '}
                {view.payments?.payhere ? t('transferTitle') : t('payTitle')}
              </h4>
              <p>{t('transferTo', { bank: transfer.bank })}</p>
              {transfer.reference && <p>{t('transferReference', { reference: transfer.reference })}</p>}
              {transfer.instructions && <p className="cake-hint">{transfer.instructions}</p>}
              {transfer.reported_at ? (
                <p role="status">{t('transferReported')}</p>
              ) : (
                <>
                  <label className="cake-field">
                    {t('transferRefLabel')}
                    <input value={reference} maxLength={80} onChange={(e) => setReference(e.target.value)} />
                  </label>
                  <button
                    type="button"
                    className="cake-button ghost"
                    disabled={!!actions.busy}
                    onClick={() => actions.onTransfer(reference.trim())}
                  >
                    {t('transferDone')}
                  </button>
                </>
              )}
            </div>
          )}
          {!view.payments?.payhere && !transfer && <p className="cake-hint">{t('noPayment')}</p>}
        </section>
      )}

      <dl className="cake-summary">
        <dt>{t('stepCake')}</dt>
        <dd>{view.product_name}</dd>
        {(view.selection.parts ?? []).map((part) => (
          <div key={part.group} className="cake-summary-row">
            <dt>{known(part.group) ? t(part.group) : part.group}</dt>
            <dd>
              {part.colour && (
                <span className="cake-swatch" style={{ background: part.colour }} aria-hidden="true" />
              )}
              {part.label}
            </dd>
          </div>
        ))}
        {view.message && (
          <div className="cake-summary-row">
            <dt>{t('message')}</dt>
            <dd>“{view.message}”</dd>
          </div>
        )}
        <dt>{t('pickup')}</dt>
        <dd>{pickupLabel(view.pickup_at, language)}</dd>
        <dt>{t('name')}</dt>
        <dd>
          {view.customer_name} · {view.customer_mobile}
        </dd>
      </dl>
      <dl className="cake-totals">
        <dt>{t('price')}</dt>
        <dd>{rupees(view.price)}</dd>
        <dt>{t('deposit')}</dt>
        <dd>{rupees(view.deposit_amount)}</dd>
        <dt>{t('paid')}</dt>
        <dd>{rupees(view.paid)}</dd>
        <dt>{t('balance')}</dt>
        <dd>
          <strong>{rupees(view.balance)}</strong>
        </dd>
      </dl>
      {view.photos.length > 0 && (
        <div className="cake-field">
          <span>{t('yourPhotos')}</span>
          <div className="cake-photos">
            {view.photos.map((p) => (
              <figure key={p.position} className="cake-photo">
                <img src={p.data_url} alt="" />
              </figure>
            ))}
          </div>
        </div>
      )}
      {view.timeline.length > 0 && (
        <section aria-labelledby="cake-history-title">
          <h3 id="cake-history-title">{t('timeline')}</h3>
          <ol className="cake-timeline">
            {view.timeline.map((e, i) => (
              <li key={i}>
                <span>{known(e.kind) ? t(e.kind) : e.kind}</span>
                <time dateTime={e.created_at}>
                  {new Date(e.created_at).toLocaleString(language === 'en' ? 'en-LK' : `${language}-LK`, {
                    timeZone: 'Asia/Colombo',
                    day: 'numeric',
                    month: 'short',
                    hour: '2-digit',
                    minute: '2-digit',
                  })}
                </time>
              </li>
            ))}
          </ol>
        </section>
      )}
    </div>
  );
}
