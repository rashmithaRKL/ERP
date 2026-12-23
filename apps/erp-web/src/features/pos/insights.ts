import { useQueries, useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { POS, qs } from './api';
import type { Details, ItemDetail } from './catalogBrowse';

/**
 * The till's shortcut reads (Bakery POS Phase 2): `GET /pos/insights/items` (the cashier's recent items and the
 * register's 30-day top sellers) and `GET /pos/insights/details` (stock, categories and variants of the items on
 * screen, at most 100 ids a request, so the till asks in chunks).
 */

export type Insights = { recent: Row[]; frequent: Row[]; frequent_days: number; business_date: string };

/** Ids per details request: about 2 KB of query string, well inside every server's limit. */
export const DETAIL_CHUNK = 50;

export function chunks<T>(values: T[], size: number): T[][] {
  const out: T[][] = [];
  for (let i = 0; i < values.length; i += size) out.push(values.slice(i, i + size));
  return out;
}

/** Recent and frequent items of a register (refreshed after each sale through the POS query key). */
export function useInsights(registerId: string, online: boolean, limit = 12) {
  return useQuery({
    queryKey: [POS, 'insights', registerId, limit],
    queryFn: ({ signal }) =>
      request<Insights>('/pos/insights/items' + qs({ registerId, limit }), undefined, undefined, { signal }),
    enabled: online,
    staleTime: 60_000,
  });
}

/** Item details of the given items (sorted and de-duplicated, so the same set shares a cache entry). */
export function useItemDetails(registerId: string, itemIds: string[], online: boolean): Details {
  const ids = [...new Set(itemIds.filter(Boolean))].sort();
  const results = useQueries({
    queries: chunks(ids, DETAIL_CHUNK).map((part) => ({
      queryKey: [POS, 'details', registerId, part.join(',')],
      queryFn: ({ signal }: { signal: AbortSignal }) =>
        request<{ items: ItemDetail[] }>(
          '/pos/insights/details' + qs({ registerId, itemIds: part.join(',') }),
          undefined,
          undefined,
          { signal },
        ),
      enabled: online,
      staleTime: 20_000,
      retry: false,
    })),
  });
  const details: Details = new Map();
  for (const result of results) for (const item of result.data?.items ?? []) details.set(item.item_id, item);
  return details;
}
