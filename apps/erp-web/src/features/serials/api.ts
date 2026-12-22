import { useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { INVENTORY } from '../inventory/api';
import { normalizeSerial } from './serials';
import type { SerialFormat } from './serials';

/**
 * V112 (MB-6b) reads and writes of `/api/serials` (docs/api/API.md, "MB-6b serial numbers and warranty"). Queries use
 * the inventory prefix, so every inventory command (and `useInventoryCommand`) refreshes them too.
 */

/** `GET /serials/units/{id}` and each item of `GET /serials/lookup`. */
export type UnitDetail = Row & { events: Row[]; sales: Row[]; warranties: Row[] };
/** `GET|POST /serials/transfers/{id}`. */
export type TransferSerials = {
  transferId: string;
  lines: {
    line_id: string;
    line_no: number;
    item_id: string;
    sku: string;
    quantity: number | string;
    serials: string[];
  }[];
};

/** Roles that read serials (every role but OPERATOR, MAINTENANCE and HR). */
export const SERIAL_READ_EXCLUDED = ['OPERATOR', 'MAINTENANCE', 'HR'];
export const mayReadSerials = (role: string | undefined) => !!role && !SERIAL_READ_EXCLUDED.includes(role);
/** Roles of each command besides ADMIN (the workspace's `can()` implies ADMIN). */
export const SERIAL_ROLES = {
  register: ['WAREHOUSE'],
  pendingLots: ['WAREHOUSE', 'PLANNER', 'QUALITY', 'SALES'],
  transfer: ['WAREHOUSE', 'PLANNER'],
  status: ['WAREHOUSE', 'QUALITY', 'SALES'],
  scrap: ['WAREHOUSE', 'QUALITY'],
  warrantyCustomer: ['SALES', 'CASHIER'],
  settings: ['PLANNER'],
};

export function useUnitDetail(id: string | undefined) {
  return useQuery({
    queryKey: [INVENTORY, 'serial-unit', id],
    queryFn: () => request<UnitDetail>(`/serials/units/${encodeURIComponent(id!)}`),
    enabled: !!id,
  });
}

export function usePendingLots(enabled: boolean) {
  return useQuery({
    queryKey: [INVENTORY, 'serial-pending-lots'],
    queryFn: () => request<{ items: Row[] }>('/serials/pending-lots'),
    enabled,
  });
}

export function useTransferSerials(transferId: string, enabled: boolean) {
  return useQuery({
    queryKey: [INVENTORY, 'serial-transfer', transferId],
    queryFn: () => request<TransferSerials>(`/serials/transfers/${encodeURIComponent(transferId)}`),
    enabled,
  });
}

/** Exact serial across every item (service desk). */
export function lookupSerial(serial: string) {
  return request<{ items: UnitDetail[] }>(
    `/serials/lookup?serial=${encodeURIComponent(normalizeSerial(serial))}`,
  );
}

export type SerialTracking = { tracked: boolean; format: SerialFormat };

const trackingCache = new Map<string, Promise<SerialTracking>>();

/**
 * Whether an item is serial-tracked, for screens that do not have the item row (the till and returns): the item read
 * carries `serial_tracked`/`serial_format`; when the role cannot read the item, an item with registered units is
 * tracked. Cached for the page's life; a failed lookup is forgotten so the next render asks again.
 */
export function serialTracking(itemId: string): Promise<SerialTracking> {
  const cached = trackingCache.get(itemId);
  if (cached) return cached;
  const id = encodeURIComponent(itemId);
  const promise = request<{ item: Row }>(`/items/${id}`)
    .then(({ item }) => ({
      tracked: item.serial_tracked === true,
      format: (item.serial_format === 'IMEI' ? 'IMEI' : 'ANY') as SerialFormat,
    }))
    .catch(() =>
      request<{ items: Row[] }>(`/serials/units?itemId=${id}&limit=1`).then(({ items }) => ({
        tracked: items.length > 0,
        format: 'ANY' as SerialFormat,
      })),
    );
  trackingCache.set(itemId, promise);
  promise.catch(() => trackingCache.delete(itemId));
  return promise;
}

/** An item's serial tracking and format (cached per page; see `serialTracking`). */
export function useSerialFormat(itemId: string | undefined) {
  return useQuery({
    queryKey: [INVENTORY, 'serial-tracking', itemId],
    queryFn: () => serialTracking(itemId!),
    enabled: !!itemId,
    staleTime: Infinity,
  });
}

/** Seeds the tracking cache (tests, or screens that already have the item row). */
export function rememberTracking(itemId: string, tracking: SerialTracking) {
  trackingCache.set(itemId, Promise.resolve(tracking));
}

/**
 * Checks one serial against a unit the line can use (`'' ` = fine): the unit exists for the item and is in the wanted
 * status (and warehouse, when given).
 */
export async function checkUnit(
  serial: string,
  want: { itemId?: string; statuses: string[]; warehouseId?: string; transferId?: string },
): Promise<string> {
  const { items } = await lookupSerial(serial);
  const units = want.itemId ? items.filter((u) => u.item_id === want.itemId) : items;
  if (!units.length) return want.itemId ? 'Not registered for this item.' : 'Not registered.';
  const unit = units[0];
  const status = String(unit.status);
  const reservedHere =
    status === 'RESERVED' && !!want.transferId && unit.reserved_transfer_id === want.transferId;
  if (!want.statuses.includes(status) && !reservedHere)
    return `It is ${status.toLowerCase().replaceAll('_', ' ')}.`;
  if (want.warehouseId && unit.warehouse_id && unit.warehouse_id !== want.warehouseId)
    return `It is in ${String(unit.warehouse_name || 'another warehouse')}.`;
  return '';
}
