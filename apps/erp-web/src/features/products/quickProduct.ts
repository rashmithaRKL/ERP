import { request } from '../../lib/api';
import type { RequestError, Row } from '../../lib/api';
import { num, text, today } from '../../lib/format';
import { cleanCode } from '../pos/scanner';
import { isStockedType, neverPurchasedTypes, readItemBarcode } from './itemMaster';

/**
 * The shop's one-screen "Add product" form (Choice Of Collection demo): scan or type a barcode, name the product, give it a
 * selling price, category, unit, opening stock and photo, and it is on the till. Everything else (type, SKU, cost, tax,
 * storage, reorder level) waits under "More options". Saving chains the existing commands: `POST /items`, then the
 * barcode (`/items/{id}/barcodes`), the till price (`/pos/prices`), the photo (`/items/{id}/image`) and the opening
 * stock (a stock adjustment, posted). Each request has a key of its own derived from the dialog key, so a retry
 * repeats none of them.
 */

/** The item types a shop sells, in the order the "Item type" select offers them. */
export const SHOP_TYPES = ['FINISHED_GOOD', 'TRADING_GOOD', 'MADE_TO_ORDER', 'SERVICE'] as const;
/** What a shop product is when nobody chooses: the type the bakery's till catalogue sells. */
export const DEFAULT_SHOP_TYPE = 'FINISHED_GOOD';

export type Draft = {
  barcode: string;
  name: string;
  price: string;
  categoryId: string;
  uom: string;
  openingQty: string;
  warehouseId: string;
  image: string;
  type: string;
  sku: string;
  standardCost: string;
  taxCodeId: string;
  reorderLevel: string;
  storageCondition: string;
  brand: string;
  description: string;
};

export type QuickLists = {
  units: Row[];
  categories: Row[];
  /** Active warehouses that can hold opening stock. */
  warehouses: Row[];
  /** Where the till sells from (the first active register's warehouse), else the first warehouse. */
  defaultWarehouseId: string;
  taxCodes: Row[];
};

/** What the signed-in user may do in the one save. */
export type QuickAbilities = {
  /** Create the till price (POS module and ADMIN or SALES). */
  price: boolean;
  /** Post opening stock (ADMIN, WAREHOUSE or PLANNER). */
  stock: boolean;
};

export function emptyDraft(lists: Pick<QuickLists, 'defaultWarehouseId'>, keep?: Partial<Draft>): Draft {
  return {
    barcode: '',
    name: '',
    price: '',
    categoryId: keep?.categoryId ?? '',
    uom: keep?.uom || 'pcs',
    openingQty: '',
    warehouseId: keep?.warehouseId || lists.defaultWarehouseId,
    image: '',
    type: keep?.type || DEFAULT_SHOP_TYPE,
    sku: '',
    standardCost: '',
    taxCodeId: keep?.taxCodeId ?? '',
    reorderLevel: '',
    storageCondition: keep?.storageCondition || 'AMBIENT',
    brand: '',
    description: '',
  };
}

/**
 * "Add another": a fresh product, keeping what a run of similar products shares (category, unit, type, tax code,
 * storage and stock location) so scanning a shelf of cakes needs only barcode, name and price each time.
 */
export const nextDraft = (previous: Draft, lists: Pick<QuickLists, 'defaultWarehouseId'>) =>
  emptyDraft(lists, previous);

/**
 * A readable unique SKU when the owner leaves it blank: up to three words of the name, four letters each, and a
 * random tail (`CHOC-CAKE-7Q2K`). The server still refuses a duplicate.
 */
export function skuFromName(name: string, random: () => number = Math.random): string {
  const words = name
    .toUpperCase()
    .replace(/[^A-Z0-9 ]+/g, ' ')
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 3)
    .map((w) => w.slice(0, 4));
  const tail = Array.from(
    { length: 4 },
    () => '23456789ABCDEFGHJKLMNPQRSTUVWXYZ'[Math.floor(random() * 32)],
  ).join('');
  return [...(words.length ? words : ['ITEM']), tail].join('-');
}

export type BarcodeCheck =
  | { state: 'idle' }
  | { state: 'checking'; code: string }
  | { state: 'free'; code: string }
  | { state: 'taken'; code: string; itemId: string; name: string; sku: string }
  | { state: 'error'; code: string; message: string };

/** Who owns `code` already (the same lookup the item master's scan box uses), or that it is free. */
export async function checkBarcode(raw: string): Promise<BarcodeCheck> {
  const code = cleanCode(raw);
  if (!code) return { state: 'idle' };
  try {
    const found = await readItemBarcode(code);
    return {
      state: 'taken',
      code,
      itemId: text(found.item.id),
      name: text(found.item.name),
      sku: text(found.item.sku),
    };
  } catch (e) {
    if ((e as RequestError).status === 404) return { state: 'free', code };
    return { state: 'error', code, message: (e as Error).message };
  }
}

/**
 * The barcode field's Enter: a USB or Bluetooth scanner types the code and presses Enter, which must move on to the
 * name, check the code, and never submit the form.
 */
export function barcodeKeyDown(
  event: { key: string; preventDefault: () => void; currentTarget: { value: string } },
  focusName: () => void,
  check: (code: string) => void,
) {
  if (event.key !== 'Enter') return;
  event.preventDefault();
  check(event.currentTarget.value);
  focusName();
}

/** Why the draft cannot be saved yet, or ''. */
export function draftProblem(draft: Draft, barcode: BarcodeCheck): string {
  if (!draft.name.trim()) return 'Enter the product name.';
  if (barcode.state === 'taken' && barcode.code === cleanCode(draft.barcode))
    return `This barcode is already used by ${barcode.name}.`;
  if (draft.price !== '' && !(num(draft.price) >= 0)) return 'Enter a selling price of 0 or more.';
  if (draft.openingQty !== '' && !(num(draft.openingQty) > 0))
    return 'Enter an opening stock above 0, or leave it empty.';
  return '';
}

export type SaveResult = {
  id: string;
  sku: string;
  name: string;
  /** The till price saved, or null. */
  price: string | null;
  barcode: string | null;
  /** The opening stock adjustment's status (`POSTED`, or `APPROVAL_REQUIRED` above the approval threshold). */
  stock: { quantity: string; status: string; number: string } | null;
  /** The type keeps stock (the till shows it out of stock until some is added). */
  stocked: boolean;
  /** Follow-up steps that did not complete; the product itself was created. */
  warnings: string[];
};

/** Creates the product and everything the form asked for. Throws only when the product itself was not created. */
export async function saveQuickProduct(draft: Draft, can: QuickAbilities, key: string): Promise<SaveResult> {
  const type = draft.type || DEFAULT_SHOP_TYPE;
  const stocked = isStockedType(type);
  const name = draft.name.trim();
  const sku = draft.sku.trim() || skuFromName(name);
  const barcode = cleanCode(draft.barcode);
  const body: Record<string, unknown> = {
    sku,
    name,
    type,
    uom: draft.uom || 'pcs',
    standardCost: draft.standardCost.trim() || '0',
    reorderLevel: stocked ? draft.reorderLevel.trim() || '0' : '0',
    soldAtPos: true,
    purchasable: !neverPurchasedTypes.includes(type),
    storageCondition: draft.storageCondition || 'AMBIENT',
  };
  if (draft.categoryId) body.categoryId = draft.categoryId;
  if (draft.brand.trim()) body.brand = draft.brand.trim();
  if (draft.description.trim()) body.description = draft.description.trim();
  const created = await request<{ id: string; sku?: string }>('/items', body, key);
  const id = created.id;
  const warnings: string[] = [];
  const step = async (label: string, run: () => Promise<void>) => {
    try {
      await run();
    } catch (e) {
      warnings.push(`${label}: ${(e as Error).message}`);
    }
  };
  let savedBarcode: string | null = null;
  if (barcode)
    await step('Barcode not saved', async () => {
      await request(`/items/${id}/barcodes`, { barcode }, `${key}-barcode`);
      savedBarcode = barcode;
    });
  let savedPrice: string | null = null;
  if (draft.price.trim() !== '' && can.price)
    await step('Till price not saved', async () => {
      const entry: Record<string, unknown> = {
        kind: 'ITEM',
        itemId: id,
        unit: body.uom,
        price: draft.price.trim(),
        effectiveFrom: today(),
      };
      if (draft.taxCodeId) entry.taxCodeId = draft.taxCodeId;
      await request('/pos/prices', entry, `${key}-price`);
      savedPrice = draft.price.trim();
    });
  if (draft.image)
    await step('Photo not saved', async () => {
      await request(`/items/${id}/image`, { image: draft.image }, `${key}-photo`);
    });
  let stock: SaveResult['stock'] = null;
  if (stocked && can.stock && draft.openingQty.trim() !== '' && num(draft.openingQty) > 0)
    await step('Opening stock not added', async () => {
      if (!draft.warehouseId) throw new Error('No stock location is set up.');
      const adjustment = await request<{ id: string; number: string }>(
        '/inventory/adjustments',
        {
          reason: 'OTHER',
          notes: `Opening stock for ${sku} (Add product)`,
          lines: [
            {
              kind: 'FOUND',
              itemId: id,
              warehouseId: draft.warehouseId,
              quantity: draft.openingQty.trim(),
              unitCost: draft.standardCost.trim() || '0',
            },
          ],
        },
        `${key}-stock`,
      );
      const posted = await request<{ status?: string; number?: string }>(
        `/inventory/adjustments/${adjustment.id}/post`,
        {},
        `${key}-stock-post`,
      );
      stock = {
        quantity: draft.openingQty.trim(),
        status: text(posted.status) || 'POSTED',
        number: text(posted.number) || text(adjustment.number),
      };
    });
  return {
    id,
    sku: text(created.sku) || sku,
    name,
    price: savedPrice,
    barcode: savedBarcode,
    stock,
    stocked,
    warnings,
  };
}

/** The success line under "Saved": where the product is now. */
export function savedSummary(result: SaveResult, can: QuickAbilities): string[] {
  const lines: string[] = [];
  if (result.price !== null) lines.push(`On the till now at Rs. ${result.price}.`);
  else if (can.price) lines.push('Not on the till yet: add a selling price in Point of sale > Price book.');
  if (result.barcode) lines.push(`Scanning ${result.barcode} adds it to a sale.`);
  if (result.stock)
    lines.push(
      result.stock.status === 'APPROVAL_REQUIRED'
        ? `Opening stock of ${result.stock.quantity} waits for approval (${result.stock.number}).`
        : `Opening stock: ${result.stock.quantity}.`,
    );
  else if (result.stocked && result.price !== null)
    lines.push('The till shows it as out of stock until you add stock (Inventory > Adjustments).');
  return lines;
}
