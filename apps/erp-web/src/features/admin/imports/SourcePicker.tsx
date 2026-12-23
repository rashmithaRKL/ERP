import { useRef, useState } from 'react';
import type { DragEvent } from 'react';
import { ClipboardPaste, FileUp, LoaderCircle } from 'lucide-react';
import { fmt } from '../../../lib/format';
import type { KindMeta } from './kinds';
import { isText, isWorkbook, pasted, readUpload } from './mapping';
import type { Upload } from './mapping';

/** Drop zone, file picker and a paste box for cells copied from a spreadsheet. */
export function SourcePicker({
  meta,
  busy,
  fileName,
  onUpload,
  onError,
}: {
  meta: KindMeta;
  busy: boolean;
  fileName?: string;
  onUpload: (upload: Upload) => void;
  onError: (message: string) => void;
}) {
  const [over, setOver] = useState(false);
  const [paste, setPaste] = useState(false);
  const [cells, setCells] = useState('');
  const input = useRef<HTMLInputElement>(null);
  const maxBytes = Math.floor((meta.maxChars * 3) / 4);

  async function choose(file: File | undefined) {
    if (!file) return;
    if (input.current) input.current.value = '';
    if (!isWorkbook(file.name, file.type) && !isText(file.name, file.type)) {
      onError(
        /\.xls$/i.test(file.name)
          ? 'Old .xls workbooks are not supported. In Excel use File → Save As → Excel Workbook (.xlsx) or CSV UTF-8.'
          : 'Choose a .csv or .xlsx file.',
      );
      return;
    }
    const limit = isWorkbook(file.name, file.type) ? Math.min(maxBytes, 5_000_000) : meta.maxChars;
    if (file.size > limit) {
      onError(`The file is larger than ${fmt(limit / 1_000_000, 1)} MB; split it into smaller files.`);
      return;
    }
    try {
      onUpload(await readUpload(file));
    } catch {
      onError('The file could not be read. Check that it is not open in another program and try again.');
    }
  }

  function drop(e: DragEvent<HTMLLabelElement>) {
    e.preventDefault();
    setOver(false);
    if (!busy) void choose(e.dataTransfer.files?.[0]);
  }

  function usePasted() {
    const text = cells.trim();
    if (!text) {
      onError('Paste the cells first, including the header row.');
      return;
    }
    if (text.length > meta.maxChars) {
      onError('The pasted cells are too large; import them as a file instead.');
      return;
    }
    onUpload(pasted(text));
  }

  return (
    <div className="imp-source">
      <label
        className={`adm-drop ${over ? 'over' : ''}`}
        onDragOver={(e) => {
          e.preventDefault();
          setOver(true);
        }}
        onDragLeave={() => setOver(false)}
        onDrop={drop}
      >
        <input
          ref={input}
          type="file"
          accept=".csv,.xlsx,text/csv,application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
          disabled={busy}
          onChange={(e) => void choose(e.target.files?.[0])}
        />
        {busy ? <LoaderCircle className="spin" size={22} /> : <FileUp size={22} />}
        <strong>{fileName || 'Choose a CSV or Excel file, or drop it here'}</strong>
        <span>
          .xlsx (first sheet unless you pick another) or UTF-8 CSV, header in the first row · up to{' '}
          {fmt(meta.maxRows)} rows
        </span>
      </label>
      <div className="imp-paste">
        <button
          type="button"
          className="button secondary small"
          aria-expanded={paste}
          aria-controls="imp-paste-box"
          disabled={busy}
          onClick={() => setPaste((p) => !p)}
        >
          <ClipboardPaste size={13} />
          {paste ? 'Hide paste box' : 'Paste cells instead'}
        </button>
        {paste && (
          <div id="imp-paste-box" className="imp-paste-box">
            <label htmlFor="imp-paste-text" className="adm-muted">
              Copy the cells in Excel or Google Sheets, including the header row, and paste them here.
            </label>
            <textarea
              id="imp-paste-text"
              rows={6}
              value={cells}
              spellCheck={false}
              placeholder={`${meta.required.join('\t')}\n…`}
              onChange={(e) => setCells(e.target.value)}
            />
            <div className="adm-actions">
              <button type="button" className="button primary small" disabled={busy} onClick={usePasted}>
                Use pasted cells
              </button>
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
