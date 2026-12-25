import { useState } from 'react';
import { ArrowRight, Copy, LoaderCircle } from 'lucide-react';
import { request, token } from '../lib/api';
import './demoAccounts.css';

/**
 * A sample password sign-in of the local demo (`GET /api/auth/config`, `demoAccounts`): sent only when the server runs
 * with `app.demo.show-sample-accounts=true`, never outside the demo.
 * `client` names the sample client workspace the account opens (for example Choice Of Collection); none means the demo workspace.
 */
export type DemoAccount = { role: string; label: string; email: string; password: string; client?: string };

/** `GET /api/auth/config`. `demoPersonas`: the password-less persona switch (`POST /api/auth/demo`) is open. */
export type AuthConfig = {
  demo: boolean;
  publicDemo?: boolean;
  demoPersonas?: boolean;
  version?: string;
  demoAccounts?: DemoAccount[];
};

/**
 * The demo's part of the sign-in page: the sample accounts the server listed, each with copy buttons and a button
 * that fills the form, and a way into the demo without a password (a persona, as before signing out).
 */
export function DemoAccounts({
  accounts,
  personas,
  onUse,
}: {
  accounts: DemoAccount[];
  personas: boolean;
  onUse: (account: DemoAccount) => void;
}) {
  const [copied, setCopied] = useState('');
  const groups: [string | undefined, DemoAccount[]][] = [];
  for (const account of accounts) {
    const group = groups.find(([client]) => client === account.client);
    if (group) group[1].push(account);
    else groups.push([account.client, [account]]);
  }
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  async function copy(label: string, value: string) {
    try {
      await navigator.clipboard.writeText(value);
      setCopied(`${label} copied.`);
    } catch {
      setCopied('Select the text and copy it.');
    }
  }
  async function explore() {
    if (pending) return;
    setPending(true);
    setError('');
    try {
      await token();
      await request('/auth/demo', {});
      window.location.replace('/');
    } catch (e) {
      setError((e as Error).message);
      setPending(false);
    }
  }
  return (
    <section className="demo-accounts" aria-labelledby="demo-accounts-title">
      <h3 id="demo-accounts-title">{accounts.length > 0 ? 'Demo accounts' : 'Explore the demo'}</h3>
      {groups.map(([client, list]) => (
        <div className="demo-account-group" key={client ?? 'demo'}>
          {client && <h4>{`${client} (sample client workspace)`}</h4>}
          <ul>
            {list.map((account) => (
              <li key={account.email}>
                <strong>{account.label}</strong>
                {(
                  [
                    ['Email', account.email],
                    ['Password', account.password],
                  ] as const
                ).map(([label, value]) => (
                  <div className="demo-account-value" key={label}>
                    <span>{label}</span>
                    <code>{value}</code>
                    <button
                      type="button"
                      className="icon-button"
                      aria-label={`Copy ${label.toLowerCase()} of ${account.label}${account.client ? ` (${account.client})` : ''}`}
                      title={`Copy ${label.toLowerCase()}`}
                      onClick={() => void copy(label, value)}
                    >
                      <Copy size={14} aria-hidden="true" />
                    </button>
                  </div>
                ))}
                <button type="button" className="button secondary small" onClick={() => onUse(account)}>
                  Use this account
                </button>
              </li>
            ))}
          </ul>
        </div>
      ))}
      {accounts.length > 0 && <p className="muted">Sample data only. Resets with the demo.</p>}
      {copied && (
        <p className="demo-account-status" role="status">
          {copied}
        </p>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      {personas && (
        <button type="button" className="button secondary" disabled={pending} onClick={() => void explore()}>
          {pending && <LoaderCircle className="spin" size={15} />}
          Explore the demo without a password
          <ArrowRight size={15} aria-hidden="true" />
        </button>
      )}
    </section>
  );
}
