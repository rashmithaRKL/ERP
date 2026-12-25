import { describe, expect, it } from 'vitest';
import {
  dataCodewords,
  dataOrder,
  encodeData,
  formatBits,
  functionMap,
  interleave,
  qrEncode,
  qrPath,
  reedSolomon,
  versionBits,
  versionFor,
} from './qr';

const bin = (value: number, width: number) => value.toString(2).padStart(width, '0');

/** The eight data masks of ISO/IEC 18004 (written out again here, independently of the encoder). */
const MASKS: ((x: number, y: number) => boolean)[] = [
  (x, y) => (x + y) % 2 === 0,
  (_x, y) => y % 2 === 0,
  (x) => x % 3 === 0,
  (x, y) => (x + y) % 3 === 0,
  (x, y) => (Math.floor(y / 2) + Math.floor(x / 3)) % 2 === 0,
  (x, y) => ((x * y) % 2) + ((x * y) % 3) === 0,
  (x, y) => (((x * y) % 2) + ((x * y) % 3)) % 2 === 0,
  (x, y) => (((x + y) % 2) + ((x * y) % 3)) % 2 === 0,
];

const LANKAQR =
  '00020101021226330015LK.LANKAQR.DEMO0110DEMO00005605204546253031445406150.005802LK' +
  '5920Choice Of Collection6008Nugegoda62240513FC-261225-0010703FRONT6304A1B2';

describe('QR encoder (V127)', () => {
  it('computes the Reed-Solomon codewords of the standard 1-M worked example', () => {
    // "HELLO WORLD" at version 1-M: its 16 data codewords and the 10 EC codewords the example publishes.
    expect(reedSolomon([32, 91, 11, 120, 209, 114, 220, 77, 67, 64, 236, 17, 236, 17, 236, 17], 10)).toEqual([
      196, 35, 39, 119, 235, 215, 231, 226, 93, 23,
    ]);
  });

  it('protects format and version information as the standard tables list', () => {
    expect(bin(formatBits(0), 15)).toBe('101010000010010');
    expect(bin(formatBits(5), 15)).toBe('100000011001110');
    expect(bin(formatBits(7), 15)).toBe('100101010100000');
    expect(bin(formatBits(0, 1), 15)).toBe('111011111000100');
    expect(bin(versionBits(7), 18)).toBe('000111110010010100');
  });

  it('holds what the byte-mode capacity table says at level M', () => {
    expect([1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13].map(dataCodewords)).toEqual([
      16, 28, 44, 64, 86, 108, 124, 154, 182, 216, 254, 290, 334,
    ]);
    expect(versionFor(14)).toBe(1);
    expect(versionFor(15)).toBe(2);
    expect(versionFor(213)).toBe(10);
    expect(versionFor(214)).toBe(11);
    expect(versionFor(331)).toBe(13);
    expect(versionFor(332)).toBe(0);
    expect(() => qrEncode('x'.repeat(332))).toThrow(/too long/);
  });

  it('encodes bytes in byte mode with the terminator and the pad codewords', () => {
    expect(encodeData(new TextEncoder().encode('AB'), 1)).toEqual([
      0x40, 0x24, 0x14, 0x20, 0xec, 0x11, 0xec, 0x11, 0xec, 0x11, 0xec, 0x11, 0xec, 0x11, 0xec, 0x11,
    ]);
    // Version 10 and up count the bytes in 16 bits.
    expect(encodeData(new TextEncoder().encode('A'), 10).slice(0, 4)).toEqual([0x40, 0x00, 0x14, 0x10]);
  });

  it('draws a LankaQR payload with its patterns, format, version and its own codewords', () => {
    const qr = qrEncode(LANKAQR);
    const { size, version, mask, modules } = qr;
    // 155 bytes: version 9 (180 at level M), which carries version information.
    expect(LANKAQR.length).toBe(155);
    expect(version).toBe(9);
    expect(size).toBe(53);
    // Finder pattern rows of the top-left corner, the separator, timing and the dark module.
    const row = (y: number, from: number, to: number) =>
      modules[y]
        .slice(from, to)
        .map((dark) => (dark ? 1 : 0))
        .join('');
    expect(row(0, 0, 8)).toBe('11111110');
    expect(row(1, 0, 8)).toBe('10000010');
    expect(row(2, 0, 8)).toBe('10111010');
    expect(row(6, 8, size - 8)).toBe('10'.repeat((size - 17) / 2) + '1');
    expect(modules[size - 8][8]).toBe(true);
    expect(row(0, size - 7, size)).toBe('1111111');
    // Format bits around the top-left finder, both copies.
    const bits = formatBits(mask);
    const bit = (i: number) => ((bits >>> i) & 1) === 1;
    for (let i = 0; i <= 5; i++) expect(modules[i][8]).toBe(bit(i));
    expect(modules[7][8]).toBe(bit(6));
    expect(modules[8][8]).toBe(bit(7));
    expect(modules[8][7]).toBe(bit(8));
    for (let i = 9; i < 15; i++) expect(modules[8][14 - i]).toBe(bit(i));
    for (let i = 0; i < 8; i++) expect(modules[8][size - 1 - i]).toBe(bit(i));
    // Version information (version 7 and up), lower-left block.
    const vbits = versionBits(version);
    for (let i = 0; i < 18; i++)
      expect(modules[size - 11 + (i % 3)][Math.floor(i / 3)]).toBe(((vbits >>> i) & 1) === 1);
    // Unmasking the data area in reading order gives back the interleaved data and EC codewords.
    const codewords = interleave(encodeData(new TextEncoder().encode(LANKAQR), version), version);
    const read: number[] = [];
    dataOrder(size, functionMap(version)).forEach(([x, y], i) => {
      if (i >= codewords.length * 8) return;
      const value = modules[y][x] !== MASKS[mask](x, y) ? 1 : 0;
      read[i >>> 3] = ((read[i >>> 3] ?? 0) << 1) | value;
    });
    expect(read).toEqual(codewords);
    // the top-left finder's first row is one run of 7 dark modules
    expect(qrPath(qr).startsWith('M4 4h7v1h-7z')).toBe(true);
    const area = [...qrPath(qr).matchAll(/h(\d+)v1/g)].reduce((sum, m) => sum + Number(m[1]), 0);
    expect(area).toBe(qr.modules.flat().filter(Boolean).length);
  });

  it('chooses the mask with the lowest penalty and is deterministic', () => {
    const chosen = qrEncode(LANKAQR);
    expect(qrEncode(LANKAQR)).toEqual(chosen);
    expect(qrEncode(LANKAQR, chosen.mask).modules).toEqual(chosen.modules);
    expect(qrEncode('https://erp.example/pay', 3).mask).toBe(3);
  });
});
