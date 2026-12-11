import { useState } from 'react';
import { X } from 'lucide-react';
import { Panel, Table } from '../../components';
import { fmt, text } from '../../lib/format';
import { dateTime, useAdminPaged, useDebounced } from './api';
import { SIGN_IN_EVENTS, shortRequestId, signInEvent } from './security';
import { LoadMore, QueryState, SearchBox, Tone } from './shared';

/**
 * EP-1b: the workspace's sign-in history (`GET /api/admin/security-events`, ADMIN only): successful sign-ins, wrong
 * passwords and two-step codes, account lockouts and attempts refused while locked, with time, account, client address
 * and result. Names that match no account are not shown (they belong to no workspace).
 */
export function SignInsTab() {
  const [search, setSearch] = useState('');
  const [event, setEvent] = useState('');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const q = useDebounced(search);
  const { query, rows, summary } = useAdminPaged('security-events', '/admin/security-events', {
    q,
    event,
    from,
    to,
    limit: 50,
  });
  const filtered = !!(search || event || from || to);

  return (
    <Panel
      title="Sign-in activity"
      subtitle="Successful and failed sign-ins of this workspace's users. Repeated wrong passwords lock the account for a short time, whichever computer they come from."
    >
      <div className="adm-toolbar">
        <div className="adm-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search account or name…" />
          <select aria-label="Result" value={event} onChange={(e) => setEvent(e.target.value)}>
            <option value="">Any result</option>
            {SIGN_IN_EVENTS.map((e) => (
              <option key={e.value} value={e.value}>
                {e.label}
              </option>
            ))}
          </select>
          <label className="adm-date">
            From
            <input type="date" value={from} max={to || undefined} onChange={(e) => setFrom(e.target.value)} />
          </label>
          <label className="adm-date">
            To
            <input type="date" value={to} min={from || undefined} onChange={(e) => setTo(e.target.value)} />
          </label>
          {filtered && (
            <button
              className="text-button"
              onClick={() => {
                setSearch('');
                setEvent('');
                setFrom('');
                setTo('');
              }}
            >
              <X size={13} />
              Clear filters
            </button>
          )}
        </div>
        {summary && (
          <div className="adm-actions" aria-label="Last 24 hours">
            <span className="adm-chip" title="Wrong passwords and two-step codes in the last 24 hours">
              <strong>{fmt(summary.failures)}</strong> failed (24 h)
            </span>
            <span className="adm-chip" title="Accounts locked in the last 24 hours">
              <strong>{fmt(summary.lockouts)}</strong> lockouts
            </span>
          </div>
        )}
      </div>
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        <Table
          rows={rows}
          compact
          label="Sign-in activity"
          pageSize={Math.max(rows.length, 1)}
          columns={[
            { label: 'Date and time', render: (r) => dateTime(r.created_at) },
            {
              label: 'Result',
              render: (r) => {
                const e = signInEvent(r.event);
                return <Tone tone={e.tone}>{e.label}</Tone>;
              },
            },
            {
              label: 'Account',
              render: (r) => (
                <div className="cell-stack">
                  <strong>{text(r.user_name) || text(r.account)}</strong>
                  {r.user_name ? <span>{text(r.account)}</span> : null}
                </div>
              ),
            },
            { label: 'Client address', render: (r) => text(r.ip) || '—' },
            {
              label: 'Detail',
              render: (r) => (
                <span className="notes-cell" title={text(r.user_agent)}>
                  {text(r.detail)}
                </span>
              ),
            },
            {
              label: 'Request',
              render: (r) =>
                r.request_id ? (
                  <code className="adm-muted" title={`Request id ${text(r.request_id)}`}>
                    {shortRequestId(r.request_id)}
                  </code>
                ) : (
                  '—'
                ),
            },
          ]}
        />
        <LoadMore query={query} count={rows.length} />
      </QueryState>
    </Panel>
  );
}
