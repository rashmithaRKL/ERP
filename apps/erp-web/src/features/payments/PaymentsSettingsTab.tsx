import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import {
  lankaQrProblem,
  saveRegisterMethods,
  saveSettings,
  usePaymentSettings,
  usePaymentsRefresh,
} from './api';
import type { SettingsView } from './api';
import './payments.css';

/**
 * Administration → Payments (V127): the online provider's status (never its secret; PayHere credentials are set on the
 * server only), payment links and the deposit percentage, the LankaQR merchant data from the bank, and the payment
 * methods each register takes. Administrators only.
 */
export function PaymentsSettingsTab() {
  const settings = usePaymentSettings();
  if (settings.isPending)
    return (
      <div className="panel adm-state" role="status">
        <LoaderCircle className="spin" size={20} />
        <span>Loading payment settings…</span>
      </div>
    );
  if (settings.isError)
    return (
      <div className="panel adm-state" role="alert">
        Payment settings could not be loaded: {settings.error.message}
      </div>
    );
  return (
    <div className="pay-settings">
      <ProviderCard view={settings.data} />
      <SettingsForm view={settings.data} />
      <RegisterTenders view={settings.data} />
    </div>
  );
}

function ProviderCard({ view }: { view: SettingsView }) {
  return (
    <section className="panel pay-card" aria-label="Online payment provider">
      <header className="panel-heading">
        <h2>Online payments provider</h2>
      </header>
      {view.providers.map((p) => (
        <dl key={p.provider} className="pay-facts">
          <dt>Provider</dt>
          <dd>{p.name}</dd>
          <dt>Status</dt>
          <dd>
            {p.configured ? (
              <span className={`badge ${p.mode === 'live' ? 'teal' : 'amber'}`}>
                <i />
                {p.mode === 'live' ? 'Live' : p.mode === 'simulated' ? 'Demo sandbox (simulated)' : 'Sandbox'}
              </span>
            ) : (
              <span className="badge gray">
                <i />
                Not configured
              </span>
            )}
          </dd>
          <dt>Merchant</dt>
          <dd>{p.merchant ?? '—'}</dd>
        </dl>
      ))}
      <p className="pos-muted">
        The merchant ID, secret and mode are set on the server (PAYHERE_MERCHANT_ID, PAYHERE_MERCHANT_SECRET,
        PAYHERE_MODE) and never shown here. Card details are entered on PayHere's page only.
      </p>
    </section>
  );
}

function SettingsForm({ view }: { view: SettingsView }) {
  const { notify } = useWorkspace();
  const refresh = usePaymentsRefresh();
  const s = view.settings;
  const [form, setForm] = useState({
    online: s.online_enabled,
    percent: text(s.deposit_percent) || '50',
    hours: String(s.link_valid_hours ?? 72),
    enabled: s.lankaqr_enabled,
    methodId: s.lankaqr_method_id ?? '',
    accountTag: s.lankaqr_account_tag ?? '26',
    gui: s.lankaqr_gui ?? '',
    merchantId: s.lankaqr_merchant_id ?? '',
    name: s.lankaqr_merchant_name ?? '',
    city: s.lankaqr_merchant_city ?? '',
    mcc: s.lankaqr_mcc ?? '5462',
    staticOnly: s.lankaqr_static_only,
  });
  const key = useRef(newRequestKey());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const set = (changes: Partial<typeof form>) => {
    key.current = newRequestKey();
    setForm((f) => ({ ...f, ...changes }));
  };
  const percentProblem =
    !/^\d{1,3}(\.\d{1,2})?$/.test(form.percent) || Number(form.percent) <= 0 || Number(form.percent) > 100
      ? 'The deposit is a percentage above 0 and at most 100.'
      : '';
  const hoursProblem =
    !/^\d{1,3}$/.test(form.hours) || Number(form.hours) < 1 || Number(form.hours) > 720
      ? 'A link is valid for 1 to 720 hours.'
      : '';
  const problem =
    percentProblem ||
    hoursProblem ||
    lankaQrProblem({
      enabled: form.enabled,
      methodId: form.methodId,
      gui: form.gui.trim(),
      merchantId: form.merchantId.trim(),
      name: form.name.trim(),
      city: form.city.trim(),
      mcc: form.mcc.trim(),
      accountTag: form.accountTag.trim(),
    });
  async function submit(e: FormEvent) {
    e.preventDefault();
    if (problem) return;
    setBusy(true);
    setError('');
    try {
      const blank = (v: string) => v.trim() || null;
      await saveSettings(
        {
          lankaqrEnabled: form.enabled,
          lankaqrMethodId: blank(form.methodId),
          lankaqrAccountTag: blank(form.accountTag),
          lankaqrGui: blank(form.gui),
          lankaqrMerchantId: blank(form.merchantId),
          lankaqrMerchantName: blank(form.name),
          lankaqrMerchantCity: blank(form.city),
          lankaqrMcc: blank(form.mcc),
          lankaqrStaticOnly: form.staticOnly,
          onlineEnabled: form.online,
          depositPercent: form.percent,
          linkValidHours: Number(form.hours),
        },
        key.current,
      );
      key.current = newRequestKey();
      await refresh();
      notify('Payment settings saved.');
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  const sample =
    form.gui.trim() && form.merchantId.trim() && form.name.trim() && form.city.trim()
      ? `${form.name.trim()} · ${form.city.trim()}`
      : '';
  return (
    <form className="panel pay-card" onSubmit={(e) => void submit(e)} aria-label="Payment settings">
      <header className="panel-heading">
        <h2>Payment links and LankaQR</h2>
      </header>
      <fieldset className="pay-fields">
        <legend>Online payment links (PayHere)</legend>
        <label className="pay-check">
          <input type="checkbox" checked={form.online} onChange={(e) => set({ online: e.target.checked })} />
          Offer "Pay deposit online" and invoice payment links
        </label>
        <label>
          Deposit (% of the order total)
          <input
            inputMode="decimal"
            value={form.percent}
            onChange={(e) => set({ percent: e.target.value })}
          />
        </label>
        <label>
          A link is valid for (hours)
          <input inputMode="numeric" value={form.hours} onChange={(e) => set({ hours: e.target.value })} />
        </label>
      </fieldset>
      <fieldset className="pay-fields">
        <legend>LankaQR (merchant data from your bank)</legend>
        <label className="pay-check">
          <input
            type="checkbox"
            checked={form.enabled}
            onChange={(e) => set({ enabled: e.target.checked })}
          />
          Show a LankaQR code at the till
        </label>
        <label>
          Payment method
          <select value={form.methodId} onChange={(e) => set({ methodId: e.target.value })}>
            <option value="">Choose a verified bank method</option>
            {view.lankaqr_methods.map((m) => (
              <option key={m.id} value={m.id}>
                {m.name} · {m.bank_name} ····{m.account_last4}
              </option>
            ))}
          </select>
        </label>
        {!view.lankaqr_methods.length && (
          <p className="pos-muted">
            Turn on bank transfer verification for a bank method first (Point of sale → Registers & payment
            methods).
          </p>
        )}
        <label>
          Network identifier
          <input value={form.gui} maxLength={32} onChange={(e) => set({ gui: e.target.value })} />
        </label>
        <label>
          Merchant ID
          <input
            value={form.merchantId}
            maxLength={32}
            onChange={(e) => set({ merchantId: e.target.value })}
          />
        </label>
        <label>
          Merchant name (as the bank registered it)
          <input value={form.name} maxLength={25} onChange={(e) => set({ name: e.target.value })} />
        </label>
        <label>
          City
          <input value={form.city} maxLength={15} onChange={(e) => set({ city: e.target.value })} />
        </label>
        <label>
          Merchant category code
          <input
            value={form.mcc}
            maxLength={4}
            inputMode="numeric"
            onChange={(e) => set({ mcc: e.target.value })}
          />
        </label>
        <label>
          Account template tag
          <input
            value={form.accountTag}
            maxLength={2}
            inputMode="numeric"
            onChange={(e) => set({ accountTag: e.target.value })}
          />
        </label>
        <label className="pay-check">
          <input
            type="checkbox"
            checked={form.staticOnly}
            onChange={(e) => set({ staticOnly: e.target.checked })}
          />
          Static code only (the customer types the amount)
        </label>
        <p className="pos-muted">
          A dynamic LankaQR code with the amount needs the merchant data your bank issues when it onboards you
          to LankaQR. Payments are confirmed by matching the bank statement; automatic confirmation needs a
          bank connection.
        </p>
        {sample && <p className="pos-muted">The code will name {sample}.</p>}
      </fieldset>
      {(problem || error) && (
        <p className="form-error" role="alert">
          {error || problem}
        </p>
      )}
      <div className="dialog-footer">
        <button className="button primary" disabled={busy || !!problem}>
          {busy && <LoaderCircle className="spin" size={15} />}
          Save payment settings
        </button>
      </div>
    </form>
  );
}

function RegisterTenders({ view }: { view: SettingsView }) {
  const { notify } = useWorkspace();
  const refresh = usePaymentsRefresh();
  const active = view.methods.filter((m) => m.active);
  const [chosen, setChosen] = useState<Record<string, string[]>>(() =>
    Object.fromEntries(view.registers.map((r) => [r.id, r.method_ids])),
  );
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  async function save(registerId: string) {
    setBusy(registerId);
    setError('');
    try {
      await saveRegisterMethods(registerId, chosen[registerId] ?? [], newRequestKey());
      await refresh();
      notify('Register payment methods saved.');
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy('');
    }
  }
  return (
    <section className="panel pay-card" aria-label="Payment methods per register">
      <header className="panel-heading">
        <h2>Payment methods per register</h2>
      </header>
      <p className="pos-muted">
        Leave every box clear to take all active methods. A register always takes cash.
      </p>
      {view.registers.map((r) => {
        const ids = chosen[r.id] ?? [];
        return (
          <div className="pay-register" key={r.id}>
            <strong>
              {r.code} · {r.name}
            </strong>
            <div className="pay-register-methods">
              {active.map((m) => (
                <label key={m.id} className="pay-check">
                  <input
                    type="checkbox"
                    checked={ids.includes(m.id)}
                    onChange={(e) =>
                      setChosen((all) => ({
                        ...all,
                        [r.id]: e.target.checked ? [...ids, m.id] : ids.filter((x) => x !== m.id),
                      }))
                    }
                  />
                  {m.name}
                </label>
              ))}
            </div>
            <span className="pos-muted">{ids.length ? `${ids.length} methods` : 'All active methods'}</span>
            <button
              type="button"
              className="button secondary small"
              disabled={!!busy}
              onClick={() => void save(r.id)}
            >
              {busy === r.id ? 'Saving…' : 'Save'}
            </button>
          </div>
        );
      })}
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
    </section>
  );
}
