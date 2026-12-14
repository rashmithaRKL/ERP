import { describe, expect, it } from 'vitest';
import JsBarcode from 'jsbarcode';
import { newInternalBarcode, productBarcodeFormat } from './barcodeLabels';

describe('store barcode labels', () => {
  it('keeps retail barcode formats when their check digits are valid', () => {
    expect(productBarcodeFormat('5901234123457')).toBe('EAN13');
    expect(productBarcodeFormat('036000291452')).toBe('UPC');
    expect(productBarcodeFormat('96385074')).toBe('EAN8');
    expect(productBarcodeFormat('5901234123450')).toBe('CODE128');
  });

  it('generates a compact internal code accepted by the barcode encoder', () => {
    const code = newInternalBarcode();
    expect(code).toMatch(/^DL[A-F0-9]{12}$/);
    expect(productBarcodeFormat(code)).toBe('CODE128');
    const print = { encodings: [] as { data: string }[] };
    JsBarcode(print, code, { format: productBarcodeFormat(code) });
    expect(print.encodings[0]?.data).toMatch(/^[01]+$/);
  });
});
