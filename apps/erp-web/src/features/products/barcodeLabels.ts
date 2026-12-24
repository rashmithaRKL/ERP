import JsBarcode from 'jsbarcode';
import { posAmount } from '../pos/money';
import { escapeHtml } from '../receivables/statement';

/**
 * Product barcodes and printable labels. New codes are in-store EAN-13 (`29` + 10 random digits + check digit): GS1
 * keeps prefixes 20–29 for a store's own use, and EAN-13 scans on every 1D or 2D scanner. Older `DL…` Code128 codes
 * keep working. Labels print in the common roll sizes, on an 80 mm receipt printer (Xprinter XP-80A: 72 mm printable at
 * 203 dpi) and on A4 sticker sheets; bars are drawn as SVG rectangles snapped to whole 203 dpi dots (0.125 mm), black
 * on white with quiet zones, so a thermal or office printer reproduces them without blurring.
 */

// ------------------------------------------------------------------ barcodes

/** The older internal code: `DL` + 12 hex digits, printed as Code128. Kept for existing products. */
export function newInternalBarcode() {
  const bytes = crypto.getRandomValues(new Uint8Array(6));
  return (
    'DL' +
    Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0'))
      .join('')
      .toUpperCase()
  );
}

/** GS1 "restricted circulation" prefix used for the store's own EAN-13 codes. */
export const STORE_BARCODE_PREFIX = '29';

/** The EAN-13 check digit of 12 digits. */
export function ean13CheckDigit(body: string): number {
  if (!/^\d{12}$/.test(body)) throw new Error('An EAN-13 body has 12 digits.');
  const sum = [...body].reduce((total, digit, i) => total + Number(digit) * (i % 2 ? 3 : 1), 0);
  return (10 - (sum % 10)) % 10;
}

const randomDigit = () => crypto.getRandomValues(new Uint8Array(1))[0] % 10;

/** A new in-store EAN-13: `29`, ten random digits and the check digit. */
export function newStoreBarcode(digit: () => number = randomDigit): string {
  const body = STORE_BARCODE_PREFIX + Array.from({ length: 10 }, () => String(digit() % 10)).join('');
  return body + ean13CheckDigit(body);
}

/** Whether `code` is one of the store's own EAN-13 codes (prefix 20–29, valid check digit). */
export const isStoreBarcode = (code: string) =>
  /^2\d{12}$/.test(code) && ean13CheckDigit(code.slice(0, 12)) === Number(code[12]);

/**
 * A store barcode that nobody uses yet: `isFree` asks the server (the item barcode lookup), and a clash draws a new
 * code, up to `attempts` times. `taken` holds codes already handed out in this batch.
 */
export async function uniqueStoreBarcode(
  isFree: (code: string) => Promise<boolean>,
  {
    make = newStoreBarcode,
    attempts = 5,
    taken,
  }: { make?: () => string; attempts?: number; taken?: Set<string> } = {},
): Promise<string> {
  for (let i = 0; i < attempts; i++) {
    const code = make();
    if (taken?.has(code)) continue;
    if (await isFree(code)) {
      taken?.add(code);
      return code;
    }
  }
  throw new Error('Could not find a free barcode. Try again.');
}

export function productBarcodeFormat(value: string) {
  const format = ({ 8: 'EAN8', 12: 'UPC', 13: 'EAN13' } as const)[value.length as 8 | 12 | 13];
  if (!format || !/^\d+$/.test(value)) return 'CODE128';
  const total = [...value]
    .reverse()
    .reduce((sum, digit, index) => sum + Number(digit) * (index % 2 ? 3 : 1), 0);
  return total % 10 === 0 ? format : 'CODE128';
}

/** The bar pattern of `code` (`1` = a dark module), in the format `productBarcodeFormat` picks. */
export function barcodeBits(code: string): string {
  const target: { encodings?: { data: string }[] } = {};
  try {
    JsBarcode(target, code, { format: productBarcodeFormat(code), flat: true });
  } catch {
    throw new Error(`Barcode ${code} cannot be printed. Use letters, digits and common symbols only.`);
  }
  const bits = (target.encodings ?? []).map((e) => e.data).join('');
  if (!/^[01]+$/.test(bits)) throw new Error(`Barcode ${code} cannot be printed.`);
  return bits;
}

/** One printer dot at 203 dpi, in millimetres (module widths are whole multiples of it). */
export const DOT_MM = 0.125;
/** Thinnest bar a 203 dpi thermal printer reproduces reliably: two dots. */
export const MIN_MODULE_MM = 0.25;
const MAX_MODULE_MM = 0.5;
/** Quiet zone on each side, in modules (EAN needs 11/7, Code128 10). */
export const QUIET_MODULES = 11;

const mm = (value: number) => `${Number(value.toFixed(3))}mm`;

/** Module width for `modules` modules (quiet zones included) in `width` mm: whole dots, or 0 when it is too narrow. */
export function moduleWidth(modules: number, width: number): number {
  const fit = Math.floor(width / modules / DOT_MM) * DOT_MM;
  return fit < MIN_MODULE_MM ? 0 : Math.min(MAX_MODULE_MM, fit);
}

/** The barcode as an SVG of `height` mm, at most `width` mm wide; throws when the label is too narrow for it. */
export function barcodeSvg(code: string, width: number, height: number, where = 'this label'): string {
  const bits = barcodeBits(code);
  const total = bits.length + 2 * QUIET_MODULES;
  const module = moduleWidth(total, width);
  if (!module)
    throw new Error(
      `Barcode ${code} is too long for ${where}. Choose a wider label, or generate a new EAN-13 barcode for this product.`,
    );
  let rects = '';
  for (let i = 0; i < bits.length;) {
    if (bits[i] !== '1') {
      i++;
      continue;
    }
    let end = i;
    while (bits[end] === '1') end++;
    rects += `<rect x="${i + QUIET_MODULES}" width="${end - i}" height="1"/>`;
    i = end;
  }
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${mm(total * module)}" height="${mm(height)}" viewBox="0 0 ${total} 1" preserveAspectRatio="none" shape-rendering="crispEdges" role="img" aria-label="Barcode ${escapeHtml(code)}"><rect width="${total}" height="1" fill="#fff"/><g fill="#000">${rects}</g></svg>`;
}

// ------------------------------------------------------------------ label layouts

export type LabelLayout =
  /** One label per page on a label printer's roll. */
  | { kind: 'roll'; width: number; height: number; name: string }
  /** Labels stacked down 80 mm receipt paper, 72 mm printable (Xprinter XP-80A). */
  | { kind: 'receipt'; width: number; height: number; name: string }
  /** A grid of labels on an A4 sticker sheet for an office printer. */
  | {
      kind: 'sheet';
      width: number;
      height: number;
      cols: number;
      rows: number;
      top: number;
      left: number;
      name: string;
    };

export type ProductLabelSize =
  '38x25' | '40x30' | '50x25' | '50x30' | '60x40' | '100x50' | 'xp80' | 'a4-24' | 'a4-40';

const roll = (width: number, height: number): LabelLayout => ({
  kind: 'roll',
  width,
  height,
  name: `${width} × ${height} mm label`,
});

export const labelLayouts: Record<ProductLabelSize, LabelLayout> = {
  '38x25': roll(38, 25),
  '40x30': roll(40, 30),
  '50x25': roll(50, 25),
  '50x30': roll(50, 30),
  '60x40': roll(60, 40),
  '100x50': roll(100, 50),
  xp80: { kind: 'receipt', width: 72, height: 38, name: '80 mm receipt printer (XP-80A), 72 × 38 mm labels' },
  'a4-24': {
    kind: 'sheet',
    width: 70,
    height: 37,
    cols: 3,
    rows: 8,
    top: 0.5,
    left: 0,
    name: 'A4 sticker sheet, 24 labels (3 × 8, 70 × 37 mm)',
  },
  'a4-40': {
    kind: 'sheet',
    width: 48.5,
    height: 25.4,
    cols: 4,
    rows: 10,
    top: 21.5,
    left: 8,
    name: 'A4 sticker sheet, 40 labels (4 × 10, 48.5 × 25.4 mm)',
  },
};

/** The size picker's groups, by the printer the client uses. */
export const labelGroups: { label: string; sizes: ProductLabelSize[] }[] = [
  { label: 'Label printer (sticker roll)', sizes: ['38x25', '40x30', '50x25', '50x30', '60x40', '100x50'] },
  { label: '80 mm receipt printer', sizes: ['xp80'] },
  { label: 'Office printer (A4 sticker sheet)', sizes: ['a4-24', 'a4-40'] },
];

export const isLabelSize = (value: unknown): value is ProductLabelSize =>
  typeof value === 'string' && Object.hasOwn(labelLayouts, value);

/** Base font size (mm) for a label height: small labels keep the bars as tall as possible. */
export const labelFont = (height: number) =>
  height <= 26 ? 2.2 : height <= 31 ? 2.5 : height <= 41 ? 2.9 : 3.6;
/** Inner margin (mm). A4 sheets keep 3 mm on wide labels: office printers cannot print to the sheet's edge. */
export function labelPadding(layout: LabelLayout) {
  if (layout.kind === 'sheet') return layout.width >= 60 ? 3 : 1.5;
  if (layout.kind === 'receipt') return 2;
  return layout.height <= 30 ? 1.2 : 2;
}

// ------------------------------------------------------------------ label content

export type LabelProduct = {
  barcode: string;
  name: string;
  sku: string;
  unit?: string;
  /** Selling price; empty or null prints no price. */
  price?: string | number | null;
};
export type LabelJob = LabelProduct & { copies: number };
export type LabelOptions = {
  /** Print the price (a shop's default). */
  price: boolean;
  /** `YYYY-MM-DD` dates typed in the print dialog, for fresh goods. */
  packedOn?: string;
  bestBefore?: string;
  /** 80 mm receipt printer: one label per page, so the auto-cutter cuts between labels. */
  cutEach?: boolean;
};

export const MAX_COPIES = 500;
export const MAX_LABELS = 2000;

/** Copies for "one label per item in stock": whole units, 0 for none, at most `MAX_COPIES`. */
export const copiesFromStock = (available: unknown) =>
  Math.min(MAX_COPIES, Math.max(0, Math.floor(Number(available) || 0)));

/** `2026-12-24` as `24/12/2026` (or `24/12/26` on a narrow label); '' for no date. */
export function labelDate(value: string | undefined, short = false): string {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(value ?? '');
  if (!match) return '';
  return `${match[3]}/${match[2]}/${short ? match[1].slice(2) : match[1]}`;
}

const hasPrice = (price: LabelProduct['price']) =>
  price !== null && price !== undefined && String(price).trim() !== '' && Number.isFinite(Number(price));

/** Why these labels cannot print, or ''. */
export function labelProblem(jobs: LabelJob[], options: LabelOptions): string {
  for (const job of jobs) {
    if (!Number.isInteger(job.copies) || job.copies < 0 || job.copies > MAX_COPIES)
      return `Enter 0 to ${MAX_COPIES} labels for ${job.name}.`;
    if (job.copies > 0 && !job.barcode.trim()) return `${job.name} has no barcode yet. Generate one first.`;
  }
  const total = jobs.reduce((sum, job) => sum + (Number.isInteger(job.copies) ? job.copies : 0), 0);
  if (total < 1) return 'Enter at least one label to print.';
  if (total > MAX_LABELS) return `Print at most ${MAX_LABELS} labels at a time (${total} asked).`;
  if (options.packedOn && options.bestBefore && options.bestBefore < options.packedOn)
    return 'The best-before date cannot be before the packed date.';
  return '';
}

/** Heights (mm) of a label's rows, and what is left for the bars. */
export function labelRows(layout: LabelLayout, options: LabelOptions) {
  const font = labelFont(layout.height);
  const pad = labelPadding(layout);
  const name = 2 * font * 1.15;
  const digits = 0.9 * font * 1.2;
  const footer = (options.price ? 1.3 : 0.85) * font * 1.15;
  const dates = options.packedOn || options.bestBefore ? 0.8 * font * 1.2 : 0;
  const gaps = 0.5 * (dates ? 4 : 3);
  const bars = Math.min(20, layout.height - 2 * pad - name - digits - footer - dates - gaps);
  return { font, pad, name, digits, footer, dates, bars };
}

function labelBody(product: LabelProduct, layout: LabelLayout, options: LabelOptions) {
  const rows = labelRows(layout, options);
  const narrow = layout.width < 45;
  const svg = barcodeSvg(product.barcode, layout.width - 2 * rows.pad, rows.bars, layout.name);
  const price =
    options.price && hasPrice(product.price) ? `<b>Rs. ${escapeHtml(posAmount(product.price))}</b>` : '';
  const dates = [
    options.packedOn ? `Packed ${labelDate(options.packedOn, narrow)}` : '',
    options.bestBefore ? `Best before ${labelDate(options.bestBefore, narrow)}` : '',
  ]
    .filter(Boolean)
    .join(' · ');
  const name = product.name.trim().slice(0, 90);
  return `<div class="name">${escapeHtml(name)}</div>
<div class="bars">${svg}</div><div class="digits">${escapeHtml(product.barcode)}</div>
<div class="footer"><small>${escapeHtml(product.sku)}</small>${price}</div>${dates ? `<div class="dates">${escapeHtml(dates)}</div>` : ''}`;
}

function pageCss(layout: LabelLayout) {
  if (layout.kind === 'roll') return `@page { size: ${mm(layout.width)} ${mm(layout.height)}; margin: 0; }`;
  if (layout.kind === 'sheet') return '@page { size: A4; margin: 0; }';
  // Receipt paper: no page size (the driver's 80 mm roll), the content 72 mm wide from the left edge.
  return '@page { margin: 0; }';
}

/**
 * A printable document of product labels: `copies` of each product, laid out for `size`. Throws with a message for the
 * user when the labels cannot print (copies out of range, a barcode too long for the label, dates in the wrong order).
 */
export function productLabelHtml(jobs: LabelJob[], size: ProductLabelSize, options: LabelOptions): string {
  const layout = labelLayouts[size];
  if (!layout) throw new Error('Choose a label size.');
  const problem = labelProblem(jobs, options);
  if (problem) throw new Error(problem);
  const rows = labelRows(layout, options);
  if (rows.bars < 5)
    throw new Error(
      `${layout.name} is too small for the price and dates. Turn one off or choose a bigger label.`,
    );
  const labels = jobs.flatMap((job) => {
    if (job.copies < 1) return [];
    const body = labelBody(job, layout, options);
    return Array.from({ length: job.copies }, () => `<section class="label">${body}</section>`);
  });
  let content: string;
  if (layout.kind === 'sheet') {
    const perSheet = layout.cols * layout.rows;
    const sheets: string[] = [];
    for (let i = 0; i < labels.length; i += perSheet)
      sheets.push(`<div class="sheet">${labels.slice(i, i + perSheet).join('')}</div>`);
    content = sheets.join('');
  } else if (layout.kind === 'receipt') {
    content = `${labels.join(options.cutEach ? '' : '<div class="cut"></div>')}<div class="feed"></div>`;
  } else content = labels.join('');
  const { font, pad } = rows;
  const sheetCss =
    layout.kind === 'sheet'
      ? `.sheet { width: 210mm; height: 296.5mm; padding: ${mm(layout.top)} 0 0 ${mm(layout.left)}; display: grid; grid-template-columns: repeat(${layout.cols}, ${mm(layout.width)}); grid-auto-rows: ${mm(layout.height)}; overflow: hidden; break-after: page; }
.sheet:last-child { break-after: auto; }`
      : '';
  const breakCss =
    layout.kind === 'roll' || (layout.kind === 'receipt' && options.cutEach)
      ? `.label { break-after: page; }
.label:last-of-type { break-after: auto; }`
      : '';
  return `<!doctype html><html><head><meta charset="utf-8"><title>Product labels</title><style>
${pageCss(layout)}
* { box-sizing: border-box; -webkit-print-color-adjust: exact; print-color-adjust: exact; }
html, body { margin: 0; padding: 0; background: #fff; color: #000; }
body { font: ${mm(font)}/1.15 Arial, 'Helvetica Neue', system-ui, sans-serif; ${layout.kind === 'receipt' ? `width: ${mm(layout.width)};` : ''} }
.label { width: ${mm(layout.width)}; height: ${mm(layout.height)}; padding: ${mm(pad)}; overflow: hidden; display: flex; flex-direction: column; justify-content: space-between; gap: 0.5mm; text-align: center; }
.name { height: ${mm(rows.name)}; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; font-weight: 600; overflow-wrap: anywhere; }
.bars { flex: none; height: ${mm(rows.bars)}; display: flex; justify-content: center; }
.bars svg { display: block; image-rendering: pixelated; image-rendering: crisp-edges; }
.digits { font: ${mm(0.9 * font)}/1.2 'Consolas', 'Courier New', ui-monospace, monospace; letter-spacing: 0.08em; white-space: nowrap; overflow: hidden; }
.footer { display: flex; justify-content: space-between; align-items: baseline; gap: 1mm; white-space: nowrap; overflow: hidden; }
.footer small { font-size: ${mm(0.85 * font)}; overflow: hidden; text-overflow: ellipsis; }
.footer b { font-size: ${mm(1.3 * font)}; margin-left: auto; }
.dates { font-size: ${mm(0.8 * font)}; white-space: nowrap; overflow: hidden; }
.cut { width: ${mm(layout.width)}; margin: 1.5mm 0; border-top: 0.3mm dashed #000; }
.feed { height: 15mm; }
${sheetCss}
${breakCss}
</style></head><body>${content}</body></html>`;
}

/** A store barcode that is valid and belongs to no product: printed on test labels only. */
export const TEST_LABEL_BARCODE = '2900000000001';

/** One sample label to check the size, the margins and that the printed bars scan. */
export function labelTestHtml(
  size: ProductLabelSize,
  options: Pick<LabelOptions, 'price'> = { price: true },
) {
  return productLabelHtml(
    [
      {
        barcode: TEST_LABEL_BARCODE,
        name: 'Test label: scan the bars, check nothing is cut off',
        sku: 'TEST',
        price: 1250,
        copies: 1,
      },
    ],
    size,
    { price: options.price },
  );
}
