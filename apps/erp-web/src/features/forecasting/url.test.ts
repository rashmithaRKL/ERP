import { describe, expect, it } from 'vitest';
import {
  canOpenForecasts,
  forecastItemLink,
  forecastSearch,
  invalidForecastParams,
  readForecastFilters,
} from './url';

const businessToday = '2026-12-02';
const read = (query: string) => readForecastFilters(new URLSearchParams(query), businessToday);
const invalid = (query: string) => invalidForecastParams(new URLSearchParams(query), businessToday);

describe('forecast URLs', () => {
  it('restores a finished item, calendar date and forecast horizon', () => {
    expect(read('item=finished-28&asOf=2024-02-29&horizonWeeks=12')).toEqual({
      itemId: 'finished-28',
      asOf: '2024-02-29',
      horizonWeeks: 12,
    });
    expect(invalid('item=finished-28&asOf=2024-02-29&horizonWeeks=12')).toEqual([]);
  });

  it('defaults omitted settings to the business date and four weeks', () => {
    expect(read('')).toEqual({ itemId: '', asOf: businessToday, horizonWeeks: 4 });
    expect(invalid('')).toEqual([]);
  });

  it('treats blank settings as omitted and marks them for removal', () => {
    expect(read('item=%20&asOf=&horizonWeeks=')).toEqual({
      itemId: '',
      asOf: businessToday,
      horizonWeeks: 4,
    });
    expect(invalid('item=%20&asOf=&horizonWeeks=')).toEqual(['item', 'asOf', 'horizonWeeks']);
  });

  it('falls back to the business date for unreal or malformed dates', () => {
    for (const date of [
      '2026-02-29',
      '2026-13-01',
      '2026-04-31',
      '0001-12-31',
      '02-12-2026',
      '2026-1-5',
      'today',
    ]) {
      expect(read(`asOf=${date}`).asOf).toBe(businessToday);
      expect(invalid(`asOf=${date}`)).toEqual(['asOf']);
    }
  });

  it('falls back to the business date for future dates but accepts the business date itself', () => {
    expect(read('asOf=2026-12-03').asOf).toBe(businessToday);
    expect(read('asOf=2027-01-01').asOf).toBe(businessToday);
    expect(invalid('asOf=2026-12-03')).toEqual(['asOf']);
    expect(read('asOf=2026-12-02').asOf).toBe('2026-12-02');
    expect(read('asOf=0002-01-01').asOf).toBe('0002-01-01');
  });

  it('accepts horizons of 1 to 12 weeks and falls back to four otherwise', () => {
    expect(read('horizonWeeks=1').horizonWeeks).toBe(1);
    expect(read('horizonWeeks=12').horizonWeeks).toBe(12);
    for (const weeks of ['0', '13', '-1', '2.5', '1e1', '04', 'four', ' ']) {
      expect(read(`horizonWeeks=${encodeURIComponent(weeks)}`).horizonWeeks).toBe(4);
      expect(invalid(`horizonWeeks=${encodeURIComponent(weeks)}`)).toEqual(['horizonWeeks']);
    }
  });

  it('round-trips every horizon, date and awkward item ID through the query string', () => {
    for (const horizonWeeks of [1, 4, 7, 12]) {
      for (const asOf of ['2024-02-29', '2026-01-01', businessToday]) {
        const filters = { itemId: 'ITEM+/7 &?#%é', asOf, horizonWeeks };
        expect(read(forecastSearch(filters).toString())).toEqual(filters);
      }
    }
  });

  it('leaves the date out of item links so they forecast as of the business date', () => {
    const itemId = 'ITEM+/7 &?';
    const [path, query] = forecastItemLink(itemId).split('?');
    expect(path).toBe('/forecasts');
    expect(new URLSearchParams(query).has('asOf')).toBe(false);
    expect(read(query)).toEqual({ itemId, asOf: businessToday, horizonWeeks: 4 });
  });

  it('shows forecast links to exactly the roles of the /forecasts route', async () => {
    const { routes } = await import('../../app/routes');
    const roles = routes.find((route) => route.path === '/forecasts')?.roles ?? [];
    const can =
      (role: string) =>
      (...allowed: string[]) =>
        ['ADMIN', ...allowed].includes(role);
    for (const role of [
      'ADMIN',
      'PLANNER',
      'WAREHOUSE',
      'SALES',
      'FINANCE',
      'VIEWER',
      'OPERATOR',
      'QUALITY',
    ]) {
      expect(canOpenForecasts(can(role))).toBe(roles.includes(role));
    }
  });
});
