/**
 * V112 (MB-6b) serial and IMEI helpers shared by the serial entry dialog, the Serial numbers tab and the warranty
 * lookup. They mirror the API's format rules (docs/api/API.md, "MB-6b serial numbers and warranty"): serials are
 * trimmed and upper-cased; `ANY` = 1–60 of `A–Z 0–9 . _ / -`; `IMEI` = exactly 15 digits with a valid Luhn check
 * digit. The server stays the authority on uniqueness and unit status.
 */

export type SerialFormat = 'ANY' | 'IMEI';

export const SERIAL_STATUSES = ['IN_STOCK', 'RESERVED', 'SOLD', 'RETURNED', 'DEFECTIVE', 'SCRAPPED'] as const;

/** A scanned or typed serial as the server stores it: trimmed and upper-cased. */
export function normalizeSerial(value: string): string {
  return value.trim().toUpperCase();
}

/**
 * Splits pasted text (one serial per line, or separated by commas, semicolons, tabs or spaces) into serials. Digit
 * groups that make exactly 15 digits together are one IMEI printed with spaces ("35 847211 000014 7").
 */
export function splitSerials(value: string): string[] {
  const tokens = value
    .split(/[\s,;]+/)
    .map(normalizeSerial)
    .filter(Boolean);
  const out: string[] = [];
  for (let i = 0; i < tokens.length; i++) {
    if (/^\d{1,14}$/.test(tokens[i])) {
      let joined = tokens[i];
      let j = i + 1;
      while (joined.length < 15 && j < tokens.length && /^\d+$/.test(tokens[j])) joined += tokens[j++];
      if (joined.length === 15) {
        out.push(joined);
        i = j - 1;
        continue;
      }
    }
    out.push(tokens[i]);
  }
  return out;
}

/** Luhn check of a string of digits. */
export function luhnValid(digits: string): boolean {
  if (!/^\d+$/.test(digits)) return false;
  let sum = 0;
  for (let i = 0; i < digits.length; i++) {
    let d = digits.charCodeAt(digits.length - 1 - i) - 48;
    if (i % 2 === 1) {
      d *= 2;
      if (d > 9) d -= 9;
    }
    sum += d;
  }
  return sum % 10 === 0;
}

export type ImeiCheck = { kind: 'valid' | 'invalid' | 'none'; message: string };

/**
 * IMEI feedback for one serial: a 15-digit number is read as an IMEI and must pass the Luhn check digit; 14 or 16
 * digits look like a mistyped IMEI. Anything else is a plain serial number.
 */
export function imeiCheck(serial: string): ImeiCheck {
  const value = normalizeSerial(serial);
  if (!/^\d+$/.test(value)) return { kind: 'none', message: '' };
  if (value.length === 15)
    return luhnValid(value)
      ? { kind: 'valid', message: 'IMEI check digit is correct.' }
      : { kind: 'invalid', message: 'Not a valid IMEI: the check digit does not match.' };
  if (value.length === 14 || value.length === 16)
    return { kind: 'invalid', message: `An IMEI has 15 digits; this has ${value.length}.` };
  return { kind: 'none', message: '' };
}

/** Why the server would refuse this serial for the item's format, in words ('' when it is acceptable). */
export function formatProblem(serial: string, format: SerialFormat = 'ANY'): string {
  const value = normalizeSerial(serial);
  if (format === 'IMEI') {
    if (!/^\d{15}$/.test(value)) return 'Not a valid IMEI: it needs exactly 15 digits.';
    if (!luhnValid(value)) return 'Not a valid IMEI: the check digit does not match.';
    return '';
  }
  if (!value) return 'Enter a serial.';
  if (value.length > 60) return 'A serial has at most 60 characters.';
  if (!/^[A-Z0-9._/-]+$/.test(value)) return 'Use only letters, digits and . _ / - in a serial.';
  return '';
}

/**
 * Feedback for one serial: a blocking `problem` (the server would refuse it) and a non-blocking `warning` (a
 * 15-digit number on an `ANY` item that fails the IMEI check is accepted, but is probably a mis-scan).
 */
export function serialFeedback(serial: string, format: SerialFormat = 'ANY') {
  const problem = formatProblem(serial, format);
  const imei = imeiCheck(serial);
  return {
    problem,
    warning: !problem && imei.kind === 'invalid' ? imei.message : '',
    imeiValid: imei.kind === 'valid',
  };
}

/**
 * The base quantity of an entered quantity in a selling unit of `factor` base units (2 of a box of 5 = 10), as a
 * decimal string rounded to six places (the API's quantity scale).
 */
export function baseQuantity(quantity: string | number, factor: number | string = 1): string {
  const q = typeof quantity === 'number' ? quantity : Number(String(quantity).trim().replaceAll(',', ''));
  const f = Number(factor);
  if (!Number.isFinite(q) || !Number.isFinite(f) || f <= 0) return String(quantity);
  return String(Math.round(q * f * 1e6) / 1e6);
}

/** Whole units expected from a quantity; null when the quantity is not a positive whole number. */
export function expectedCount(quantity: string | number): number | null {
  const n = typeof quantity === 'number' ? quantity : Number(String(quantity).trim().replaceAll(',', ''));
  if (!Number.isFinite(n) || n <= 0 || !Number.isInteger(n)) return null;
  return n;
}

/**
 * The first problem of a serial list for a quantity, in words ('' when it can be sent): the quantity must be whole, the
 * count must match it, serials must be distinct and valid for the format.
 */
export function serialListProblem(
  serials: string[],
  quantity: string | number,
  format: SerialFormat = 'ANY',
  /** A partial list is fine (a lot registered in parts): at least one, at most `quantity`. */
  upTo = false,
): string {
  const expected = expectedCount(quantity);
  if (expected === null) return 'A serial-tracked item is counted in whole units.';
  const seen = new Set<string>();
  for (const raw of serials) {
    const serial = normalizeSerial(raw);
    if (seen.has(serial)) return `${serial} is entered twice.`;
    seen.add(serial);
    const problem = formatProblem(serial, format);
    if (problem) return `${serial}: ${problem}`;
  }
  const missing = expected - serials.length;
  if (upTo && serials.length === 0) return 'Scan at least one serial.';
  if (missing > 0 && !upTo)
    return `Scan ${missing} more serial${missing === 1 ? '' : 's'}: ${serials.length} of ${expected} entered.`;
  if (missing < 0)
    return `Too many serials: ${serials.length} entered for a quantity of ${expected}. Remove ${-missing}.`;
  return '';
}

/** Adds scanned serials to a list (normalized), skipping blanks and ones already present; reports duplicates. */
export function addSerials(list: string[], incoming: string[]): { list: string[]; duplicates: string[] } {
  const seen = new Set(list);
  const next = list.slice();
  const duplicates: string[] = [];
  for (const raw of incoming) {
    const serial = normalizeSerial(raw);
    if (!serial) continue;
    if (seen.has(serial)) {
      duplicates.push(serial);
      continue;
    }
    seen.add(serial);
    next.push(serial);
  }
  return { list: next, duplicates };
}

/** Warranty coverage label and badge tone of a warranty row (`coverage` and `days_left` come from the server). */
export function coverageLabel(row: { coverage?: unknown; days_left?: unknown; void_reason?: unknown }): {
  label: string;
  tone: 'green' | 'amber' | 'red' | 'gray';
} {
  const days = Number(row.days_left);
  if (row.coverage === 'IN_WARRANTY')
    return Number.isFinite(days)
      ? {
          label: `In warranty · ${days} day${days === 1 ? '' : 's'} left`,
          tone: days <= 30 ? 'amber' : 'green',
        }
      : { label: 'In warranty', tone: 'green' };
  if (row.coverage === 'EXPIRED') return { label: 'Expired', tone: 'red' };
  if (row.coverage === 'VOID')
    return {
      label: row.void_reason
        ? `Void · ${String(row.void_reason).toLowerCase().replaceAll('_', ' ')}`
        : 'Void',
      tone: 'gray',
    };
  return { label: 'No warranty', tone: 'gray' };
}

/**
 * Status moves a person may make with `POST /serials/units/{id}/status` from a unit's current status. `scrap` (the
 * WAREHOUSE and QUALITY roles) also takes the quality decisions: scrapping, and putting a defective unit back in stock.
 */
export function statusMoves(status: string, role: { scrap: boolean }): string[] {
  const moves: Record<string, string[]> = {
    IN_STOCK: ['DEFECTIVE', 'SCRAPPED'],
    RETURNED: ['IN_STOCK', 'DEFECTIVE'],
    DEFECTIVE: ['IN_STOCK', 'SCRAPPED'],
  };
  const quality = status === 'DEFECTIVE' ? ['IN_STOCK', 'SCRAPPED'] : ['SCRAPPED'];
  return (moves[status] || []).filter((s) => !quality.includes(s) || role.scrap);
}

/** The serial problem of a serial-tracked till line, in words ('' when it may be sold or the item is untracked); one serial
 * per base unit. */
export function lineSerialProblem(line: {
  description: string;
  quantity: string;
  serials?: string[];
  serialTracked?: boolean;
  serialFormat?: SerialFormat;
  /** Base units per entered unit (2 boxes of 5 need 10 serials); 1 when the line is in the base unit. */
  serialFactor?: number;
}): string {
  if (!line.serialTracked) return '';
  const base = baseQuantity(line.quantity, line.serialFactor ?? 1);
  const problem = serialListProblem(line.serials ?? [], base, line.serialFormat);
  return problem ? `${line.description}: ${problem}` : '';
}

/** The till row's serial fields as cart-entry fields (left out for untracked rows, so their entries do not change). */
export function serialEntryFields(row: Record<string, unknown>) {
  return row.serial_tracked === true
    ? { serialTracked: true, serialFormat: (row.serial_format === 'IMEI' ? 'IMEI' : 'ANY') as SerialFormat }
    : {};
}

/**
 * Whether a serial sale or warranty row comes with its customer and receipt hidden: the API shows them to SALES, ADMIN
 * and the receipt's own cashier only, and sends `sale_id: null` to everyone else.
 */
export function customerHidden(row: Record<string, unknown>): boolean {
  return 'sale_id' in row && (row.sale_id === null || row.sale_id === undefined);
}
