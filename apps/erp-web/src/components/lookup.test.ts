import { InfiniteQueryObserver, QueryClient } from '@tanstack/react-query';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { request } from '../lib/api';
import {
  debounce,
  LOOKUP_DEBOUNCE_MS,
  lookupIdOptions,
  lookupLabel,
  lookupPageOptions,
  pickerKey,
  pickerStatus,
} from './lookup';

vi.mock('../lib/api', () => ({ request: vi.fn() }));

const remote = vi.mocked(request);
const filter = { type: 'SUPPLIER', active: true };
const supplier = { id: 'supplier-300', name: 'Supplier 300', active: false };

describe('server-backed lookup', () => {
  let client: QueryClient;

  beforeEach(() => {
    client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } });
    remote.mockReset();
  });

  afterEach(() => {
    client.clear();
    vi.useRealTimers();
  });

  it('waits for typing to stop before requesting the final search', async () => {
    vi.useFakeTimers();
    remote.mockResolvedValue({ items: [], next: '' });
    const search = debounce(
      (q: string) => void client.fetchInfiniteQuery(lookupPageOptions('partners', q, filter)),
    );

    search('sup');
    await vi.advanceTimersByTimeAsync(LOOKUP_DEBOUNCE_MS - 1);
    search('supplier 300');
    await vi.advanceTimersByTimeAsync(LOOKUP_DEBOUNCE_MS - 1);
    expect(remote).not.toHaveBeenCalled();

    await vi.advanceTimersByTimeAsync(1);
    expect(remote).toHaveBeenCalledTimes(1);
    expect(remote.mock.calls[0][0]).toBe(
      '/lookups/partners?q=supplier+300&type=SUPPLIER&active=true&limit=25',
    );

    search('closed popup');
    search.cancel();
    await vi.advanceTimersByTimeAsync(LOOKUP_DEBOUNCE_MS);
    expect(remote).toHaveBeenCalledTimes(1);
  });

  it('loads the next server page using the returned cursor and keeps both pages', async () => {
    const first = { id: 'raw-001', sku: 'RAW-001', name: 'First material' };
    const next = { id: 'raw-300', sku: 'RAW-300', name: 'Later material' };
    remote
      .mockResolvedValueOnce({ items: [first], next: first.id })
      .mockResolvedValueOnce({ items: [next], next: '' });
    const options = lookupPageOptions('items', 'raw', { type: ['RAW_MATERIAL', 'PACKAGING'], active: true });
    await client.fetchInfiniteQuery(options);
    const pages = new InfiniteQueryObserver(client, options);

    expect(pages.getCurrentResult().hasNextPage).toBe(true);
    expect(pickerKey({ open: true, active: -1 }, 'ArrowDown', 1, true).effect).toBe('more');
    const more = await pages.fetchNextPage();

    expect(remote.mock.calls[1][0]).toBe(
      '/lookups/items?q=raw&type=RAW_MATERIAL%2CPACKAGING&active=true&after=raw-001&limit=25',
    );
    expect(more.data?.pages.flatMap((page) => page.items)).toEqual([first, next]);
    expect(more.hasNextPage).toBe(false);
  });

  it('announces an empty search and keeps Enter inside an open picker', async () => {
    remote.mockResolvedValue({ items: [], next: '' });
    const q = 'unknown supplier';
    const result = await client.fetchInfiniteQuery(lookupPageOptions('partners', q, filter));
    const count = result.pages.flatMap((page) => page.items).length;

    expect(pickerStatus({ pending: false, error: false, count, hasMore: false, q, noun: 'suppliers' })).toBe(
      'No suppliers match “unknown supplier”.',
    );
    expect(pickerKey({ open: true, active: -1 }, 'Enter', count, false)).toMatchObject({
      effect: 'none',
      handled: true,
    });
  });

  it('resolves an inactive selected supplier beyond the state cap by its ID', async () => {
    remote.mockResolvedValue({ items: [supplier], next: '' });
    const options = lookupIdOptions('partners', supplier.id);
    const row = await client.fetchQuery(options);

    expect(remote.mock.calls[0][0]).toBe('/lookups/partners?id=supplier-300');
    expect(row && lookupLabel('partners', row)).toBe('Supplier 300 (inactive)');
    expect(client.getQueryData(options.queryKey)).toEqual(supplier);
  });
});
