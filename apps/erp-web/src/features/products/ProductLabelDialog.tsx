import { useState } from 'react';
import { Printer } from 'lucide-react';
import { Overlay } from '../../components';
import { printHtml } from '../receivables/statement';
import { productLabelHtml, productLabelSizes } from './barcodeLabels';
import type { ProductLabelSize } from './barcodeLabels';

export function ProductLabelDialog({
  label,
  onClose,
}: {
  label: { barcode: string; name: string; sku: string; unit: string };
  onClose: () => void;
}) {
  const [error, setError] = useState('');
  return (
    <Overlay title="Print product labels" subtitle={label.name} onClose={onClose}>
      <form
        onSubmit={(event) => {
          event.preventDefault();
          const data = new FormData(event.currentTarget);
          try {
            printHtml(
              productLabelHtml(label, data.get('size') as ProductLabelSize, Number(data.get('copies'))),
            );
            setError('');
          } catch (err) {
            setError((err as Error).message);
          }
        }}
      >
        <div className="form-fields">
          <p className="field full">
            Barcode <strong className="barcode-code">{label.barcode}</strong>
          </p>
          <label className="field">
            <span>Label stock</span>
            <select name="size" defaultValue="60x40">
              {Object.entries(productLabelSizes).map(([key, [width, height]]) => (
                <option value={key} key={key}>
                  {width} × {height} mm
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>Copies</span>
            <input name="copies" type="number" min="1" max="100" defaultValue="1" required />
          </label>
          <p className="field full">
            In the print dialog, select your label printer, match the stock size and use actual size.
          </p>
          {error && (
            <p className="form-error" role="alert">
              {error}
            </p>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" onClick={onClose}>
            Done
          </button>
          <button type="submit" className="button primary">
            <Printer size={15} /> Print labels
          </button>
        </div>
      </form>
    </Overlay>
  );
}
