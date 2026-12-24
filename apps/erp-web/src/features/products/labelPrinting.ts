import { request } from '../../lib/api';
import type { RequestError, Row } from '../../lib/api';
import { text } from '../../lib/format';
import { uniqueStoreBarcode } from './barcodeLabels';
import type { LabelJob } from './barcodeLabels';
import { readItemBarcode } from './itemMaster';
import type { ItemFilters } from './itemMaster';

/**
 * Barcodes and labels for many products at once (the Products list): generate store EAN-13 codes for products without
 * one, through the existing item barcode command, and gather what their labels print (barcode, name, SKU, till price).
 */

/**
 * Whether nobody uses `code`, per the item barcode lookup: 404 = free; a product or a scale label answering it (200, or
 * a 400/409 from a scale-label rule) = taken. Other failures (offline) are thrown.
 */
export async function barcodeIsFree(code: string): Promise<boolean> {
  try {
    await readItemBarcode(code);
    return false;
  } catch (e) {
    const status = (e as RequestError).status;
    if (status === 404) return true;
    if (status === 400 || status === 409) return false;
    throw e;
  }
}

/** A new store EAN-13 that no product uses (`taken`: codes already handed out in this batch). */
export const freeStoreBarcode = (taken?: Set<string>) => uniqueStoreBarcode(barcodeIsFree, { taken });

export type Generated = { id: string; sku: string; name: string; barcode: string };
export type GenerateResult = { done: Generated[]; failed: { sku: string; name: string; message: string }[] };

/**
 * Gives each item a new store barcode with `POST /items/{id}/barcodes` (one scan = one base unit). A clash at save
 * (409: someone took the code meanwhile) draws another code, up to three times; any other failure is reported and the
 * next item goes on. `key` makes the requests safe to retry.
 */
export async function generateBarcodes(
  items: Row[],
  key: string,
  onProgress?: (done: number, total: number) => void,
): Promise<GenerateResult> {
  const result: GenerateResult = { done: [], failed: [] };
  const taken = new Set<string>();
  for (const [index, item] of items.entries()) {
    const id = text(item.id);
    let problem: unknown = null;
    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        const barcode = await freeStoreBarcode(taken);
        await request(`/items/${id}/barcodes`, { barcode }, `${key}-${id}-${attempt}`);
        result.done.push({ id, sku: text(item.sku), name: text(item.name), barcode });
        problem = null;
        break;
      } catch (e) {
        problem = e;
        if ((e as RequestError).status !== 409) break;
      }
    }
    if (problem)
      result.failed.push({ sku: text(item.sku), name: text(item.name), message: (problem as Error).message });
    onProgress?.(index + 1, items.length);
  }
  return result;
}

/** Every item matching the list's filters that has no barcode yet (all pages, at most `max`). */
export async function itemsWithoutBarcode(filters: ItemFilters, max = 1000): Promise<Row[]> {
  const out: Row[] = [];
  let after = '';
  do {
    const params = new URLSearchParams(
      Object.entries({ ...filters, barcode: 'none', limit: '200', after }).filter(([, v]) => v),
    );
    const page = await request<{ items: Row[]; next: string }>(`/items?${params}`);
    out.push(...page.items);
    after = page.next;
  } while (after && out.length < max);
  return out.slice(0, max);
}

/**
 * The till price a label shows for `item` among price-book rows: a current item price, the register-wide one before
 * a register's own, the item's base unit before another unit. Null without one.
 */
export function currentPrice(rows: Row[], item: Row): string | null {
  const own = rows.filter((r) => r.kind === 'ITEM' && r.item_id === item.id && r.current !== false);
  own.sort(
    (a, b) =>
      Number(!!a.register_id) - Number(!!b.register_id) ||
      Number(text(a.unit) !== text(item.uom)) - Number(text(b.unit) !== text(item.uom)),
  );
  const price = own[0]?.unit_price;
  return price === null || price === undefined || price === '' ? null : text(price);
}

/**
 * The till prices of `items` by item id, from the POS price book (needs Sales or Finance; without access or the POS
 * module the labels simply start without prices, and the user may type them).
 */
export async function labelPrices(items: Row[]): Promise<Record<string, string>> {
  const prices: Record<string, string> = {};
  const queue = [...items];
  const worker = async () => {
    for (let item = queue.shift(); item; item = queue.shift()) {
      try {
        const page = await request<{ items: Row[] }>(
          `/pos/prices?q=${encodeURIComponent(text(item.sku))}&limit=50`,
        );
        const price = currentPrice(page.items, item);
        if (price !== null) prices[text(item.id)] = price;
      } catch (e) {
        // No price-book access or no POS module: stop asking; labels print without a price unless one is typed.
        if ([401, 403, 404].includes((e as RequestError).status ?? 0)) queue.length = 0;
      }
    }
  };
  await Promise.all(Array.from({ length: Math.min(4, items.length) }, worker));
  return prices;
}

/** Adds (or removes) `rows` to the selection kept across pages. */
export function selectRows(selected: Map<string, Row>, rows: Row[], on: boolean): Map<string, Row> {
  const next = new Map(selected);
  for (const row of rows) {
    if (on) next.set(text(row.id), row);
    else next.delete(text(row.id));
  }
  return next;
}

/** The print jobs of the dialog's lines (typed prices win over the price book). */
export function labelJobs(
  lines: {
    id?: unknown;
    name?: unknown;
    sku?: unknown;
    uom?: unknown;
    label_barcode?: unknown;
    copies: number;
  }[],
  prices: Record<string, string>,
): LabelJob[] {
  return lines.map((line) => ({
    barcode: text(line.label_barcode),
    name: text(line.name),
    sku: text(line.sku),
    unit: text(line.uom),
    price: prices[text(line.id)] ?? null,
    copies: line.copies,
  }));
}
