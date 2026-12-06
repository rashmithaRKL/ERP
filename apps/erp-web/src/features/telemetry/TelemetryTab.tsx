import { useId, useRef, useState } from 'react';
import { useInfiniteQuery, useQuery, useQueryClient } from '@tanstack/react-query';
import { CircleCheck, LoaderCircle } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { Empty, Panel, Table } from '../../components';
import type { Column } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { fmt, text } from '../../lib/format';
import { params } from '../admin/api';
import { LoadMore, QueryState } from '../admin/shared';
import { utcTime } from './history';
import { MAX_FILE_BYTES, MAX_OBSERVATIONS, SOURCE_KEY, parseObservations } from './observations';
import type { Batch, ImportCounts, Observation } from './observations';
import './telemetry.css';

type Machine = { id: string; code: string; name: string };
type FileBatch = { name: string; observations: Observation[] };
type Preview = { batch: Batch; counts: ImportCounts };
type Operation = 'file' | 'preview' | 'import';
type Page = { items: Row[]; next: string };

function observedTime(value: Value) {
  if (typeof value !== 'string') return '—';
  const label = utcTime(value);
  if (!label) return value;
  return (
    <time dateTime={value} title={value}>
      {label}
    </time>
  );
}

const historyColumns: Column[] = [
  { label: 'Work center', key: 'machineName' },
  {
    label: 'Source',
    render: (r) => (
      <span className="notes-cell" title={text(r.source)}>
        {text(r.source)}
      </span>
    ),
  },
  {
    label: 'Event ID',
    render: (r) => (
      <span className="notes-cell" title={text(r.eventId)}>
        {text(r.eventId)}
      </span>
    ),
  },
  {
    label: 'Observed state',
    render: (r) => <span className="capitalize">{text(r.state).toLowerCase()}</span>,
  },
  { label: 'Observed (UTC)', render: (r) => observedTime(r.observedAt) },
  { label: 'Received (UTC)', render: (r) => observedTime(r.receivedAt) },
];

export function TelemetryTab() {
  const { user } = useWorkspace();
  // A session change must discard any prepared import and isolate the cached observations.
  return <TelemetryImports key={`${user.tenant.id}/${user.id}`} scope={`${user.tenant.id}/${user.id}`} />;
}

function TelemetryImports({ scope }: { scope: string }) {
  const formId = useId();
  const qc = useQueryClient();
  const [url, updateUrl] = useUrlParams();
  const historyMachineId = url.get('machineId') || '';
  const [source, setSource] = useState('');
  const [machineId, setMachineId] = useState('');
  const [file, setFile] = useState<FileBatch>();
  const [preview, setPreview] = useState<Preview>();
  const [completed, setCompleted] = useState<ImportCounts>();
  const [error, setError] = useState('');
  const [busy, setBusy] = useState<Operation>();
  const active = useRef(false);
  const importKey = useRef<string>(undefined);
  const historyKey = ['telemetry', scope, 'observations'];
  const machines = useQuery({
    queryKey: ['telemetry', scope, 'work-centers'],
    queryFn: () => request<{ items: Machine[] }>('/maintenance/machines'),
  });
  const history = useInfiniteQuery({
    queryKey: [...historyKey, historyMachineId],
    queryFn: ({ pageParam }) =>
      request<Page>(
        `/telemetry/observations${params({ limit: 25, before: pageParam, machineId: historyMachineId })}`,
      ),
    initialPageParam: '',
    getNextPageParam: (page) => page.next || undefined,
    gcTime: 0,
  });
  const rows = history.data?.pages.flatMap((page) => page.items) ?? [];
  const workCenters = machines.data?.items ?? [];
  const unlistedFilter = historyMachineId && !workCenters.some((machine) => machine.id === historyMachineId);

  function filterHistory(next: string) {
    if (next === historyMachineId) return;
    qc.removeQueries({ queryKey: [...historyKey, next], exact: true });
    updateUrl({ machineId: next });
  }

  function resetReview() {
    setPreview(undefined);
    setCompleted(undefined);
    setError('');
    importKey.current = undefined;
  }

  async function perform(operation: Operation, run: () => Promise<void>) {
    if (active.current) return;
    active.current = true;
    setBusy(operation);
    setError('');
    try {
      await run();
    } catch (e) {
      setError(e instanceof Error ? e.message : 'The telemetry import could not be processed.');
    } finally {
      active.current = false;
      setBusy(undefined);
    }
  }

  function chooseFile(selected: File | undefined) {
    if (!selected || active.current) return;
    resetReview();
    setFile(undefined);
    void perform('file', async () => {
      if (!/\.json$/i.test(selected.name)) throw new Error('Choose a .json file.');
      if (selected.size > MAX_FILE_BYTES) throw new Error('The file exceeds 128 KB. Choose a smaller file.');
      setFile({ name: selected.name, observations: parseObservations(await selected.text()) });
    });
  }

  function review() {
    if (!file || !machineId || active.current) return;
    if (!SOURCE_KEY.test(source)) {
      setError('Enter a source key with 1–64 letters, numbers, dots, underscores or hyphens.');
      return;
    }
    setPreview(undefined);
    setCompleted(undefined);
    const batch = { source, machineId, observations: file.observations };
    void perform('preview', async () => {
      const counts = await request<ImportCounts>('/telemetry/preview', batch);
      setPreview({ batch, counts });
    });
  }

  function confirmImport() {
    if (!preview || active.current) return;
    // A failed response can follow a committed request, so keep this key until success or a changed input.
    const key = (importKey.current ??= crypto.randomUUID());
    void perform('import', async () => {
      const result = await request<ImportCounts>('/telemetry/import', preview.batch, key);
      setCompleted(result);
      setPreview(undefined);
      importKey.current = undefined;
      void qc.invalidateQueries({ queryKey: historyKey });
    });
  }

  return (
    <div className="admin-section">
      <Panel title="Telemetry imports" subtitle="Review a JSON file of observations for one work center.">
        <form
          className="adm-import-body"
          onSubmit={(e) => {
            e.preventDefault();
            review();
          }}
          aria-busy={!!busy}
        >
          <fieldset className="telemetry-fields" disabled={!!busy}>
            <div className="adm-form-grid">
              <label className="field">
                <span>Work center</span>
                <select
                  required
                  value={machineId}
                  disabled={!machines.data?.items.length}
                  onChange={(e) => {
                    setMachineId(e.target.value);
                    resetReview();
                  }}
                >
                  <option value="">
                    {machines.isPending ? 'Loading work centers…' : 'Select a work center'}
                  </option>
                  {machines.data?.items.map((machine) => (
                    <option key={machine.id} value={machine.id}>
                      {machine.code} · {machine.name}
                    </option>
                  ))}
                </select>
              </label>
              <label className="field">
                <span id={`${formId}-source-label`}>Source key</span>
                <input
                  required
                  aria-labelledby={`${formId}-source-label`}
                  aria-describedby={`${formId}-source-help`}
                  maxLength={64}
                  value={source}
                  autoComplete="off"
                  spellCheck={false}
                  placeholder="e.g. line-a-log"
                  onChange={(e) => {
                    setSource(e.target.value);
                    resetReview();
                  }}
                />
                <em id={`${formId}-source-help`}>Reuse the same key for files from the same source.</em>
              </label>
            </div>
            {machines.isError && (
              <div className="adm-buttons">
                <div className="form-error" role="alert">
                  {machines.error.message}
                </div>
                <button
                  type="button"
                  className="button secondary small"
                  onClick={() => void machines.refetch()}
                >
                  Retry work centers
                </button>
              </div>
            )}
            {machines.data?.items.length === 0 && <p className="adm-muted">No work centers are available.</p>}
            <label className="field">
              <span id={`${formId}-file-label`}>Observations file</span>
              <input
                className="telemetry-file"
                type="file"
                aria-labelledby={`${formId}-file-label`}
                aria-describedby={`${formId}-file-help`}
                accept=".json,application/json"
                onChange={(e) => {
                  const selected = e.target.files?.[0];
                  if (selected && !active.current) {
                    // Allow selecting the same path again after editing the file.
                    e.target.value = '';
                    chooseFile(selected);
                  }
                }}
              />
              <em id={`${formId}-file-help`} aria-live="polite">
                {file
                  ? `${file.name} · ${fmt(file.observations.length)} observations`
                  : `JSON · up to ${MAX_OBSERVATIONS} observations and 128 KB`}
              </em>
            </label>
          </fieldset>
          <details className="telemetry-example">
            <summary>JSON file format</summary>
            <p>
              Use one record per event. Include a time-zone offset. State values are RUNNING, IDLE and
              STOPPED.
            </p>
            <pre>{`[
  { "eventId": "line-a-001", "observedAt": "2026-01-15T08:30:00+05:30", "state": "RUNNING" }
]`}</pre>
          </details>
          <div className="adm-buttons">
            <button className="button secondary small" disabled={!!busy || !file || !machineId || !source}>
              {(busy === 'preview' || busy === 'file') && <LoaderCircle className="spin" size={14} />}
              Preview import
            </button>
          </div>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
          {preview && (
            <div className="adm-confirm">
              <div className="adm-figures" role="status">
                <div>
                  <span>Rows checked</span>
                  <strong>{fmt(preview.counts.total)}</strong>
                </div>
                <div>
                  <span>Ready to record</span>
                  <strong>{fmt(preview.counts.accepted)}</strong>
                </div>
                <div>
                  <span>Already recorded</span>
                  <strong>{fmt(preview.counts.duplicates)}</strong>
                </div>
              </div>
              <div className="adm-buttons">
                <button
                  type="button"
                  className="button primary small"
                  disabled={!!busy}
                  onClick={confirmImport}
                >
                  {busy === 'import' && <LoaderCircle className="spin" size={14} />}
                  Confirm import
                </button>
              </div>
            </div>
          )}
          {completed && (
            <div className="adm-note success" role="status">
              <CircleCheck size={16} />
              <span>
                Recorded {fmt(completed.accepted)} of {fmt(completed.total)} observations. Already recorded{' '}
                {fmt(completed.duplicates)}.
              </span>
            </div>
          )}
        </form>
      </Panel>

      <Panel title="Recent observations" subtitle="Newest imports first. Times are shown in UTC.">
        <div className="adm-toolbar">
          <label className="field telemetry-history-filter">
            <span>Filter history by work center</span>
            <select
              value={historyMachineId}
              disabled={!workCenters.length}
              onChange={(e) => filterHistory(e.target.value)}
            >
              <option value="">{machines.isPending ? 'Loading work centers…' : 'All work centers'}</option>
              {unlistedFilter && (
                <option value={historyMachineId}>
                  {machines.isPending ? 'Loading selected work center…' : 'Work center unavailable'}
                </option>
              )}
              {workCenters.map((machine) => (
                <option key={machine.id} value={machine.id}>
                  {machine.code} · {machine.name}
                </option>
              ))}
            </select>
          </label>
          {historyMachineId && (
            <button type="button" className="button secondary small" onClick={() => filterHistory('')}>
              Clear filter
            </button>
          )}
        </div>
        <QueryState
          pending={history.isPending}
          error={rows.length ? null : history.error}
          retry={() => void history.refetch()}
        >
          {rows.length ? (
            <>
              <Table
                rows={rows}
                columns={historyColumns}
                label="Telemetry observations"
                compact
                pageSize={rows.length}
              />
              {history.error && (
                <div className="adm-toolbar">
                  <div className="form-error" role="alert">
                    {history.error.message}
                  </div>
                  {!history.isFetchNextPageError && (
                    <button
                      type="button"
                      className="button secondary small"
                      onClick={() => void history.refetch()}
                    >
                      Retry observations
                    </button>
                  )}
                </div>
              )}
              <LoadMore query={history} count={rows.length} />
            </>
          ) : (
            <Empty
              title={historyMachineId ? 'No observations for this work center' : 'No observations yet'}
              body="Imported observations will appear here."
            />
          )}
        </QueryState>
      </Panel>
    </div>
  );
}
