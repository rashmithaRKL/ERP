import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { num } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';

/** Query-key prefix of every branch read (V132). */
export const BRANCHES = 'branches';

/** Who opens the branches page (ADMIN always). */
export const BRANCH_READERS = ['SALES', 'PLANNER', 'WAREHOUSE', 'FINANCE'];
/** Who places and submits branch orders (ADMIN always). */
export const ORDERERS = ['SALES', 'PLANNER'];
/** Who dispatches and receives transfers (ADMIN always). */
export const MOVERS = ['SALES', 'PLANNER', 'WAREHOUSE'];

export type Num = number | string | null;

export const KIND_LABELS: Record<string, string> = {
  SHOP: 'Shop',
  CENTRAL: 'Central bakery',
  SITE: 'Site',
};

export type Hours = { open: string; close: string };

export type Branch = {
  id: string;
  code: string;
  name: string;
  kind: 'SHOP' | 'CENTRAL' | 'SITE';
  site_id: string;
  site_name?: string;
  company_id: string;
  address: string | null;
  phone: string | null;
  opening_hours: Record<string, Hours> | null;
  receipt_prefix: string | null;
  stock_warehouse_id: string | null;
  stock_warehouse_name?: string | null;
  supplied_by: string | null;
  supplied_by_name?: string | null;
  is_default: boolean;
  active: boolean;
  registers: { id: string; code: string; name: string; receipt_prefix: string; active: boolean }[];
};

export type Branches = {
  branches: Branch[];
  simple: boolean;
  kinds: string[];
  departments: Row[];
  cost_centres: Row[];
};

export type BranchOrder = {
  id: string;
  number: string;
  branch_id: string;
  branch_name: string;
  supplier_branch_id: string;
  supplier_name: string;
  delivery_date: string;
  status: 'DRAFT' | 'SUBMITTED' | 'DISPATCHED' | 'RECEIVED' | 'CANCELLED';
  notes: string | null;
  lines: Num;
  transfer_id: string | null;
};

export type Line = { id?: string; item_id: string; sku: string; name: string; uom: string; quantity: Num };

export type BranchOrderDetail = Omit<BranchOrder, 'lines'> & {
  lines: Line[];
  transfer: { id: string; number: string; status: string } | null;
  can: { edit: boolean; submit: boolean; cancel: boolean; fill: boolean };
};

export type Transfer = {
  id: string;
  number: string;
  status: 'DRAFT' | 'DISPATCHED' | 'RECEIVED' | 'CANCELLED';
  from_branch_id: string;
  from_branch_name: string;
  to_branch_id: string;
  to_branch_name: string;
  branch_order_id: string | null;
  branch_order_number: string | null;
  delivery_date: string | null;
  dispatched_value?: Num;
  received_value?: Num;
  loss_value?: Num;
  created_at: string;
  dispatched_at: string | null;
  received_at: string | null;
};

export type TransferLine = {
  id: string;
  line_no: number;
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  quantity: Num;
  dispatched_quantity: Num;
  received_quantity: Num;
  short_quantity: Num;
  damaged_quantity: Num;
  reason: string | null;
  dispatched_value?: Num;
  loss_value?: Num;
};

export type TransferDetail = Transfer & {
  notes: string | null;
  receive_notes: string | null;
  company_name: string;
  from_address: string | null;
  from_phone: string | null;
  to_address: string | null;
  to_phone: string | null;
  created_by_name: string | null;
  dispatched_by_name: string | null;
  received_by_name: string | null;
  lines: TransferLine[];
  lots: {
    line_id: string;
    source_lot: string;
    transit_lot: string;
    received_lot: string | null;
    quantity: Num;
    received_quantity: Num;
    expiry_date: string | null;
  }[];
  can: { dispatch: boolean; receive: boolean; cancel: boolean };
};

export type StockRow = {
  branch_id: string;
  branch_name: string;
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  on_hand: Num;
  in_transit: Num;
  stock_value?: Num;
  next_expiry: string | null;
};

export type PerformanceRow = {
  branch_id: string;
  code: string;
  name: string;
  kind: string;
  receipts: Num;
  till_sales: Num;
  wholesale_sales: Num;
  net_sales: Num;
  branch_cogs?: Num;
  branch_margin?: Num;
  branch_margin_pct?: Num;
  waste_value: Num;
  loss_value: Num;
};

export type Performance = {
  from: string;
  to: string;
  branches: PerformanceRow[];
  totals: Record<string, Num>;
};

export type Demand = {
  date: string;
  centrals: {
    branch_id: string;
    branch_name: string;
    stock_warehouse_id: string | null;
    orders: { id: string; number: string; status: string; branch_name: string }[];
    lines: {
      item_id: string;
      sku: string;
      name: string;
      uom: string;
      branch_name: string;
      status: string;
      quantity: Num;
    }[];
  }[];
};

/** One line of the receive form: what arrived in good order, short and damaged, and why. */
export type Receipt = { received: string; short: string; damaged: string; reason: string };

/** The default receipt of a line: everything sent arrived in good order. */
export const fullReceipt = (line: TransferLine): Receipt => ({
  received: String(num(line.dispatched_quantity)),
  short: '0',
  damaged: '0',
  reason: '',
});

/**
 * The receive command's lines: only the lines that did not arrive in full (the server takes an unlisted line as
 * received in full). Throws with the product named when the quantities do not add up to what was sent, or a short or
 * damaged quantity has no reason.
 */
export function receiptLines(
  lines: TransferLine[],
  receipts: Record<string, Receipt>,
  t: Translate = englishText,
) {
  const out: {
    lineId: string;
    received: string;
    shortQuantity: string;
    damaged: string;
    reason: string | null;
  }[] = [];
  for (const line of lines) {
    const r = receipts[line.id];
    if (!r) continue;
    const sent = num(line.dispatched_quantity);
    const [received, short, damaged] = [r.received, r.short, r.damaged].map((v) =>
      v.trim() === '' ? 0 : Number(v),
    );
    if (![received, short, damaged].every((v) => Number.isFinite(v) && v >= 0))
      throw new Error(t('{item}: quantities are numbers of zero or more.', { item: line.name }));
    if (Math.abs(received + short + damaged - sent) > 0.000001)
      throw new Error(
        t('{item}: received, short and damaged must add up to the {quantity} sent.', {
          item: line.name,
          quantity: sent,
        }),
      );
    if (short + damaged === 0) continue;
    if (!r.reason.trim())
      throw new Error(t('{item}: say why some did not arrive in good order.', { item: line.name }));
    out.push({
      lineId: line.id,
      received: String(received),
      shortQuantity: String(short),
      damaged: String(damaged),
      reason: r.reason.trim(),
    });
  }
  return out;
}

/** The order-line editor's rows to command lines; empty rows are skipped, a bad quantity names the product. */
export function commandLines(
  rows: { item_id: string; name?: string; quantity: string }[],
  t: Translate = englishText,
) {
  const out: { itemId: string; quantity: string }[] = [];
  for (const row of rows) {
    if (!row.item_id) continue;
    const q = Number(row.quantity);
    if (!Number.isFinite(q) || q <= 0)
      throw new Error(t('{item}: enter a quantity greater than zero.', { item: row.name || t('A product') }));
    out.push({ itemId: row.item_id, quantity: String(q) });
  }
  if (!out.length) throw new Error(t('Add at least one product.'));
  return out;
}

/** Typed rows for the generic `Table` (which keys rows by `id`). */
export const tableRows = <T extends object>(rows: T[], id: (row: T) => string) =>
  rows.map((row) => ({ ...row, id: id(row) }) as unknown as Row);

export const qs = (params: Record<string, string | null | undefined>) => {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) if (value) search.set(key, value);
  const s = search.toString();
  return s ? `?${s}` : '';
};

const get =
  <T>(url: string) =>
  ({ signal }: { signal: AbortSignal }) =>
    request<T>(url, undefined, undefined, { signal });

export function useBranches(enabled = true) {
  return useQuery({ queryKey: [BRANCHES, 'list'], enabled, queryFn: get<Branches>('/branches') });
}

export function useBranchOrders(status: string, branchId: string) {
  return useQuery({
    queryKey: [BRANCHES, 'orders', status, branchId],
    queryFn: get<{ orders: BranchOrder[] }>('/branches/orders' + qs({ status, branchId })),
  });
}

export function useBranchOrder(id: string | null) {
  return useQuery({
    queryKey: [BRANCHES, 'order', id],
    enabled: !!id,
    queryFn: get<BranchOrderDetail>(`/branches/orders/${id}`),
  });
}

export function useDemand(date: string) {
  return useQuery({
    queryKey: [BRANCHES, 'demand', date],
    queryFn: get<Demand>('/branches/demand' + qs({ date })),
  });
}

export function useTransfers(status: string, branchId: string) {
  return useQuery({
    queryKey: [BRANCHES, 'transfers', status, branchId],
    queryFn: get<{ transfers: Transfer[] }>('/branches/transfers' + qs({ status, branchId })),
  });
}

export function useTransfer(id: string | null) {
  return useQuery({
    queryKey: [BRANCHES, 'transfer', id],
    enabled: !!id,
    queryFn: get<TransferDetail>(`/branches/transfers/${id}`),
  });
}

export function useBranchStock(branchId: string) {
  return useQuery({
    queryKey: [BRANCHES, 'stock', branchId],
    queryFn: get<{ rows: StockRow[] }>('/branches/stock' + qs({ branchId })),
  });
}

export function usePerformance(from: string, to: string, branchId: string, enabled = true) {
  return useQuery({
    queryKey: [BRANCHES, 'performance', from, to, branchId],
    enabled,
    queryFn: get<Performance>('/branches/performance' + qs({ from, to, branchId })),
  });
}

/** POSTs a branch command, then refreshes every branch read and the workspace state. */
export function useBranchCommand() {
  const qc = useQueryClient();
  const { notify, refresh } = useWorkspace();
  const [busy, setBusy] = useState(false);
  async function run<T = Row>(
    url: string,
    body: unknown,
    success?: string,
    key = newRequestKey(),
  ): Promise<T> {
    setBusy(true);
    try {
      const result = await request<T>(url, body ?? {}, key);
      await Promise.all([qc.invalidateQueries({ queryKey: [BRANCHES] }), refresh()]);
      if (success) notify(success);
      return result;
    } finally {
      setBusy(false);
    }
  }
  return { run, busy };
}
