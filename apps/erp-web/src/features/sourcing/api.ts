import { keepPreviousData, useInfiniteQuery, useQuery } from '@tanstack/react-query';
import type { QueryClient } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { fmt, money, num, text } from '../../lib/format';

/**
 * MB-6d (V111) item sourcing: supplier links, per-warehouse stock levels, substitutes, compatibility and the item
 * lifecycle (`docs/api/API.md`, "MB-6d item suppliers and reorder"). Item reads sit under `['items', …]`, so the item
 * master sync refreshes them after every workspace refresh; the suggestions sit under `['purchasing', …]`, so
 * `invalidatePurchasing` (a new draft order) refreshes them.
 */

/** `GET /api/items/{id}/sourcing` */
export type ItemSourcing = {
  item: Row;
  suppliers: Row[];
  stockLevels: Row[];
  substitutes: Row[];
  substituteFor: Row[];
  compatibility: Row[];
  lifecycleHistory: Row[];
  currency: string;
  openPurchaseLines: number;
};

/** `GET /api/purchases/reorder-suggestions` */
export type ReorderGroup = {
  supplier_id: string | null;
  supplier: string | null;
  line_count: number;
  estimated_value: number | string;
  lines: Row[];
};
export type ReorderSuggestions = {
  asOf: string;
  currency: string;
  groups: ReorderGroup[];
  lineCount: number;
  skipped: Record<'phase_out' | 'discontinued' | 'blocked' | 'inactive' | 'not_purchasable', number>;
};
export type ReorderFilters = { warehouseId: string; supplierId: string; includePhaseOut: boolean };
export type StockLevelFilters = { warehouseId: string; q: string; belowOnly: boolean };

/** Reads need one of these roles; warehouse-scoped accounts never reach the full workspace. */
export const SOURCING_READ_ROLES = ['ADMIN', 'PLANNER', 'WAREHOUSE'];
/** Supplier links and stock levels: the purchasing and inventory roles (`can()` adds ADMIN). */
export const SOURCING_WRITE_ROLES = ['PLANNER', 'WAREHOUSE'];
/** Substitutes, compatibility and lifecycle: the item master role. */
export const ITEM_MASTER_ROLES = ['PLANNER'];
/** Plan module of `/api/purchases/**` (the suggestions and draft orders). */
export const PROCUREMENT_MODULE = 'SALES_PROCUREMENT';

export const sourcingKeys = {
  item: (id: string) => ['items', 'sourcing', id] as const,
  levels: (f: StockLevelFilters) => ['items', 'stock-levels', f] as const,
  compatibility: (q: string) => ['items', 'compatibility', q] as const,
  suggestions: (f: ReorderFilters) => ['purchasing', 'reorder-suggestions', f] as const,
};

const query = (params: Record<string, string | boolean | undefined>) => {
  const search = new URLSearchParams();
  for (const [k, v] of Object.entries(params))
    if (v !== '' && v !== undefined && v !== false) search.set(k, String(v));
  const s = search.toString();
  return s ? `?${s}` : '';
};

export function useItemSourcing(id: string, enabled = true) {
  return useQuery({
    queryKey: sourcingKeys.item(id),
    queryFn: () => request<ItemSourcing>(`/items/${id}/sourcing`),
    enabled: enabled && !!id,
  });
}

export function useReorderSuggestions(filters: ReorderFilters, enabled = true) {
  return useQuery({
    queryKey: sourcingKeys.suggestions(filters),
    queryFn: () => request<ReorderSuggestions>(`/purchases/reorder-suggestions${query(filters)}`),
    placeholderData: keepPreviousData,
    enabled,
  });
}

export function useStockLevels(filters: StockLevelFilters) {
  return useInfiniteQuery({
    queryKey: sourcingKeys.levels(filters),
    queryFn: ({ pageParam }) =>
      request<{ items: Row[]; next: string }>(
        `/items/stock-levels${query({ ...filters, limit: '50', after: pageParam })}`,
      ),
    initialPageParam: '',
    getNextPageParam: (page) => page.next || undefined,
    placeholderData: keepPreviousData,
  });
}

export function useCompatibilitySearch(q: string) {
  return useQuery({
    queryKey: sourcingKeys.compatibility(q),
    queryFn: () => request<{ items: Row[] }>(`/items/compatibility/search${query({ q, limit: '50' })}`),
    enabled: q.length > 0,
    placeholderData: keepPreviousData,
  });
}

/** Refreshes every item read (sourcing, stock levels, the item drawer) and the suggestions. */
export const invalidateSourcing = (qc: QueryClient) =>
  Promise.all([
    qc.invalidateQueries({ queryKey: ['items'] }),
    qc.invalidateQueries({ queryKey: ['purchasing', 'reorder-suggestions'] }),
  ]);

/** Empty form values become `null`, so optional numbers reach the API as absent rather than as `""`. */
export const orNull = (value: string | undefined) => {
  const v = (value ?? '').trim();
  return v === '' ? null : v;
};

/** `SupplierLink` body from the supplier form (field order follows the contract; the server hashes the body). */
export function supplierLinkBody(v: Record<string, string>) {
  return {
    supplierId: v.supplierId,
    supplierItemCode: orNull(v.supplierItemCode),
    purchaseUnit: orNull(v.purchaseUnit),
    packSize: orNull(v.packSize),
    minOrderQty: orNull(v.minOrderQty),
    agreedPrice: orNull(v.agreedPrice),
    currency: orNull(v.currency)?.toUpperCase() ?? null,
    leadTimeDays: orNull(v.leadTimeDays),
    preferred: v.preferred === 'true' ? true : v.preferred === 'false' ? false : null,
    notes: orNull(v.notes),
  };
}

/** `StockLevel` body; at least a maximum or a reorder quantity is required, which the form checks first. */
export function stockLevelBody(v: Record<string, string>) {
  return {
    warehouseId: v.warehouseId,
    minQty: orNull(v.minQty) ?? '0',
    reorderPoint: orNull(v.reorderPoint),
    maxQty: orNull(v.maxQty),
    reorderQty: orNull(v.reorderQty),
  };
}

/** Client-side check of the stock-level rules, so the planner sees the reason before the server's 409. */
export function stockLevelProblem(body: ReturnType<typeof stockLevelBody>): string | null {
  const min = num(body.minQty);
  const point = body.reorderPoint == null ? min : num(body.reorderPoint);
  if (min < 0) return 'The minimum cannot be negative.';
  if (point < min) return 'The reorder point cannot be below the minimum.';
  if (body.maxQty != null) {
    if (!(num(body.maxQty) > 0)) return 'The maximum must be above zero.';
    if (num(body.maxQty) < point) return 'The maximum cannot be below the reorder point.';
  }
  if (body.maxQty == null && !(num(body.reorderQty) > 0))
    return 'Enter a maximum or a reorder quantity above zero, so a suggestion knows how much to order.';
  return null;
}

/* Lifecycle */

export const LIFECYCLE_STATUSES = ['ACTIVE', 'PHASE_OUT', 'DISCONTINUED', 'BLOCKED'] as const;
export type LifecycleStatus = (typeof LIFECYCLE_STATUSES)[number];

export const lifecycleLabels: Record<string, string> = {
  ACTIVE: 'Active',
  PHASE_OUT: 'Phase-out',
  DISCONTINUED: 'Discontinued',
  BLOCKED: 'Blocked',
};
export const lifecycleTones: Record<string, string> = {
  ACTIVE: 'green',
  PHASE_OUT: 'amber',
  DISCONTINUED: 'gray',
  BLOCKED: 'red',
};
/** What each status does to purchasing, sales and the till (the contract's lifecycle table). */
export const lifecycleEffects: Record<string, string> = {
  ACTIVE: 'Bought, sold and suggested for reorder as usual.',
  PHASE_OUT:
    'Still bought and sold, but left out of reorder suggestions unless phase-out items are included. Use up the stock and name a replacement.',
  DISCONTINUED:
    'No new purchase-order lines, and orders with it cannot be submitted or approved. Remaining stock can still be sold (sell-through) and received on orders already approved.',
  BLOCKED:
    'No new purchase-order lines, sales-order lines or till sales. Receipts, invoices and returns of existing documents still work.',
};
export const lifecycleActions: Record<string, string> = {
  ACTIVE: 'Reactivate',
  PHASE_OUT: 'Phase out',
  DISCONTINUED: 'Discontinue',
  BLOCKED: 'Block',
};

export const lifecycleNeedsReason = (status: string) => status !== 'ACTIVE';
export const lifecycleTakesReplacement = (status: string) =>
  status === 'PHASE_OUT' || status === 'DISCONTINUED';
/** Statuses an item can move to (any other than the current one). */
export const lifecycleTargets = (current: unknown) =>
  LIFECYCLE_STATUSES.filter((s) => s !== (text(current) || 'ACTIVE'));

/** Warning about open purchase lines when a change stops new buying (the open lines stay valid). */
export function openLinesWarning(target: string, openLines: number) {
  if (!openLines || target === 'ACTIVE' || target === 'PHASE_OUT') return '';
  return `${fmt(openLines)} open purchase-order ${openLines === 1 ? 'line has' : 'lines have'} this item. Approved lines can still be received; draft or submitted orders must drop the line before approval.`;
}

/** A warning for a document line of an item in this status, or '' (the web's warnings in the lifecycle table). */
export function lifecycleLineWarning(status: unknown, document: 'purchase' | 'sale') {
  const s = text(status);
  if (s === 'BLOCKED')
    return document === 'purchase' ? 'Blocked: it cannot be purchased.' : 'Blocked: it cannot be sold.';
  if (s === 'DISCONTINUED')
    return document === 'purchase'
      ? 'Discontinued: it cannot be put on new purchase orders.'
      : 'Discontinued: selling the remaining stock only.';
  if (s === 'PHASE_OUT' && document === 'purchase') return 'Phase-out: consider the replacement item.';
  return '';
}

/* Reorder suggestions → draft purchase orders */

export type DraftLine = {
  itemId: string;
  quantity: string;
  unit: string | null;
  unitCost: string;
  expectedDate: string | null;
};
export type DraftOrder = {
  supplierId: string | null;
  supplierReference: null;
  dueDate: string | null;
  notes: string;
  lines: DraftLine[];
};

const round6 = (x: number) => Math.round(x * 1e6) / 1e6;

/**
 * The `POST /api/purchases/orders` body for one supplier group (the contract's recipe): one line per item and
 * purchase unit, adding the purchase quantities of its warehouse rows; due on the latest expected date.
 * `quantities` overrides a line's purchase quantity by `key`; lines with no quantity are left out.
 */
export function draftOrderFor(
  group: ReorderGroup,
  asOf: string,
  include: (line: Row) => boolean = () => true,
  quantities: Record<string, string> = {},
): DraftOrder | null {
  const merged = new Map<string, DraftLine & { total: number }>();
  let due = '';
  for (const line of group.lines) {
    if (!include(line)) continue;
    const key = text(line.key);
    const quantity = num(quantities[key] ?? line.suggested_purchase_quantity);
    if (!(quantity > 0)) continue;
    const expected = text(line.expected_date) || null;
    if (expected && expected > due) due = expected;
    const unit = text(line.purchase_unit) || null;
    const id = `${text(line.item_id)}|${unit ?? ''}`;
    const existing = merged.get(id);
    if (existing) {
      existing.total = round6(existing.total + quantity);
      existing.quantity = String(existing.total);
      if (expected && (!existing.expectedDate || expected < existing.expectedDate))
        existing.expectedDate = expected;
    } else
      merged.set(id, {
        itemId: text(line.item_id),
        quantity: String(round6(quantity)),
        total: round6(quantity),
        unit,
        unitCost: String(num(line.po_unit_cost)),
        expectedDate: expected,
      });
  }
  if (!merged.size) return null;
  return {
    supplierId: group.supplier_id || null,
    supplierReference: null,
    dueDate: due || null,
    notes: `From reorder suggestions ${asOf}`,
    lines: [...merged.values()].map(({ itemId, quantity, unit, unitCost, expectedDate }) => ({
      itemId,
      quantity,
      unit,
      unitCost,
      expectedDate,
    })),
  };
}

/** Estimated value of the chosen lines of a group (`po_unit_cost` × purchase quantity). */
export function groupValue(
  group: ReorderGroup,
  include: (line: Row) => boolean = () => true,
  quantities: Record<string, string> = {},
) {
  return group.lines
    .filter(include)
    .reduce(
      (sum, l) => sum + num(quantities[text(l.key)] ?? l.suggested_purchase_quantity) * num(l.po_unit_cost),
      0,
    );
}

/** Stable id of a supplier group (the group without a supplier has `supplier_id = null`). */
export const groupId = (group: ReorderGroup) => group.supplier_id || 'none';

/** Price with its currency when it is not the workspace's (`money()` is for the workspace currency). */
export function priceLabel(value: unknown, currency: unknown, workspaceCurrency: string) {
  if (value == null || value === '') return '—';
  const c = text(currency) || workspaceCurrency;
  return c === workspaceCurrency ? money(value) : `${c} ${fmt(value, 2)}`;
}
