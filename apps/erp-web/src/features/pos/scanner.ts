import { validQuantity } from './cart';

/**
 * Barcode input at a busy counter (Bakery POS Phase 2). A USB or Bluetooth scanner in keyboard-wedge mode "types" the
 * code very fast and presses Enter (or Tab, or nothing, depending on its setup). `Wedge` tells such a burst from a person typing, so the till adds the item even
 * when focus is on a tile, a button or a cart field, and never lets a scan type into an open dialog. The helpers below
 * read a quantity prefix ("6*" before a scan or a tap), list the barcode forms to try (UPC-A and EAN-13 differ only by
 * a leading zero) and word a failed lookup for the cashier.
 */

// ------------------------------------------------------------------ quantity prefix ("6*")

const PREFIX = /^\s*(\d{1,9}(?:\.\d{1,6})?)\s*\*\s*(.*)$/s;

/**
 * Splits "6*4791234567890" into quantity "6" and the code, or "6*" into quantity "6" and nothing. `quantity` is null
 * without a valid prefix (zero, too many decimals, no star) and `rest` is then the whole input, trimmed.
 */
export function splitQuantity(input: string): { quantity: string | null; rest: string } {
  const match = PREFIX.exec(input);
  if (!match || validQuantity(match[1]) === null) return { quantity: null, rest: input.trim() };
  return { quantity: match[1], rest: match[2].trim() };
}

/** The quantity waiting for the next scan or tap when the search field holds only a prefix ("6*"), else null. */
export function pendingQuantity(input: string): string | null {
  const { quantity, rest } = splitQuantity(input);
  return quantity !== null && rest === '' ? quantity : null;
}

// ------------------------------------------------------------------ barcode forms

/**
 * Scanner prefixes and suffixes removed: CR, LF, tab and other control characters (a QR or 2D code may end in CR/LF or
 * carry GS separators), surrounding spaces, and an AIM symbology identifier (`]E0`, `]C1`, `]Q1`, `]d2`) that some
 * scanners put in front of the data when configured to. Nothing else changes.
 */
export const cleanCode = (code: string) =>
  code
    .replace(/[\p{Cc}]/gu, '')
    .trim()
    .replace(/^\][A-Za-z][0-9A-Za-z](?=.)/, '');

/** Whether a GTIN-8, UPC-A (12), EAN-13 or GTIN-14 has a correct check digit. */
export function gtinValid(code: string): boolean {
  if (!/^(\d{8}|\d{12}|\d{13}|\d{14})$/.test(code)) return false;
  const digits = [...code].map(Number);
  const check = digits.pop()!;
  const sum = digits.reverse().reduce((total, digit, i) => total + digit * (i % 2 === 0 ? 3 : 1), 0);
  return (10 - (sum % 10)) % 10 === check;
}

/**
 * The codes to look up, in order: exactly as scanned (leading zeros kept, so an internal code `000123` stays itself),
 * then the same product's other retail form: a 12-digit UPC-A as its 13-digit EAN-13 (`0` + code) and back, and a
 * GTIN-14 that starts with `0` as its EAN-13. Only valid check digits get an alternative.
 */
export function barcodeCandidates(scanned: string): string[] {
  const code = cleanCode(scanned);
  if (!code) return [];
  const out = [code];
  if (/^\d{12}$/.test(code) && gtinValid(code)) out.push(`0${code}`);
  if (/^0\d{12}$/.test(code) && gtinValid(code)) out.push(code.slice(1));
  if (/^0\d{13}$/.test(code) && gtinValid(code)) out.push(code.slice(1));
  // A GS1 QR or DataMatrix element string ("01" + GTIN-14 + more AIs, or "(01)…" as printed): its GTIN.
  const gtin = (/^\(01\)(\d{14})/.exec(code) ?? /^01(\d{14})./.exec(code))?.[1];
  if (gtin && gtinValid(gtin)) out.push(...(gtin.startsWith('0') ? [gtin.slice(1), gtin] : [gtin]));
  return [...new Set(out)];
}

/** A store weight label (V88): 13 digits starting with 2. */
export const looksLikeScaleLabel = (code: string) => /^2\d{12}$/.test(cleanCode(code));

/** The cashier's message for a failed lookup (`status` of the API error; 404 = no such barcode). */
export function scanProblem(code: string, status: number | undefined, message: string): string {
  const shown = cleanCode(code);
  if (status === 404) {
    if (looksLikeScaleLabel(shown))
      return `Scale label ${shown} is not set up for any product. Check the item's scale label in Products, or enter the weight with Weight-based sale.`;
    if (/^\d+$/.test(shown) && /^\d{8}$|^\d{12,14}$/.test(shown) && !gtinValid(shown))
      return `Barcode ${shown} did not scan correctly (check digit). Scan it again or type the code.`;
    return `No product has barcode ${shown}. Search by name or SKU, or ask a manager to add the barcode in Products.`;
  }
  return message || `Could not look up ${shown}.`;
}

// ------------------------------------------------------------------ keyboard wedge

/** Where a key press lands. */
export type KeyTarget =
  /** The till's search field: typing and Enter work natively (the form looks the code up). */
  | 'search'
  /** A field that takes scans itself (the scale-label field of Weight-based sale). */
  | 'accepts-scan'
  /** Any other text field (a cart quantity, the discount, cash received, a dialog field). */
  | 'editable'
  /** A button, a tile or the page. */
  | 'other';

export type WedgeKey = {
  key: string;
  /** Event time in milliseconds. */
  time: number;
  target: KeyTarget;
  /** A modal dialog is open: a scan never types into it. */
  inDialog: boolean;
  /** Ctrl, Alt or Meta held (shortcuts, never scanner input). */
  modifier?: boolean;
  /** An auto-repeated key (a key held down): a person, never a scanner. */
  repeat?: boolean;
};

export type WedgeAction =
  /** Let the browser handle the key. `start` = the first key of a possible scan (remember the field's value). */
  | { kind: 'pass'; start?: boolean }
  /** Swallow the key: it is part of a scan, or held until it is clear whether a person is typing. */
  | { kind: 'hold' }
  /** A complete scan: add `code`. `restore` = put back the field's value from before the first key. */
  | { kind: 'scan'; code: string; restore: boolean }
  /** A scan while a dialog is open: ignore it, tell the cashier, and restore the field. */
  | { kind: 'blocked'; code: string; restore: boolean }
  /** The search field holds a complete scan that ended with Tab or no suffix: submit its form (Enter does by itself). */
  | { kind: 'submit' };

export type WedgeOptions = {
  /** Longest gap between two scanner keys (ms). People rarely type four keys this fast. */
  maxGap: number;
  /** Shortest code treated as a scan. */
  minLength: number;
  /**
   * Longest gap between the last key and the suffix, Enter or Tab (ms). A burst followed by a longer pause is a scan
   * from a scanner set to send no suffix.
   */
  enterGap: number;
};

export const WEDGE_DEFAULTS: WedgeOptions = { maxGap: 35, minLength: 4, enterGap: 120 };

/**
 * A keyboard-wedge scan detector, fed with every key press of the till (pure: the time comes with the key). A scan is
 * at least `minLength` printable keys each within `maxGap` ms of the previous one, ended by Enter or Tab (the scanner's
 * suffix), or by a pause of more than `enterGap` ms for a scanner that sends no suffix (`idle`). Keys outside a text
 * field are held from the first one (a tile or button never reacts to a scan); `flush` hands held keys back as typing
 * when no burst followed. In a text field the first two keys land (they may be a person typing) and the rest of a
 * burst is swallowed; the field is restored when the scan completes. Auto-repeated keys are never a scan.
 */
export class Wedge {
  private buffer = '';
  private held = '';
  private last = Number.NEGATIVE_INFINITY;
  private target: KeyTarget = 'other';
  private inDialog = false;

  constructor(private readonly options: WedgeOptions = WEDGE_DEFAULTS) {}

  key(input: WedgeKey): WedgeAction {
    if (input.modifier || input.repeat || input.target === 'accepts-scan') {
      this.reset();
      return { kind: 'pass' };
    }
    if (input.key === 'Enter' || input.key === 'Tab') return this.end(input);
    if (input.key.length !== 1) return { kind: 'pass' }; // Shift (scanners send it for capitals), arrows, F-keys
    const fast = input.time - this.last <= this.options.maxGap;
    this.last = input.time;
    this.target = input.target;
    this.inDialog = input.inDialog;
    if (!fast) {
      this.buffer = input.key;
      this.held = '';
      if (input.target === 'other' && !input.inDialog && input.key !== ' ') {
        this.held = input.key;
        return { kind: 'hold' };
      }
      return { kind: 'pass', start: true };
    }
    this.buffer += input.key;
    if (this.held) {
      this.held += input.key;
      return { kind: 'hold' };
    }
    if (input.target === 'search' && !input.inDialog) return { kind: 'pass' };
    // Two quick keys can be a person's key rollover: they land, and a completed scan restores the field.
    if (this.buffer.length <= 2) return { kind: 'pass' };
    return { kind: 'hold' };
  }

  private end(input: WedgeKey): WedgeAction {
    const code = this.buffer;
    const scan = code.length >= this.options.minLength && input.time - this.last <= this.options.enterGap;
    // A person's Tab moves focus and leaves any held keys to `flush`, as before Tab suffixes were read.
    if (!scan && input.key === 'Tab') return { kind: 'pass' };
    this.reset();
    if (!scan) return { kind: 'pass' };
    if (input.target === 'search' && !input.inDialog)
      return input.key === 'Enter' ? { kind: 'pass' } : { kind: 'submit' }; // the search form takes the code
    return this.complete(code, input.target, input.inDialog);
  }

  private complete(code: string, target: KeyTarget, inDialog: boolean): WedgeAction {
    if (inDialog) return { kind: 'blocked', code, restore: target === 'editable' };
    if (target === 'search') return { kind: 'submit' };
    return { kind: 'scan', code, restore: target === 'editable' };
  }

  /**
   * A scanner set to send no suffix: a burst of at least `minLength` keys followed by more than `enterGap` ms without a
   * key is a complete scan. Null while a burst may still be under way or when the keys were not a burst.
   */
  idle(time: number): WedgeAction | null {
    if (this.buffer.length < this.options.minLength || time - this.last <= this.options.enterGap) return null;
    const { buffer, target, inDialog } = this;
    this.reset();
    return this.complete(buffer, target, inDialog);
  }

  /**
   * Keys held outside a text field that turned out to be a person typing (no key for `maxGap` ms and no Enter): the
   * till moves them into the search field. Empty while a burst may still be under way, and for a burst long enough to
   * be a scan (its suffix or `idle` completes it).
   */
  flush(time: number): string {
    if (!this.held || time - this.last <= this.options.maxGap) return '';
    if (this.held.length >= this.options.minLength) return '';
    const typed = this.held;
    this.reset();
    return typed;
  }

  reset() {
    this.buffer = '';
    this.held = '';
    this.last = Number.NEGATIVE_INFINITY;
  }
}

/**
 * Scan detection inside one field that takes barcodes (the Add product barcode field, the Products search): a burst of
 * at least `minLength` scanner-speed keys is a scan when Enter or Tab follows within `enterGap` ms, or when nothing
 * follows for longer (a scanner set to send no suffix). Pure, like `Wedge`; `useScanField` feeds it.
 */
export class ScanBurst {
  private count = 0;
  private last = Number.NEGATIVE_INFINITY;

  constructor(private readonly options: WedgeOptions = WEDGE_DEFAULTS) {}

  /** True when this Enter or Tab ends a scanner burst (the field's value is the code). */
  key(key: string, time: number, repeat = false): boolean {
    if (repeat) {
      this.reset();
      return false;
    }
    if (key === 'Enter' || key === 'Tab') {
      const scan = this.count >= this.options.minLength && time - this.last <= this.options.enterGap;
      this.reset();
      return scan;
    }
    if (key.length !== 1) return false;
    this.count = time - this.last <= this.options.maxGap ? this.count + 1 : 1;
    this.last = time;
    return false;
  }

  /** True once when a burst ended without a suffix (no key for more than `enterGap` ms). */
  idle(time: number): boolean {
    if (this.count < this.options.minLength || time - this.last <= this.options.enterGap) return false;
    this.reset();
    return true;
  }

  reset() {
    this.count = 0;
    this.last = Number.NEGATIVE_INFINITY;
  }
}

/**
 * Looks up the first barcode form the server knows (`barcodeCandidates` order). A 404 tries the next form; any other
 * failure (an invalid scale label, offline) stops and is thrown, as is the last 404.
 */
export async function lookupFirst<T>(
  scanned: string,
  fetch: (code: string) => Promise<T>,
): Promise<{ code: string; found: T }> {
  const candidates = barcodeCandidates(scanned);
  if (!candidates.length) throw Object.assign(new Error('Scan or type a barcode.'), { status: 400 });
  let last: unknown = null;
  for (const code of candidates) {
    try {
      return { code, found: await fetch(code) };
    } catch (error) {
      last = error;
      if ((error as { status?: number } | null)?.status !== 404) break;
    }
  }
  throw last;
}
