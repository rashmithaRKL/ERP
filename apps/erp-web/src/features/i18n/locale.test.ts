import { afterEach, describe, expect, it, vi } from 'vitest';
import { catalogs, translate } from './catalog';
import { dateIn, dateTag } from '../../lib/format';
import {
  formatLocaleDate,
  formatLocaleDateTime,
  formatLocaleNumber,
  localeLanguage,
  localeStorageKey,
  persistLocale,
  readLocale,
} from './locale';

afterEach(() => vi.unstubAllGlobals());

describe('browser locale preference', () => {
  it('round-trips Sinhala and keeps English as the default for stale or unsupported values', () => {
    const stored = new Map<string, string>();
    vi.stubGlobal('localStorage', {
      getItem: (key: string) => stored.get(key) ?? null,
      setItem: (key: string, value: string) => stored.set(key, value),
    });

    expect(readLocale()).toBe('en-LK');
    persistLocale('si-LK');
    expect(stored.get(localeStorageKey)).toBe('si-LK');
    expect(readLocale()).toBe('si-LK');
    persistLocale('ta-LK');
    expect(readLocale()).toBe('ta-LK');
    stored.set(localeStorageKey, 'unsupported');
    expect(readLocale()).toBe('en-LK');
  });

  it('allows use when browser storage is blocked', () => {
    const denied = () => {
      throw new Error('Storage blocked');
    };
    vi.stubGlobal('localStorage', { getItem: denied, setItem: denied });

    expect(readLocale()).toBe('en-LK');
    expect(() => persistLocale('si-LK')).not.toThrow();
  });
});

describe('message catalogs', () => {
  it('covers each English key in Sinhala and preserves the reporting-period placeholder', () => {
    expect(Object.keys(catalogs['si-LK']).sort()).toEqual(Object.keys(catalogs['en-LK']).sort());
    expect(translate('si-LK', 'shell.lastDays')).toContain('{days}');
    expect(translate('en-LK', 'shell.lastDays')).toContain('{days}');
    expect(translate('si-LK', 'settings.language')).not.toBe(translate('en-LK', 'settings.language'));
  });

  it('uses English for an unknown locale or an unavailable translation', () => {
    expect(translate('unsupported', 'settings.language')).toBe('Interface language');

    const localized = catalogs['si-LK'];
    const translation = localized['settings.language'];
    try {
      delete localized['settings.language'];
      expect(translate('si-LK', 'settings.language')).toBe('Interface language');
    } finally {
      localized['settings.language'] = translation;
    }
  });
});

describe('locale-aware display', () => {
  it('preserves a calendar date and uses the Colombo day boundary for instants', () => {
    const december = formatLocaleDate('si-LK', '2026-12-01');
    expect(formatLocaleDate('si-LK', '2026-11-30T18:30:00Z')).toBe(december);
    expect(formatLocaleDate('si-LK', '2026-11-30T18:29:59Z')).toBe(formatLocaleDate('si-LK', '2026-11-30'));
    expect(december).not.toBe(formatLocaleDate('en-LK', '2026-12-01'));
  });

  it('handles missing or invalid date values without relying on the browser timezone', () => {
    expect(formatLocaleDate('en-LK', undefined)).toBe('—');
    expect(formatLocaleDate('en-LK', '2026-02-29')).toBe('—');
    expect(formatLocaleDate('en-LK', '2026-12-01T00:00')).toBe('—');
  });

  it('writes a date and time in Sinhala and Tamil on the Colombo clock, whatever the browser zone', () => {
    for (const locale of ['si-LK', 'ta-LK'] as const) {
      const evening = formatLocaleDateTime(locale, '2026-12-26T18:29:00Z');
      expect(evening).toMatch(/23[.:]59/); // Sinhala writes the time with a dot
      expect(evening).toContain('26');
      expect(formatLocaleDateTime(locale, '2026-12-26T18:30:00Z')).toMatch(/00[.:]00/);
      expect(formatLocaleDateTime(locale, '2026-12-26T18:30:00Z')).toContain('27');
      expect(evening).not.toBe(formatLocaleDateTime('en-LK', '2026-12-26T18:29:00Z'));
      expect(formatLocaleDateTime(locale, '2026-12-26 18:29')).toBe('—');
    }
    expect(formatLocaleDate('ta-LK', '2026-12-01')).not.toBe(formatLocaleDate('en-LK', '2026-12-01'));
  });

  it('names months in the screen language and keeps day-first English elsewhere', () => {
    expect(dateTag('si-LK')).toBe('si-LK');
    expect(dateTag('ta-LK')).toBe('ta-LK');
    expect(dateTag('en-LK')).toBe('en-GB');
    expect(dateTag()).toBe('en-GB');
    expect(dateIn('2026-12-26')).toBe('26 Dec');
    expect(dateIn('2026-12-26', 'si-LK')).not.toBe('26 Dec');
    expect(dateIn('2026-12-26', 'ta-LK')).not.toBe(dateIn('2026-12-26', 'si-LK'));
    expect(dateIn('', 'si-LK')).toBe('—');
    expect(localeLanguage('ta-LK')).toBe('ta');
    expect(localeLanguage('en-LK')).toBe('en');
  });

  it('formats display quantities with the requested precision', () => {
    expect(formatLocaleNumber('si-LK', 1234.567, 2)).toBe(
      new Intl.NumberFormat('si-LK', { maximumFractionDigits: 2 }).format(1234.567),
    );
    expect(formatLocaleNumber('si-LK', Number.POSITIVE_INFINITY)).toBe('—');
  });
});
