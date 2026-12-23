import { useEffect, useRef, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Ban, Download, FileSpreadsheet, LoaderCircle, RotateCcw, TriangleAlert, X } from 'lucide-react';
import { useWorkspace } from '../../../app/workspace';
import { Panel, Progress, Table } from '../../../components';
import type { Row } from '../../../lib/api';
import { request } from '../../../lib/api';
import { fmt, money, text } from '../../../lib/format';
import { ADMIN, dateTime, download, useAdminPaged, useInvalidateAdmin } from '../api';
import { LoadMore, QueryState, Tone } from '../shared';
import { JOB_STATUS, LABELS, jobActive } from './kinds';

type Job = Row & { errors?: Row[] };

function Status({ job }: { job: Row }) {
  if (job.stalled) return <Tone tone="red">Stopped</Tone>;
  const s = JOB_STATUS[text(job.status)] ?? { label: text(job.status), tone: 'gray' as const };
  return <Tone tone={s.tone}>{s.label}</Tone>;
}

/** One background import: progress (polled while it runs), cancel, retry and the failed rows. */
function JobCard({ id, onClose }: { id: string; onClose: () => void }) {
  const { notify, refresh } = useWorkspace();
  const qc = useQueryClient();
  const invalidate = useInvalidateAdmin();
  const [busy, setBusy] = useState<'cancel' | 'retry' | 'download'>();
  const [error, setError] = useState('');
  const keys = useRef({ cancel: crypto.randomUUID(), retry: crypto.randomUUID() });
  const job = useQuery({
    queryKey: [ADMIN, 'import-job', id],
    queryFn: () => request<Job>(`/admin/import-jobs/${id}`),
    refetchInterval: (q) => (jobActive(q.state.data) && !q.state.data?.stalled ? 2000 : false),
  });
  const data = job.data;
  const wasActive = useRef<boolean | undefined>(undefined);
  const active = jobActive(data);

  useEffect(() => {
    if (!data) return;
    if (wasActive.current && !active) {
      notify(`Import ${text(data.number)} finished: ${fmt(data.imported_rows)} rows imported.`);
      void Promise.all([invalidate(), refresh(), qc.invalidateQueries({ queryKey: ['inventory'] })]);
    }
    wasActive.current = active;
  }, [active, data?.status]);

  async function act(action: 'cancel' | 'retry') {
    setBusy(action);
    setError('');
    try {
      const next = await request<Job>(`/admin/import-jobs/${id}/${action}`, {}, keys.current[action]);
      keys.current[action] = crypto.randomUUID();
      qc.setQueryData([ADMIN, 'import-job', id], (old: Job | undefined) => ({ ...old, ...next }));
      notify(
        action === 'cancel'
          ? `Import ${text(next.number)} cancelled; rows already imported stay imported.`
          : `Import ${text(next.number)} restarted for its failed and cancelled rows.`,
      );
      await Promise.all([job.refetch(), invalidate()]);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(undefined);
    }
  }

  async function failedRows() {
    setBusy('download');
    try {
      await download(
        `/admin/import-jobs/${id}/failed-rows`,
        `${text(data?.number).toLowerCase()}-failed-rows.csv`,
      );
      notify(
        'Failed rows downloaded. Correct them and import the file again; the extra columns are ignored.',
      );
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(undefined);
    }
  }

  const notImported = Number(data?.failed_rows ?? 0) + Number(data?.cancelled_rows ?? 0);
  const canRetry =
    !!data &&
    (!!data.stalled ||
      ((data.status === 'COMPLETED_WITH_ERRORS' || data.status === 'CANCELLED') && notImported > 0));

  return (
    <section className="imp-job" aria-labelledby={`imp-job-${id}`} aria-busy={active}>
      <QueryState pending={job.isPending} error={job.error} retry={() => job.refetch()}>
        {data && (
          <>
            <div className="imp-job-head">
              <div className="cell-stack">
                <strong id={`imp-job-${id}`}>
                  {text(data.number)} · {LABELS[text(data.kind)] ?? text(data.kind)}
                </strong>
                <span>
                  <FileSpreadsheet size={11} /> {text(data.file_name)} · started {dateTime(data.created_at)}{' '}
                  by {text(data.created_by)}
                </span>
              </div>
              <div className="imp-job-status">
                <Status job={data} />
                <button
                  type="button"
                  className="icon-button"
                  aria-label="Close import details"
                  title="Close"
                  onClick={onClose}
                >
                  <X size={15} />
                </button>
              </div>
            </div>
            <Progress value={Number(data.progress)} label />
            <div className="adm-figures">
              <div>
                <span>Rows</span>
                <strong>{fmt(data.total_rows)}</strong>
              </div>
              <div>
                <span>Imported</span>
                <strong>{fmt(data.imported_rows)}</strong>
              </div>
              <div>
                <span>Failed</span>
                <strong className={Number(data.failed_rows) ? 'negative' : undefined}>
                  {fmt(data.failed_rows)}
                </strong>
              </div>
              {Number(data.cancelled_rows) > 0 && (
                <div>
                  <span>Cancelled</span>
                  <strong>{fmt(data.cancelled_rows)}</strong>
                </div>
              )}
              {active && (
                <div>
                  <span>Waiting</span>
                  <strong>{fmt(data.pending_rows)}</strong>
                </div>
              )}
              {Number(data.opening_value) > 0 && (
                <div>
                  <span>Opening value</span>
                  <strong>{money(data.opening_value)}</strong>
                </div>
              )}
            </div>
            {data.stalled ? (
              <div className="adm-note danger" role="alert">
                <TriangleAlert size={16} />
                <span>
                  The import stopped after repeated failures of its background worker. Rows already imported
                  stay imported; retry to continue with the rest.
                </span>
              </div>
            ) : (
              active && (
                <p className="adm-muted" role="status">
                  Importing in the background, about 100 rows at a time. You can leave this page; the import
                  continues.
                </p>
              )
            )}
            {error && (
              <div className="form-error" role="alert">
                {error}
              </div>
            )}
            <div className="adm-actions">
              {active && !data.stalled && (
                <button
                  className="button secondary small"
                  disabled={!!busy}
                  onClick={() => void act('cancel')}
                >
                  {busy === 'cancel' ? <LoaderCircle className="spin" size={13} /> : <Ban size={13} />}
                  Cancel import
                </button>
              )}
              {notImported > 0 && (
                <button
                  className="button secondary small"
                  disabled={!!busy}
                  onClick={() => void failedRows()}
                >
                  {busy === 'download' ? <LoaderCircle className="spin" size={13} /> : <Download size={13} />}
                  Download {fmt(notImported)} rows not imported
                </button>
              )}
              {canRetry && (
                <button className="button primary small" disabled={!!busy} onClick={() => void act('retry')}>
                  {busy === 'retry' ? <LoaderCircle className="spin" size={13} /> : <RotateCcw size={13} />}
                  {data.stalled ? 'Retry import' : 'Retry rows not imported'}
                </button>
              )}
            </div>
            {canRetry && !data.stalled && (
              <p className="adm-muted">
                Retry runs the same rows again, for example after you added a missing category or unit. To
                change the values, download the rows, correct them and import that file as a new import.
              </p>
            )}
            {(data.errors?.length ?? 0) > 0 && (
              <div className="adm-subtable">
                <h3>
                  Failed rows
                  <span>
                    {Number(data.failed_rows) > (data.errors?.length ?? 0)
                      ? `first ${fmt(data.errors?.length)} of ${fmt(data.failed_rows)}`
                      : fmt(data.failed_rows)}
                  </span>
                </h3>
                <Table
                  compact
                  pageSize={10}
                  rows={(data.errors ?? []).map((e) => ({ ...e, id: text(e.row) }))}
                  columns={[
                    { label: 'Row', key: 'row' },
                    { label: 'SKU', render: (r) => text(r.sku) || '—' },
                    {
                      label: 'Column',
                      render: (r) => (r.column ? <code className="adm-mono">{text(r.column)}</code> : '—'),
                    },
                    { label: 'Problem', className: 'adm-error-cell', render: (r) => text(r.message) },
                  ]}
                />
              </div>
            )}
          </>
        )}
      </QueryState>
    </section>
  );
}

/** Background import jobs: the selected job and the keyset-paged history. */
export function ImportJobs({ selected, onSelect }: { selected?: string; onSelect: (id?: string) => void }) {
  const history = useAdminPaged('import-jobs', '/admin/import-jobs', { limit: 20 });
  const running = history.rows.some((r) => jobActive(r) && !r.stalled);
  const qc = useQueryClient();

  // Keep the list's figures moving while any job runs (the open job polls on its own).
  useEffect(() => {
    if (!running) return;
    const timer = setInterval(() => void qc.invalidateQueries({ queryKey: [ADMIN, 'import-jobs'] }), 5000);
    return () => clearInterval(timer);
  }, [running, qc]);

  return (
    <Panel
      title="Background imports"
      subtitle="Product imports run in chunks. Open one to follow its progress, cancel it or retry the rows that were not imported."
    >
      <div className="adm-import-body">
        {selected && <JobCard key={selected} id={selected} onClose={() => onSelect(undefined)} />}
        <QueryState
          pending={history.query.isPending}
          error={history.query.error}
          retry={() => history.query.refetch()}
        >
          {history.rows.length === 0 ? (
            <p className="adm-muted">No background imports yet. Product files you import appear here.</p>
          ) : (
            <>
              <Table
                rows={history.rows}
                compact
                label="Background imports"
                pageSize={Math.max(history.rows.length, 1)}
                onRow={(r) => onSelect(r.id)}
                columns={[
                  {
                    label: 'Import',
                    render: (r) => (
                      <div className="cell-stack">
                        <strong>{text(r.number)}</strong>
                        <span>
                          <FileSpreadsheet size={11} /> {text(r.file_name)}
                        </span>
                      </div>
                    ),
                  },
                  { label: 'Status', render: (r) => <Status job={r} /> },
                  { label: 'Progress', render: (r) => `${fmt(r.progress)}%` },
                  { label: 'Imported', render: (r) => `${fmt(r.imported_rows)} of ${fmt(r.total_rows)}` },
                  { label: 'Failed', render: (r) => fmt(r.failed_rows) },
                  { label: 'By', key: 'created_by' },
                  { label: 'Started', render: (r) => dateTime(r.created_at) },
                ]}
              />
              <LoadMore query={history.query} count={history.rows.length} />
            </>
          )}
        </QueryState>
      </div>
    </Panel>
  );
}
