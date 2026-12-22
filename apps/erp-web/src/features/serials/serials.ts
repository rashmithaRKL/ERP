/**
 * V112 (MB-6b) serial and IMEI helpers shared by the serial entry dialog, the Serial numbers tab and the warranty
 * lookup. The server is the authority on uniqueness and status; these checks give the cashier or storekeeper
 * immediate feedback while scanning.
 */

/** A scanned or typed serial without surrounding blanks; inner spaces are kept (some makers print them). */
export function normalizeSerial(value: string): string {
  return value.trim();
}

/** Splits pasted text (one serial per line, or separated by commas, semicolons or tabs) into serials. */
export function splitSerials(value: string): string[] {
  return value
    .split(/[\n\r,;\t]+/)
    .map(normalizeSerial)
    .filter(Boolean);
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
 * IMEI feedback for one serial. A 15-digit number (spaces, dashes and slashes ignored) is read as an IMEI and must pass
 * the Luhn check digit; 14 or 16 digits look like a mistyped IMEI (an IMEISV has 16 and no check digit, so it is
 * accepted). Anything else is a plain serial number.
 */
export function imeiCheck(serial: string): ImeiCheck {
  const digits = serial.replace(/[\s\-/]/g, '');
  if (!/^\d+$/.test(digits)) return { kind: 'none', message: '' };
  if (digits.length === 15)
    return luhnValid(digits)
      ? { kind: 'valid', message: 'IMEI check digit is correct.' }
      : { kind: 'invalid', message: 'Not a valid IMEI: the check digit does not match.' };
  if (digits.length === 14) return { kind: 'invalid', message: 'An IMEI has 15 digits; this has 14.' };
  return { kind: 'none', message: '' };
}

/** Whether every serial of the list must be an IMEI (the item requires it) and this one is not valid. */
export function imeiProblem(serial: string, imeiRequired: boolean): string {
  const check = imeiCheck(serial);
  if (check.kind === 'invalid') return check.message;
  if (imeiRequired && check.kind !== 'valid') return 'This item needs a 15-digit IMEI.';
  return '';
}

/** Whole units expected from a quantity; null when the quantity is not a positive whole number. */
export function expectedCount(quantity: string | number): number | null {
  const n = typeof quantity === 'number' ? quantity : Number(String(quantity).trim().replaceAll(',', ''));
  if (!Number.isFinite(n) || n <= 0 || !Number.isInteger(n)) return null;
  return n;
}

/**
 * The first problem of a serial list for a quantity, in words ('' when it can be sent): the quantity must be whole, the
 * count must match it, serials must be distinct and pass the IMEI check.
 */
export function serialListProblem(
  serials: string[],
  quantity: string | number,
  imeiRequired = false,
): string {
  const expected = expectedCount(quantity);
  if (expected === null) return 'A serial-tracked item is counted in whole units.';
  const seen = new Set<string>();
  for (const serial of serials) {
    const key = serial.toUpperCase();
    if (seen.has(key)) return `${serial} is entered twice.`;
    seen.add(key);
    const imei = imeiProblem(serial, imeiRequired);
    if (imei) return `${serial}: ${imei}`;
  }
  if (serials.length < expected)
    return `Scan ${expected - serials.length} more serial${expected - serials.length === 1 ? '' : 's'}: ${serials.length} of ${expected} entered.`;
  if (serials.length > expected)
    return `Too many serials: ${serials.length} entered for a quantity of ${expected}. Remove ${serials.length - expected}.`;
  return '';
}

/** Adds scanned serials to a list, skipping blanks and ones already present (case-insensitive); reports duplicates. */
export function addSerials(list: string[], incoming: string[]): { list: string[]; duplicates: string[] } {
  const seen = new Set(list.map((s) => s.toUpperCase()));
  const next = list.slice();
  const duplicates: string[] = [];
  for (const raw of incoming) {
    const serial = normalizeSerial(raw);
    if (!serial) continue;
    if (seen.has(serial.toUpperCase())) {
      duplicates.push(serial);
      continue;
    }
    seen.add(serial.toUpperCase());
    next.push(serial);
  }
  return { list: next, duplicates };
}
