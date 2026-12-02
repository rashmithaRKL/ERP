export const FORECAST_HORIZONS = Array.from({ length: 12 }, (_, i) => i + 1);
const DEFAULT_HORIZON = 4;
const EARLIEST_AS_OF = '0002-01-01';

export function readForecastFilters(params: URLSearchParams, businessToday: string) {
  const itemId = params.get('item')?.trim() ?? '';
  const requestedDate = params.get('asOf')?.trim() || businessToday;
  const date = new Date(`${requestedDate}T00:00:00Z`);
  const validDate =
    /^\d{4}-\d{2}-\d{2}$/.test(requestedDate) &&
    requestedDate >= EARLIEST_AS_OF &&
    requestedDate <= businessToday &&
    Number.isFinite(date.getTime()) &&
    date.toISOString().slice(0, 10) === requestedDate;
  const horizon = params.get('horizonWeeks');
  const horizonWeeks = horizon && /^(?:[1-9]|1[0-2])$/.test(horizon) ? Number(horizon) : DEFAULT_HORIZON;
  return { itemId, asOf: validDate ? requestedDate : '', horizonWeeks };
}

/** Include the business date so a shared link retains the same forecast settings. */
export function forecastItemLink(itemId: string, asOf: string) {
  const query = new URLSearchParams({ item: itemId, asOf, horizonWeeks: String(DEFAULT_HORIZON) });
  return `/forecasts?${query}`;
}
