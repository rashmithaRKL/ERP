import { describe, expect, it } from 'vitest';
import {
  addSerials,
  coverageLabel,
  expectedCount,
  formatProblem,
  imeiCheck,
  luhnValid,
  serialFeedback,
  serialListProblem,
  splitSerials,
  statusMoves,
} from './serials';
import { entryFeedback } from './SerialEntryDialog';
import { settingsBody, trackingBlocker } from './forms';
import { returnSerials, withTracking } from './PosSerials';
import { unassignedLines } from './TransferSerials';
import { addToCart, cartBody, cartProblem, emptyCart } from '../pos/cart';

// 490154203237518 is the well-known sample IMEI with a valid check digit.
const IMEI = '490154203237518';
const BAD_IMEI = '490154203237517';

describe('IMEI validation feedback', () => {
  it('accepts a 15-digit IMEI with a correct Luhn check digit', () => {
    expect(luhnValid(IMEI)).toBe(true);
    expect(imeiCheck(IMEI)).toEqual({ kind: 'valid', message: 'IMEI check digit is correct.' });
    expect(formatProblem(IMEI, 'IMEI')).toBe('');
  });

  it('refuses a wrong check digit, a wrong length and separators on an IMEI item', () => {
    expect(formatProblem(BAD_IMEI, 'IMEI')).toMatch(/check digit/);
    expect(formatProblem('49015420323751', 'IMEI')).toMatch(/exactly 15 digits/);
    expect(formatProblem('49-015420-323751-8', 'IMEI')).toMatch(/exactly 15 digits/);
    expect(imeiCheck('49015420323751').message).toBe('An IMEI has 15 digits; this has 14.');
  });

  it('only warns about a failed IMEI check on an item with any-serial format', () => {
    expect(serialFeedback(BAD_IMEI, 'ANY')).toEqual({
      problem: '',
      warning: 'Not a valid IMEI: the check digit does not match.',
      imeiValid: false,
    });
    expect(serialFeedback(IMEI, 'ANY').imeiValid).toBe(true);
  });

  it('applies the server charset and length to any-serial items', () => {
    expect(formatProblem('sn-ab/12.3_x')).toBe('');
    expect(formatProblem('SN AB')).toMatch(/Use only letters/);
    expect(formatProblem('A'.repeat(61))).toMatch(/at most 60/);
  });

  it('describes what the entry box shows for a scan', () => {
    expect(entryFeedback([IMEI], [], 'IMEI')).toEqual({
      tone: 'valid',
      text: `${IMEI}: IMEI check digit is correct.`,
    });
    expect(entryFeedback([BAD_IMEI], [], 'IMEI')?.tone).toBe('invalid');
    expect(entryFeedback([BAD_IMEI], [], 'ANY')?.tone).toBe('warn');
    expect(entryFeedback(['SN1'], [], 'ANY', { SN1: 'It is sold.' })).toEqual({
      tone: 'invalid',
      text: 'SN1: It is sold.',
    });
    expect(entryFeedback([], ['SN1'], 'ANY')).toEqual({ tone: 'warn', text: 'Already entered: SN1.' });
  });
});

describe('serial count must match the quantity', () => {
  it('asks for more serials when fewer than the quantity are entered', () => {
    expect(serialListProblem(['A1'], 3)).toBe('Scan 2 more serials: 1 of 3 entered.');
    expect(serialListProblem([], '1')).toBe('Scan 1 more serial: 0 of 1 entered.');
  });

  it('refuses more serials than the quantity', () => {
    expect(serialListProblem(['A1', 'A2', 'A3'], 2)).toBe(
      'Too many serials: 3 entered for a quantity of 2. Remove 1.',
    );
  });

  it('accepts an exact count and refuses fractional quantities', () => {
    expect(serialListProblem(['A1', 'A2'], '2.000000')).toBe('');
    expect(serialListProblem(['A1'], '1.5')).toBe('A serial-tracked item is counted in whole units.');
    expect(expectedCount('0')).toBeNull();
    expect(expectedCount('1,000')).toBe(1000);
  });

  it('refuses duplicates (case-insensitive) and invalid IMEIs in the list', () => {
    expect(serialListProblem(['a1', 'A1'], 2)).toBe('A1 is entered twice.');
    expect(serialListProblem([BAD_IMEI], 1, 'IMEI')).toMatch(/check digit/);
  });
});

describe('scanning and pasting', () => {
  it('splits pasted lists, upper-cases and skips duplicates', () => {
    expect(splitSerials(' a1\nA2, A3;\tA4 \n\n')).toEqual(['A1', 'A2', 'A3', 'A4']);
    expect(addSerials(['A1'], ['a1', 'b2', ' ', 'B2'])).toEqual({
      list: ['A1', 'B2'],
      duplicates: ['A1', 'B2'],
    });
  });
});

describe('warranty lookup and settings', () => {
  it('labels coverage from the server row', () => {
    expect(coverageLabel({ coverage: 'IN_WARRANTY', days_left: 120 })).toEqual({
      label: 'In warranty · 120 days left',
      tone: 'green',
    });
    expect(coverageLabel({ coverage: 'IN_WARRANTY', days_left: 1 }).tone).toBe('amber');
    expect(coverageLabel({ coverage: 'EXPIRED', days_left: 0 }).label).toBe('Expired');
    expect(coverageLabel({ coverage: 'VOID', void_reason: 'RETURNED' }).label).toBe('Void · returned');
  });

  it('offers the allowed status moves by role', () => {
    expect(statusMoves('RETURNED', { scrap: false })).toEqual(['IN_STOCK', 'DEFECTIVE']);
    expect(statusMoves('DEFECTIVE', { scrap: false })).toEqual(['IN_STOCK']);
    expect(statusMoves('DEFECTIVE', { scrap: true })).toEqual(['IN_STOCK', 'SCRAPPED']);
    expect(statusMoves('SOLD', { scrap: true })).toEqual([]);
  });

  it('needs warranty months and type together', () => {
    expect(
      settingsBody({
        serialTracked: 'true',
        serialFormat: 'IMEI',
        warrantyMonths: '12',
        warrantyType: 'SELLER',
      }),
    ).toEqual({ serialTracked: true, serialFormat: 'IMEI', warrantyMonths: 12, warrantyType: 'SELLER' });
    expect(() => settingsBody({ serialTracked: 'true', warrantyMonths: '12', warrantyType: '' })).toThrow(
      /both/,
    );
    expect(() =>
      settingsBody({ serialTracked: 'true', warrantyMonths: '121', warrantyType: 'SELLER' }),
    ).toThrow(/1 to 120/);
  });

  it('only tracks stocked whole-piece items', () => {
    expect(trackingBlocker({ id: 'i', type: 'FINISHED_GOOD', uom: 'pcs' })).toBe('');
    expect(trackingBlocker({ id: 'i', type: 'SERVICE', uom: 'pcs' })).toMatch(/stocked/);
    expect(trackingBlocker({ id: 'i', type: 'RAW_MATERIAL', uom: 'kg' })).toMatch(/pcs/);
  });
});

describe('till and return serials', () => {
  const line = {
    ...addToCart(emptyCart(), {
      itemId: 'phone',
      chargeCode: null,
      unit: 'pcs',
      description: 'Phone X',
      sku: 'PH-X',
      unitPrice: '100',
      openPrice: false,
    }).lines[0],
  };

  it('marks tracked lines once and keeps the array when nothing changes', () => {
    const tracking = new Map([['phone', { tracked: true, format: 'IMEI' as const }]]);
    const marked = withTracking([line], tracking);
    expect(marked[0]).toMatchObject({ serialTracked: true, serialFormat: 'IMEI' });
    expect(withTracking(marked, tracking)).toBe(marked);
  });

  it('blocks checkout until a tracked line has one valid serial per unit', () => {
    const cart = { ...emptyCart(), lines: [{ ...line, quantity: '2', serialTracked: true }] };
    expect(cartProblem(cart)).toBe('Phone X: Scan 2 more serials: 0 of 2 entered.');
    const scanned = { ...cart, lines: [{ ...cart.lines[0], serials: ['SN1', 'SN2'] }] };
    expect(cartProblem(scanned)).toBe('');
    expect(cartBody(scanned).lines[0]).toMatchObject({ serials: ['SN1', 'SN2'] });
  });

  it('leaves serials out of an untracked line body', () => {
    expect('serials' in cartBody({ ...emptyCart(), lines: [line] }).lines[0]).toBe(false);
  });

  it('reads and checks a return line from the form', () => {
    const form = new FormData();
    expect(returnSerials(form, 'l1-serials', '1', 'Phone X')).toEqual({});
    form.set('l1-serials', 'sn1\nsn2');
    expect(returnSerials(form, 'l1-serials', '2', 'Phone X')).toEqual({ serials: ['SN1', 'SN2'] });
    expect(() => returnSerials(form, 'l1-serials', '3', 'Phone X')).toThrow(
      'Phone X: Scan 1 more serial: 2 of 3 entered.',
    );
  });
});

describe('transfer assignment', () => {
  it('lists lines still short of serials', () => {
    const lines = [
      {
        line_id: 'a',
        line_no: 1,
        item_id: 'phone',
        sku: 'PH-X',
        quantity: '2.000000',
        serials: ['SN1', 'SN2'],
      },
      { line_id: 'b', line_no: 2, item_id: 'phone', sku: 'PH-X', quantity: 1, serials: [] },
    ];
    expect(unassignedLines(lines).map((l) => l.line_no)).toEqual([2]);
  });
});
