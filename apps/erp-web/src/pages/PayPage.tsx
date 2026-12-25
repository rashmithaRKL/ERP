import { useEffect, useState } from 'react';
import { CreditCard, LoaderCircle } from 'lucide-react';
import { request } from '../lib/api';
import { parsePayToken } from '../features/payments/api';
import '../features/payments/payments.css';

/** What `POST /public/payments/view` returns: the business, what is paid, the amount and the state. Nothing else. */
export type PayView = {
  business: string;
  description: string;
  payment_number: string;
  order_id: string;
  amount: string | number;
  currency: string;
  status: string;
  expires_at: string | null;
  payable: boolean;
  sandbox: boolean;
  simulated: boolean;
  checkout_url?: string;
  fields?: Record<string, string>;
  payer_fields?: string[];
};

const PAYER_LABELS: Record<string, string> = {
  first_name: 'First name',
  last_name: 'Last name',
  email: 'E-mail',
  phone: 'Phone',
  address: 'Address',
  city: 'City',
  country: 'Country',
};

const RESULT: Record<string, string> = {
  return: 'Thank you. Your payment is being confirmed; the shop receives the result directly from PayHere.',
  cancel: 'The payment was cancelled. You can use the link again while it is valid.',
};

const STATUS_TEXT: Record<string, string> = {
  SUCCEEDED: 'This payment has been received. Thank you.',
  PENDING: 'This payment is being processed.',
  EXPIRED: 'This payment link has expired. Ask the shop for a new one.',
  REFUNDED: 'This payment was refunded.',
};

/**
 * Public `/pay#<token>` (V127): a payment link opened by the customer, outside any session. The token is read from the
 * fragment (never sent in a URL to a server log), kept in memory, and posted to the server, which shows only the
 * business, what is paid and the amount. The payer's details and card go to PayHere's page, never to this server.
 */
export default function PayPage() {
  const [token] = useState(() => parsePayToken(window.location.hash));
  const [result] = useState(() => new URLSearchParams(window.location.search).get('result') ?? '');
  const [view, setView] = useState<PayView | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    if (window.location.hash)
      window.history.replaceState(null, '', window.location.pathname + window.location.search);
  }, []);
  useEffect(() => {
    if (!token) return;
    const controller = new AbortController();
    request<PayView>('/public/payments/view', { token }, undefined, {
      signal: controller.signal,
      refreshSessionOnError: false,
    }).then(
      (v) => {
        setView(v);
        setError('');
      },
      (e: Error) => !controller.signal.aborted && setError(e.message),
    );
    return () => controller.abort();
  }, [token, attempt]);

  async function simulate(outcome: 'SUCCESS' | 'FAILED') {
    if (!token) return;
    setBusy(true);
    try {
      await request('/public/payments/simulate', { token, outcome }, undefined, {
        refreshSessionOnError: false,
      });
      setAttempt((n) => n + 1);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="pay-page">
      <section className="pay-sheet" aria-labelledby="pay-title">
        <h1 id="pay-title">
          <CreditCard size={22} aria-hidden="true" /> {view?.business ?? 'Payment'}
        </h1>
        {result && RESULT[result] && <p role="status">{RESULT[result]}</p>}
        {!token && !result && <p role="alert">This payment link is not valid. Ask the shop for a new one.</p>}
        {error && <p role="alert">{error}</p>}
        {token && !view && !error && (
          <p role="status">
            <LoaderCircle className="spin" size={16} /> Opening the payment…
          </p>
        )}
        {view && (
          <PayDetails
            view={view}
            busy={busy}
            onSimulate={(outcome) => void simulate(outcome)}
            onPay={() => setBusy(true)}
          />
        )}
      </section>
    </main>
  );
}

/** The payment: what is paid, the amount, and either the demo's simulate buttons or the form posted to PayHere. */
export function PayDetails({
  view,
  busy,
  onSimulate,
  onPay,
}: {
  view: PayView;
  busy: boolean;
  onSimulate: (outcome: 'SUCCESS' | 'FAILED') => void;
  onPay: () => void;
}) {
  return (
    <>
      <p className="pay-what">{view.description}</p>
      <p className="pay-amount">
        {view.currency}{' '}
        {Number(view.amount).toLocaleString('en-LK', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}
      </p>
      <p className="pos-muted">Payment {view.payment_number}</p>
      {view.sandbox && <p className="badge amber">Test payment: no real money moves</p>}
      {!view.payable && <p role="status">{STATUS_TEXT[view.status] ?? 'This payment is not open.'}</p>}
      {view.payable && view.simulated && (
        <div className="pay-actions">
          <p className="pos-muted">Demo: no payment page is opened. Choose what the bank answers.</p>
          <button className="button primary" disabled={busy} onClick={() => onSimulate('SUCCESS')}>
            Simulate a successful payment
          </button>
          <button className="button secondary" disabled={busy} onClick={() => onSimulate('FAILED')}>
            Simulate a declined card
          </button>
        </div>
      )}
      {view.payable && !view.simulated && view.checkout_url && view.fields && (
        <form method="post" action={view.checkout_url} onSubmit={onPay} className="pay-form">
          {Object.entries(view.fields).map(([name, value]) => (
            <input key={name} type="hidden" name={name} value={value} />
          ))}
          {(view.payer_fields ?? []).map((name) => (
            <label key={name}>
              {PAYER_LABELS[name] ?? name}
              <input
                name={name}
                required
                type={name === 'email' ? 'email' : name === 'phone' ? 'tel' : 'text'}
                defaultValue={name === 'country' ? 'Sri Lanka' : ''}
                autoComplete={name === 'phone' ? 'tel' : name === 'email' ? 'email' : 'on'}
              />
            </label>
          ))}
          <button className="button primary" disabled={busy}>
            Pay with PayHere
          </button>
          <p className="pos-muted">You enter your card on PayHere's secure page. This shop never sees it.</p>
        </form>
      )}
    </>
  );
}
