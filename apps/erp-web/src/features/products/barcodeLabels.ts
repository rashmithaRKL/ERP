import JsBarcode from 'jsbarcode';
import { escapeHtml } from '../receivables/statement';

export const productLabelSizes = {
  '50x30': [50, 30],
  '60x40': [60, 40],
  '100x50': [100, 50],
} as const;

export type ProductLabelSize = keyof typeof productLabelSizes;

export function newInternalBarcode() {
  const bytes = crypto.getRandomValues(new Uint8Array(6));
  return (
    'DL' +
    Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0'))
      .join('')
      .toUpperCase()
  );
}

export function productBarcodeFormat(value: string) {
  const format = ({ 8: 'EAN8', 12: 'UPC', 13: 'EAN13' } as const)[value.length as 8 | 12 | 13];
  if (!format || !/^\d+$/.test(value)) return 'CODE128';
  const total = [...value]
    .reverse()
    .reduce((sum, digit, index) => sum + Number(digit) * (index % 2 ? 3 : 1), 0);
  return total % 10 === 0 ? format : 'CODE128';
}

export function productLabelHtml(
  label: { barcode: string; name: string; sku: string; unit: string },
  size: ProductLabelSize,
  copies: number,
) {
  const [width, height] = productLabelSizes[size];
  if (!Number.isInteger(copies) || copies < 1 || copies > 100) throw new Error('Enter 1 to 100 labels.');
  const barcode = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  JsBarcode(barcode, label.barcode, {
    format: productBarcodeFormat(label.barcode),
    displayValue: false,
    width: 1,
    height: 30,
    margin: 0,
    marginLeft: 12,
    marginRight: 12,
  });
  const modules = Number.parseInt(barcode.getAttribute('width') ?? '', 10);
  const printWidth = width - 4;
  if (!modules || printWidth / modules < 0.24) {
    throw new Error(
      'This barcode needs wider label stock. Choose a larger size or generate a shorter internal code.',
    );
  }
  barcode.setAttribute('width', `${printWidth}mm`);
  barcode.setAttribute('height', '12mm');
  barcode.setAttribute('preserveAspectRatio', 'none');
  const copy = `<section><strong>${escapeHtml(label.name)}</strong>
<p>${escapeHtml([label.sku, label.unit].filter(Boolean).join(' · '))}</p>
${barcode.outerHTML}<code>${escapeHtml(label.barcode)}</code></section>`;
  return `<!doctype html><html><head><meta charset="utf-8"><title>Product barcode labels</title><style>
@page { size: ${width}mm ${height}mm; margin: 0; }
* { box-sizing: border-box; }
body { margin: 0; font: 9pt/1.2 system-ui, sans-serif; color: #000; }
section { width: ${width}mm; height: ${height}mm; padding: 2mm; break-after: page; overflow: hidden; text-align: center; }
section:last-child { break-after: auto; }
strong, p { display: block; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; margin: 0 0 1mm; }
svg { display: block; }
code { display: block; font-size: 8pt; overflow-wrap: anywhere; }
</style></head><body>${copy.repeat(copies)}</body></html>`;
}
