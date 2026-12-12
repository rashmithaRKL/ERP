import { useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle } from 'lucide-react';
import { Overlay } from '../../components';
import type { Row } from '../../lib/api';
import { money, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { OVERHEAD_BASIS, useCostingCommand } from './api';

/**
 * Standard labour/machine rate and overhead of one work center (`POST /costing/work-centers/{id}`). An empty rate uses
 * the work center's hourly cost. New and recomputed drafts use these rates; approved standards keep theirs.
 */
export function RatesDialog({ machine, onClose }: { machine: Row; onClose: () => void }) {
  const { run, busy } = useCostingCommand();
  const key = useRef(newRequestKey());
  const [basis, setBasis] = useState(text(machine.overhead_basis) || 'NONE');
  const [error, setError] = useState('');
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const rate = text(form.get('standardRate')).trim();
    const overhead = text(form.get('overheadRate')).trim();
    setError('');
    try {
      await run(
        `/costing/work-centers/${machine.id}`,
        {
          standardRate: rate === '' ? null : rate,
          overheadBasis: basis,
          overheadRate: basis === 'NONE' || overhead === '' ? null : overhead,
        },
        `Standard rates of ${text(machine.code)} saved.`,
        key.current,
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={`Standard rates · ${text(machine.code)}`}
      subtitle="Used when standards are computed or recomputed; approved standards keep the rates they were computed with."
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="cst-form">
          <div className="cst-form-grid">
            <label className="field cst-wide">
              <span>Standard labour & machine rate per hour</span>
              <input
                name="standardRate"
                inputMode="decimal"
                pattern="[0-9]+(\.[0-9]{1,6})?"
                placeholder={`${money(machine.hourly_rate)} (hourly cost)`}
                defaultValue={machine.standard_rate == null ? '' : text(Number(machine.standard_rate))}
              />
              <em>Leave empty to use the work center&apos;s hourly cost.</em>
            </label>
            <label className="field">
              <span>Overhead</span>
              <select value={basis} onChange={(e) => setBasis(e.target.value)}>
                {Object.entries(OVERHEAD_BASIS).map(([value, label]) => (
                  <option key={value} value={value}>
                    {label}
                  </option>
                ))}
              </select>
            </label>
            {basis !== 'NONE' && (
              <label className="field">
                <span>{basis === 'HOUR' ? 'Rupees per hour' : 'Percent'}</span>
                <input
                  name="overheadRate"
                  required
                  inputMode="decimal"
                  pattern="[0-9]+(\.[0-9]{1,6})?"
                  defaultValue={Number(machine.overhead_rate) ? text(Number(machine.overhead_rate)) : ''}
                />
              </label>
            )}
          </div>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy}>
            {busy && <LoaderCircle className="spin" size={15} />}
            Save rates
          </button>
        </div>
      </form>
    </Overlay>
  );
}
