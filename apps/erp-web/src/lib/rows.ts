import type { Row } from './api';
import { text } from './format';

/** Open documents: anything not closed, cancelled or completed. */
export const isActive = (r: Row) => !['CLOSED', 'CANCELLED', 'COMPLETED'].includes(text(r.status));

/**
 * Free-text search across every column plus a status tab filter.
 * `tab` is `'all'`, `'active'` (see {@link isActive}) or an exact status code.
 */
export const filterRows = (rows: Row[], search: string, tab: string) =>
  rows.filter(
    (r) =>
      Object.values(r).some((x) => text(x).toLowerCase().includes(search.toLowerCase())) &&
      (tab === 'all' || text(r.status) === tab || (tab === 'active' && isActive(r))),
  );

/**
 * EP-1a: whether the server sent `key`. The API leaves cost and value fields out for roles that may not see them
 * (the cost and value table in docs/FEATURES.md), so a page hides that column or figure when the field is absent
 * instead of showing `Rs. 0`. An empty list hides nothing.
 */
type Fields = Readonly<Record<string, unknown>>;

export const shows = (rows: Fields | readonly Fields[] | null | undefined, key: string) => {
  const list: readonly Fields[] = Array.isArray(rows) ? rows : rows ? [rows as Fields] : [];
  return list.length === 0 || list.some((r) => r != null && key in r);
};
