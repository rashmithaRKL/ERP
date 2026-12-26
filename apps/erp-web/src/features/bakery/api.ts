import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { newRequestKey } from '../../lib/idempotency';
import { useDebounced } from '../quality/shared';

/** Query-key prefix of every bake plan and margin read (V125). */
export const BAKERY = 'bakery';

/** Who opens the bake plan and records bakes (ADMIN always). */
export const BAKERS = ['PLANNER', 'SALES'];
/** Who opens the margins (ADMIN always). */
export const MARGIN_READERS = ['PLANNER', 'SALES', 'FINANCE'];
/** Who records supplier prices and category targets (ADMIN always). */
export const PRICE_KEEPERS = ['PLANNER', 'FINANCE'];

export type Num = number | string | null;

export type BakeSettings = {
  history_weeks: number;
  buffer_pct: Num;
  trend_cap_pct: Num;
  sold_out_uplift_pct: Num;
  margin_threshold_pct: Num;
  cost_method: 'LATEST' | 'AVERAGE' | 'STANDARD';
  warehouse_id: string | null;
};

export type CalendarEntry = {
  day: string;
  kind: string;
  label: string;
  multiplier: Num;
  updated_at?: string;
};

/** One product's suggestion, with the inputs behind it. */
export type Suggestion = {
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  type: string;
  section: string;
  recipe_source: 'RECIPE' | 'BOM';
  rounding: Num;
  status: 'AVAILABLE' | 'NO_HISTORY';
  history_days: number;
  trimmed_days: number;
  weekday_average: Num;
  trend_pct: Num;
  day_multiplier: Num;
  forecast: Num;
  buffer_pct: Num;
  orders_quantity: Num;
  /** V132: the part of `orders_quantity` that is not cake orders: branch orders, wholesale and standing orders. */
  other_orders?: { label: string; quantity: Num }[];
  on_hand: Num;
  need: Num;
  suggested_quantity: Num;
  reason: string;
};

export type PlanLine = {
  line_no: number;
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  type: string;
  section: string;
  suggested_quantity: Num;
  planned_quantity: Num;
  baked_quantity: Num;
  bake_value: Num;
  output_lot: string | null;
  production_order: string | null;
  production_order_id: string | null;
  reason: string;
  sold_quantity?: Num;
  leftover_quantity?: Num;
  leftover_cost?: Num;
  sold_out?: boolean;
  /** V128: what the leftovers screen wasted of it that day. */
  waste_quantity?: Num;
  waste_cost?: Num;
};

export type Plan = {
  id: string;
  number: string;
  plan_date: string;
  warehouse_id: string;
  warehouse_name: string;
  status: 'CONFIRMED' | 'BAKED' | 'CANCELLED';
  version: number;
  notes: string;
  confirmed_by_name: string | null;
  confirmed_at: string;
  baked_by_name: string | null;
  baked_at: string | null;
  bake_kind: 'RECORDED' | 'ORDERS' | null;
  bake_value: Num;
  lines: PlanLine[];
  past: boolean;
  made_total?: Num;
  sold_total?: Num;
  leftover_total?: Num;
  leftover_cost_total?: Num;
  sold_out_count?: number;
  accuracy_pct?: Num;
  waste_total?: Num;
  waste_cost_total?: Num;
  waste_pct?: Num;
};

export type Ingredient = {
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  type: string;
  stocked: boolean;
  needed: Num;
  available: Num;
  short: Num;
  unit_cost: Num;
  short_value: Num;
};

export type PlanView = {
  date: string;
  today: string;
  warehouse_id: string | null;
  warehouses: Row[];
  settings: BakeSettings;
  calendar: CalendarEntry | null;
  manufacturing: boolean;
  procurement: boolean;
  machines: Row[];
  plan: Plan | null;
  suggestions: Suggestion[];
  ingredients: Ingredient[];
};

export type Results = {
  from: string;
  to: string;
  plans: Plan[];
  days: number;
  leftover_cost: Num;
  accuracy_pct: Num;
  /** V128: wasted at cost on the leftovers screen in these days. */
  waste_cost?: Num;
};

export type RecipeLine = {
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  quantity: Num;
  sub_recipe: boolean;
};

export type Recipe = {
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  type: string;
  source: 'RECIPE' | 'BOM';
  batch_quantity: Num;
  round_to: Num;
  labour_per_batch: Num;
  overhead_per_batch: Num;
  shelf_life_days: number | null;
  section: string;
  planned: boolean;
  version: number | null;
  notes?: string;
  lines: RecipeLine[];
};

export type Recipes = { recipes: Recipe[]; products: Row[]; ingredients: Row[] };

export type SettingsView = BakeSettings & {
  bake_warehouse_id: string | null;
  warehouses: Row[];
  categories: { id: string; name: string; threshold_pct: Num }[];
  history_imported: { days: number; first: string | null; last: string | null };
};

export type MarginPoint = { at: string; unit_cost: Num; price: Num; margin_pct: Num; cause: string };

export type MarginPart = {
  item_id: string;
  name: string;
  per_unit: Num;
  unit_cost: Num;
  cost: Num;
  source: string;
};

export type Margin = {
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  type: string;
  category: string;
  recipe_source: string;
  material_cost: Num;
  labour_overhead: Num;
  unit_cost: Num;
  gross_price: Num;
  price: Num;
  margin_amount: Num;
  margin_pct: Num;
  threshold_pct: Num;
  below_threshold: boolean;
  parts: MarginPart[];
  history: MarginPoint[];
};

export type MarginAlert = {
  id: string;
  item_id: string;
  sku: string;
  name: string;
  status: 'OPEN' | 'RESOLVED';
  margin_pct: Num;
  threshold_pct: Num;
  unit_cost: Num;
  price: Num;
  cause: string;
  raised_at: string;
  updated_at: string;
  resolved_at: string | null;
};

export type WhatIfIngredient = {
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  unit_cost: Num;
  source: string;
  used_in: number;
};

export type Margins = {
  method: string;
  threshold_pct: Num;
  products: Margin[];
  alerts: MarginAlert[];
  ingredients: WhatIfIngredient[];
};

export type WhatIfRow = {
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  unit_cost: Num;
  new_unit_cost: Num;
  cost_change: Num;
  gross_price: Num;
  price: Num;
  margin_pct: Num;
  new_margin_pct: Num;
  threshold_pct: Num;
  target_pct: Num;
  below_target: boolean;
  suggested_price: Num;
};

export type WhatIf = {
  method: string;
  changes: { item_id: string; name: string; uom: string; unit_cost: Num }[];
  products: WhatIfRow[];
};

const qs = (params: Record<string, string | null | undefined>) => {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) if (value) search.set(key, value);
  const s = search.toString();
  return s ? `?${s}` : '';
};

export function usePlan(date: string, warehouseId: string) {
  return useQuery({
    queryKey: [BAKERY, 'plan', date, warehouseId],
    queryFn: ({ signal }) =>
      request<PlanView>('/bakery/plan' + qs({ date, warehouseId }), undefined, undefined, { signal }),
  });
}

export function useResults(from: string, to: string) {
  return useQuery({
    queryKey: [BAKERY, 'results', from, to],
    queryFn: ({ signal }) =>
      request<Results>('/bakery/results' + qs({ from, to }), undefined, undefined, { signal }),
  });
}

export function useRecipes() {
  return useQuery({
    queryKey: [BAKERY, 'recipes'],
    queryFn: ({ signal }) => request<Recipes>('/bakery/recipes', undefined, undefined, { signal }),
  });
}

export function useCalendar() {
  return useQuery({
    queryKey: [BAKERY, 'calendar'],
    queryFn: ({ signal }) =>
      request<{ from: string; to: string; days: CalendarEntry[] }>('/bakery/calendar', undefined, undefined, {
        signal,
      }),
  });
}

export function useBakerySettings() {
  return useQuery({
    queryKey: [BAKERY, 'settings'],
    queryFn: ({ signal }) => request<SettingsView>('/bakery/settings', undefined, undefined, { signal }),
  });
}

export function useMargins(method: string) {
  return useQuery({
    queryKey: [BAKERY, 'margins', method],
    queryFn: ({ signal }) =>
      request<Margins>('/bakery/margins' + qs({ method }), undefined, undefined, { signal }),
  });
}

/**
 * The what-if query string: one `item`/`cost` pair per complete change (an ingredient and a price not below zero), the
 * target margin and the cost method; '' when no change is complete yet.
 */
export function whatIfQuery(changes: { itemId: string; cost: string }[], target: string, method: string) {
  const valid = changes.filter((c) => c.itemId && c.cost.trim() !== '' && Number(c.cost) >= 0);
  if (!valid.length) return '';
  const params = new URLSearchParams();
  for (const c of valid) {
    params.append('item', c.itemId);
    params.append('cost', c.cost.trim());
  }
  if (target.trim()) params.set('target', target.trim());
  if (method) params.set('method', method);
  return params.toString();
}

/** The what-if of one or more ingredient costs; runs only once a change is complete. */
export function useWhatIf(changes: { itemId: string; cost: string }[], target: string, method: string) {
  const query = useDebounced(whatIfQuery(changes, target, method), 300);
  return useQuery({
    queryKey: [BAKERY, 'what-if', query],
    enabled: query !== '',
    queryFn: ({ signal }) =>
      request<WhatIf>(`/bakery/margins/what-if?${query}`, undefined, undefined, { signal }),
  });
}

/** POSTs a bakery command, then refreshes every bakery read and the workspace state (overview cards, attention). */
export function useBakeryCommand() {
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
      await Promise.all([qc.invalidateQueries({ queryKey: [BAKERY] }), refresh()]);
      if (success) notify(success);
      return result;
    } finally {
      setBusy(false);
    }
  }
  return { run, busy };
}
