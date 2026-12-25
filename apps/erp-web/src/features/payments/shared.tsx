import { useRef, useState } from 'react';
import { Copy, Link2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { newRequestKey } from '../../lib/idempotency';
import { posMoney } from '../pos/money';
import {
  ATTENTION_LABEL,
  depositLink,
  invoiceLink,
  LINK_ROLES,
  STATUS_LABEL,
  usePaymentsRefresh,
} from './api';
import type { IntentStatus, LinkResult } from './api';
import './payments.css';

export function IntentBadge({ status }: { status: IntentStatus }) {
  const s = STATUS_LABEL[status];
  if (!s) return <span className="pos-muted">—</span>;
  return (
    <span className={`badge ${s.tone}`}>
      <i />
      {s.label}
    </span>
  );
}

export function AttentionNote({ value }: { value?: string | null }) {
  if (!value) return null;
  return <span className="badge red">{ATTENTION_LABEL[value] ?? value}</span>;
}

/** A link with a copy button (the link is shown in full: staff send it to the customer). */
export function LinkBox({ link, note }: { link: string; note?: string }) {
  const [copied, setCopied] = useState(false);
  return (
    <div className="pay-link-box">
      <input aria-label="Payment link" readOnly value={link} onFocus={(e) => e.currentTarget.select()} />
      <button
        type="button"
        className="button secondary small"
        onClick={() =>
          void navigator.clipboard.writeText(link).then(
            () => setCopied(true),
            () => setCopied(false),
          )
        }
      >
        <Copy size={14} /> {copied ? 'Copied' : 'Copy link'}
      </button>
      {note && <p className="pos-muted">{note}</p>}
    </div>
  );
}

/**
 * "Pay deposit online" (a cake order without an advance) or "Payment link" (a posted invoice): issues a PayHere link
 * and shows it to copy and send. Off when the workspace has not turned payment links on.
 */
export function PaymentLinkButton({
  kind,
  id,
  label,
  disabled,
}: {
  kind: 'deposit' | 'invoice';
  id: string;
  label?: string;
  disabled?: boolean;
}) {
  const { can } = useWorkspace();
  const refresh = usePaymentsRefresh();
  const key = useRef(newRequestKey());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [result, setResult] = useState<LinkResult | null>(null);
  if (!can(...LINK_ROLES) || (kind === 'invoice' && !can('SALES', 'FINANCE'))) return null;
  async function issue() {
    setBusy(true);
    setError('');
    try {
      const out =
        kind === 'deposit'
          ? await depositLink(id, null, key.current)
          : await invoiceLink(id, null, key.current);
      setResult(out);
      await refresh();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <div className="pay-link-action">
      {!result && (
        <button
          type="button"
          className="button secondary"
          disabled={busy || disabled}
          onClick={() => void issue()}
        >
          <Link2 size={15} /> {label ?? (kind === 'deposit' ? 'Pay deposit online' : 'Payment link')}
        </button>
      )}
      {result && (
        <LinkBox
          link={result.link}
          note={`${result.number}: ${posMoney(result.amount)} by card or online banking${
            result.sandbox ? ' (sandbox: no real money moves)' : ''
          }. ${
            kind === 'deposit'
              ? 'The order records the deposit when the payment succeeds.'
              : 'The invoice is settled when the payment succeeds.'
          }`}
        />
      )}
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
    </div>
  );
}
