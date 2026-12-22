import { describe, expect, it } from 'vitest';
import {
  addSerials,
  expectedCount,
  imeiCheck,
  imeiProblem,
  luhnValid,
  serialListProblem,
  splitSerials,
} from './serials';

// 490154203237518 is the well-known sample IMEI with a valid check digit.
const IMEI = '490154203237518';
const BAD_IMEI = '490154203237517';

describe('IMEI validation feedback', () => {
  it('accepts a 15-digit IMEI with a correct Luhn check digit', () => {
    expect(luhnValid(IMEI)).toBe(true);
    expect(imeiCheck(IMEI)).toEqual({ kind: 'valid', message: 'IMEI check digit is correct.' });
    expect(imeiCheck('49-015420-323751-8').kind).toBe('valid');
  });

  it('rejects a wrong check digit and a 14-digit number', () => {
    expect(imeiCheck(BAD_IMEI).kind).toBe('invalid');
    expect(imeiCheck(BAD_IMEI).message).toMatch(/check digit/);
    expect(imeiCheck('49015420323751').message).toMatch(/15 digits/);
  });

  it('treats letters and other lengths as plain serials', () => {
    expect(imeiCheck('SN-AB12345').kind).toBe('none');
    expect(imeiCheck('1234').kind).toBe('none');
    expect(imeiProblem('SN-AB12345', false)).toBe('');
  });

  it('demands an IMEI when the item requires one', () => {
    expect(imeiProblem('SN-AB12345', true)).toBe('This item needs a 15-digit IMEI.');
    expect(imeiProblem(IMEI, true)).toBe('');
  });
});

describe('serial count must match the quantity', () => {
  it('asks for more serials when fewer than the quantity are entered', () => {
    expect(serialListProblem(['A1'], 3)).toBe('Scan 2 more serials: 1 of 3 entered.');
    expect(serialListProblem([], '1')).toBe('Scan 1 more serial: 0 of 1 entered.');
  });

  it('refuses more serials than the quantity', () => {
    expect(serialListProblem(['A1', 'A2', 'A3'], 2)).toMatch(
      /Too many serials: 3 entered for a quantity of 2/,
    );
  });

  it('accepts an exact count and refuses fractional quantities', () => {
    expect(serialListProblem(['A1', 'A2'], '2')).toBe('');
    expect(serialListProblem(['A1'], '1.5')).toBe('A serial-tracked item is counted in whole units.');
    expect(expectedCount('0')).toBeNull();
    expect(expectedCount('1,000')).toBe(1000);
  });

  it('refuses duplicates and invalid IMEIs in the list', () => {
    expect(serialListProblem(['a1', 'A1'], 2)).toBe('A1 is entered twice.');
    expect(serialListProblem([BAD_IMEI], 1)).toMatch(/check digit/);
  });
});

describe('scanning and pasting', () => {
  it('splits pasted lists and skips duplicates case-insensitively', () => {
    expect(splitSerials(' A1\nA2, A3;\tA4 \n\n')).toEqual(['A1', 'A2', 'A3', 'A4']);
    expect(addSerials(['A1'], ['a1', 'B2', ' ', 'B2'])).toEqual({
      list: ['A1', 'B2'],
      duplicates: ['a1', 'B2'],
    });
  });
});
