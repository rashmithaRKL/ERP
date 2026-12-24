import { useEffect, useMemo, useState } from 'react';
import { LoaderCircle, Printer } from 'lucide-react';
import { Overlay } from '../../components';
import { text } from '../../lib/format';
import { printHtml } from '../receivables/statement';
import {
  MAX_COPIES,
  copiesFromStock,
  isLabelSize,
  labelGroups,
  labelLayouts,
  labelTestHtml,
  productLabelHtml,
} from './barcodeLabels';
import type { LabelJob, LabelOptions, ProductLabelSize } from './barcodeLabels';
import { labelJobs, labelPrices } from './labelPrinting';
import './product-labels.css';

/** A product whose labels the dialog prints. `barcode` '' = none yet (skipped). */
export type LabelItem = {
  id: string;
  barcode: string;
  name: string;
  sku: string;
  unit?: string;
  uom?: string;
  /** Available stock, for "copies = current stock". */
  available?: unknown;
  /** A till price already known (typed prices win). */
  price?: string | null;
};

const SIZE_KEY = 'dex-label-size';
const DEFAULT_SIZE: ProductLabelSize = 'xp80';

function savedSize(): ProductLabelSize {
  try {
    const saved = localStorage.getItem(SIZE_KEY);
    return isLabelSize(saved) ? saved : DEFAULT_SIZE;
  } catch {
    return DEFAULT_SIZE;
  }
}

/** What to set in the browser's print dialog for the chosen size. */
export function printTips(size: ProductLabelSize): string[] {
  const layout = labelLayouts[size];
  const common = 'Margins: None. Scale: 100 (or "Actual size"), not "Fit to page". Headers and footers: off.';
  if (layout.kind === 'receipt')
    return [
      'Printer: your 80 mm receipt printer (Xprinter XP-80A).',
      'Paper size: 80 mm roll, for example "80(72.1) x 210 mm" in the Xprinter driver.',
      common,
      'Plain receipt paper prints labels to cut with scissors; 80 mm sticker (label) rolls print peel-off stickers.',
      'Tick "Cut after each label" if the driver is set to cut at the end of every page.',
    ];
  if (layout.kind === 'sheet')
    return [
      'Printer: your office (A4) printer, with the sticker sheet loaded the right way up.',
      'Paper size: A4.',
      common,
      'Print one sheet on plain paper first and hold it against a sticker sheet to check the alignment.',
    ];
  return [
    `Printer: your label printer (for example Xprinter XP-365B or XP-420B), loaded with ${layout.width} × ${layout.height} mm labels.`,
    `Paper size: ${layout.width} × ${layout.height} mm (add it in the printer driver's paper sizes if it is missing).`,
    common,
    'A receipt printer like the XP-80A cannot print separate sticker labels; choose "80 mm receipt printer" for it.',
  ];
}

/**
 * Print barcode labels for one product (the item drawer) or many (Products list selection): a standard label size,
 * the price, packed and best-before dates for fresh goods, copies per product or one per item in stock, a test label
 * and the print-setup tips for the client's printer.
 */
export function ProductLabelDialog({ items: given, onClose }: { items: LabelItem[]; onClose: () => void }) {
  const [items] = useState(given);
  const [size, setSize] = useState<ProductLabelSize>(savedSize);
  const [showPrice, setShowPrice] = useState(true);
  const [packedOn, setPackedOn] = useState('');
  const [bestBefore, setBestBefore] = useState('');
  const [cutEach, setCutEach] = useState(false);
  const [fromStock, setFromStock] = useState(false);
  const [copies, setCopies] = useState<Record<string, string>>(() =>
    Object.fromEntries(items.map((item) => [item.id, item.barcode ? '1' : '0'])),
  );
  const [prices, setPrices] = useState<Record<string, string>>(() =>
    Object.fromEntries(items.filter((i) => i.price).map((i) => [i.id, text(i.price)])),
  );
  const [loadingPrices, setLoadingPrices] = useState(true);
  const [error, setError] = useState('');
  const layout = labelLayouts[size];

  useEffect(() => {
    let live = true;
    void labelPrices(items.map((i) => ({ id: i.id, sku: i.sku, uom: i.uom ?? i.unit ?? '' })))
      .then((found) => {
        if (live) setPrices((typed) => ({ ...found, ...typed }));
      })
      .finally(() => {
        if (live) setLoadingPrices(false);
      });
    return () => {
      live = false;
    };
  }, [items]);

  const missing = items.filter((i) => !i.barcode);
  const jobs: LabelJob[] = useMemo(
    () =>
      labelJobs(
        items.map((item) => ({
          id: item.id,
          name: item.name,
          sku: item.sku,
          uom: item.unit,
          label_barcode: item.barcode,
          copies: item.barcode ? Number(copies[item.id] || 0) : 0,
        })),
        prices,
      ),
    [items, prices, copies],
  );
  const total = jobs.reduce((sum, job) => sum + (Number.isInteger(job.copies) ? job.copies : 0), 0);
  const sheets = layout.kind === 'sheet' ? Math.ceil(total / (layout.cols * layout.rows)) : 0;
  const options: LabelOptions = {
    price: showPrice,
    packedOn: packedOn || undefined,
    bestBefore: bestBefore || undefined,
    cutEach: layout.kind === 'receipt' && cutEach,
  };

  function chooseSize(next: ProductLabelSize) {
    setSize(next);
    try {
      localStorage.setItem(SIZE_KEY, next);
    } catch {
      // Private mode: the size is simply not remembered.
    }
  }

  function applyStock(on: boolean) {
    setFromStock(on);
    setCopies(
      Object.fromEntries(
        items.map((item) => [item.id, item.barcode ? String(on ? copiesFromStock(item.available) : 1) : '0']),
      ),
    );
  }

  function print(html: () => string) {
    try {
      printHtml(html());
      setError('');
    } catch (err) {
      setError((err as Error).message);
    }
  }

  return (
    <Overlay
      title="Print barcode labels"
      subtitle={items.length === 1 ? items[0].name : `${items.length} products`}
      className="product-label-dialog"
      wide
      onClose={onClose}
    >
      <form
        onSubmit={(event) => {
          event.preventDefault();
          print(() => productLabelHtml(jobs, size, options));
        }}
      >
        <div className="form-fields">
          <label className="field full">
            <span>Printer and label size</span>
            <select
              name="size"
              value={size}
              onChange={(e) => isLabelSize(e.target.value) && chooseSize(e.target.value)}
            >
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
          <label className="field label-check">
            <input type="checkbox" checked={fromStock} onChange={(e) => applyStock(e.target.checked)} />
            <span>One label per item in stock</span>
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

        <div className="label-lines" role="group" aria-label="Labels per product">
          <div className="label-line head" aria-hidden="true">
            <span>Product</span>
            <span>Price (Rs.)</span>
            <span>Labels</span>
          </div>
          {items.map((item) => (
            <div className="label-line" key={item.id}>
              <span className="label-product">
                <strong>{item.name}</strong>
                <small>
                  {item.sku} ·{' '}
                  {item.barcode ? (
                    <span className="barcode-code">{item.barcode}</span>
                  ) : (
                    <em>No barcode: skipped</em>
                  )}
                </small>
              </span>
              <input
                aria-label={`Price for ${item.name}`}
                type="number"
                inputMode="decimal"
                min="0"
                step="0.01"
                placeholder={loadingPrices ? '…' : 'No price'}
                disabled={!showPrice}
                value={prices[item.id] ?? ''}
                onChange={(e) => setPrices((p) => ({ ...p, [item.id]: e.target.value }))}
              />
              <input
                aria-label={`Labels for ${item.name}`}
                type="number"
                inputMode="numeric"
                min="0"
                max={MAX_COPIES}
                step="1"
                disabled={!item.barcode}
                value={copies[item.id] ?? '0'}
                onChange={(e) => setCopies((c) => ({ ...c, [item.id]: e.target.value }))}
              />
            </div>
          ))}
        </div>

        <p className="label-summary" aria-live="polite">
          {loadingPrices && <LoaderCircle className="spin" size={13} aria-hidden="true" />}
          {total} label{total === 1 ? '' : 's'}
          {sheets ? ` on ${sheets} A4 sheet${sheets === 1 ? '' : 's'}` : ''}
          {missing.length > 0 &&
            ` · ${missing.length} product${missing.length === 1 ? ' has' : 's have'} no barcode: generate one first`}
        </p>

        <details className="label-tips">
          <summary>Print setup tips</summary>
          <ul>
            {printTips(size).map((tip) => (
              <li key={tip}>{tip}</li>
            ))}
          </ul>
        </details>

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
            onClick={() => print(() => labelTestHtml(size, { price: showPrice }))}
          >
            Test print
          </button>
          <button type="submit" className="button primary" disabled={total < 1}>
            <Printer size={15} /> Print {total > 0 ? total : ''} label{total === 1 ? '' : 's'}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
