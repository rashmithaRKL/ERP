import { describe, expect, it } from 'vitest';
import {
  barcodeCandidates,
  cleanCode,
  gtinValid,
  lookupFirst,
  looksLikeScaleLabel,
  pendingQuantity,
  ScanBurst,
  scanProblem,
  splitQuantity,
  Wedge,
} from './scanner';
import type { KeyTarget, WedgeAction } from './scanner';

/** Feeds a string as key presses `gap` ms apart, then Enter (or `suffix`); returns every action. */
function type(
  wedge: Wedge,
  text: string,
  {
    gap = 8,
    start = 1000,
    target = 'other',
    inDialog = false,
    enter = true,
    enterGap,
    suffix = 'Enter',
  }: {
    gap?: number;
    start?: number;
    target?: KeyTarget;
    inDialog?: boolean;
    enter?: boolean;
    enterGap?: number;
    suffix?: 'Enter' | 'Tab';
  } = {},
): WedgeAction[] {
  const actions: WedgeAction[] = [];
  let time = start;
  for (const key of text) {
    actions.push(wedge.key({ key, time, target, inDialog }));
    time += gap;
  }
  if (enter) actions.push(wedge.key({ key: suffix, time: time - gap + (enterGap ?? gap), target, inDialog }));
  return actions;
}

describe('quantity prefix', () => {
  it('reads "6*" before a scan or a tap, with decimals for weighed items', () => {
    expect(splitQuantity('6*4791234567892')).toEqual({ quantity: '6', rest: '4791234567892' });
    expect(splitQuantity(' 12 * piping bag')).toEqual({ quantity: '12', rest: 'piping bag' });
    expect(splitQuantity('1.5*')).toEqual({ quantity: '1.5', rest: '' });
    expect(pendingQuantity('6*')).toBe('6');
    expect(pendingQuantity('6*abc')).toBeNull();
  });

  it('ignores a zero, an over-precise or a missing prefix', () => {
    expect(splitQuantity('0*123')).toEqual({ quantity: null, rest: '0*123' });
    expect(splitQuantity('1.1234567*x').quantity).toBeNull();
    expect(splitQuantity('4791234567892')).toEqual({ quantity: null, rest: '4791234567892' });
    expect(pendingQuantity('')).toBeNull();
  });
});

describe('barcode forms', () => {
  it('checks GTIN check digits', () => {
    expect(gtinValid('4006381333931')).toBe(true); // EAN-13
    expect(gtinValid('4006381333932')).toBe(false);
    expect(gtinValid('036000291452')).toBe(true); // UPC-A
    expect(gtinValid('96385074')).toBe(true); // EAN-8
    expect(gtinValid('ABC')).toBe(false);
  });

  it('keeps leading zeros and tries the UPC-A / EAN-13 twin second', () => {
    expect(barcodeCandidates('036000291452')).toEqual(['036000291452', '0036000291452']);
    expect(barcodeCandidates('0036000291452')).toEqual(['0036000291452', '036000291452']);
    expect(barcodeCandidates('00036000291452')).toEqual(['00036000291452', '0036000291452']);
    // An internal code with leading zeros stays exactly as scanned.
    expect(barcodeCandidates('000123')).toEqual(['000123']);
    // A misread (bad check digit) gets no alternative.
    expect(barcodeCandidates('036000291453')).toEqual(['036000291453']);
    expect(barcodeCandidates('\r\n')).toEqual([]);
    expect(cleanCode('\u00024791234567892\r\n')).toBe('4791234567892');
  });

  it('words unknown codes, misreads and unset scale labels for the cashier', () => {
    expect(scanProblem('9999', 404, 'No item has barcode 9999')).toBe(
      'No product has barcode 9999. Search by name or SKU, or ask a manager to add the barcode in Products.',
    );
    expect(scanProblem('4006381333932', 404, '')).toContain('did not scan correctly');
    expect(looksLikeScaleLabel('2012345003750')).toBe(true);
    expect(scanProblem('2012345003750', 404, '')).toContain('Scale label 2012345003750 is not set up');
    // A recognised label with a bad check digit keeps the server's exact reason (409).
    expect(scanProblem('2012345003751', 409, 'The label check digit is wrong')).toBe(
      'The label check digit is wrong',
    );
  });

  it('looks up the scanned form first, then its twin, and stops on other failures', async () => {
    const asked: string[] = [];
    const found = await lookupFirst('036000291452', async (code) => {
      asked.push(code);
      if (code === '036000291452') throw Object.assign(new Error('No item'), { status: 404 });
      return { item_id: 'cola', code };
    });
    expect(asked).toEqual(['036000291452', '0036000291452']);
    expect(found).toEqual({ code: '0036000291452', found: { item_id: 'cola', code: '0036000291452' } });

    const refusals: string[] = [];
    await expect(
      lookupFirst('036000291452', async (code) => {
        refusals.push(code);
        throw Object.assign(new Error('Inactive item'), { status: 409 });
      }),
    ).rejects.toMatchObject({ status: 409 });
    expect(refusals).toEqual(['036000291452']);
    await expect(
      lookupFirst('9999', async () => {
        throw Object.assign(new Error('No item has barcode 9999'), { status: 404 });
      }),
    ).rejects.toMatchObject({ status: 404 });
  });
});

describe('keyboard-wedge scanner bursts', () => {
  it('adds a burst ending in Enter while focus is on a tile or button, holding every key', () => {
    const wedge = new Wedge();
    const actions = type(wedge, '4791234567892');
    expect(actions.slice(0, -1).every((a) => a.kind === 'hold')).toBe(true);
    expect(actions.at(-1)).toEqual({ kind: 'scan', code: '4791234567892', restore: false });
  });

  it('keeps leading zeros of the burst exactly', () => {
    expect(type(new Wedge(), '000123').at(-1)).toEqual({ kind: 'scan', code: '000123', restore: false });
  });

  it('takes a burst in a cart field as a scan and restores the field', () => {
    const actions = type(new Wedge(), '96385074', { target: 'editable' });
    // A person's two-key rollover lands; the rest of the burst is swallowed.
    expect(actions.slice(0, 2).map((a) => a.kind)).toEqual(['pass', 'pass']);
    expect(actions[0]).toEqual({ kind: 'pass', start: true });
    expect(actions.slice(2, -1).every((a) => a.kind === 'hold')).toBe(true);
    expect(actions.at(-1)).toEqual({ kind: 'scan', code: '96385074', restore: true });
  });

  it('never types a scan into an open dialog', () => {
    const inField = type(new Wedge(), '4791234567892', { target: 'editable', inDialog: true });
    expect(inField.at(-1)).toEqual({ kind: 'blocked', code: '4791234567892', restore: true });
    expect(inField.slice(2, -1).every((a) => a.kind === 'hold')).toBe(true);
    const onButton = type(new Wedge(), '4791234567892', { target: 'other', inDialog: true });
    expect(onButton.at(-1)).toEqual({ kind: 'blocked', code: '4791234567892', restore: false });
  });

  it('leaves the search field to the browser (its form looks the code up)', () => {
    const actions = type(new Wedge(), '4791234567892', { target: 'search' });
    expect(actions.every((a) => a.kind === 'pass')).toBe(true);
  });

  it('lets a person type normally: slow keys and a late Enter are not a scan', () => {
    const slow = type(new Wedge(), '1250', { target: 'editable', gap: 120 });
    expect(slow.every((a) => a.kind === 'pass')).toBe(true);
    const lateEnter = type(new Wedge(), '4791234567892', { enterGap: 600 });
    expect(lateEnter.at(-1)).toEqual({ kind: 'pass' });
    // Too short to be a code.
    expect(type(new Wedge(), '12').at(-1)).toEqual({ kind: 'pass' });
  });

  it('hands keys typed on a tile back as search text when no burst follows', () => {
    const wedge = new Wedge();
    expect(wedge.key({ key: 'c', time: 1000, target: 'other', inDialog: false })).toEqual({ kind: 'hold' });
    expect(wedge.flush(1010)).toBe(''); // a burst may still follow
    expect(wedge.flush(1100)).toBe('c');
    expect(wedge.flush(1200)).toBe('');
    // A space on a focused button still presses it.
    expect(wedge.key({ key: ' ', time: 2000, target: 'other', inDialog: false })).toEqual({
      kind: 'pass',
      start: true,
    });
  });

  it('ignores Shift inside a burst and resets on shortcuts and scan-taking fields', () => {
    const wedge = new Wedge();
    wedge.key({ key: 'A', time: 0, target: 'other', inDialog: false });
    expect(wedge.key({ key: 'Shift', time: 4, target: 'other', inDialog: false })).toEqual({ kind: 'pass' });
    for (const [i, key] of ['B', 'C', '1'].entries())
      wedge.key({ key, time: 8 + i * 8, target: 'other', inDialog: false });
    expect(wedge.key({ key: 'Enter', time: 40, target: 'other', inDialog: false })).toEqual({
      kind: 'scan',
      code: 'ABC1',
      restore: false,
    });
    const shortcut = new Wedge();
    type(shortcut, '4791', { enter: false });
    expect(shortcut.key({ key: 'c', time: 1040, target: 'other', inDialog: false, modifier: true })).toEqual({
      kind: 'pass',
    });
    expect(shortcut.key({ key: 'Enter', time: 1044, target: 'other', inDialog: false })).toEqual({
      kind: 'pass',
    });
    const label = type(new Wedge(), '2012345003750', { target: 'accepts-scan', inDialog: true });
    expect(label.every((a) => a.kind === 'pass')).toBe(true);
  });

  it('treats two scans in a row as two codes', () => {
    const wedge = new Wedge();
    expect(type(wedge, '96385074', { start: 0 }).at(-1)).toMatchObject({ code: '96385074' });
    expect(type(wedge, '4791234567892', { start: 500 }).at(-1)).toMatchObject({ code: '4791234567892' });
  });
});

describe('Xprinter desktop 2D scanner: suffixes and 2D content', () => {
  it('takes a scan ending in Tab like one ending in Enter', () => {
    expect(type(new Wedge(), '4006381333931', { suffix: 'Tab' }).at(-1)).toEqual({
      kind: 'scan',
      code: '4006381333931',
      restore: false,
    });
    expect(type(new Wedge(), '96385074', { target: 'editable', suffix: 'Tab' }).at(-1)).toEqual({
      kind: 'scan',
      code: '96385074',
      restore: true,
    });
    // In the till's search field the code is already there: Tab submits its form instead of leaving the field.
    expect(type(new Wedge(), '4006381333931', { target: 'search', suffix: 'Tab' }).at(-1)).toEqual({
      kind: 'submit',
    });
    expect(
      type(new Wedge(), '4006381333931', { target: 'editable', inDialog: true, suffix: 'Tab' }).at(-1),
    ).toEqual({
      kind: 'blocked',
      code: '4006381333931',
      restore: true,
    });
    // A person pressing Tab after typing keeps normal focus movement.
    expect(type(new Wedge(), '1250', { target: 'editable', gap: 150, suffix: 'Tab' }).at(-1)).toEqual({
      kind: 'pass',
    });
  });

  it('completes a scan without a suffix once the burst pauses', () => {
    const wedge = new Wedge();
    const keys = type(wedge, '4006381333931', { enter: false });
    expect(keys.every((a) => a.kind === 'hold')).toBe(true);
    const last = 1000 + 12 * 8;
    expect(wedge.flush(last + 60)).toBe(''); // a burst is never handed back as typing
    expect(wedge.idle(last + 60)).toBeNull(); // a suffix may still come
    expect(wedge.idle(last + 200)).toEqual({ kind: 'scan', code: '4006381333931', restore: false });
    expect(wedge.idle(last + 400)).toBeNull();

    const field = new Wedge();
    type(field, '96385074', { target: 'editable', enter: false });
    expect(field.idle(5000)).toEqual({ kind: 'scan', code: '96385074', restore: true });
    const search = new Wedge();
    type(search, '96385074', { target: 'search', enter: false });
    expect(search.idle(5000)).toEqual({ kind: 'submit' });
    const dialog = new Wedge();
    type(dialog, '96385074', { target: 'other', inDialog: true, enter: false });
    expect(dialog.idle(5000)).toEqual({ kind: 'blocked', code: '96385074', restore: false });
  });

  it('never takes a person typing or a held-down key for a suffix-less scan', () => {
    const slow = new Wedge();
    type(slow, '1250', { target: 'search', gap: 150, enter: false });
    expect(slow.idle(5000)).toBeNull();
    const short = new Wedge();
    type(short, '12', { target: 'search', enter: false });
    expect(short.idle(5000)).toBeNull();
    const held = new Wedge();
    for (let i = 0; i < 8; i++)
      expect(
        held.key({ key: 'a', time: 1000 + i * 30, target: 'search', inDialog: false, repeat: i > 0 }),
      ).toEqual(i === 0 ? { kind: 'pass', start: true } : { kind: 'pass' });
    expect(held.idle(5000)).toBeNull();
  });

  it('cleans CR/LF, spaces and AIM symbology prefixes from QR and 2D scans', () => {
    expect(cleanCode(' 4006381333931\r\n')).toBe('4006381333931');
    expect(cleanCode(']E04006381333931')).toBe('4006381333931');
    expect(cleanCode(']Q14006381333931\r')).toBe('4006381333931');
    expect(cleanCode(']C1DL0A1B2C3D4E5F')).toBe('DL0A1B2C3D4E5F');
    expect(cleanCode(']')).toBe(']');
    expect(barcodeCandidates('4006381333931\r\n')).toEqual(['4006381333931']);
    expect(barcodeCandidates(']d24006381333931')).toEqual(['4006381333931']);
  });

  it('finds the GTIN inside a GS1 QR or DataMatrix element string', () => {
    expect(barcodeCandidates('010400638133393117261231')).toEqual([
      '010400638133393117261231',
      '4006381333931',
      '04006381333931',
    ]);
    expect(barcodeCandidates('(01)04006381333931')).toEqual([
      '(01)04006381333931',
      '4006381333931',
      '04006381333931',
    ]);
    // A 16-digit internal code that merely starts with 01 gets no GTIN without a valid check digit.
    expect(barcodeCandidates('0112345678901234')).toEqual(['0112345678901234']);
  });
});

describe('scan fields (Add product barcode, Products search)', () => {
  const burst = (field: ScanBurst, text: string, start = 1000, gap = 8) => {
    let time = start;
    for (const key of text) {
      expect(field.key(key, time)).toBe(false);
      time += gap;
    }
    return time - gap;
  };

  it('ends a scan on Enter or Tab right after a burst', () => {
    const field = new ScanBurst();
    let last = burst(field, '4006381333931');
    expect(field.key('Tab', last + 10)).toBe(true);
    last = burst(field, '96385074', 2000);
    expect(field.key('Enter', last + 10)).toBe(true);
    // Typed by a person: Tab is just Tab.
    last = burst(field, '1250', 3000, 200);
    expect(field.key('Tab', last + 10)).toBe(false);
  });

  it('ends a scan without a suffix on the pause after the burst', () => {
    const field = new ScanBurst();
    const last = burst(field, '4006381333931');
    expect(field.idle(last + 50)).toBe(false);
    expect(field.idle(last + 200)).toBe(true);
    expect(field.idle(last + 300)).toBe(false);
    burst(field, '125', 5000);
    expect(field.idle(6000)).toBe(false);
    const held = new ScanBurst();
    for (let i = 0; i < 6; i++) held.key('a', 1000 + i * 30, i > 0);
    expect(held.idle(5000)).toBe(false);
  });
});
