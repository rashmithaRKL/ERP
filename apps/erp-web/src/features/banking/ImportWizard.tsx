import { useMemo, useRef, useState } from 'react';
import type { ChangeEvent } from 'react';
import { FileUp, LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { date, fmt, money } from '../../lib/format';
import { SKIP_LABELS, useBankAccount, useBankingCommand } from './api';
import type { ImportPreview } from './api';
import {
  DATE_FORMATS,
  MAX_FILE_BYTES,
  MAX_ROWS,
  applyMapping,
  fitsFile,
  guessMapping,
  parseCsv,
} from './csv';
import type { Mapping } from './csv';

type Step = 'file' | 'mapping' | 'review';

/**
 * Statement import (V80): 1. pick a CSV file (read in the browser; nothing is uploaded as a file), 2. map its columns
 * with a live preview (a saved template is applied when it fits), 3. the server's validation summary (dates, amounts,
 * running balances, duplicates skipped) and the import.
 */
export function ImportWizard({ accountId, onClose }: { accountId: string; onClose: () => void }) {
  const account = useBankAccount(accountId);
  const { run, busy } = useBankingCommand();
  const key = useRef(crypto.randomUUID());
  const [step, setStep] = useState<Step>('file');
  const [fileName, setFileName] = useState('');
  const [rows, setRows] = useState<string[][]>([]);
  const [mapping, setMapping] = useState<Mapping>();
  const [fromTemplate, setFromTemplate] = useState(false);
  const [opening, setOpening] = useState('');
  const [closing, setClosing] = useState('');
  const [saveTemplate, setSaveTemplate] = useState(true);
  const [preview, setPreview] = useState<ImportPreview>();
  const [checking, setChecking] = useState(false);
  const [error, setError] = useState('');
  const parsed = useMemo(() => (mapping ? applyMapping(mapping, rows) : []), [mapping, rows]);
  const width = Math.max(0, ...rows.slice(0, 20).map((r) => r.length));
  const columns = Array.from({ length: width }, (_, i) => i);
  const header = mapping && mapping.skipRows > 0 ? rows[mapping.skipRows - 1] : undefined;
  const columnLabel = (i: number) => `${i + 1}${header?.[i] ? ` · ${header[i].slice(0, 24)}` : ''}`;

  async function pick(e: ChangeEvent<HTMLInputElement>) {
    const file = e.target.files?.[0];
    setError('');
    if (!file) return;
    if (file.size > MAX_FILE_BYTES)
      return setError('The file is larger than 2 MB. Split the statement by month.');
    if (!/\.(csv|txt)$/i.test(file.name))
      return setError('Choose a CSV file exported from your online banking.');
    const content = await file.text();
    const table = parseCsv(content);
    if (table.length === 0) return setError('The file has no rows.');
    if (table.length > MAX_ROWS)
      return setError(`The file has more than ${fmt(MAX_ROWS)} rows. Split it by month.`);
    const template = account.data?.importTemplate;
    const useTemplate = !!template && fitsFile(template, table);
    setFileName(file.name.slice(0, 200));
    setRows(table);
    setMapping(useTemplate ? template! : guessMapping(table));
    setFromTemplate(useTemplate);
    setStep('mapping');
  }

  const body = () => ({
    fileName,
    mapping,
    rows,
    openingBalance: opening === '' ? null : opening,
    closingBalance: closing === '' ? null : closing,
    saveTemplate,
  });

  async function validate() {
    setError('');
    setChecking(true);
    try {
      setPreview(
        await request<ImportPreview>(
          `/banking/accounts/${encodeURIComponent(accountId)}/imports/preview`,
          body(),
          crypto.randomUUID(),
        ),
      );
      setStep('review');
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setChecking(false);
    }
  }

  async function importNow() {
    setError('');
    try {
      await run(
        `/banking/accounts/${encodeURIComponent(accountId)}/imports`,
        body(),
        key.current,
        'Bank statement imported.',
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }

  const set = (patch: Partial<Mapping>) => {
    setMapping((m) => (m ? { ...m, ...patch } : m));
    setPreview(undefined);
    key.current = crypto.randomUUID();
  };
  const columnSelect = (
    label: string,
    value: number | null,
    onChange: (v: number | null) => void,
    optional = true,
  ) => (
    <label className="field">
      <span>
        {label}
        {optional && <small>Optional</small>}
      </span>
      <select
        value={value == null ? '' : String(value)}
        onChange={(e) => onChange(e.target.value === '' ? null : Number(e.target.value))}
      >
        {optional && <option value="">Not in the file</option>}
        {columns.map((i) => (
          <option key={i} value={i}>
            Column {columnLabel(i)}
          </option>
        ))}
      </select>
    </label>
  );
  const okRows = parsed.filter((r) => !r.error);
  const badRows = parsed.filter((r) => r.error);

  return (
    <Overlay
      wide
      title="Import bank statement"
      subtitle={
        step === 'file'
          ? 'Step 1 of 3 · choose the CSV file'
          : step === 'mapping'
            ? `Step 2 of 3 · map the columns of ${fileName}`
            : 'Step 3 of 3 · check and import'
      }
      onClose={() => !busy && onClose()}
    >
      {step === 'file' && (
        <div className="form-fields">
          <label className="field bank-file" style={{ gridColumn: '1 / -1' }}>
            <span>Statement file (CSV)</span>
            <input type="file" accept=".csv,.txt,text/csv" onChange={pick} />
            <em>
              Your browser reads the file; only its rows are sent. Up to {fmt(MAX_ROWS)} rows and 2 MB. Comma,
              semicolon or tab separated.
            </em>
          </label>
          {error && (
            <div className="form-error" role="alert" style={{ gridColumn: '1 / -1' }}>
              {error}
            </div>
          )}
          <div className="dialog-footer" style={{ gridColumn: '1 / -1' }}>
            <button type="button" className="button secondary" onClick={onClose}>
              Cancel
            </button>
          </div>
        </div>
      )}
      {step === 'mapping' && mapping && (
        <>
          {fromTemplate && <p className="bank-hint">The saved mapping of this account was applied.</p>}
          <div className="form-fields bank-mapping">
            <label className="field">
              <span>Header rows to skip</span>
              <input
                type="number"
                min={0}
                max={50}
                value={mapping.skipRows}
                onChange={(e) => set({ skipRows: Math.max(0, Math.min(50, Number(e.target.value) || 0)) })}
              />
            </label>
            <label className="field">
              <span>Date format</span>
              <select value={mapping.dateFormat} onChange={(e) => set({ dateFormat: e.target.value })}>
                {DATE_FORMATS.map((f) => (
                  <option key={f} value={f}>
                    {f}
                  </option>
                ))}
              </select>
            </label>
            <label className="field">
              <span>Decimal separator</span>
              <select
                value={mapping.decimalSeparator}
                onChange={(e) => set({ decimalSeparator: e.target.value as '.' | ',' })}
              >
                <option value=".">Point (1,234.50)</option>
                <option value=",">Comma (1.234,50)</option>
              </select>
            </label>
            {columnSelect('Date column', mapping.dateColumn, (v) => set({ dateColumn: v ?? 0 }), false)}
            {columnSelect('Description column', mapping.descriptionColumn, (v) =>
              set({ descriptionColumn: v }),
            )}
            {columnSelect('Reference column', mapping.referenceColumn, (v) => set({ referenceColumn: v }))}
            <label className="field">
              <span>Amounts</span>
              <select
                value={mapping.amountMode}
                onChange={(e) =>
                  set(
                    e.target.value === 'SIGNED'
                      ? { amountMode: 'SIGNED', amountColumn: mapping.amountColumn ?? 0 }
                      : {
                          amountMode: 'DEBIT_CREDIT',
                          debitColumn: mapping.debitColumn ?? 0,
                          creditColumn: mapping.creditColumn ?? 0,
                        },
                  )
                }
              >
                <option value="SIGNED">One signed column (minus = money out)</option>
                <option value="DEBIT_CREDIT">Debit (out) and credit (in) columns</option>
              </select>
            </label>
            {mapping.amountMode === 'SIGNED' ? (
              columnSelect('Amount column', mapping.amountColumn, (v) => set({ amountColumn: v }), false)
            ) : (
              <>
                {columnSelect(
                  'Debit (money out)',
                  mapping.debitColumn,
                  (v) => set({ debitColumn: v }),
                  false,
                )}
                {columnSelect(
                  'Credit (money in)',
                  mapping.creditColumn,
                  (v) => set({ creditColumn: v }),
                  false,
                )}
              </>
            )}
            {columnSelect('Running balance column', mapping.balanceColumn, (v) => set({ balanceColumn: v }))}
            <label className="field">
              <span>
                Statement opening balance<small>Optional</small>
              </span>
              <input type="number" step="0.01" value={opening} onChange={(e) => setOpening(e.target.value)} />
            </label>
            <label className="field">
              <span>
                Statement closing balance<small>Optional</small>
              </span>
              <input type="number" step="0.01" value={closing} onChange={(e) => setClosing(e.target.value)} />
            </label>
            <label className="inv-check">
              <input
                type="checkbox"
                checked={saveTemplate}
                onChange={(e) => setSaveTemplate(e.target.checked)}
              />
              Save this mapping for the account
            </label>
          </div>
          <p className="bank-hint" role="status">
            Preview: {fmt(okRows.length)} rows read
            {badRows.length > 0 ? `, ${fmt(badRows.length)} with problems` : ''} (the server checks again).
          </p>
          <div className="table-scroll compact" role="region" tabIndex={0} aria-label="Mapped rows preview">
            <table>
              <thead>
                <tr>
                  <th>Row</th>
                  <th>Date</th>
                  <th>Description</th>
                  <th>Reference</th>
                  <th>Amount</th>
                  <th>Balance</th>
                </tr>
              </thead>
              <tbody>
                {parsed.slice(0, 8).map((r) =>
                  r.error ? (
                    <tr key={r.row}>
                      <td>{r.row}</td>
                      <td colSpan={5} className="bank-error">
                        {r.error}
                      </td>
                    </tr>
                  ) : (
                    <tr key={r.row}>
                      <td>{r.row}</td>
                      <td>{date(r.date)}</td>
                      <td>{r.description}</td>
                      <td>{r.reference}</td>
                      <td className="acc-amount">{money(r.amount)}</td>
                      <td className="acc-amount">{r.balance == null ? '' : money(r.balance)}</td>
                    </tr>
                  ),
                )}
              </tbody>
            </table>
          </div>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
          <div className="dialog-footer">
            <button
              type="button"
              className="button secondary"
              disabled={checking}
              onClick={() => setStep('file')}
            >
              Back
            </button>
            <button
              type="button"
              className="button primary"
              disabled={checking || okRows.length === 0}
              onClick={validate}
            >
              {checking && <LoaderCircle className="spin" size={15} />}
              Check statement
            </button>
          </div>
        </>
      )}
      {step === 'review' && preview && (
        <>
          <div className="acc-tb-totals" aria-label="Validation summary">
            <div>
              <span>Rows</span>
              <strong>{fmt(preview.total)}</strong>
            </div>
            <div>
              <span>To import</span>
              <strong>{fmt(preview.importable)}</strong>
            </div>
            <div>
              <span>Skipped</span>
              <strong>{fmt(preview.skipped)}</strong>
            </div>
            <div>
              <span>Period</span>
              <strong>
                {preview.periodFrom ? `${date(preview.periodFrom)} – ${date(preview.periodTo)}` : '—'}
              </strong>
            </div>
            <div>
              <span>Opening</span>
              <strong>{preview.openingBalance == null ? '—' : money(preview.openingBalance)}</strong>
            </div>
            <div>
              <span>Closing</span>
              <strong>{preview.closingBalance == null ? '—' : money(preview.closingBalance)}</strong>
            </div>
          </div>
          {Object.keys(preview.skippedByReason).length > 0 && (
            <p className="bank-hint">
              Skipped:{' '}
              {Object.entries(preview.skippedByReason)
                .map(([reason, n]) => `${fmt(n)} ${SKIP_LABELS[reason] ?? reason.toLowerCase()}`)
                .join(' · ')}
            </p>
          )}
          {preview.errors.length > 0 && (
            <div className="form-error" role="alert">
              <strong>Fix these before importing:</strong>
              <ul className="bank-list">
                {preview.errors.slice(0, 10).map((m) => (
                  <li key={m}>{m}</li>
                ))}
                {preview.errors.length > 10 && <li>… and {fmt(preview.errors.length - 10)} more</li>}
              </ul>
            </div>
          )}
          {preview.warnings.length > 0 && (
            <div className="bank-note" role="note">
              <ul className="bank-list">
                {preview.warnings.map((m) => (
                  <li key={m}>{m}</li>
                ))}
              </ul>
            </div>
          )}
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
          <div className="dialog-footer">
            <button
              type="button"
              className="button secondary"
              disabled={busy}
              onClick={() => setStep('mapping')}
            >
              Back
            </button>
            <button
              type="button"
              className="button primary"
              disabled={busy || !preview.ok}
              onClick={importNow}
            >
              {busy ? <LoaderCircle className="spin" size={15} /> : <FileUp size={15} />}
              Import {fmt(preview.importable)} lines
            </button>
          </div>
        </>
      )}
    </Overlay>
  );
}
