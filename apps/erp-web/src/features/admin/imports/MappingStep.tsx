import { ArrowRight, LoaderCircle, ShieldCheck, TriangleAlert } from 'lucide-react';
import { fmt } from '../../../lib/format';
import type { Inspection } from './kinds';
import { columnLabel, duplicateTargets, missingRequired } from './mapping';

/**
 * Source column → import column. Suggestions come from the server (exact names first, then synonyms); the choice is
 * remembered per import type in this browser.
 */
export function MappingStep({
  inspection,
  mapping,
  busy,
  onChange,
  onSheet,
  onCheck,
}: {
  inspection: Inspection;
  mapping: Record<string, string>;
  busy: boolean;
  onChange: (source: string, column: string) => void;
  onSheet: (sheet: string) => void;
  onCheck: () => void;
}) {
  const { required, optional, code } = inspection.columns;
  const columns = [...required, ...optional];
  const missing = missingRequired(mapping, required);
  const twice = duplicateTargets(mapping);
  const ready = missing.length === 0 && twice.length === 0;

  return (
    <section className="imp-mapping" aria-labelledby="imp-mapping-title">
      <div className="imp-mapping-head">
        <div>
          <h3 id="imp-mapping-title">Match the columns</h3>
          <p className="adm-muted">
            {fmt(inspection.rows)} {inspection.rows === 1 ? 'row' : 'rows'} in {inspection.fileName}. Choose
            which import column each of your columns fills, or ignore it.
          </p>
        </div>
        {inspection.sheets.length > 1 && (
          <label className="imp-sheet">
            <span>Sheet</span>
            <select value={inspection.sheet ?? ''} disabled={busy} onChange={(e) => onSheet(e.target.value)}>
              {inspection.sheets.map((s) => (
                <option key={s} value={s}>
                  {s}
                </option>
              ))}
            </select>
          </label>
        )}
      </div>
      <div className="imp-map-list" role="list">
        {inspection.headers.map((h, i) => {
          const value = mapping[h.source] ?? '';
          const id = `imp-map-${i}`;
          const clash = value && twice.includes(value);
          return (
            <div className={`imp-map-row ${value ? '' : 'ignored'}`} role="listitem" key={h.source + i}>
              <div className="imp-map-source">
                <label htmlFor={id}>{h.source || `Column ${i + 1}`}</label>
                <span title={h.samples.join(' · ')}>
                  {h.samples.length ? h.samples.join(' · ') : 'No values'}
                </span>
              </div>
              <ArrowRight size={14} aria-hidden className="imp-map-arrow" />
              <div className="imp-map-target">
                <select
                  id={id}
                  value={value}
                  disabled={busy}
                  aria-invalid={clash || undefined}
                  onChange={(e) => onChange(h.source, e.target.value)}
                >
                  <option value="">Ignore this column</option>
                  <optgroup label="Required">
                    {required.map((c) => (
                      <option key={c} value={c}>
                        {columnLabel(c)}
                      </option>
                    ))}
                  </optgroup>
                  <optgroup label="Optional">
                    {optional.map((c) => (
                      <option key={c} value={c}>
                        {columnLabel(c)}
                      </option>
                    ))}
                  </optgroup>
                </select>
                {value && code.includes(value) && (
                  <span className="imp-map-hint">
                    <ShieldCheck size={11} /> Kept as text, so leading zeros stay
                  </span>
                )}
                {clash && <span className="imp-map-hint danger">Chosen for another column too</span>}
              </div>
            </div>
          );
        })}
      </div>
      {!ready && (
        <div className="adm-note warning" role="status">
          <TriangleAlert size={16} />
          <span>
            {missing.length > 0 && (
              <>
                Map a column to <strong>{missing.map(columnLabel).join(', ')}</strong>.{' '}
              </>
            )}
            {twice.length > 0 && <>Each import column can be filled from one column only.</>}
          </span>
        </div>
      )}
      <div className="adm-actions imp-map-actions">
        <span className="adm-muted">
          {columns.length - required.length} optional columns available. Unmapped optional columns stay empty.
        </span>
        <button type="button" className="button primary small" disabled={busy || !ready} onClick={onCheck}>
          {busy ? <LoaderCircle className="spin" size={13} /> : <ShieldCheck size={13} />}
          Check rows
        </button>
      </div>
    </section>
  );
}
