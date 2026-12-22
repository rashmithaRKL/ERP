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

/** `GET /serials/check`: one serial of an item, without customer data (the till and the transfer form). */
export type SerialCheck = {
  serial: string;
  item_id: string;
  sku: string;
  found: boolean;
  status?: string;
  warehouse_id?: string | null;
  warehouse_name?: string | null;
  lot_id?: string;
  lot_number?: string;
  reserved_transfer_id?: string | null;
  /** In stock and its lot can be sold now (released, not expired, not on a recall hold; in `warehouseId` if given). */
  sellable: boolean;
  /** Why not, in words ('' when sellable). */
  reason: string;
};

export function checkSerial(itemId: string, serial: string, warehouseId?: string) {
  const query = new URLSearchParams({ itemId, serial: normalizeSerial(serial) });
  if (warehouseId) query.set('warehouseId', warehouseId);
  return request<SerialCheck>(`/serials/check?${query}`);
}

/** Exact serial across every item (service desk; customer and receipt only for SALES, ADMIN and the receipt's cashier). */
export function lookupSerial(serial: string) {
  return request<{ items: UnitDetail[] }>(
    `/serials/lookup?serial=${encodeURIComponent(normalizeSerial(serial))}`,
  );
}

/**
 * Checks one serial against a unit the line can use (`''` = fine) with `GET /serials/check`: the unit exists for the
 * item and is in the wanted status (and warehouse, when given); with `sellable`, its lot can be sold now. Without an
 * item there is nothing to ask: the server checks on save.
 */
export async function checkUnit(
  serial: string,
  want: {
    itemId?: string;
    statuses: string[];
    warehouseId?: string;
    transferId?: string;
    sellable?: boolean;
  },
): Promise<string> {
  if (!want.itemId) return '';
  const unit = await checkSerial(want.itemId, serial, want.warehouseId);
  if (!unit.found) return 'Not registered for this item.';
  const status = String(unit.status);
  const reservedHere =
    status === 'RESERVED' && !!want.transferId && unit.reserved_transfer_id === want.transferId;
  if (!want.statuses.includes(status) && !reservedHere)
    return `It is ${status.toLowerCase().replaceAll('_', ' ')}.`;
  if (want.warehouseId && unit.warehouse_id && unit.warehouse_id !== want.warehouseId)
    return `It is in ${String(unit.warehouse_name || 'another warehouse')}.`;
  if (want.sellable && !unit.sellable) return unit.reason || 'It cannot be sold now.';
  return '';
}

/**
 * A return without a receipt (`''` = fine): an unknown serial is accepted (it is registered on the return's quarantine
 * lot); a serial still sold on a receipt goes back against that receipt.
 */
export async function checkReturnWithoutReceipt(serial: string, itemId?: string): Promise<string> {
  if (!itemId) return '';
  const unit = await checkSerial(itemId, serial);
  if (!unit.found) return '';
  return unit.status === 'SOLD'
    ? 'Sold on a receipt: return it against that receipt.'
    : `It is ${String(unit.status).toLowerCase().replaceAll('_', ' ')}, not sold.`;
}
