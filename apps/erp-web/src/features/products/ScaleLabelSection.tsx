import { useState } from 'react';
import type { FormEvent } from 'react';
import { ScanBarcode, Trash2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { selectField } from '../../components';
import { request } from '../../lib/api';
import { fmt, text } from '../../lib/format';
import { readItemBarcode } from './itemMaster';
import type { ItemDetail } from './itemMaster';

export function ScaleLabelSection({ data, editable }: { data: ItemDetail; editable: boolean }) {
  const { busy, mutate, openForm } = useWorkspace();
  const [barcode, setBarcode] = useState('');
  const [preview, setPreview] = useState('');
  const [error, setError] = useState('');
  const [checking, setChecking] = useState(false);
  const { item, scaleLabel } = data;
  const path = `/items/${item.id}/scale-label`;
  const baseUnit = text(item.uom);

  function configure() {
    const precision = Math.min(5, data.units.find((unit) => unit.source === 'BASE')?.decimals ?? 0);
    openForm({
      title: 'Scale label setup',
      description: `Match your scale’s 13-digit label format. The prefix is followed by five weight digits in ${baseUnit} and one check digit.`,
      submit: 'Save scale label',
      fields: [
        {
          name: 'prefix',
          label: 'Seven-digit label prefix',
          defaultValue: scaleLabel?.prefix,
          hint: 'Copy the first seven digits from the scale label. The first digit must be 2.',
        },
        selectField(
          'decimalPlaces',
          'Weight decimal places',
          Array.from({ length: precision + 1 }, (_, digits) => ({
            value: String(digits),
            label: String(digits),
          })),
          String(scaleLabel?.decimal_places ?? Math.min(3, precision)),
        ),
      ],
      run: (values, key) =>
        request(path, { prefix: values.prefix.trim(), decimalPlaces: Number(values.decimalPlaces) }, key),
    });
  }

  async function testLabel(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const code = barcode.trim();
    if (!code || checking) return;
    setPreview('');
    setError('');
    setChecking(true);
    try {
      const match = await readItemBarcode(code);
      if (match.item.id !== item.id || match.barcodeType !== 'SCALE_WEIGHT') {
        setError('This barcode did not resolve as a scale label for this item.');
      } else {
        setPreview(`One scan adds ${fmt(match.quantity, 6)} ${match.unit} of ${text(item.sku)}.`);
      }
    } catch (problem) {
      setError((problem as Error).message);
    } finally {
      setChecking(false);
    }
  }

  return (
    <div className="drawer-section">
      <h3>
        <span>Scale labels</span>
        {editable && (
          <button className="button secondary small" onClick={configure} disabled={busy}>
            {scaleLabel ? 'Edit scale label' : 'Set up scale label'}
          </button>
        )}
      </h3>
      <div className="panel-inline">
        {scaleLabel ? (
          <>
            <p>
              Prefix <span className="barcode-code">{scaleLabel.prefix}</span> · {scaleLabel.decimal_places}{' '}
              decimal places · {scaleLabel.unit_code}
            </p>
            <form onSubmit={testLabel}>
              <label className="field">
                <span>Test a printed label</span>
                <input
                  inputMode="numeric"
                  value={barcode}
                  onChange={(event) => {
                    setBarcode(event.target.value);
                    setPreview('');
                    setError('');
                  }}
                  maxLength={13}
                  disabled={checking}
                />
              </label>
              <button className="button secondary small" disabled={checking || !barcode.trim()}>
                <ScanBarcode size={14} />
                {checking ? 'Checking label…' : 'Check label'}
              </button>
            </form>
            {preview && <p role="status">{preview}</p>}
            {error && (
              <p className="form-error" role="alert">
                {error}
              </p>
            )}
            {editable && (
              <button
                className="button secondary small"
                disabled={busy}
                onClick={() => mutate(`${path}/remove`)}
              >
                <Trash2 size={14} />
                Remove scale label
              </button>
            )}
          </>
        ) : (
          <p>Set up the prefix and weight precision used by your label-printing scale.</p>
        )}
      </div>
    </div>
  );
}
