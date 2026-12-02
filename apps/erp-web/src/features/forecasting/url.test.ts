import { describe, expect, it } from 'vitest';
import { forecastItemLink, readForecastFilters } from './url';

const businessToday = '2026-12-02';
const read = (query: string) => readForecastFilters(new URLSearchParams(query), businessToday);

describe('forecast URLs', () => {
  it('restores a finished item, calendar date and forecast horizon', () => {
    expect(read('item=finished-28&asOf=2024-02-29&horizonWeeks=12')).toEqual({
      itemId: 'finished-28',
      asOf: '2024-02-29',
      horizonWeeks: 12,
    });
  });

  it('defaults omitted or blank settings to the Colombo business date and four weeks', () => {
    expect(read('item=&asOf=&horizonWeeks=')).toEqual({
      itemId: '',
      asOf: businessToday,
      horizonWeeks: 4,
    });
  });

  it('rejects invalid and future dates instead of requesting a forecast for them', () => {
    for (const date of ['2026-02-29', '2026-12-03', '0001-01-01', '02-12-2026']) {
      expect(read(`asOf=${date}`).asOf).toBe('');
    }
  });

  it('falls back to four weeks for invalid or out-of-range horizons', () => {
    for (const weeks of ['0', '13', '-1', '2.5', '1e1']) {
      expect(read(`horizonWeeks=${weeks}`).horizonWeeks).toBe(4);
    }
  });

  it('encodes the item ID and fixes the date and horizon in a drawer link', () => {
    const itemId = 'ITEM+/7 &?';
    const [path, query] = forecastItemLink(itemId, '2026-11-30').split('?');
    expect(path).toBe('/forecasts');
    expect(read(query)).toEqual({ itemId, asOf: '2026-11-30', horizonWeeks: 4 });
  });
});
