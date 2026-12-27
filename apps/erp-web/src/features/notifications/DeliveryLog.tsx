import { useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle, Plus, X } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Panel, Table } from '../../components';
import type { Row } from '../../lib/api';
import { request } from '../../lib/api';
import { text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { dateTime, useAdminPaged, useDebounced, useInvalidateAdmin } from '../admin/api';
import { LoadMore, QueryState, SearchBox, Tone } from '../admin/shared';
import type { LogFilters, NotificationEvent } from './api';
import {
  CHANNEL_LABELS,
  channelLabel,
  filtered,
  logQuery,
  NO_FILTERS,
  reasonLabel,
  sourceLabel,
  STATUSES,
  statusTone,
} from './api';
import { useLocale } from '../i18n/LocaleProvider';

/**
 * Every message the workspace queued, newest first (`GET /admin/notifications/messages`): masked recipient, status and
 * reason, never the text or full address once a message is finished.
 */
export function DeliveryLog({ events }: { events: NotificationEvent[] }) {
  const { known, locale, t } = useLocale();
  const [filters, setFilters] = useState<LogFilters>(NO_FILTERS);
  const q = useDebounced(filters.q);
  const { query, rows } = useAdminPaged(
    'notification-messages',
    '/admin/notifications/messages',
    logQuery({ ...filters, q }),
  );
  return (
    <Panel
      title={t('Delivery log')}
      subtitle={t('Addresses are masked; the message text is removed once a message is sent or has failed.')}
    >
      <LogFilterBar filters={filters} events={events} onChange={setFilters} />
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        <Table
          rows={rows}
          compact
          label={t('Delivery log')}
          pageSize={Math.max(rows.length, 1)}
          columns={[
            { label: t('Queued'), render: (r) => dateTime(r.created_at, locale) },
            {
              label: t('Message'),
              render: (r) => (
                <div className="cell-stack">
                  <strong>{known(text(r.event_label)) ?? text(r.event_label)}</strong>
                  <span>{sourceLabel(r.source_type, r.source_ref, t)}</span>
                </div>
              ),
            },
            { label: t('Channel'), render: (r) => channelLabel(r.channel, t) },
            {
              label: t('Recipient'),
              render: (r) => <span className="adm-mono">{text(r.recipient_masked)}</span>,
            },
            {
              label: t('Status'),
              render: (r) => {
                const s = statusTone(r.status, t);
                return (
                  <div className="cell-stack">
                    <Tone tone={s.tone}>{s.label}</Tone>
                    {r.status_reason ? (
                      <span title={text(r.last_error)}>{reasonLabel(r.status_reason, t)}</span>
                    ) : null}
                  </div>
                );
              },
            },
            {
              label: t('Attempts'),
              render: (r) =>
                t('{count} of {total}', { count: text(r.attempts), total: text(r.max_attempts) }),
            },
            { label: t('Sent'), render: (r) => dateTime(r.sent_at, locale) },
          ]}
        />
        <LoadMore query={query} count={rows.length} />
      </QueryState>
    </Panel>
  );
}

export function LogFilterBar({
  filters,
  events,
  onChange,
}: {
  filters: LogFilters;
  events: NotificationEvent[];
  onChange: (filters: LogFilters) => void;
}) {
  const { known, t } = useLocale();
  const set = (name: keyof LogFilters) => (value: string) => onChange({ ...filters, [name]: value });
  return (
    <div className="adm-toolbar">
      <div className="adm-filters">
        <SearchBox value={filters.q} onChange={set('q')} placeholder={t('Search number or order…')} />
        <select
          aria-label={t('Status')}
          value={filters.status}
          onChange={(e) => set('status')(e.target.value)}
        >
          <option value="">{t('Any status')}</option>
          {STATUSES.map((s) => (
            <option key={s} value={s}>
              {statusTone(s, t).label}
            </option>
          ))}
        </select>
        <select
          aria-label={t('Channel')}
          value={filters.channel}
          onChange={(e) => set('channel')(e.target.value)}
        >
          <option value="">{t('Any channel')}</option>
          {Object.entries(CHANNEL_LABELS).map(([value, label]) => (
            <option key={value} value={value}>
              {t(label)}
            </option>
          ))}
        </select>
        <select
          aria-label={t('Message')}
          value={filters.event}
          onChange={(e) => set('event')(e.target.value)}
        >
          <option value="">{t('Any message')}</option>
          {events.map((e) => (
            <option key={e.key} value={e.key}>
              {known(e.label) ?? e.label}
            </option>
          ))}
        </select>
        <label className="adm-date">
          {t('From')}
          <input
            type="date"
            value={filters.from}
            max={filters.to || undefined}
            onChange={(e) => set('from')(e.target.value)}
          />
        </label>
        <label className="adm-date">
          {t('To')}
          <input
            type="date"
            value={filters.to}
            min={filters.from || undefined}
            onChange={(e) => set('to')(e.target.value)}
          />
        </label>
        {filtered(filters) && (
          <button className="text-button" onClick={() => onChange(NO_FILTERS)}>
            <X size={13} />
            {t('Clear filters')}
          </button>
        )}
      </div>
    </div>
  );
}

/** Demo and development only: what the development provider "delivered", in full, as the customer would read it. */
export function TestInbox() {
  const { t } = useLocale();
  const [channel, setChannel] = useState('');
  const { query, rows } = useAdminPaged('notification-inbox', '/admin/notifications/inbox', {
    channel,
    limit: 20,
  });
  return (
    <Panel
      title={t('Test inbox')}
      subtitle={t(
        'Messages the development provider received instead of a real SMS, WhatsApp or e-mail service. Not available on a live server.',
      )}
      action={
        <select aria-label={t('Channel')} value={channel} onChange={(e) => setChannel(e.target.value)}>
          <option value="">{t('All channels')}</option>
          {Object.entries(CHANNEL_LABELS).map(([value, label]) => (
            <option key={value} value={value}>
              {t(label)}
            </option>
          ))}
        </select>
      }
    >
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {rows.length === 0 ? (
          <p className="adm-state">{t('Nothing received yet. Send a test message from Setup.')}</p>
        ) : (
          <ul className="notify-inbox">
            {rows.map((r) => (
              <InboxMessage key={r.id} message={r} />
            ))}
          </ul>
        )}
        <LoadMore query={query} count={rows.length} />
      </QueryState>
    </Panel>
  );
}

export function InboxMessage({ message }: { message: Row }) {
  const { known, locale, t } = useLocale();
  return (
    <li>
      <div className="notify-inbox-head">
        <Tone tone="blue">{channelLabel(message.channel, t)}</Tone>
        <strong>{known(text(message.event_label)) ?? text(message.event_label)}</strong>
        <span className="adm-muted">{dateTime(message.created_at, locale)}</span>
      </div>
      <span className="adm-muted">
        {t('Recipient')}: <span className="adm-mono">{text(message.recipient)}</span>
        {message.sender ? ` · ${t('from {sender}', { sender: text(message.sender) })}` : ''}
        {message.whatsapp_template
          ? ` · ${t('template {name}', { name: text(message.whatsapp_template) })}`
          : ''}
      </span>
      {message.subject ? <strong className="notify-inbox-subject">{text(message.subject)}</strong> : null}
      <p className={message.channel === 'EMAIL' ? 'notify-mail-body' : 'notify-bubble'}>
        {text(message.body)}
      </p>
    </li>
  );
}

/** Addresses that receive no customer messages; the owner and account e-mails are not affected. */
export function OptOuts() {
  const { locale, t } = useLocale();
  const { notify } = useWorkspace();
  const invalidate = useInvalidateAdmin();
  const { query, rows } = useAdminPaged('notification-opt-outs', '/admin/notifications/opt-outs', {
    limit: 50,
  });
  const [address, setAddress] = useState('');
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState('');
  const [error, setError] = useState('');
  const [key, setKey] = useState(newRequestKey);

  async function add(e: FormEvent) {
    e.preventDefault();
    setBusy('add');
    setError('');
    try {
      await request(
        '/admin/notifications/opt-outs',
        { address: address.trim(), reason: reason.trim() || null },
        key,
      );
      setKey(newRequestKey());
      setAddress('');
      setReason('');
      notify(t('Messages stopped for that address.'));
      await invalidate();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy('');
    }
  }

  async function remove(row: Row) {
    setBusy(row.id);
    setError('');
    try {
      await request(
        `/admin/notifications/opt-outs/${encodeURIComponent(row.id)}/remove`,
        {},
        newRequestKey(),
      );
      notify(t('Messages allowed again for {address}.', { address: text(row.address_masked) }));
      await invalidate();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy('');
    }
  }

  return (
    <Panel
      title={t('Opt-outs')}
      subtitle={t(
        'Customers who asked not to receive messages. Only a masked form of the number or e-mail is shown.',
      )}
    >
      <form className="notify-form notify-try" onSubmit={add}>
        <label className="field">
          <span>{t('Mobile number or e-mail')}</span>
          <input value={address} required maxLength={200} onChange={(e) => setAddress(e.target.value)} />
        </label>
        <label className="field">
          <span>
            {t('Reason')} <small>{t('Optional')}</small>
          </span>
          <input value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} />
        </label>
        <button className="button secondary small" disabled={!!busy || !address.trim()}>
          {busy === 'add' ? <LoaderCircle className="spin" size={13} /> : <Plus size={13} />}
          {t('Stop messages')}
        </button>
      </form>
      {error && (
        <div className="form-error notify-form" role="alert">
          {error}
        </div>
      )}
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        <Table
          rows={rows}
          compact
          label={t('Opt-outs')}
          pageSize={Math.max(rows.length, 1)}
          columns={[
            {
              label: t('Address'),
              render: (r) => <span className="adm-mono">{text(r.address_masked)}</span>,
            },
            { label: t('Customer'), render: (r) => text(r.partner_name) || '—' },
            { label: t('Reason'), render: (r) => text(r.reason) || '—' },
            {
              label: t('Since'),
              render: (r) => (
                <div className="cell-stack">
                  <span>{dateTime(r.created_at, locale)}</span>
                  {r.created_by_name ? <span>{text(r.created_by_name)}</span> : null}
                </div>
              ),
            },
            {
              label: '',
              render: (r) => (
                <button
                  className="button small secondary"
                  disabled={!!busy}
                  aria-label={t('Allow messages again for {address}', { address: text(r.address_masked) })}
                  onClick={() => void remove(r)}
                >
                  {busy === r.id && <LoaderCircle className="spin" size={13} />}
                  {t('Allow again')}
                </button>
              ),
            },
          ]}
        />
        <LoadMore query={query} count={rows.length} />
      </QueryState>
    </Panel>
  );
}
