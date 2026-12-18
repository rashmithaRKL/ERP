import { describe, expect, it } from 'vitest';
import {
  barcodeCandidates,
  cleanCode,
  gtinValid,
  lookupFirst,
  looksLikeScaleLabel,
  pendingQuantity,
  scanProblem,
  splitQuantity,
  Wedge,
} from './scanner';
import type { KeyTarget, WedgeAction } from './scanner';

/** Feeds a string as key presses `gap` ms apart, then Enter; returns every action. */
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
  }: {
    gap?: number;
    start?: number;
    target?: KeyTarget;
    inDialog?: boolean;
    enter?: boolean;
    enterGap?: number;
  } = {},
): WedgeAction[] {
  const actions: WedgeAction[] = [];
  let time = start;
  for (const key of text) {
    actions.push(wedge.key({ key, time, target, inDialog }));
    time += gap;
  }
  if (enter)
    actions.push(wedge.key({ key: 'Enter', time: time - gap + (enterGap ?? gap), target, inDialog }));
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
