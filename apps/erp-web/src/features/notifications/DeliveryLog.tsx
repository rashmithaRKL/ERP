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

/**
 * Every message the workspace queued, newest first (`GET /admin/notifications/messages`): masked recipient, status and
 * reason, never the text or full address once a message is finished.
 */
export function DeliveryLog({ events }: { events: NotificationEvent[] }) {
  const [filters, setFilters] = useState<LogFilters>(NO_FILTERS);
  const q = useDebounced(filters.q);
  const { query, rows } = useAdminPaged(
    'notification-messages',
    '/admin/notifications/messages',
    logQuery({ ...filters, q }),
  );
  return (
    <Panel
      title="Delivery log"
      subtitle="Addresses are masked; the message text is removed once a message is sent or has failed."
    >
      <LogFilterBar filters={filters} events={events} onChange={setFilters} />
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        <Table
          rows={rows}
          compact
          label="Delivery log"
          pageSize={Math.max(rows.length, 1)}
          columns={[
            { label: 'Queued', render: (r) => dateTime(r.created_at) },
            {
              label: 'Message',
              render: (r) => (
                <div className="cell-stack">
                  <strong>{text(r.event_label)}</strong>
                  <span>{sourceLabel(r.source_type, r.source_ref)}</span>
                </div>
              ),
            },
            { label: 'Channel', render: (r) => channelLabel(r.channel) },
            { label: 'To', render: (r) => <span className="adm-mono">{text(r.recipient_masked)}</span> },
            {
              label: 'Status',
              render: (r) => {
                const s = statusTone(r.status);
                return (
                  <div className="cell-stack">
                    <Tone tone={s.tone}>{s.label}</Tone>
                    {r.status_reason ? (
                      <span title={text(r.last_error)}>{reasonLabel(r.status_reason)}</span>
                    ) : null}
                  </div>
                );
              },
            },
            {
              label: 'Attempts',
              render: (r) => `${text(r.attempts)} of ${text(r.max_attempts)}`,
            },
            { label: 'Sent', render: (r) => dateTime(r.sent_at) },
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
  const set = (name: keyof LogFilters) => (value: string) => onChange({ ...filters, [name]: value });
  return (
    <div className="adm-toolbar">
      <div className="adm-filters">
        <SearchBox value={filters.q} onChange={set('q')} placeholder="Search number or order…" />
        <select aria-label="Status" value={filters.status} onChange={(e) => set('status')(e.target.value)}>
          <option value="">Any status</option>
          {STATUSES.map((s) => (
            <option key={s} value={s}>
              {statusTone(s).label}
            </option>
          ))}
        </select>
        <select aria-label="Channel" value={filters.channel} onChange={(e) => set('channel')(e.target.value)}>
          <option value="">Any channel</option>
          {Object.entries(CHANNEL_LABELS).map(([value, label]) => (
            <option key={value} value={value}>
              {label}
            </option>
          ))}
        </select>
        <select aria-label="Message" value={filters.event} onChange={(e) => set('event')(e.target.value)}>
          <option value="">Any message</option>
          {events.map((e) => (
            <option key={e.key} value={e.key}>
              {e.label}
            </option>
          ))}
        </select>
        <label className="adm-date">
          From
          <input
            type="date"
            value={filters.from}
            max={filters.to || undefined}
            onChange={(e) => set('from')(e.target.value)}
          />
        </label>
        <label className="adm-date">
          To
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
            Clear filters
          </button>
        )}
      </div>
    </div>
  );
}

/** Demo and development only: what the development provider "delivered", in full, as the customer would read it. */
export function TestInbox() {
  const [channel, setChannel] = useState('');
  const { query, rows } = useAdminPaged('notification-inbox', '/admin/notifications/inbox', {
    channel,
    limit: 20,
  });
  return (
    <Panel
      title="Test inbox"
      subtitle="Messages the development provider received instead of a real SMS, WhatsApp or e-mail service. Not available on a live server."
      action={
        <select aria-label="Channel" value={channel} onChange={(e) => setChannel(e.target.value)}>
          <option value="">All channels</option>
          {Object.entries(CHANNEL_LABELS).map(([value, label]) => (
            <option key={value} value={value}>
              {label}
            </option>
          ))}
        </select>
      }
    >
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {rows.length === 0 ? (
          <p className="adm-state">Nothing received yet. Send a test message from Setup.</p>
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
  return (
    <li>
      <div className="notify-inbox-head">
        <Tone tone="blue">{channelLabel(message.channel)}</Tone>
        <strong>{text(message.event_label)}</strong>
        <span className="adm-muted">{dateTime(message.created_at)}</span>
      </div>
      <span className="adm-muted">
        To <span className="adm-mono">{text(message.recipient)}</span>
        {message.sender ? ` · from ${text(message.sender)}` : ''}
        {message.whatsapp_template ? ` · template ${text(message.whatsapp_template)}` : ''}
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
      notify('Messages stopped for that address.');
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
      notify(`Messages allowed again for ${text(row.address_masked)}.`);
      await invalidate();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy('');
    }
  }

  return (
    <Panel
      title="Opt-outs"
      subtitle="Customers who asked not to receive messages. Only a masked form of the number or e-mail is shown."
    >
      <form className="notify-form notify-try" onSubmit={add}>
        <label className="field">
          <span>Mobile number or e-mail</span>
          <input value={address} required maxLength={200} onChange={(e) => setAddress(e.target.value)} />
        </label>
        <label className="field">
          <span>
            Reason <small>Optional</small>
          </span>
          <input value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} />
        </label>
        <button className="button secondary small" disabled={!!busy || !address.trim()}>
          {busy === 'add' ? <LoaderCircle className="spin" size={13} /> : <Plus size={13} />}
          Stop messages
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
          label="Opt-outs"
          pageSize={Math.max(rows.length, 1)}
          columns={[
            { label: 'Address', render: (r) => <span className="adm-mono">{text(r.address_masked)}</span> },
            { label: 'Customer', render: (r) => text(r.partner_name) || '—' },
            { label: 'Reason', render: (r) => text(r.reason) || '—' },
            {
              label: 'Since',
              render: (r) => (
                <div className="cell-stack">
                  <span>{dateTime(r.created_at)}</span>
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
                  aria-label={`Allow messages again for ${text(r.address_masked)}`}
                  onClick={() => void remove(r)}
                >
                  {busy === r.id && <LoaderCircle className="spin" size={13} />}
                  Allow again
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
