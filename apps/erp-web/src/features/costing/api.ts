import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';

/** Query-key prefix of every costing read (V51); one invalidation refreshes the Costing page and order drawers. */
export const COSTING = 'costing';

/** Who computes, approves and maintains standards (ADMIN always). */
export const ACTORS = ['FINANCE', 'PLANNER'];
/** Who reads standards and variances (ADMIN always). */
export const READERS = ['FINANCE', 'PLANNER', 'VIEWER'];

export const STATUS_LABEL: Record<string, string> = {
  DRAFT: 'Draft',
  APPROVED: 'Approved',
  SUPERSEDED: 'Superseded',
  CANCELLED: 'Cancelled',
};
const STATUS_TONE: Record<string, string> = {
  DRAFT: 'amber',
  APPROVED: 'green',
  SUPERSEDED: 'gray',
  CANCELLED: 'red',
};
export const statusTone = (status: unknown) => STATUS_TONE[String(status ?? '')] || 'gray';

export const PRICE_SOURCE: Record<string, string> = {
  MANUAL: 'Entered',
  LAST_PURCHASE: 'Last approved purchase',
  AVERAGE: 'Average cost of stock',
  STANDARD: 'Approved standard',
  ROLLUP: 'Rolled up from its BOM',
  ITEM_STANDARD: 'Item master standard cost',
};

export const OVERHEAD_BASIS: Record<string, string> = {
  NONE: 'No overhead',
  HOUR: 'Rupees per work-center hour',
  PERCENT: '% of labour and machine cost',
};

/** `GET /costing/standards/{id}`: a version, its stored breakdown and the item's other versions. */
export type StandardDetail = Row & { warnings: string[]; lines: Row[]; history: Row[] };

/** `GET /costing/proposal?itemId=`: what a new version of an item starts from. */
export type Proposal = {
  item: Row;
  kind: 'MANUFACTURED' | 'PURCHASED';
  boms: Row[];
  default_bom_id: string | null;
  default_lot_size: Value;
  routings: Row[];
  current_routing_id: string | null;
  in_effect: { id: string; number: string; unit_cost: Value; effective_from: string } | null;
  item_standard_cost: Value;
  last_purchase_price: Value;
  average_cost: Value;
};

/** `GET /costing/variances/orders/{id}`. `analysis`: NO_OUTPUT, NO_STANDARD, PARTIAL or COMPLETE. */
export type OrderVariance = Row & {
  analysis: 'NO_OUTPUT' | 'NO_STANDARD' | 'PARTIAL' | 'COMPLETE';
  by_type?: Record<string, Value>;
  materials?: Row[];
  operations?: Row[];
  lines?: Row[];
};

/** One roll-up group (`GET /costing/variances/rollup`). */
export type RollupGroup = {
  key: string;
  label: string;
  orders: number;
  standard: Value;
  actual: Value;
  variance: Value;
  variance_pct: Value;
  favourable: boolean;
  by_type: Record<string, Value>;
  top_drivers: { type: string; label: string; amount: Value; orders: number }[];
};
export type Rollup = {
  group_by: string;
  from: string;
  to: string;
  items: RollupGroup[];
  totals: RollupGroup;
  no_standard_orders: number;
  truncated: boolean;
};

export type { CostingSummary } from '../../lib/api';

/** `?a=1&b=x` from the defined, non-empty values. */
export function qs(values: Record<string, string | number | boolean | undefined | null>) {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(values))
    if (value !== undefined && value !== null && value !== '' && value !== false)
      search.set(key, String(value));
  const s = search.toString();
  return s ? `?${s}` : '';
}

export function useStandard(id: string) {
  return useQuery({
    queryKey: [COSTING, 'standard', id],
    queryFn: () => request<StandardDetail>(`/costing/standards/${id}`),
    enabled: !!id,
  });
}

export function useProposal(itemId: string) {
  return useQuery({
    queryKey: [COSTING, 'proposal', itemId],
    queryFn: () => request<Proposal>(`/costing/proposal${qs({ itemId })}`),
    enabled: !!itemId,
  });
}

export function useWorkCenterRates() {
  return useQuery({
    queryKey: [COSTING, 'work-centers'],
    queryFn: () => request<{ items: Row[] }>('/costing/work-centers'),
  });
}

export function useOrderVariance(id: string, enabled = true) {
  return useQuery({
    queryKey: [COSTING, 'order', id],
    queryFn: () => request<OrderVariance>(`/costing/variances/orders/${id}`),
    enabled: !!id && enabled,
  });
}

export function useRollup(groupBy: string, filters: Record<string, string>) {
  return useQuery({
    queryKey: [COSTING, 'rollup', groupBy, filters],
    queryFn: () => request<Rollup>(`/costing/variances/rollup${qs({ groupBy, ...filters })}`),
  });
}

/** Runs a costing command with a fresh idempotency key and refreshes costing reads and the shared state. */
export function useCostingCommand() {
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
      await Promise.all([qc.invalidateQueries({ queryKey: [COSTING] }), refresh()]);
      if (success) notify(success);
      return result;
    } finally {
      setBusy(false);
    }
  }
  return { run, busy };
}
