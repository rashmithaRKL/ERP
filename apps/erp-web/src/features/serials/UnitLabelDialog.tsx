import { useEffect, useMemo, useState } from 'react';
import { LoaderCircle, Printer } from 'lucide-react';
import { Overlay } from '../../components';
import { readDevice, writeDevice } from '../../lib/browserStorage';
import { text } from '../../lib/format';
import { printTips } from '../products/ProductLabelDialog';
import {
  isLabelSize,
  labelGroups,
  labelLayouts,
  labelTestHtml,
  productLabelHtml,
} from '../products/barcodeLabels';
import type { LabelOptions, ProductLabelSize } from '../products/barcodeLabels';
import { labelPrices } from '../products/labelPrinting';
import { printHtml } from '../receivables/statement';
import { MAX_LABELS, labelCount, loadLabelGroups, markPrinted, unitLabelJobs } from './unitCodes';
import type { UnitLabelGroup, UnitLabelProduct } from './unitCodes';
import '../products/product-labels.css';
import './serials.css';

type Scope = 'not_printed' | 'in_stock';

function savedSize(): ProductLabelSize {
  const saved = readDevice('labelSize');
  return isLabelSize(saved) ? saved : 'xp80';
}

/**
 * V122: print unit labels, one per unit with its own code: the units given (one, or those selected), or for each
 * product either the units never printed or every unit in stock. Same sizes, price and dates as product labels; the
 * printed labels are recorded so "not yet printed" stays true.
 */
export function UnitLabelDialog({
  products: given,
  units: givenUnits,
  scope: initialScope = 'not_printed',
  onPrinted,
  onClose,
}: {
  products: UnitLabelProduct[];
  /** Exactly these units (one product); without them the dialog loads by scope. */
  units?: { id: string; code: string }[];
  scope?: Scope;
  onPrinted?: (count: number) => void;
  onClose: () => void;
}) {
  // The dialog keeps what it was opened with (callers pass new arrays on every render).
  const [products] = useState(given);
  const [units] = useState(givenUnits);
  const [scope, setScope] = useState<Scope>(initialScope);
  const [groups, setGroups] = useState<UnitLabelGroup[] | null>(
    units ? [{ item: products[0], units }] : null,
  );
  const [size, setSize] = useState<ProductLabelSize>(savedSize);
  const [showPrice, setShowPrice] = useState(true);
  const [packedOn, setPackedOn] = useState('');
  const [bestBefore, setBestBefore] = useState('');
  const [cutEach, setCutEach] = useState(false);
  const [prices, setPrices] = useState<Record<string, string>>({});
  const [error, setError] = useState('');
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const layout = labelLayouts[size];

  useEffect(() => {
    if (units) return;
    let live = true;
    setGroups(null);
    loadLabelGroups(products, scope)
      .then((found) => live && setGroups(found))
      .catch((err: Error) => live && setError(err.message));
    return () => {
      live = false;
    };
  }, [products, units, scope]);

  useEffect(() => {
    let live = true;
    void labelPrices(products.map((p) => ({ id: p.id, sku: p.sku, uom: p.uom ?? '' }))).then(
      (found) => live && setPrices((typed) => ({ ...found, ...typed })),
    );
    return () => {
      live = false;
    };
  }, [products]);

  const total = groups ? labelCount(groups) : 0;
  const jobs = useMemo(() => (groups ? unitLabelJobs(groups, prices) : []), [groups, prices]);
  const options: LabelOptions = {
    price: showPrice,
    packedOn: packedOn || undefined,
    bestBefore: bestBefore || undefined,
    cutEach: layout.kind === 'receipt' && cutEach,
  };

  function chooseSize(next: ProductLabelSize) {
    setSize(next);
    writeDevice('labelSize', next);
  }

  async function print() {
    if (!groups) return;
    setError('');
    setNote('');
    try {
      printHtml(productLabelHtml(jobs, size, options));
    } catch (err) {
      setError((err as Error).message);
      return;
    }
    setBusy(true);
    try {
      const done = await markPrinted(groups.flatMap((g) => g.units.map((u) => u.id)));
      setNote(`${done} label${done === 1 ? '' : 's'} sent to the printer and marked printed.`);
      onPrinted?.(done);
    } catch (err) {
      setError(`Printed, but not marked as printed: ${(err as Error).message}`);
    } finally {
      setBusy(false);
    }
  }

  const sheets = layout.kind === 'sheet' ? Math.ceil(total / (layout.cols * layout.rows)) : 0;
  return (
    <Overlay
      title="Print unit labels"
      subtitle={
        products.length === 1 ? `${products[0].sku} · ${products[0].name}` : `${products.length} products`
      }
      className="product-label-dialog"
      wide
      onClose={onClose}
    >
      <form
        onSubmit={(event) => {
          event.preventDefault();
          void print();
        }}
      >
        <div className="form-fields">
          {!units && (
            <label className="field full">
              <span>Which units</span>
              <select value={scope} onChange={(e) => setScope(e.target.value as Scope)}>
                <option value="not_printed">Units in stock whose label was never printed</option>
                <option value="in_stock">Every unit in stock (reprint all)</option>
              </select>
            </label>
          )}
          <label className="field full">
            <span>Printer and label size</span>
            <select value={size} onChange={(e) => isLabelSize(e.target.value) && chooseSize(e.target.value)}>
              {labelGroups.map((group) => (
                <optgroup key={group.label} label={group.label}>
                  {group.sizes.map((key) => (
                    <option value={key} key={key}>
                      {labelLayouts[key].name}
                    </option>
                  ))}
                </optgroup>
              ))}
            </select>
          </label>
          <label className="field label-check">
            <input type="checkbox" checked={showPrice} onChange={(e) => setShowPrice(e.target.checked)} />
            <span>Show the price (Rs.)</span>
          </label>
          {layout.kind === 'receipt' && (
            <label className="field label-check">
              <input type="checkbox" checked={cutEach} onChange={(e) => setCutEach(e.target.checked)} />
              <span>Cut after each label</span>
            </label>
          )}
          <label className="field">
            <span>
              Packed on <small>Optional</small>
            </span>
            <input type="date" value={packedOn} onChange={(e) => setPackedOn(e.target.value)} />
          </label>
          <label className="field">
            <span>
              Best before <small>Optional</small>
            </span>
            <input type="date" value={bestBefore} onChange={(e) => setBestBefore(e.target.value)} />
          </label>
        </div>

        <div className="label-lines" role="group" aria-label="Unit labels per product">
          <div className="label-line head" aria-hidden="true">
            <span>Product</span>
            <span>Price (Rs.)</span>
            <span>Labels</span>
          </div>
          {products.map((p) => {
            const count = groups?.find((g) => g.item.id === p.id)?.units.length;
            return (
              <div className="label-line" key={p.id}>
                <span className="label-product">
                  <strong>{p.name}</strong>
                  <small>{p.sku} · one label per unit, each with its own code</small>
                </span>
                <input
                  aria-label={`Price for ${p.name}`}
                  type="number"
                  inputMode="decimal"
                  min="0"
                  step="0.01"
                  placeholder="No price"
                  disabled={!showPrice}
                  value={prices[p.id] ?? ''}
                  onChange={(e) => setPrices((all) => ({ ...all, [p.id]: e.target.value }))}
                />
                <output aria-label={`Labels for ${p.name}`}>
                  {count === undefined ? <LoaderCircle className="spin" size={13} /> : count}
                </output>
              </div>
            );
          })}
        </div>

        <p className="label-summary" aria-live="polite">
          {groups === null && <LoaderCircle className="spin" size={13} aria-hidden="true" />}
          {groups === null ? 'Loading the units…' : `${total} label${total === 1 ? '' : 's'}`}
          {sheets ? ` on ${sheets} A4 sheet${sheets === 1 ? '' : 's'}` : ''}
          {total >= MAX_LABELS ? ` (at most ${MAX_LABELS} at a time)` : ''}
          {groups !== null && total === 0
            ? scope === 'not_printed'
              ? ' · every unit in stock already has its label printed'
              : ' · no units in stock with a code'
            : ''}
        </p>

        <details className="label-tips">
          <summary>Print setup tips</summary>
          <ul>
            {printTips(size).map((tip) => (
              <li key={tip}>{tip}</li>
            ))}
          </ul>
        </details>

        {note && (
          <p className="serial-feedback valid" role="status">
            {note}
          </p>
        )}
        {error && (
          <p className="form-error" role="alert">
            {error}
          </p>
        )}
        <div className="dialog-footer">
          <button type="button" className="button secondary" onClick={onClose}>
            Done
          </button>
          <button
            type="button"
            className="button secondary"
            onClick={() => {
              try {
                printHtml(labelTestHtml(size, { price: showPrice }));
              } catch (err) {
                setError((err as Error).message);
              }
            }}
          >
            Test print
          </button>
          <button type="submit" className="button primary" disabled={busy || total < 1}>
            {busy ? <LoaderCircle className="spin" size={15} /> : <Printer size={15} />} Print {total || ''}{' '}
            label
            {total === 1 ? '' : 's'}
          </button>
        </div>
      </form>
    </Overlay>
  );
}

/** A product row (or the item drawer's item) as a unit-label product. */
export const unitLabelProduct = (row: Record<string, unknown>): UnitLabelProduct => ({
  id: text(row.id),
  sku: text(row.sku),
  name: text(row.name),
  uom: text(row.uom),
});
