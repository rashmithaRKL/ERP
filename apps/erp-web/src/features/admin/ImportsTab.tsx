import { useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { CircleCheck, Download, FileSpreadsheet, LoaderCircle, RotateCcw } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Panel, Table } from '../../components';
import type { Row } from '../../lib/api';
import { request } from '../../lib/api';
import { fmt, money, text } from '../../lib/format';
import { dateTime, download, useAdminPaged, useInvalidateAdmin } from './api';
import { LoadMore, QueryState } from './shared';
import { ImportJobs } from './imports/ImportJobs';
import { KINDS, LABELS } from './imports/kinds';
import type { Inspection, Kind, Preview } from './imports/kinds';
import { initialMapping, remember, remembered } from './imports/mapping';
import type { Upload } from './imports/mapping';
import { MappingStep } from './imports/MappingStep';
import { PreviewResult } from './imports/PreviewResult';
import { SourcePicker } from './imports/SourcePicker';
import './imports/imports.css';

/** The mapping to send: none when every column already has its import name (keeps the V8 file hash). */
function sentMapping(inspection: Inspection, mapping: Record<string, string>) {
  const identity = inspection.headers.every((h) => mapping[h.source] === h.key);
  return identity ? undefined : mapping;
}

/**
 * Import from CSV, Excel or pasted cells: choose the file, match its columns, check every row, then import. Items,
 * customers/suppliers and opening stock commit in one request (V8); products run as a chunked background job (V105).
 * ADMIN only (the Administration page is gated, and the API refuses other roles).
 */
export function ImportsTab() {
  const { notify, refresh, user } = useWorkspace();
  const owner = { tenantId: user.tenant.id, userId: user.id };
  const data = useStateData();
  // Opening stock goes only into active warehouses (the server refuses inactive ones row by row).
  const warehouseCodes = data.warehouses
    .filter((w) => w.active !== false && w.code)
    .map((w) => `${text(w.code)} (${text(w.name)})`);
  const qc = useQueryClient();
  const invalidate = useInvalidateAdmin();
  const [kind, setKind] = useState<Kind>('products');
  const [upload, setUpload] = useState<Upload>();
  const [inspection, setInspection] = useState<Inspection>();
  const [mapping, setMapping] = useState<Record<string, string>>({});
  const [result, setResult] = useState<Preview>();
  const [busy, setBusy] = useState<'inspect' | 'validate' | 'commit'>();
  const [error, setError] = useState('');
  const [done, setDone] = useState<Row>();
  const [job, setJob] = useState<string>();
  const [picker, setPicker] = useState(0);
  const commitKey = useRef(crypto.randomUUID());
  const history = useAdminPaged('imports', '/admin/imports', { limit: 20 });
  const meta = KINDS.find((k) => k.value === kind)!;

  function reset(next?: Kind) {
    if (next) setKind(next);
    setUpload(undefined);
    setInspection(undefined);
    setMapping({});
    setResult(undefined);
    setError('');
    setDone(undefined);
    setPicker((p) => p + 1);
    commitKey.current = crypto.randomUUID();
  }

  /** Reads the headers (and sheets), builds the starting mapping and checks the rows when nothing needs a choice. */
  async function inspect(next: Upload) {
    setError('');
    setResult(undefined);
    setDone(undefined);
    commitKey.current = crypto.randomUUID();
    setBusy('inspect');
    try {
      const found = await request<Inspection>(`/admin/imports/${kind}/inspect`, {
        fileName: next.fileName,
        content: next.content,
        format: next.format,
        sheet: next.sheet,
      });
      const columns = [...found.columns.required, ...found.columns.optional];
      const start = initialMapping(found.headers, columns, remembered(kind, owner));
      const ready = { ...next, sheet: found.sheet ?? undefined };
      setUpload(ready);
      setInspection(found);
      setMapping(start);
      const complete =
        found.headers.every((h) => start[h.source] === h.key) &&
        found.columns.required.every((c) => Object.values(start).includes(c));
      if (complete) await validate(ready, found, start);
      else setBusy(undefined);
    } catch (e) {
      setError((e as Error).message);
      setBusy(undefined);
    }
  }

  async function validate(f = upload, found = inspection, map = mapping) {
    if (!f || !found) return;
    setBusy('validate');
    setError('');
    remember(kind, owner, map, found.headers);
    try {
      const path = meta.background
        ? `/admin/import-jobs/${kind}/validate`
        : `/admin/imports/${kind}/validate`;
      setResult(await request<Preview>(path, { ...f, mapping: sentMapping(found, map) }));
      commitKey.current = crypto.randomUUID();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(undefined);
    }
  }

  async function commit() {
    if (!upload || !inspection) return;
    setBusy('commit');
    setError('');
    try {
      const batch = await request<Row>(
        `/admin/imports/${kind}/commit`,
        { ...upload, mapping: sentMapping(inspection, mapping) },
        commitKey.current,
      );
      reset();
      setDone(batch);
      notify(
        batch.duplicate
          ? `This file was already imported as ${text(batch.number)}; nothing was created.`
          : `Import ${text(batch.number)} completed successfully.`,
      );
      await Promise.all([invalidate(), refresh(), qc.invalidateQueries({ queryKey: ['inventory'] })]);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(undefined);
    }
  }

  async function start(acceptErrors: boolean) {
    if (!upload || !inspection) return;
    setBusy('commit');
    setError('');
    try {
      const started = await request<Row>(
        `/admin/import-jobs/${kind}`,
        { ...upload, mapping: sentMapping(inspection, mapping), acceptErrors },
        commitKey.current,
      );
      reset();
      setJob(started.id);
      notify(
        started.duplicate
          ? `This file was already imported as ${text(started.number)}; showing that import.`
          : `Import ${text(started.number)} started: ${fmt(started.total_rows)} rows in the background.`,
      );
      await invalidate();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(undefined);
    }
  }

  async function template(format: 'csv' | 'xlsx') {
    try {
      await download(
        `/admin/imports/${kind}/template${format === 'xlsx' ? '?format=xlsx' : ''}`,
        `${kind}-template.${format}`,
      );
      notify(format === 'xlsx' ? 'Excel template downloaded.' : 'CSV template downloaded.');
    } catch (e) {
      notify((e as Error).message);
    }
  }

  return (
    <div className="admin-section">
      <Panel
        title="Import from Excel or CSV"
        subtitle="Check first: every row is validated and simulated, nothing is saved until you import."
        action={
          <div className="adm-actions">
            <button className="button secondary small" onClick={() => void template('xlsx')}>
              <Download size={14} />
              Excel template
            </button>
            <button className="button secondary small" onClick={() => void template('csv')}>
              <Download size={14} />
              CSV template
            </button>
          </div>
        }
      >
        <div className="adm-import-body">
          <div className="adm-kinds" role="group" aria-label="Import type">
            {KINDS.map((k) => (
              <button
                key={k.value}
                type="button"
                className={kind === k.value ? 'active' : ''}
                aria-pressed={kind === k.value}
                disabled={!!busy}
                onClick={() => reset(k.value)}
              >
                {k.label}
              </button>
            ))}
          </div>
          <p className="adm-muted">
            {meta.description}
            {(kind === 'opening-stock' || kind === 'products') && warehouseCodes.length > 0
              ? ` Active warehouse codes: ${warehouseCodes.join(', ')}. Inactive items and warehouses are refused.`
              : ''}
          </p>
          <div className="adm-columns">
            Columns (bold = required):
            {meta.required.map((c) => (
              <code key={c} className="required" title="Required">
                {c}
              </code>
            ))}
            {meta.optional.map((c) => (
              <code key={c}>{c}</code>
            ))}
          </div>

          <SourcePicker
            key={`${kind}-${picker}`}
            meta={meta}
            busy={!!busy}
            fileName={upload?.fileName}
            onUpload={(u) => void inspect(u)}
            onError={(m) => {
              setError(m);
              setResult(undefined);
            }}
          />

          {busy === 'inspect' && (
            <p className="adm-muted" role="status">
              <LoaderCircle className="spin" size={12} /> Reading the file…
            </p>
          )}

          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}

          {done && (
            <div className="adm-note success" role="status">
              <CircleCheck size={16} />
              <span>
                <strong>{text(done.number)}</strong>{' '}
                {done.duplicate
                  ? 'already contained this exact file; nothing new was created.'
                  : `imported ${fmt(done.row_count)} rows from ${text(done.file_name)}.`}
              </span>
            </div>
          )}

          {inspection && upload && (
            <details className="imp-details" open={!result}>
              <summary>
                Column mapping
                <span className="adm-muted">
                  {Object.values(mapping).filter(Boolean).length} of {inspection.headers.length} columns used
                </span>
              </summary>
              <MappingStep
                inspection={inspection}
                mapping={mapping}
                busy={!!busy}
                onChange={(source, column) => {
                  setMapping((m) => ({ ...m, [source]: column }));
                  setResult(undefined);
                }}
                onSheet={(sheet) => void inspect({ ...upload, sheet })}
                onCheck={() => void validate()}
              />
            </details>
          )}

          {result && (
            <>
              <PreviewResult
                meta={meta}
                result={result}
                busy={busy === 'inspect' ? 'validate' : busy}
                onClear={() => reset()}
                onCommit={() => void commit()}
                onStart={(accept) => void start(accept)}
              />
              <div className="adm-actions">
                <button className="button secondary small" disabled={!!busy} onClick={() => void validate()}>
                  <RotateCcw size={13} />
                  Check again
                </button>
              </div>
            </>
          )}
        </div>
      </Panel>

      <ImportJobs selected={job} onSelect={setJob} />

      <Panel title="Import history" subtitle="Committed files. Each file’s content can be imported once.">
        <QueryState
          pending={history.query.isPending}
          error={history.query.error}
          retry={() => history.query.refetch()}
        >
          <Table
            rows={history.rows}
            compact
            pageSize={Math.max(history.rows.length, 1)}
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
              { label: 'Type', render: (r) => LABELS[text(r.kind)] ?? text(r.kind) },
              { label: 'Rows', render: (r) => fmt(r.row_count) },
              { label: 'Value', render: (r) => (r.kind === 'OPENING_STOCK' ? money(r.total_value) : '—') },
              { label: 'By', key: 'created_by' },
              { label: 'Imported', render: (r) => dateTime(r.created_at) },
            ]}
          />
          {history.rows.length > 0 && <LoadMore query={history.query} count={history.rows.length} />}
        </QueryState>
      </Panel>
    </div>
  );
}
