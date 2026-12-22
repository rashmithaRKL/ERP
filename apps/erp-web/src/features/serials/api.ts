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
  /** Every line of the transfer; a tracked line with nothing assigned has `serials: []`. */
  lines: {
    line_id: string;
    line_no: number;
    item_id: string;
    sku: string;
    serial_tracked: boolean;
    serial_format: SerialFormat;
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
