import { useState } from 'react';
import { CircleCheck, Info, LoaderCircle, Play, ShieldAlert, TriangleAlert, Upload } from 'lucide-react';
import { Table } from '../../../components';
import type { Value } from '../../../lib/api';
import { fmt, money, text } from '../../../lib/format';
import { dateTime } from '../api';
import type { KindMeta, Preview, Problem } from './kinds';
import { LABELS, PREVIEW_COLUMNS } from './kinds';

function Problems({
  title,
  items,
  total,
  tone,
}: {
  title: string;
  items: Problem[];
  total: number;
  tone: string;
}) {
  if (items.length === 0) return null;
  return (
    <div className={`adm-subtable imp-problems ${tone}`}>
      <h3>
        {title}
        <span>{total > items.length ? `first ${fmt(items.length)} of ${fmt(total)}` : fmt(total)}</span>
      </h3>
      <Table
        compact
        pageSize={10}
        rows={items.map((e, i) => ({ id: String(i), row: e.row, column: e.column, message: e.message }))}
        columns={[
          { label: 'Row', render: (r) => (r.row === null ? 'File' : text(r.row)) },
          {
            label: 'Column',
            render: (r) => (r.column ? <code className="adm-mono">{text(r.column)}</code> : '—'),
          },
          {
            label: tone === 'warning' ? 'Note' : 'Problem',
            className: 'adm-error-cell',
            render: (r) => text(r.message),
          },
        ]}
      />
    </div>
  );
}

const accountsText = (accounts: Record<string, Value>) =>
  Object.entries(accounts)
    .map(([account, value]) => `${money(value)} to ${account.replaceAll('_', ' ').toLowerCase()}`)
    .join(' and ');

/** Validation result: figures, errors, warnings and the rows that will be created, with the import action. */
export function PreviewResult({
  meta,
  result,
  busy,
  onClear,
  onCommit,
  onStart,
}: {
  meta: KindMeta;
  result: Preview;
  busy?: 'validate' | 'commit';
  onClear: () => void;
  onCommit: () => void;
  onStart: (acceptErrors: boolean) => void;
}) {
  const [acceptErrors, setAcceptErrors] = useState(false);
  const summary = result.summary;
  const accounts = (summary?.accounts ?? {}) as Record<string, Value>;
  const errorTotal = result.errorCount ?? result.errors.length;
  const warningTotal = result.warningCount ?? result.warnings.length;
  const openingValue = meta.background ? summary?.openingValue : summary?.totalValue;
  const errorRows = result.errorRows ?? result.rows - result.validRows;
  const canStart =
    meta.background && !result.alreadyImported && result.validRows > 0 && (result.valid || acceptErrors);

  return (
    <>
      <div className="adm-result-head">
        <div className="adm-figures">
          <div>
            <span>Rows</span>
            <strong>{fmt(result.rows)}</strong>
          </div>
          <div>
            <span>Ready</span>
            <strong>{fmt(result.validRows)}</strong>
          </div>
          <div>
            <span>Errors</span>
            <strong className={errorTotal ? 'negative' : undefined}>{fmt(errorTotal)}</strong>
          </div>
          {warningTotal > 0 && (
            <div>
              <span>Warnings</span>
              <strong>{fmt(warningTotal)}</strong>
            </div>
          )}
          {openingValue !== undefined && openingValue !== null && Number(openingValue) > 0 && (
            <div>
              <span>Opening value</span>
              <strong>{money(openingValue as Value)}</strong>
            </div>
          )}
        </div>
        <div className="adm-actions">
          <button className="button secondary small" disabled={!!busy} onClick={onClear}>
            Clear
          </button>
          {meta.background ? (
            <button
              className="button primary small"
              disabled={!!busy || !canStart}
              onClick={() => onStart(acceptErrors)}
            >
              {busy === 'commit' ? <LoaderCircle className="spin" size={13} /> : <Play size={13} />}
              Import {fmt(result.validRows)} {result.validRows === 1 ? 'row' : 'rows'}
            </button>
          ) : (
            <button
              className="button primary small"
              disabled={!!busy || !result.valid || !!result.alreadyImported}
              onClick={onCommit}
            >
              {busy === 'commit' ? <LoaderCircle className="spin" size={13} /> : <Upload size={13} />}
              Import {fmt(result.rows)} {result.rows === 1 ? 'row' : 'rows'}
            </button>
          )}
        </div>
      </div>

      {result.alreadyImported ? (
        <div className="adm-note warning">
          <ShieldAlert size={16} />
          <span>
            This exact file was already imported as <strong>{text(result.alreadyImported.number)}</strong> on{' '}
            {dateTime(result.alreadyImported.created_at)} by {text(result.alreadyImported.created_by)}.
            Importing it again would create nothing
            {meta.background ? '; open it in the import jobs below to retry its failed rows.' : '.'}
          </span>
        </div>
      ) : result.valid ? (
        <div className="adm-note success">
          <CircleCheck size={16} />
          <span>
            Every row passed validation.
            {Object.keys(accounts).length > 0 && (
              <> The opening stock posts {accountsText(accounts)}, credited to opening equity.</>
            )}
            {meta.background && ' The import runs in the background; you can leave this page and come back.'}
          </span>
        </div>
      ) : meta.background && result.validRows > 0 ? (
        <div className="adm-note danger">
          <TriangleAlert size={16} />
          <span>
            {fmt(errorRows)} {errorRows === 1 ? 'row has' : 'rows have'} errors. Fix them in your spreadsheet
            and choose the file again, or import the valid rows now and download the failed rows afterwards.
            <label className="imp-accept">
              <input
                type="checkbox"
                checked={acceptErrors}
                disabled={!!busy}
                onChange={(e) => setAcceptErrors(e.target.checked)}
              />
              Import the {fmt(result.validRows)} valid rows and keep the others as failed rows
            </label>
          </span>
        </div>
      ) : (
        <div className="adm-note danger">
          <TriangleAlert size={16} />
          <span>
            Fix the rows below in your spreadsheet and choose the file again. Nothing is imported while any
            row has an error.
          </span>
        </div>
      )}

      {warningTotal > 0 && (
        <div className="adm-note">
          <Info size={16} />
          <span>Warnings do not stop the import; check them before you continue.</span>
        </div>
      )}

      <Problems title="Errors" items={result.errors} total={errorTotal} tone="danger" />
      <Problems title="Warnings" items={result.warnings} total={warningTotal} tone="warning" />

      {result.preview.length > 0 && (
        <div className="adm-subtable">
          <h3>
            {result.valid ? 'Will be created' : 'Rows without errors'}
            <span>
              {result.preview.length < result.validRows
                ? `first ${fmt(result.preview.length)} of ${fmt(result.validRows)}`
                : fmt(result.preview.length)}
            </span>
          </h3>
          <Table compact pageSize={10} rows={result.preview} columns={PREVIEW_COLUMNS[meta.value]} />
        </div>
      )}
      <span className="sr-only" role="status">
        {LABELS[result.kind] ?? result.kind}: {fmt(result.validRows)} of {fmt(result.rows)} rows ready
      </span>
    </>
  );
}
