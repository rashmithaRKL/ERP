import { infiniteQueryOptions, queryOptions } from '@tanstack/react-query';
import { request } from '../lib/api';
import type { Row } from '../lib/api';
import { text } from '../lib/format';

/**
 * EP-1e: the server-side search behind `LookupPicker` (`GET /api/lookups/partners` by name, `GET /api/lookups/items`
 * by SKU). Rows have the shape of the `partners` and `items` rows of `/api/state`, so editors use either.
 */
export type LookupKind = 'partners' | 'items';

/** Server-side filters: `type` is one type or several (items: `['RAW_MATERIAL', 'PACKAGING']`). */
export type LookupFilter = { type?: string | string[]; active?: boolean };

export type LookupPage = { items: Row[]; next: string };

const LOOKUP_PAGE_SIZE = 25;
/** Typing waits this long before it searches, so a word is one request and not one per letter. */
export const LOOKUP_DEBOUNCE_MS = 250;

/** The request path of one page (or of the records `ids`, whatever the filters). */
export function lookupPath(
  kind: LookupKind,
  {
    q = '',
    filter = {},
    after = '',
    ids = [],
    limit = LOOKUP_PAGE_SIZE,
  }: {
    q?: string;
    filter?: LookupFilter;
    after?: string;
    ids?: string[];
    limit?: number;
  } = {},
): string {
  const params = new URLSearchParams();
  if (ids.length) params.set('id', ids.join(','));
  else {
    if (q.trim()) params.set('q', q.trim());
    const type = Array.isArray(filter.type) ? filter.type.join(',') : filter.type;
    if (type) params.set('type', type);
    if (filter.active !== undefined) params.set('active', String(filter.active));
    if (after) params.set('after', after);
    params.set('limit', String(limit));
  }
  return `/lookups/${kind}?${params}`;
}

export function lookupPageOptions(kind: LookupKind, q: string, filter: LookupFilter) {
  return infiniteQueryOptions({
    queryKey: ['lookup', kind, 'search', filter, q],
    queryFn: ({ pageParam, signal }) =>
      request<LookupPage>(lookupPath(kind, { q, filter, after: pageParam }), undefined, undefined, {
        signal,
      }),
    initialPageParam: '',
    getNextPageParam: (last) => last.next || undefined,
    staleTime: 30_000,
  });
}

export function lookupIdOptions(kind: LookupKind, id: string) {
  return queryOptions({
    queryKey: ['lookup', kind, 'id', id],
    queryFn: async ({ signal }) =>
      (await request<LookupPage>(lookupPath(kind, { ids: [id] }), undefined, undefined, { signal }))
        .items[0] ?? null,
    staleTime: 5 * 60_000,
  });
}

/** The default text of a row: partners by name, items as `name · SKU`; inactive records are marked. */
export function lookupLabel(kind: LookupKind, row: Row): string {
  const base = kind === 'items' ? `${text(row.name)} · ${text(row.sku)}` : text(row.name);
  return row.active === false ? `${base} (inactive)` : base;
}

/** Calls `fn` with the last value once `ms` have passed without another call. */
export function debounce<T>(fn: (value: T) => void, ms = LOOKUP_DEBOUNCE_MS) {
  let timer: ReturnType<typeof setTimeout> | undefined;
  const call = (value: T) => {
    if (timer !== undefined) clearTimeout(timer);
    timer = setTimeout(() => {
      timer = undefined;
      fn(value);
    }, ms);
  };
  call.cancel = () => {
    if (timer !== undefined) clearTimeout(timer);
    timer = undefined;
  };
  return call;
}

/** Keyboard state of the picker's list: whether it is open and which option is active (-1 = none). */
export type PickerNav = { open: boolean; active: number };

/** What a key asks the picker to do besides moving the active option. */
export type PickerEffect = 'select' | 'close' | 'more' | 'none';

/**
 * The listbox keyboard model (WAI-ARIA combobox): ↓/↑ open the list and move, Home/End jump, Enter picks the active
 * option, Escape closes. Moving onto the last option asks for the next page when there is one (`more`).
 */
export function pickerKey(
  nav: PickerNav,
  key: string,
  count: number,
  hasMore: boolean,
): { nav: PickerNav; effect: PickerEffect; handled: boolean } {
  const last = count - 1;
  const at = (active: number) => ({
    nav: { open: true, active },
    effect: (hasMore && active === last ? 'more' : 'none') as PickerEffect,
    handled: true,
  });
  switch (key) {
    case 'ArrowDown':
      if (!nav.open) return { nav: { open: true, active: nav.active }, effect: 'none', handled: true };
      return at(count ? Math.min(nav.active + 1, last) : -1);
    case 'ArrowUp':
      if (!nav.open) return { nav: { open: true, active: nav.active }, effect: 'none', handled: true };
      return at(count ? Math.max(nav.active - 1, 0) : -1);
    case 'Home':
      return nav.open && count ? at(0) : { nav, effect: 'none', handled: false };
    case 'End':
      return nav.open && count ? at(last) : { nav, effect: 'none', handled: false };
    case 'Enter':
      if (nav.open && nav.active >= 0 && nav.active < count) return { nav, effect: 'select', handled: true };
      return { nav, effect: 'none', handled: nav.open };
    case 'Escape':
      return nav.open
        ? { nav: { open: false, active: -1 }, effect: 'close', handled: true }
        : { nav, effect: 'none', handled: false };
    case 'Tab':
      return { nav: { open: false, active: -1 }, effect: nav.open ? 'close' : 'none', handled: false };
    default:
      return { nav, effect: 'none', handled: false };
  }
}

/** The polite status line under the list: loading, error, empty state, or how many choices are shown. */
export function pickerStatus({
  pending,
  error,
  count,
  hasMore,
  q,
  noun,
}: {
  pending: boolean;
  error: boolean;
  count: number;
  hasMore: boolean;
  q: string;
  noun: string;
}): string {
  if (error) return `Could not load ${noun}. Close the list and try again.`;
  if (pending && !count) return `Searching ${noun}…`;
  if (!count) return q.trim() ? `No ${noun} match “${q.trim()}”.` : `No ${noun} yet.`;
  const shown = `${count} ${count === 1 ? noun.replace(/s$/, '') : noun}`;
  return hasMore ? `${shown} shown. Scroll or keep typing to find more.` : `${shown}.`;
}
