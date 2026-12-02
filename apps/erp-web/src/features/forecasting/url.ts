/**
 * Shareable Forecasts filters (V34): `/forecasts?item=&asOf=&horizonWeeks=`.
 *
 * A parameter is only in the URL when the planner chose it. Without `asOf` the page forecasts as of the business date
 * (`today()`, Asia/Colombo), so a link without a date stays current; a chosen date pins the view for whoever opens the
 * link. Invalid values (unreal or future dates, horizons outside 1–12) fall back to the defaults and are removed from
 * the URL instead of reaching the API.
 */
export const FORECAST_HORIZONS = Array.from({ length: 12 }, (_, i) => i + 1);
export const DEFAULT_HORIZON_WEEKS = 4;
/** The API rejects years before 2 (`ForecastQuery`). */
const EARLIEST_AS_OF = '0002-01-01';

export type ForecastFilters = { itemId: string; asOf: string; horizonWeeks: number };

/** Roles that can open `/forecasts` (the route's `ADMIN`, `PLANNER`); `can()` always includes ADMIN. */
export const canOpenForecasts = (can: (...roles: string[]) => boolean) => can('PLANNER');

function validDate(value: string, businessToday: string) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value) || value < EARLIEST_AS_OF || value > businessToday) return false;
  const parsed = new Date(`${value}T00:00:00Z`);
  return Number.isFinite(parsed.getTime()) && parsed.toISOString().slice(0, 10) === value;
}

const validHorizon = (value: string) => /^(?:[1-9]|1[0-2])$/.test(value);

export function readForecastFilters(params: URLSearchParams, businessToday: string): ForecastFilters {
  const asOf = params.get('asOf')?.trim() ?? '';
  const horizon = params.get('horizonWeeks')?.trim() ?? '';
  return {
    itemId: params.get('item')?.trim() ?? '',
    asOf: validDate(asOf, businessToday) ? asOf : businessToday,
    horizonWeeks: validHorizon(horizon) ? Number(horizon) : DEFAULT_HORIZON_WEEKS,
  };
}

/** Parameters present in the URL whose values `readForecastFilters` ignores, to be removed from the address bar. */
export function invalidForecastParams(params: URLSearchParams, businessToday: string) {
  const invalid: string[] = [];
  const item = params.get('item');
  const asOf = params.get('asOf');
  const horizon = params.get('horizonWeeks');
  if (item != null && !item.trim()) invalid.push('item');
  if (asOf != null && !validDate(asOf.trim(), businessToday)) invalid.push('asOf');
  if (horizon != null && !validHorizon(horizon.trim())) invalid.push('horizonWeeks');
  return invalid;
}

/** Query string for the given filters; `asOf` and `horizonWeeks` are left out when not given. */
export function forecastSearch(filters: { itemId?: string; asOf?: string; horizonWeeks?: number }) {
  const query = new URLSearchParams();
  if (filters.itemId) query.set('item', filters.itemId);
  if (filters.asOf) query.set('asOf', filters.asOf);
  if (filters.horizonWeeks) query.set('horizonWeeks', String(filters.horizonWeeks));
  return query;
}

/** Link to one finished item's forecast as of the business date, with the default horizon. */
export const forecastItemLink = (itemId: string) => `/forecasts?${forecastSearch({ itemId })}`;
