import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { LoaderCircle, MessageSquare, Send } from 'lucide-react';
import { request } from '../../lib/api';
import type { RequestError } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { channelLabel, mobileProblem, reasonLabel } from '../notifications/api';
import './pos-send-receipt.css';
import { useLocale, type Translate } from '../i18n/LocaleProvider';
import { englishText } from '../i18n/catalog';

type Sent = {
  status: string;
  statusReason?: string | null;
  recipient: string;
  channel: string;
  duplicate?: boolean;
};

/**
 * V124: after a sale, "Send receipt" by SMS or WhatsApp to a number the customer gives. Hidden while offline and when
 * an administrator has not switched digital receipts on (`GET /pos/sales/{id}/receipt-messages` lists no channel).
 */
export function SendReceipt({ saleId, online = true }: { saleId: string; online?: boolean }) {
  const { t } = useLocale();
  const path = `/pos/sales/${encodeURIComponent(saleId)}`;
  const available = useQuery({
    queryKey: ['pos', 'receipt-messages', saleId],
    queryFn: ({ signal }) =>
      request<{ channels: string[] }>(`${path}/receipt-messages`, undefined, undefined, { signal }),
    enabled: online,
    staleTime: 60_000,
    retry: false,
  });
  const [sent, setSent] = useState<Sent | null>(null);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  // Keep the key when the reply was lost, so a retry cannot send the receipt twice.
  const pending = useRef<{ body: string; key: string } | null>(null);
  const channels = available.data?.channels ?? [];
  if (!online || channels.length === 0) return null;

  async function send(channel: string, phone: string) {
    const problem = mobileProblem(phone, t);
    if (problem) return setError(problem);
    const body = { channel, phone: phone.trim() };
    const serialized = JSON.stringify(body);
    if (pending.current?.body !== serialized) pending.current = { body: serialized, key: newRequestKey() };
    setBusy(true);
    setError('');
    try {
      setSent(await request<Sent>(`${path}/send-receipt`, body, pending.current.key));
      pending.current = null;
    } catch (cause) {
      const failure = cause as RequestError;
      if (failure.status && failure.status < 500) pending.current = null;
      setError(failure.message);
    } finally {
      setBusy(false);
    }
  }

  return <SendReceiptForm channels={channels} busy={busy} error={error} sent={sent} onSend={send} />;
}

export function SendReceiptForm({
  channels,
  busy = false,
  error = '',
  sent = null,
  onSend,
}: {
  channels: string[];
  busy?: boolean;
  error?: string;
  sent?: Sent | null;
  onSend: (channel: string, phone: string) => void;
}) {
  const { t } = useLocale();
  const [phone, setPhone] = useState('');
  const [chosen, setChosen] = useState(channels[0] ?? 'SMS');
  const channel = channels.includes(chosen) ? chosen : channels[0];
  const submit = (e: FormEvent) => {
    e.preventDefault();
    if (!busy) onSend(channel, phone);
  };
  return (
    <form className="pos-send-receipt" onSubmit={submit} aria-label={t('Send receipt')}>
      <strong>
        <MessageSquare size={15} aria-hidden />
        {t('Send receipt')}
      </strong>
      <div className="pos-send-receipt-row">
        <input
          type="tel"
          inputMode="tel"
          autoComplete="off"
          aria-label={t('Customer mobile number')}
          placeholder={t('07X XXX XXXX')}
          maxLength={20}
          value={phone}
          onChange={(e) => setPhone(e.target.value)}
        />
        {channels.length > 1 && (
          <div className="pos-send-receipt-channels" role="radiogroup" aria-label={t('Send by')}>
            {channels.map((c) => (
              <button
                key={c}
                type="button"
                role="radio"
                aria-checked={channel === c}
                className={channel === c ? 'active' : ''}
                onClick={() => setChosen(c)}
              >
                {channelLabel(c, t)}
              </button>
            ))}
          </div>
        )}
        <button className="button secondary" disabled={busy || !phone.trim()}>
          {busy ? <LoaderCircle className="spin" size={14} /> : <Send size={14} />}
          {channels.length > 1 ? t('Send') : t('Send by {channel}', { channel: channelLabel(channel, t) })}
        </button>
      </div>
      {sent && <span role="status">{sentLabel(sent, t)}</span>}
      {error && <p role="alert">{error}</p>}
    </form>
  );
}

/** "Sending by SMS to +9477•••567." / "Not sent: the customer asked not to receive messages." */
export function sentLabel(sent: Sent, t: Translate = englishText): string {
  if (sent.status === 'SKIPPED' || sent.status === 'FAILED') {
    const reason = reasonLabel(sent.statusReason, t);
    return t('Not sent: {reason}.', { reason: reason ? reason.toLowerCase() : t('see the delivery log') });
  }
  const values = { channel: channelLabel(sent.channel, t), recipient: sent.recipient };
  if (sent.status === 'SENT') return t('Sent by {channel} to {recipient}.', values);
  return sent.duplicate
    ? t('Already sending by {channel} to {recipient}.', values)
    : t('Sending by {channel} to {recipient}.', values);
}
