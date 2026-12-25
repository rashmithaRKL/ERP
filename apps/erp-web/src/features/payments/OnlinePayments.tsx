import { useState } from 'react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay } from '../../components';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { bankLabel, useBankAccounts } from '../banking/api';
import { posMoney } from '../pos/money';
import { PosDialog, ReasonDialog } from '../pos/shared';
import {
  cancelLink,
  FINANCE_ROLES,
  LINK_ROLES,
  PURPOSE_LABEL,
  recordPayout,
  recordRefund,
  renewLink,
  STATUS_LABEL,
  useIntent,
  useIntents,
  usePaymentsRefresh,
  usePayouts,
} from './api';
import type { Intent, IntentFilter, IntentStatus, Purpose } from './api';
import { AttentionNote, IntentBadge, LinkBox } from './shared';
import './payments.css';

/** Today in Colombo, `yyyy-MM-dd`. */
export const colomboToday = () =>
  new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Colombo' }).format(new Date());

const EMPTY: IntentFilter = {
  status: '',
  provider: '',
  purpose: '',
  attention: false,
  from: '',
  to: '',
  q: '',
};

/**
 * Point of sale → Online payments (V127): every PayHere and LankaQR payment with its state, filters, the event history
 * (provider notifications included), the link to send again, refunds recorded after they were made in the PayHere
 * portal, and payouts received in the bank. Sales managers and Finance (ADMIN always).
 */
export function OnlinePayments() {
  const { can } = useWorkspace();
  const [filter, setFilter] = useState<IntentFilter>(EMPTY);
  const [open, setOpen] = useState<string | null>(null);
  const [payout, setPayout] = useState(false);
  const list = useIntents(filter);
  const finance = can(...FINANCE_ROLES);
  const set = (changes: Partial<IntentFilter>) => setFilter((f) => ({ ...f, ...changes }));
  const unpaidOut = (list.data?.items ?? []).filter(
    (i) => i.provider === 'PAYHERE' && i.status === 'SUCCEEDED' && !i.payout_id,
  );
  return (
    <div className="panel pay-log">
      <header className="panel-heading pay-log-head">
        <h2>Online payments</h2>
        {list.data && (
          <p className="pos-muted">
            Paid {posMoney(list.data.totals.succeeded)} · awaiting payout{' '}
            {posMoney(list.data.totals.awaiting_payout)}
          </p>
        )}
        {finance && (
          <button
            type="button"
            className="button secondary"
            disabled={!unpaidOut.length}
            onClick={() => setPayout(true)}
          >
            Record payout
          </button>
        )}
      </header>
      <div className="pay-filters" role="group" aria-label="Filter payments">
        <select aria-label="Status" value={filter.status} onChange={(e) => set({ status: e.target.value })}>
          <option value="">Every status</option>
          {(Object.keys(STATUS_LABEL) as IntentStatus[]).map((s) => (
            <option key={s} value={s}>
              {STATUS_LABEL[s].label}
            </option>
          ))}
        </select>
        <select
          aria-label="Provider"
          value={filter.provider}
          onChange={(e) => set({ provider: e.target.value })}
        >
          <option value="">PayHere and LankaQR</option>
          <option value="PAYHERE">PayHere</option>
          <option value="LANKAQR">LankaQR</option>
        </select>
        <select
          aria-label="Purpose"
          value={filter.purpose}
          onChange={(e) => set({ purpose: e.target.value })}
        >
          <option value="">Every purpose</option>
          {(Object.keys(PURPOSE_LABEL) as Purpose[]).map((p) => (
            <option key={p} value={p}>
              {PURPOSE_LABEL[p]}
            </option>
          ))}
        </select>
        <input
          aria-label="From"
          type="date"
          value={filter.from}
          onChange={(e) => set({ from: e.target.value })}
        />
        <input aria-label="To" type="date" value={filter.to} onChange={(e) => set({ to: e.target.value })} />
        <input
          aria-label="Search payments"
          placeholder="Number, order, customer or PayHere ID"
          value={filter.q}
          onChange={(e) => set({ q: e.target.value })}
        />
        <label className="pay-check">
          <input
            type="checkbox"
            checked={filter.attention}
            onChange={(e) => set({ attention: e.target.checked })}
          />
          Needs attention
        </label>
      </div>
      {list.isPending && <p role="status">Loading payments…</p>}
      {list.isError && (
        <p className="form-error" role="alert">
          Payments could not be loaded: {list.error.message}
        </p>
      )}
      {list.data && !list.data.items.length && (
        <Empty title="No payments" body="Payment links, LankaQR payments and their results appear here." />
      )}
      {list.data && list.data.items.length > 0 && (
        <table className="pay-table">
          <thead>
            <tr>
              <th>Payment</th>
              <th>For</th>
              <th>Customer</th>
              <th className="num">Amount</th>
              <th>Status</th>
            </tr>
          </thead>
          <tbody>
            {list.data.items.map((i) => (
              <tr key={i.id} onClick={() => setOpen(i.id)} className="pay-row">
                <td>
                  <button type="button" className="link-button" onClick={() => setOpen(i.id)}>
                    {i.number}
                  </button>
                  <span className="pos-muted">{i.provider === 'PAYHERE' ? 'PayHere' : 'LankaQR'}</span>
                </td>
                <td>
                  {PURPOSE_LABEL[i.purpose]} {text(i.reference)}
                </td>
                <td>{text(i.customer) || '—'}</td>
                <td className="num">{posMoney(i.amount)}</td>
                <td>
                  <IntentBadge status={i.status} /> <AttentionNote value={i.attention} />
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {open && <IntentDrawer id={open} onClose={() => setOpen(null)} />}
      {payout && <PayoutDialog intents={unpaidOut} onClose={() => setPayout(false)} />}
      {finance && <PayoutList />}
    </div>
  );
}

function IntentDrawer({ id, onClose }: { id: string; onClose: () => void }) {
  const { can, notify } = useWorkspace();
  const refresh = usePaymentsRefresh();
  const detail = useIntent(id);
  const [cancelling, setCancelling] = useState(false);
  const [refunding, setRefunding] = useState(false);
  const [error, setError] = useState('');
  const d = detail.data;
  const linkOpen = d?.provider === 'PAYHERE' && ['CREATED', 'FAILED', 'EXPIRED'].includes(d.status);
  async function renew() {
    setError('');
    try {
      await renewLink(id, newRequestKey());
      await refresh();
      notify('A new link was issued; the previous one no longer works.');
    } catch (e) {
      setError((e as Error).message);
    }
  }
  return (
    <Overlay title={d ? `Payment ${d.number}` : 'Payment'} onClose={onClose} wide>
      {detail.isPending && <p role="status">Loading…</p>}
      {detail.isError && <p className="form-error">{detail.error.message}</p>}
      {d && (
        <div className="pos-form pay-detail">
          <dl className="pay-facts">
            <dt>Status</dt>
            <dd>
              <IntentBadge status={d.status} /> <AttentionNote value={d.attention} />
            </dd>
            <dt>Amount</dt>
            <dd>{posMoney(d.amount)}</dd>
            <dt>For</dt>
            <dd>
              {PURPOSE_LABEL[d.purpose]}{' '}
              {text(d.pickup_number ?? d.invoice_number ?? d.sale_number ?? d.reference)}
            </dd>
            <dt>Customer</dt>
            <dd>{text(d.customer) || '—'}</dd>
            {d.provider_payment_id && (
              <>
                <dt>{d.provider === 'PAYHERE' ? 'PayHere payment' : 'Reference'}</dt>
                <dd>
                  {d.provider_payment_id} {text(d.provider_method)}
                </dd>
              </>
            )}
            {d.receipt_number && (
              <>
                <dt>Receipt</dt>
                <dd>{d.receipt_number}</dd>
              </>
            )}
            {d.refund_reference && (
              <>
                <dt>Refund</dt>
                <dd>
                  {d.refund_reference} · {text(d.refund_note)}
                </dd>
              </>
            )}
          </dl>
          {d.link && <LinkBox link={d.link} note="Send this link to the customer again if needed." />}
          <h3>History</h3>
          <ol className="pay-events">
            {d.events.map((e) => (
              <li key={e.id} className={`pay-event ${e.outcome.toLowerCase()}`}>
                <span className="pos-muted">{new Date(e.created_at).toLocaleString()}</span>{' '}
                <strong>
                  {e.to_status ? STATUS_LABEL[e.to_status as IntentStatus]?.label : e.outcome.toLowerCase()}
                </strong>{' '}
                {e.detail}
                {e.actor ? ` · ${e.actor}` : ''}
              </li>
            ))}
          </ol>
          {error && (
            <p className="form-error" role="alert">
              {error}
            </p>
          )}
          <div className="dialog-footer">
            {linkOpen && can(...LINK_ROLES) && (
              <button type="button" className="button secondary" onClick={() => void renew()}>
                New link
              </button>
            )}
            {d.provider === 'PAYHERE' && ['CREATED', 'FAILED'].includes(d.status) && can(...LINK_ROLES) && (
              <button type="button" className="button secondary" onClick={() => setCancelling(true)}>
                Cancel link
              </button>
            )}
            {d.provider === 'PAYHERE' && d.status === 'SUCCEEDED' && can(...FINANCE_ROLES) && (
              <button type="button" className="button secondary" onClick={() => setRefunding(true)}>
                Record refund
              </button>
            )}
            <button type="button" className="button primary" onClick={onClose}>
              Close
            </button>
          </div>
        </div>
      )}
      {cancelling && (
        <ReasonDialog
          title="Cancel payment link"
          submit="Cancel link"
          onClose={() => setCancelling(false)}
          run={async (reason, key) => {
            await cancelLink(id, reason, key);
            await refresh();
          }}
        />
      )}
      {refunding && d && (
        <PosDialog
          title="Record refund"
          subtitle={`Refund ${posMoney(d.amount)} in the PayHere portal first, then record it here.`}
          submit="Record refund"
          onClose={() => setRefunding(false)}
          run={async (form, key) => {
            await recordRefund(id, String(form.get('reference') ?? ''), String(form.get('note') ?? ''), key);
            await refresh();
          }}
        >
          <label>
            PayHere refund reference
            <input name="reference" required maxLength={80} pattern="[A-Za-z0-9_./-]{1,80}" />
          </label>
          <label>
            Reason
            <input name="note" required minLength={3} maxLength={400} />
          </label>
          <p className="pos-muted">
            The receipt is reversed (an invoice payment) or the customer's credit refunded (a deposit of a
            cancelled order). No money is sent from here.
          </p>
        </PosDialog>
      )}
    </Overlay>
  );
}

function PayoutDialog({ intents, onClose }: { intents: Intent[]; onClose: () => void }) {
  const banks = useBankAccounts();
  const refresh = usePaymentsRefresh();
  const [chosen, setChosen] = useState<string[]>(intents.map((i) => i.id));
  const gross = intents
    .filter((i) => chosen.includes(i.id))
    .reduce((sum, i) => sum + Math.round(Number(i.amount) * 100), 0);
  return (
    <PosDialog
      title="Record payout"
      subtitle="A PayHere payout received in your bank: the net amount, the fees and the payments it covers."
      submit="Record payout"
      wide
      disabled={!chosen.length}
      onClose={onClose}
      run={async (form, key) => {
        await recordPayout(
          {
            intentIds: chosen,
            payoutDate: String(form.get('payoutDate') ?? ''),
            bankAccountId: String(form.get('bankAccountId') ?? ''),
            net: String(form.get('net') ?? ''),
            reference: String(form.get('reference') ?? ''),
          },
          key,
        );
        await refresh();
      }}
    >
      <fieldset className="pay-fields">
        <legend>Payments in this payout ({posMoney(gross / 100)})</legend>
        {intents.map((i) => (
          <label key={i.id} className="pay-check">
            <input
              type="checkbox"
              checked={chosen.includes(i.id)}
              onChange={(e) =>
                setChosen((all) => (e.target.checked ? [...all, i.id] : all.filter((x) => x !== i.id)))
              }
            />
            {i.number} · {posMoney(i.amount)} · {text(i.customer)}
          </label>
        ))}
      </fieldset>
      <label>
        Payout date
        <input name="payoutDate" type="date" required defaultValue={colomboToday()} />
      </label>
      <label>
        Bank account
        <select name="bankAccountId" required>
          {(banks.data?.items ?? [])
            .filter((b) => b.active)
            .map((b) => (
              <option key={b.id} value={b.id}>
                {bankLabel(b)}
              </option>
            ))}
        </select>
      </label>
      <label>
        Net amount received
        <input name="net" required inputMode="decimal" pattern="\d{1,12}(\.\d{1,2})?" />
      </label>
      <label>
        Payout reference
        <input name="reference" required maxLength={80} pattern="[A-Za-z0-9_./-]{1,80}" />
      </label>
      <p className="pos-muted">
        The difference between the payments and the net amount is booked as provider fees.
      </p>
    </PosDialog>
  );
}

function PayoutList() {
  const payouts = usePayouts();
  if (!payouts.data?.items.length) return null;
  return (
    <section className="pay-payouts" aria-label="Payouts">
      <h3>Payouts</h3>
      <table className="pay-table">
        <thead>
          <tr>
            <th>Payout</th>
            <th>Date</th>
            <th>Bank</th>
            <th className="num">Gross</th>
            <th className="num">Fees</th>
            <th className="num">Net</th>
          </tr>
        </thead>
        <tbody>
          {payouts.data.items.map((p) => (
            <tr key={p.id}>
              <td>
                {p.number} <span className="pos-muted">{p.reference}</span>
              </td>
              <td>{p.payout_date}</td>
              <td>{bankLabel(p)}</td>
              <td className="num">{posMoney(p.gross)}</td>
              <td className="num">{posMoney(p.fees)}</td>
              <td className="num">{posMoney(p.net)}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}
