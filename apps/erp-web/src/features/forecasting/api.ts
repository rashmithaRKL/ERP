import { useInfiniteQuery, useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';

export type ForecastItem = { id: string; sku: string; name: string };
export type ForecastMethod = 'LAST_WEEK' | 'TRAILING_4_WEEK_MEAN';
export type ForecastStatus = 'AVAILABLE' | 'NO_HISTORY' | 'TOO_FEW_WEEKS' | 'SPARSE_HISTORY';

export type Forecast = {
  item: ForecastItem & { unit: string };
  asOf: string;
  horizonWeeks: number;
  source: {
    measure: 'GROSS_SHIPPED';
    quantityField: string;
    itemField: string;
    timestampField: string;
    timeZone: string;
  };
  coverage: {
    historyStart: string;
    cutoffExclusive: string;
    observedFrom: string | null;
    observedWeeks: number;
    positiveWeeks: number;
    shipmentRows: number;
  };
  history: { weekStart: string; quantity: number | null; shipmentRows: number | null }[];
  status: ForecastStatus;
  evaluation: {
    trainingStart: string;
    validationStart: string;
    validationEndExclusive: string;
    trainingWeeks: number;
    validationWeeks: number;
    candidates: { method: ForecastMethod; weeklyEstimate: number; mae: number; wapePercent: number | null }[];
  } | null;
  method: ForecastMethod | null;
  forecast: { weekStart: string; quantity: number }[];
};

export function useForecastItems(userId: string, search: string) {
  return useInfiniteQuery({
    queryKey: ['forecast-items', userId, search],
    initialPageParam: '',
    queryFn: ({ pageParam }) => {
      const params = new URLSearchParams({ type: 'FINISHED_GOOD', q: search, after: pageParam, limit: '25' });
      return request<{ items: ForecastItem[]; next: string }>(`/items?${params}`);
    },
    getNextPageParam: (page) => page.next || undefined,
  });
}

export function useDemandForecast(
  userId: string,
  itemId: string,
  asOf: string,
  horizonWeeks: number,
  enabled: boolean,
) {
  return useQuery({
    queryKey: ['demand-forecast', userId, itemId, asOf, horizonWeeks],
    queryFn: () => {
      const params = new URLSearchParams({ asOf, horizonWeeks: String(horizonWeeks) });
      return request<Forecast>(`/forecasting/items/${encodeURIComponent(itemId)}?${params}`);
    },
    enabled,
  });
}
