import { describe, expect, it } from 'vitest';
import {
  addSerials,
  baseQuantity,
  coverageLabel,
  expectedCount,
  formatProblem,
  imeiCheck,
  luhnValid,
  serialFeedback,
  serialEntryFields,
  serialListProblem,
  customerHidden,
  splitSerials,
  statusMoves,
} from './serials';
import { entryFeedback } from './SerialEntryDialog';
import { settingsBody, trackingBlocker } from './forms';
import { lineFactor, lineSerialProps, prefillReturn, returnSerials, withFactors } from './PosSerials';
import { trackedLines, unassignedLines } from './TransferSerials';
import { addToCart, cartBody, cartProblem, emptyCart } from '../pos/cart';
import { auditLabel } from '../audit/auditLabel';
import type { Details } from '../pos/catalogBrowse';
import { toEntry } from '../pos/sale';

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

  it('takes a partial list up to the quantity for a lot registered in parts', () => {
    expect(serialListProblem(['A1'], 3, 'ANY', true)).toBe('');
    expect(serialListProblem([], 3, 'ANY', true)).toBe('Scan at least one serial.');
    expect(serialListProblem(['A1', 'A2', 'A3', 'A4'], 3, 'ANY', true)).toMatch(/^Too many serials/);
  });

  it('refuses duplicates (case-insensitive) and invalid IMEIs in the list', () => {
    expect(serialListProblem(['a1', 'A1'], 2)).toBe('A1 is entered twice.');
    expect(serialListProblem([BAD_IMEI], 1, 'IMEI')).toMatch(/check digit/);
  });
});

describe('scanning and pasting', () => {
  it('splits pasted lists, upper-cases and skips duplicates', () => {
    expect(splitSerials(' a1\nA2, A3;\tA4 \n\n')).toEqual(['A1', 'A2', 'A3', 'A4']);
    // An IMEI printed in digit groups stays one serial; whole IMEIs side by side stay apart.
    expect(splitSerials('35 847211 000014 7')).toEqual(['358472110000147']);
    expect(splitSerials('358472110000147 358472110000220')).toEqual(['358472110000147', '358472110000220']);
    expect(splitSerials('35 847211 000014 7\n35 847211 000022 0')).toEqual([
      '358472110000147',
      '358472110000220',
    ]);
    expect(splitSerials('12 34 SN-9')).toEqual(['12', '34', 'SN-9']);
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
    // Back in stock from defective is a quality decision (WAREHOUSE, QUALITY), not a sales one.
    expect(statusMoves('DEFECTIVE', { scrap: false })).toEqual([]);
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
  const row = {
    id: 'phone:pcs',
    item_id: 'phone',
    unit: 'box',
    name: 'Phone X',
    sku: 'PH-X',
    unit_price: '100',
    serial_tracked: true,
    serial_format: 'IMEI',
  };
  const tracked = addToCart(emptyCart(), toEntry(row)).lines[0];
  const plain = addToCart(emptyCart(), toEntry({ ...row, serial_tracked: false, serial_format: null }))
    .lines[0];
  const details: Details = new Map([['phone', { item_id: 'phone', uom: 'pcs', units: { box: 5 } }]]);

  it('takes tracking and format from the till row, and nothing for an untracked row', () => {
    expect(tracked).toMatchObject({ serialTracked: true, serialFormat: 'IMEI' });
    expect('serialTracked' in plain).toBe(false);
    expect(serialEntryFields({ serial_tracked: true })).toEqual({ serialTracked: true, serialFormat: 'ANY' });
  });

  it('counts serials in base units: 2 boxes of 5 need 10', () => {
    expect(baseQuantity('2', 5)).toBe('10');
    expect(lineFactor({ itemId: 'phone', unit: 'box' }, details)).toBe(5);
    expect(lineFactor({ itemId: 'phone', unit: 'pcs' }, details)).toBe(1);
    expect(lineFactor({ itemId: 'other', unit: 'box' }, details)).toBeUndefined();
    const lines = withFactors([{ ...tracked, quantity: '2' }], details);
    expect(lines[0].serialFactor).toBe(5);
    expect(withFactors(lines, details)).toBe(lines);
    expect(cartProblem({ ...emptyCart(), lines })).toBe('Phone X: Scan 10 more serials: 0 of 10 entered.');
  });

  it('blocks checkout until a tracked line has one valid serial per base unit', () => {
    const cart = { ...emptyCart(), lines: [{ ...tracked, serialFormat: 'ANY' as const, quantity: '2' }] };
    expect(cartProblem(cart)).toBe('Phone X: Scan 2 more serials: 0 of 2 entered.');
    const scanned = { ...cart, lines: [{ ...cart.lines[0], serials: ['SN1', 'SN2'] }] };
    expect(cartProblem(scanned)).toBe('');
    expect(cartBody(scanned).lines[0]).toMatchObject({ serials: ['SN1', 'SN2'] });
  });

  it('leaves serials out of an untracked line body', () => {
    expect('serials' in cartBody({ ...emptyCart(), lines: [plain] }).lines[0]).toBe(false);
  });

  it('reads a receipt line and prefills a full return from its returnable serials', () => {
    const line = {
      serial_tracked: true,
      serial_format: 'IMEI',
      factor: '5.000000',
      unit: 'box',
      returnable_serials: [IMEI, '356938035643809'],
    };
    expect(lineSerialProps(line)).toEqual({
      tracked: true,
      format: 'IMEI',
      factor: 5,
      unit: 'box',
      returnable: [IMEI, '356938035643809'],
    });
    expect(lineSerialProps({ serial_tracked: true, unit: 'box', factor: 5 }, false)).toEqual({
      tracked: true,
      format: 'ANY',
      factor: 1,
      unit: 'box',
    });
    // A receipt line sold before the item was tracked recorded no serials: returned without them.
    expect(lineSerialProps({ ...line, serials: [], returnable_serials: [] }).tracked).toBe(false);
    expect(lineSerialProps({ ...line, serials: [IMEI] }).tracked).toBe(true);
    expect(prefillReturn(['sn1', 'sn2'], '2')).toEqual(['SN1', 'SN2']);
    expect(prefillReturn(['sn1', 'sn2'], '1')).toEqual([]);
    expect(
      prefillReturn(
        Array.from({ length: 5 }, (_, i) => `S${i}`),
        '1',
        5,
      ),
    ).toHaveLength(5);
  });

  it('flags a serial that is not returnable on the receipt line', () => {
    expect(
      entryFeedback(['SN9'], [], 'ANY', { SN9: 'Not sold on this receipt line, or already returned.' }),
    ).toEqual({
      tone: 'invalid',
      text: 'SN9: Not sold on this receipt line, or already returned.',
    });
  });

  it('reads and checks a return line from the form, in base units', () => {
    const form = new FormData();
    expect(returnSerials(form, 'l1-serials', '1', 'Phone X')).toEqual({});
    form.set('l1-serials', 'sn1\nsn2');
    expect(returnSerials(form, 'l1-serials', '2', 'Phone X')).toEqual({ serials: ['SN1', 'SN2'] });
    expect(() => returnSerials(form, 'l1-serials', '3', 'Phone X')).toThrow(
      'Phone X: Scan 1 more serial: 2 of 3 entered.',
    );
    expect(() => returnSerials(form, 'l1-serials', '1', 'Phone X', 5)).toThrow(
      'Phone X: Scan 3 more serials: 2 of 5 entered.',
    );
  });
});

describe('transfer assignment', () => {
  const line = (no: number, tracked: boolean, quantity: string | number, serials: string[]) => ({
    line_id: `l${no}`,
    line_no: no,
    item_id: 'phone',
    sku: 'PH-X',
    serial_tracked: tracked,
    serial_format: 'ANY' as const,
    quantity,
    serials,
  });

  it('keeps only tracked lines and lists those still short of serials', () => {
    const lines = [line(1, true, '2.000000', ['SN1', 'SN2']), line(2, true, 1, []), line(3, false, 4, [])];
    expect(trackedLines(lines).map((l) => l.line_no)).toEqual([1, 2]);
    expect(unassignedLines(lines).map((l) => l.line_no)).toEqual([2]);
  });
});

describe('customer data in serial reads', () => {
  it('treats a sale or warranty row without its sale id as hidden for this role', () => {
    expect(customerHidden({ sale_id: null, customer_name: null })).toBe(true);
    expect(customerHidden({ sale_id: 'S1', customer_name: null })).toBe(false);
    expect(customerHidden({ serial: 'X' })).toBe(false);
  });
});

describe('serial audit labels', () => {
  it('reads the V112 audit actions', () => {
    expect(auditLabel('SERIALS_REGISTERED')).toBe('Serial numbers registered on a lot');
    expect(auditLabel('WARRANTY_CUSTOMER_LINKED')).toBe('Warranty customer linked');
  });
});
