import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Overlay, Panel, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { QueryState } from '../admin/shared';
import { writeBlock } from '../subscription/subscription';
import { DOCUMENT_TYPES, STATUSES, batchScope, isBatch, label } from './api';
import type { Settings } from './api';

export function BackdatingPanel() {
  const { can } = useWorkspace();
  return can('FINANCE', 'SALES') ? <BackdatingContent /> : null;
}

function BackdatingContent() {
  const { can, user, refresh, notify } = useWorkspace();
  const state = useStateData();
  const blocked = writeBlock(state.licence, user.entitlements);
  const client = useQueryClient();
  const [status, setStatus] = useState('REQUESTED');
  const [mine, setMine] = useState(false);
  const [enabled, setEnabled] = useState<boolean>();
  const [days, setDays] = useState<number>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [action, setAction] = useState<{ row?: Row; kind: string }>();
  const key = useRef(crypto.randomUUID());
  const settings = useQuery({
    queryKey: ['backdating', 'settings'],
    queryFn: () => request<Settings>('/backdating/settings'),
  });
  const requests = useInfiniteQuery({
    queryKey: ['backdating', 'requests', status, mine],
    initialPageParam: '',
    queryFn: ({ pageParam }) =>
      request<{ items: Row[]; next: string | null }>(
        `/backdating/requests?limit=50&status=${status}&mine=${mine}&before=${encodeURIComponent(pageParam)}`,
      ),
    getNextPageParam: (page) => page.next || undefined,
  });
  async function done() {
    await Promise.all([client.invalidateQueries({ queryKey: ['backdating'] }), refresh()]);
  }
  async function save(e: FormEvent) {
    e.preventDefault();
    if (!settings.data || busy) return;
    setBusy(true);
    setError('');
    try {
      await request(
        '/backdating/settings',
        { enabled: enabled ?? settings.data.enabled, windowDays: days ?? settings.data.windowDays },
        key.current,
      );
      key.current = crypto.randomUUID();
      setEnabled(undefined);
      setDays(undefined);
      notify('Backdating window saved successfully.');
      await done();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  const data = settings.data;
  return (
    <>
      <Panel
        title="Backdating window"
        subtitle="Dates before this window require an independent finance or administrator approval. Closed periods and fiscal years remain locked."
      >
        <QueryState pending={settings.isPending} error={settings.error} retry={() => settings.refetch()}>
          {data && (
            <form className="adm-period-form" onSubmit={save}>
              <label className="field">
                <span>Control</span>
                <select
                  value={String(enabled ?? data.enabled)}
                  disabled={!can() || busy || !!blocked}
                  onChange={(e) => setEnabled(e.target.value === 'true')}
                >
                  <option value="true">Enabled</option>
                  <option value="false">Disabled</option>
                </select>
              </label>
              <label className="field">
                <span>Window days (0–366)</span>
                <input
                  type="number"
                  min={0}
                  max={366}
                  step={1}
                  required
                  value={Number.isNaN(days) ? '' : (days ?? data.windowDays)}
                  disabled={!can() || busy || !!blocked}
                  onChange={(e) => setDays(e.target.value === '' ? NaN : Number(e.target.value))}
                />
              </label>
              <p>
                {data.enabled
                  ? `Posting dates from ${data.windowStart} need no separate approval.`
                  : 'Backdating control is off.'}{' '}
                Today: {data.today}.
              </p>
              {can() && (
                <button
                  className="button primary"
                  disabled={busy || !!blocked || !Number.isInteger(days ?? data.windowDays)}
                >
                  Save window
                </button>
              )}
              {blocked && <p role="note">{blocked}</p>}
              {error && (
                <div className="form-error" role="alert">
                  {error}
                </div>
              )}
            </form>
          )}
        </QueryState>
      </Panel>
      <Panel
        title="Backdating requests"
        subtitle="An approval covers one posting or one explicitly approved batch by the requester. It remains available until used or cancelled."
      >
        <div className="adm-period-form">
          <label className="field">
            <span>Status</span>
            <select value={status} onChange={(e) => setStatus(e.target.value)}>
              <option value="">All statuses</option>
              {STATUSES.map((s) => (
                <option key={s} value={s}>
                  {label(s)}
                </option>
              ))}
            </select>
          </label>
          <label>
            <input type="checkbox" checked={mine} onChange={(e) => setMine(e.target.checked)} /> My requests
            only
          </label>
          <button
            className="button primary"
            disabled={!data?.enabled || !!blocked}
            onClick={() => setAction({ kind: 'request' })}
          >
            Request approval
          </button>
        </div>
        <QueryState pending={requests.isPending} error={requests.error} retry={() => requests.refetch()}>
          <Table
            rows={requests.data?.pages.flatMap((p) => p.items) ?? []}
            columns={[
              {
                label: 'Posting',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>
                      {label(text(r.document_type))} · {text(r.posting_date)}
                    </strong>
                    <span>
                      {isBatch(text(r.document_type)) ? 'One batch' : text(r.subject_label) || 'Any subject'}{' '}
                      · {text(r.source)}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Request',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.requested_by_name)}</strong>
                    <span>{text(r.reason)}</span>
                    <span>{text(r.requested_at)}</span>
                  </div>
                ),
              },
              {
                label: 'Status',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{label(text(r.status))}</strong>
                    <span>
                      {text(r.approved_by_name)} {text(r.approved_at)}
                    </span>
                    <span>{text(r.rejected_reason)}</span>
                    <span>
                      {text(r.used_reference)} {text(r.used_by_name)} {text(r.used_at)}
                    </span>
                    <span>{text(r.cancelled_at)}</span>
                  </div>
                ),
              },
              {
                label: 'Actions',
                render: (r) => (
                  <>
                    {!!r.can_approve && (
                      <>
                        <button
                          className="button secondary small"
                          disabled={!!blocked}
                          onClick={() => setAction({ row: r, kind: 'approve' })}
                        >
                          Approve
                        </button>
                        <button
                          className="button secondary small"
                          disabled={!!blocked}
                          onClick={() => setAction({ row: r, kind: 'reject' })}
                        >
                          Reject
                        </button>
                      </>
                    )}
                    {!!r.can_cancel && (
                      <button
                        className="button secondary small"
                        disabled={!!blocked}
                        onClick={() => setAction({ row: r, kind: 'cancel' })}
                      >
                        Cancel
                      </button>
                    )}
                  </>
                ),
              },
            ]}
          />
          {requests.hasNextPage && (
            <button
              className="button secondary"
              disabled={requests.isFetchingNextPage}
              onClick={() => requests.fetchNextPage()}
            >
              Load more
            </button>
          )}
        </QueryState>
      </Panel>
      {action && (
        <RequestAction
          kind={action.kind}
          row={action.row}
          onClose={() => setAction(undefined)}
          onDone={async () => {
            setAction(undefined);
            notify('Backdating request updated successfully.');
            await done();
          }}
        />
      )}
    </>
  );
}

function RequestAction({
  kind,
  row,
  onClose,
  onDone,
}: {
  kind: string;
  row?: Row;
  onClose: () => void;
  onDone: () => Promise<void>;
}) {
  const [reason, setReason] = useState('');
  const [type, setType] = useState<string>(DOCUMENT_TYPES[0]);
  const [date, setDate] = useState('');
  const [subject, setSubject] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const key = useRef(crypto.randomUUID());
  const needsReason = kind === 'request' || kind === 'reject';
  async function submit(e: FormEvent) {
    e.preventDefault();
    if (busy) return;
    setBusy(true);
    setError('');
    try {
      await request(
        kind === 'request' ? '/backdating/requests' : `/backdating/requests/${row!.id}/${kind}`,
        kind === 'request'
          ? {
              documentType: type,
              postingDate: date,
              ...(!isBatch(type) && subject.trim() ? { subjectId: subject.trim() } : {}),
              reason: reason.trim(),
            }
          : kind === 'reject'
            ? { reason: reason.trim() }
            : {},
        key.current,
      );
      await onDone();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  }
  return (
    <Overlay
      title={`${kind === 'request' ? 'Request approval' : label(kind)}${row ? `: ${text(row.subject_label) || label(text(row.document_type))} · ${text(row.posting_date)}` : ''}`}
      onClose={() => {
        if (!busy) onClose();
      }}
    >
      <form onSubmit={submit}>
        <div className="form-fields">
          {kind === 'request' ? (
            <>
              <label className="field">
                <span>Document type</span>
                <select value={type} onChange={(e) => setType(e.target.value)}>
                  {DOCUMENT_TYPES.map((t) => (
                    <option key={t} value={t}>
                      {label(t)}
                    </option>
                  ))}
                </select>
              </label>
              <label className="field">
                <span>Posting date</span>
                <input type="date" required value={date} onChange={(e) => setDate(e.target.value)} />
              </label>
              {isBatch(type) ? (
                <p>{batchScope}</p>
              ) : (
                <label className="field">
                  <span>Subject ID (optional)</span>
                  <input value={subject} onChange={(e) => setSubject(e.target.value)} />
                  <em>
                    Leave blank for one posting of this type and date. The approval dialog on a refused
                    posting fills the subject automatically.
                  </em>
                </label>
              )}
            </>
          ) : (
            <>
              <p>
                {text(row?.reason)} · Requested by {text(row?.requested_by_name)}
              </p>
              {isBatch(text(row?.document_type)) && <p>{batchScope}</p>}
            </>
          )}
          {needsReason && (
            <label className="field">
              <span>Reason (5–400 characters)</span>
              <textarea
                required
                minLength={5}
                maxLength={400}
                rows={3}
                value={reason}
                onChange={(e) => setReason(e.target.value)}
              />
            </label>
          )}
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Close
          </button>
          <button className="button primary" disabled={busy || (needsReason && reason.trim().length < 5)}>
            Confirm {label(kind)}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
