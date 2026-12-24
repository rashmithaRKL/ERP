import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { CheckCircle2, LoaderCircle, ScanBarcode, Trash2, TriangleAlert } from 'lucide-react';
import { Overlay } from '../../components';
import { request } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { useScanField } from '../pos/useScanField';
import type { SerialFormat } from './serials';
import {
  MAX_CODES,
  addScan,
  readyCodes,
  removeScan,
  scanTotals,
  settleScan,
  unitCodesPath,
} from './unitCodes';
import type { ScanEntry, UnitCodeSummary } from './unitCodes';
import './serials.css';

/** A short beep: high for a code taken in, low for a refused one (no sound where the browser has no audio). */
function beep(ok: boolean) {
  try {
    const Context =
      window.AudioContext ??
      (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
    if (!Context) return;
    const audio = new Context();
    const tone = audio.createOscillator();
    const gain = audio.createGain();
    tone.frequency.value = ok ? 1320 : 330;
    gain.gain.value = 0.08;
    tone.connect(gain).connect(audio.destination);
    tone.start();
    tone.stop(audio.currentTime + (ok ? 0.08 : 0.25));
    tone.onended = () => void audio.close();
  } catch {
    // Sound is a courtesy only.
  }
}

/**
 * V122: scan the unit labels of one product one after another (scanner with Enter, Tab or no suffix). Each code is
 * checked as it is scanned (duplicates in the list, codes of another product and product barcodes are refused) and
 * listed with a running count; a mistaken scan can be removed before saving. Save gives each code to one unit of the
 * product's stock without a code at the chosen location (no stock is added).
 */
export function UnitScanDialog({
  item,
  format,
  summary,
  onSaved,
  onClose,
}: {
  item: { id: string; sku: string; name: string; uom: string };
  format: SerialFormat;
  summary: UnitCodeSummary | undefined;
  onSaved: (count: number) => void;
  onClose: () => void;
}) {
  const places = (summary?.locations ?? []).filter((l) => Number(l.without_code) > 0);
  const [warehouseId, setWarehouseId] = useState(places.length === 1 ? places[0].warehouse_id : '');
  const [list, setShown] = useState<ScanEntry[]>([]);
  // Scans can arrive faster than renders: the latest list lives in a ref.
  const latest = useRef<ScanEntry[]>([]);
  const setList = (change: (current: ScanEntry[]) => ScanEntry[]) => {
    latest.current = change(latest.current);
    setShown(latest.current);
  };
  const [draft, setDraft] = useState('');
  const [flash, setFlash] = useState<'ok' | 'bad' | ''>('');
  const [last, setLast] = useState<ScanEntry | null>(null);
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const key = useRef(newRequestKey());
  const input = useRef<HTMLInputElement>(null);
  const room = warehouseId
    ? Number(places.find((p) => p.warehouse_id === warehouseId)?.without_code ?? 0)
    : Number(summary?.without_code ?? 0);
  const totals = scanTotals(list, summary ? room : null);

  useEffect(() => {
    if (!flash) return;
    const t = window.setTimeout(() => setFlash(''), 350);
    return () => window.clearTimeout(t);
  }, [flash]);

  function signal(entry: ScanEntry) {
    setLast(entry);
    const ok = entry.state !== 'refused';
    setFlash(ok ? 'ok' : 'bad');
    beep(ok);
  }

  async function take(raw: string) {
    setDraft('');
    setError('');
    const { list: next, entry } = addScan(latest.current, raw, format);
    if (!entry) return;
    key.current = newRequestKey();
    setList(() => next);
    if (entry.state === 'refused') {
      signal(entry);
      return;
    }
    try {
      const answer = await request<{ code: string; free: boolean; reason: string }>(
        `${unitCodesPath(item.id)}/check?code=${encodeURIComponent(entry.code)}`,
      );
      setList((current) => settleScan(current, entry.code, answer.free, answer.reason));
      signal({ code: entry.code, state: answer.free ? 'ready' : 'refused', reason: answer.reason });
    } catch (err) {
      setList((current) => settleScan(current, entry.code, false, (err as Error).message));
      signal({ code: entry.code, state: 'refused', reason: (err as Error).message });
    }
    input.current?.focus();
  }

  const scanKeys = useScanField((value) => void take(value));

  function submit(event: FormEvent) {
    event.preventDefault();
    void take(draft);
  }

  async function save() {
    if (totals.problem) return;
    setSaving(true);
    setError('');
    try {
      const codes = readyCodes(latest.current);
      await request(unitCodesPath(item.id), { warehouseId: warehouseId || null, codes }, key.current);
      onSaved(codes.length);
    } catch (err) {
      setError((err as Error).message);
      key.current = newRequestKey();
    } finally {
      setSaving(false);
    }
  }

  return (
    <Overlay title="Scan unit barcodes" subtitle={`${item.sku} · ${item.name}`} wide onClose={onClose}>
      <div className="unit-scan">
        <p className="muted inv-small">
          Scan each unit's label, one after another. Every code goes to one {item.uom} in stock that has no
          code yet: nothing is added to stock.{' '}
          {summary ? `${Number(summary.without_code)} in stock without a code.` : ''}
        </p>
        {places.length > 1 && (
          <label className="field">
            <span>Location</span>
            <select value={warehouseId} onChange={(e) => setWarehouseId(e.target.value)}>
              <option value="">Any location</option>
              {places.map((p) => (
                <option key={p.warehouse_id} value={p.warehouse_id}>
                  {p.warehouse_name} ({Number(p.without_code)} without a code)
                </option>
              ))}
            </select>
          </label>
        )}
        <form className={`unit-scan-entry ${flash}`} onSubmit={submit}>
          <label className="field">
            <span>Scan or type a code</span>
            <input
              ref={input}
              autoFocus
              value={draft}
              autoComplete="off"
              spellCheck={false}
              aria-label="Unit code"
              disabled={saving}
              onChange={(e) => setDraft(e.target.value)}
              onKeyDown={scanKeys}
            />
          </label>
          <button type="submit" className="button secondary" disabled={saving || !draft.trim()}>
            <ScanBarcode size={15} /> Add
          </button>
        </form>
        {last && (
          <p className={`serial-feedback ${last.state === 'refused' ? 'invalid' : 'valid'}`} role="status">
            {last.state === 'refused' ? `${last.code}: ${last.reason}` : `${last.code} added.`}
          </p>
        )}
        <p className="unit-scan-count" aria-live="polite">
          <strong>{totals.line}</strong>
          {list.length >= MAX_CODES && ` · at most ${MAX_CODES} per save`}
        </p>
        {list.length > 0 && (
          <ol className="unit-scan-list">
            {list.map((e) => (
              <li key={e.code} className={e.state}>
                {e.state === 'checking' ? (
                  <LoaderCircle className="spin" size={14} aria-label="Checking" />
                ) : e.state === 'ready' ? (
                  <CheckCircle2 size={14} aria-label="Ready" />
                ) : (
                  <TriangleAlert size={14} aria-label="Refused" />
                )}
                <code>{e.code}</code>
                {e.reason && <small>{e.reason}</small>}
                <button
                  type="button"
                  className="icon-button"
                  aria-label={`Remove ${e.code}`}
                  disabled={saving}
                  onClick={() => {
                    key.current = newRequestKey();
                    setList((current) => removeScan(current, e.code));
                  }}
                >
                  <Trash2 size={14} />
                </button>
              </li>
            ))}
          </ol>
        )}
        {(error || (list.length > 0 && totals.problem)) && (
          <p className="form-error" role="alert">
            {error || totals.problem}
          </p>
        )}
        <div className="dialog-footer">
          <button type="button" className="button secondary" onClick={onClose} disabled={saving}>
            Cancel
          </button>
          <button
            type="button"
            className="button primary"
            disabled={saving || !!totals.problem}
            onClick={() => void save()}
          >
            {saving && <LoaderCircle className="spin" size={15} />}
            Save {totals.ready || ''} code{totals.ready === 1 ? '' : 's'}
          </button>
        </div>
      </div>
    </Overlay>
  );
}
