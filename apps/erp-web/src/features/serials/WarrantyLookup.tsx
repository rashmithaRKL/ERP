import { useState } from 'react';
import type { FormEvent } from 'react';
import { LoaderCircle, Search, ShieldCheck } from 'lucide-react';
import { Empty } from '../../components';
import { date, text } from '../../lib/format';
import { lookupSerial } from './api';
import type { UnitDetail } from './api';
import { CoverageBadge, SerialStatusBadge } from './SerialBadges';
import { customerHidden, imeiCheck, normalizeSerial } from './serials';

/** The warranty that answers a service-desk lookup: the active one, else the most recent. */
export function currentWarranty(unit: UnitDetail) {
  const list = unit.warranties || [];
  return list.find((w) => w.status === 'ACTIVE') || list[list.length - 1] || null;
}

/**
 * V112 warranty lookup by exact serial or IMEI (`GET /serials/lookup`), for the service desk: each matching unit with
 * its status, item and the warranty's coverage, start and end dates and customer. `onOpen` opens the unit's history.
 */
export function WarrantyLookup({ onOpen }: { onOpen: (unitId: string) => void }) {
  const [serial, setSerial] = useState('');
  const [result, setResult] = useState<{ serial: string; units: UnitDetail[] } | null>(null);
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const imei = imeiCheck(serial);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const value = normalizeSerial(serial);
    if (!value) return;
    setPending(true);
    setError('');
    try {
      const found = await lookupSerial(value);
      setResult({ serial: value, units: found.items });
    } catch (e) {
      setResult(null);
      setError((e as Error).message);
    } finally {
      setPending(false);
    }
  }

  return (
    <section className="serial-lookup-panel" aria-labelledby="serial-lookup-title">
      <h3 id="serial-lookup-title">
        <ShieldCheck size={15} aria-hidden="true" /> Warranty lookup
      </h3>
      <form className="serial-lookup" onSubmit={submit}>
        <label className="field">
          <span>Serial or IMEI</span>
          <input
            value={serial}
            autoComplete="off"
            spellCheck={false}
            maxLength={60}
            placeholder="Scan or type the exact serial"
            onChange={(e) => setSerial(e.target.value)}
          />
        </label>
        <button className="button secondary" disabled={pending || !serial.trim()}>
          {pending ? <LoaderCircle className="spin" size={15} /> : <Search size={15} />}
          Look up
        </button>
      </form>
      {imei.kind === 'invalid' && (
        <p className="serial-feedback warn" role="status">
          {imei.message}
        </p>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      {result && !result.units.length && (
        <Empty title="No unit with this serial" body={`${result.serial} is not registered for any item.`} />
      )}
      {result?.units.map((unit) => {
        const warranty = currentWarranty(unit);
        return (
          <div className="serial-lookup-result" key={unit.id}>
            <div className="serial-lookup-head">
              <div className="cell-stack">
                <strong>
                  <code>{text(unit.serial)}</code>
                </strong>
                <span>
                  {text(unit.sku)} · {text(unit.item_name)}
                </span>
              </div>
              <SerialStatusBadge value={unit.status} />
              <span className="grow" />
              <button type="button" className="text-button" onClick={() => onOpen(unit.id)}>
                History
              </button>
            </div>
            {warranty ? (
              <div className="serial-warranty">
                <div>
                  <span>Coverage</span>
                  <CoverageBadge row={warranty} />
                </div>
                <div>
                  <span>Starts</span>
                  <strong>{date(warranty.starts_on)}</strong>
                </div>
                <div>
                  <span>Ends (last covered day)</span>
                  <strong>{date(warranty.ends_on)}</strong>
                </div>
                <div>
                  <span>Customer</span>
                  <strong>
                    {customerHidden(warranty)
                      ? 'Not shown to your role'
                      : text(warranty.customer_name) || 'Walk-in, not linked'}
                  </strong>
                  {warranty.customer_phone && <small>{text(warranty.customer_phone)}</small>}
                </div>
                <div>
                  <span>Terms</span>
                  <strong>
                    {text(warranty.months)} months ·{' '}
                    {warranty.warranty_type === 'MANUFACTURER' ? 'manufacturer' : 'seller'}
                  </strong>
                </div>
                <div>
                  <span>Receipt</span>
                  <strong>{text(warranty.sale_number) || '—'}</strong>
                </div>
              </div>
            ) : (
              <p className="muted inv-small">
                {unit.status === 'SOLD'
                  ? 'Sold without warranty terms.'
                  : 'No warranty: the unit has not been sold with warranty terms.'}
              </p>
            )}
          </div>
        );
      })}
    </section>
  );
}
