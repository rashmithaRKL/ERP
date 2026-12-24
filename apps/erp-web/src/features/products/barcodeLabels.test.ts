import { describe, expect, it } from 'vitest';
import JsBarcode from 'jsbarcode';
import { gtinValid } from '../pos/scanner';
import {
  DOT_MM,
  MAX_COPIES,
  MAX_LABELS,
  TEST_LABEL_BARCODE,
  barcodeBits,
  barcodeSvg,
  copiesFromStock,
  ean13CheckDigit,
  isStoreBarcode,
  labelDate,
  labelGroups,
  labelLayouts,
  labelRows,
  labelTestHtml,
  moduleWidth,
  newInternalBarcode,
  newStoreBarcode,
  productBarcodeFormat,
  productLabelHtml,
  uniqueStoreBarcode,
} from './barcodeLabels';
import type { LabelJob, LabelOptions, ProductLabelSize } from './barcodeLabels';

const cake = (patch: Partial<LabelJob> = {}): LabelJob => ({
  barcode: '2900000000001',
  name: 'Chocolate fudge cake slice',
  sku: 'CHOC-CAKE-7Q2K',
  unit: 'pcs',
  price: 450,
  copies: 1,
  ...patch,
});
const count = (html: string, needle: string) => html.split(needle).length - 1;
const sizes = Object.keys(labelLayouts) as ProductLabelSize[];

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

describe('in-store EAN-13 barcodes', () => {
  it('computes the EAN-13 check digit', () => {
    expect(ean13CheckDigit('590123412345')).toBe(7);
    expect(ean13CheckDigit('400638133393')).toBe(1);
    expect(ean13CheckDigit('290000000000')).toBe(1);
    expect(() => ean13CheckDigit('12345')).toThrow();
  });

  it('makes 29-prefixed codes with a valid check digit that print as EAN-13', () => {
    expect(newStoreBarcode(() => 0)).toBe('2900000000001');
    for (let i = 0; i < 200; i++) {
      const code = newStoreBarcode();
      expect(code).toMatch(/^29\d{11}$/);
      expect(gtinValid(code)).toBe(true);
      expect(isStoreBarcode(code)).toBe(true);
      expect(productBarcodeFormat(code)).toBe('EAN13');
    }
    expect(isStoreBarcode('2900000000002')).toBe(false);
    expect(isStoreBarcode('4006381333931')).toBe(false);
  });

  it('retries on a clash with an existing barcode and gives up after a few tries', async () => {
    const codes = ['2900000000001', '2900000000018', '2900000000025'];
    const asked: string[] = [];
    const free = await uniqueStoreBarcode(
      async (code) => {
        asked.push(code);
        return code === '2900000000025';
      },
      { make: () => codes.shift()! },
    );
    expect(free).toBe('2900000000025');
    expect(asked).toEqual(['2900000000001', '2900000000018', '2900000000025']);
    await expect(uniqueStoreBarcode(async () => false, { attempts: 3 })).rejects.toThrow(/free barcode/);
  });

  it('never hands out the same code twice in one batch', async () => {
    const taken = new Set(['2900000000001']);
    const made = ['2900000000001', '2900000000018'];
    const code = await uniqueStoreBarcode(async () => true, { make: () => made.shift()!, taken });
    expect(code).toBe('2900000000018');
    expect(taken.has('2900000000018')).toBe(true);
  });
});

describe('printable bars at 203 dpi', () => {
  it('encodes EAN-13 as 95 modules and the older DL codes as Code128', () => {
    expect(barcodeBits('2900000000001')).toHaveLength(95);
    expect(barcodeBits('DL0A1B2C3D4E5F')).toMatch(/^[01]{100,}$/);
  });

  it('snaps the module width to whole printer dots and refuses bars thinner than two dots', () => {
    expect(moduleWidth(117, 35.6)).toBe(0.25);
    expect(moduleWidth(117, 47)).toBe(0.375);
    expect(moduleWidth(117, 200)).toBe(0.5);
    expect(moduleWidth(211, 35.6)).toBe(0);
    for (const width of [30, 40, 55, 68]) expect((moduleWidth(117, width) / DOT_MM) % 1).toBe(0);
  });

  it('draws black bars on white with quiet zones and crisp edges', () => {
    const svg = barcodeSvg('2900000000001', 35.6, 9);
    expect(svg).toContain('width="29.25mm"'); // (95 + 2 × 11 quiet modules) × 0.25 mm
    expect(svg).toContain('height="9mm"');
    expect(svg).toContain('shape-rendering="crispEdges"');
    expect(svg).toContain('<rect width="117" height="1" fill="#fff"/>');
    expect(svg).toMatch(/<rect x="11" /); // the first guard bar after the left quiet zone
    expect(count(svg, '<rect x=')).toBe(30); // EAN-13 has 30 bars
    expect(() => barcodeSvg('DL0A1B2C3D4E5F', 35.6, 9, '38 × 25 mm label')).toThrow(
      /too long for 38 × 25 mm label.*EAN-13/,
    );
  });
});

describe('label layouts', () => {
  it('offers the common roll sizes, the XP-80A and two A4 sheets', () => {
    expect(labelGroups.flatMap((g) => g.sizes).sort()).toEqual([...sizes].sort());
    expect(sizes).toEqual(
      expect.arrayContaining([
        '38x25',
        '40x30',
        '50x25',
        '50x30',
        '60x40',
        '100x50',
        'xp80',
        'a4-24',
        'a4-40',
      ]),
    );
    const sheet24 = labelLayouts['a4-24'];
    const sheet40 = labelLayouts['a4-40'];
    if (sheet24.kind !== 'sheet' || sheet40.kind !== 'sheet') throw new Error('sheets');
    expect(sheet24.cols * sheet24.rows).toBe(24);
    expect(sheet40.cols * sheet40.rows).toBe(40);
    // The grid plus its margins fits on A4 (210 × 297 mm).
    for (const s of [sheet24, sheet40]) {
      expect(2 * s.left + s.cols * s.width).toBeLessThanOrEqual(210);
      expect(2 * s.top + s.rows * s.height).toBeLessThanOrEqual(297);
    }
    expect(labelLayouts.xp80).toMatchObject({ kind: 'receipt', width: 72 });
  });

  it('prints a scannable label in every size, with and without price and dates', () => {
    for (const size of sizes) {
      const html = productLabelHtml([cake({ copies: 2 })], size, {
        price: true,
        packedOn: '2026-12-24',
        bestBefore: '2026-12-27',
      });
      expect(count(html, '<section class="label">')).toBe(2);
      expect(html).toContain('2900000000001');
      expect(html).toContain('Rs. 450.00');
      expect(html).toContain('CHOC-CAKE-7Q2K');
      expect(
        labelRows(labelLayouts[size], { price: true, packedOn: '2026-12-24' }).bars,
      ).toBeGreaterThanOrEqual(5);
      expect(() => labelTestHtml(size)).not.toThrow();
    }
  });

  it('sizes the page of a roll label to the label with zero margins', () => {
    const html = productLabelHtml([cake()], '38x25', { price: true });
    expect(html).toContain('@page { size: 38mm 25mm; margin: 0; }');
    expect(html).toContain('.label { width: 38mm; height: 25mm;');
    expect(html).toContain('break-after: page');
    expect(productLabelHtml([cake()], '100x50', { price: true })).toContain('size: 100mm 50mm');
  });

  it('stacks labels 72 mm wide for the XP-80A, with cut lines or a cut per label and a final feed', () => {
    const stacked = productLabelHtml([cake({ copies: 3 })], 'xp80', { price: true });
    expect(stacked).toContain('@page { margin: 0; }');
    expect(stacked).toContain('width: 72mm;');
    expect(count(stacked, '<div class="cut"></div>')).toBe(2);
    expect(stacked).toContain('<div class="feed"></div>');
    expect(stacked).not.toContain('.label { break-after: page; }');
    const cut = productLabelHtml([cake({ copies: 3 })], 'xp80', { price: true, cutEach: true });
    expect(count(cut, '<div class="cut"></div>')).toBe(0);
    expect(cut).toContain('.label { break-after: page; }');
  });

  it('fills A4 sheets in a grid and starts a new sheet when one is full', () => {
    const html = productLabelHtml([cake({ copies: 20 }), cake({ name: 'Butter cake', copies: 5 })], 'a4-24', {
      price: true,
    });
    expect(html).toContain('@page { size: A4; margin: 0; }');
    expect(html).toContain('grid-template-columns: repeat(3, 70mm)');
    expect(html).toContain('grid-auto-rows: 37mm');
    expect(count(html, '<div class="sheet">')).toBe(2);
    expect(count(html, '<section class="label">')).toBe(25);
    const forty = productLabelHtml([cake({ copies: 40 })], 'a4-40', { price: false });
    expect(forty).toContain('grid-template-columns: repeat(4, 48.5mm)');
    expect(forty).toContain('padding: 21.5mm 0 0 8mm');
    expect(count(forty, '<div class="sheet">')).toBe(1);
  });

  it('shows the price only when asked and known', () => {
    expect(productLabelHtml([cake({ price: 1250 })], '50x30', { price: true })).toContain('Rs. 1,250.00');
    expect(productLabelHtml([cake()], '50x30', { price: false })).not.toContain('Rs.');
    expect(productLabelHtml([cake({ price: null })], '50x30', { price: true })).not.toContain('Rs.');
    expect(productLabelHtml([cake({ price: '' })], '50x30', { price: true })).not.toContain('Rs.');
  });

  it('prints packed and best-before dates, shorter on narrow labels', () => {
    const wide = productLabelHtml([cake()], '50x30', {
      price: true,
      packedOn: '2026-12-24',
      bestBefore: '2026-12-27',
    });
    expect(wide).toContain('Packed 24/12/2026 · Best before 27/12/2026');
    const narrow = productLabelHtml([cake()], '38x25', { price: true, bestBefore: '2026-12-27' });
    expect(narrow).toContain('Best before 27/12/26');
    expect(narrow).not.toContain('Packed');
    expect(productLabelHtml([cake()], '50x30', { price: true })).not.toContain('class="dates"');
    expect(labelDate('24/12/2026')).toBe('');
  });

  it('escapes and shortens the product name', () => {
    const html = productLabelHtml([cake({ name: `<b>Cake</b> ${'x'.repeat(200)}` })], '60x40', {
      price: true,
    });
    expect(html).toContain('&lt;b&gt;Cake&lt;/b&gt;');
    expect(html).not.toContain('x'.repeat(100));
  });

  it('enforces copy limits, needs a barcode and keeps the dates in order', () => {
    const print =
      (jobs: LabelJob[], options: LabelOptions = { price: true }) =>
      () =>
        productLabelHtml(jobs, '50x30', options);
    expect(print([cake({ copies: 0 })])).toThrow('Enter at least one label to print.');
    expect(print([cake({ copies: MAX_COPIES + 1 })])).toThrow(`Enter 0 to ${MAX_COPIES} labels`);
    expect(print([cake({ copies: 1.5 })])).toThrow(`Enter 0 to ${MAX_COPIES} labels`);
    expect(print(Array.from({ length: 5 }, () => cake({ copies: MAX_COPIES })))).toThrow(
      `Print at most ${MAX_LABELS} labels`,
    );
    expect(print([cake({ barcode: '', copies: 1 })])).toThrow('has no barcode yet');
    expect(print([cake({ barcode: '', copies: 0 }), cake({ copies: 1 })])).not.toThrow();
    expect(print([cake()], { price: true, packedOn: '2026-12-24', bestBefore: '2026-12-20' })).toThrow(
      'best-before date cannot be before',
    );
  });

  it('takes the copies from stock: whole units, none below zero, capped', () => {
    expect(copiesFromStock(12.7)).toBe(12);
    expect(copiesFromStock('8')).toBe(8);
    expect(copiesFromStock(-3)).toBe(0);
    expect(copiesFromStock(undefined)).toBe(0);
    expect(copiesFromStock(99999)).toBe(MAX_COPIES);
  });

  it('prints a test label with a valid store code that belongs to no product', () => {
    expect(isStoreBarcode(TEST_LABEL_BARCODE)).toBe(true);
    expect(labelTestHtml('xp80')).toContain('Test label');
  });
});
