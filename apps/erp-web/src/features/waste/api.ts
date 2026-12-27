import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { num } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

/** Query-key prefix of every waste and expiry read (V128). */
export const WASTE = 'waste';

/** Who opens the waste page (ADMIN always). */
export const WASTE_READERS = ['SALES', 'PLANNER', 'FINANCE'];
/** Who records the leftovers, runs the expiry scan and sees the markdown hints (ADMIN always). */
export const SHOP = ['SALES'];

export type Num = number | string | null;

export const REASONS: Record<string, ShopText> = {
  EXPIRED: 'Expired / end of day',
  DAMAGED: 'Damaged or dropped',
  QUALITY: 'Quality problem',
  STAFF_MEAL: 'Staff meal',
  DONATED: 'Donated',
  RETURNED: 'Customer return',
};

export const KINDS: Record<string, ShopText> = { EVENING: 'Evening', DAY_OLD: 'Day-old' };

export type LeftoverLot = {
  lot_id: string;
  lot_number: string;
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  category: string | null;
  made_on: string | null;
  expiry_date: string | null;
  shelf_life_days: number | null;
  last_day: string;
  quantity: Num;
  on_hand: Num;
  unit_cost: Num;
  value: Num;
  days_over: number;
  carried: boolean;
  markdown: {
    rule_id: string;
    name: string;
    percent: Num;
    extra_days: number;
    sellable_until: string;
  } | null;
  can_keep: boolean;
  keep_until: string;
};

export type WasteRecord = {
  id: string;
  number: string;
  kind: 'LEFTOVERS' | 'IMPORTED';
  business_date: string;
  warehouse_name?: string;
  waste_quantity: Num;
  waste_value: Num;
  markdown_quantity: Num;
  kept_quantity: Num;
  recorded_at: string;
  recorded_by_name: string | null;
};

export type Leftovers = {
  date: string;
  today: string;
  warehouse_id: string | null;
  warehouse_name?: string;
  lines: LeftoverLot[];
  lots?: number;
  units?: Num;
  value?: Num;
  records?: WasteRecord[];
};

export type MarkdownRule = {
  id: string;
  name: string;
  kind: 'EVENING' | 'DAY_OLD';
  item_id: string | null;
  sku: string | null;
  item_name: string | null;
  category_id: string | null;
  category_name: string | null;
  percent: Num;
  starts_at: string | null;
  ends_at: string | null;
  extra_days: number | null;
  active: boolean;
  version: number;
  updated_at: string;
  updated_by_name: string | null;
};

export type Rules = { items: MarkdownRule[]; given: { lines: Num; amount: Num; units: Num } };

export type Hint = {
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  stock: Num;
  expected: Num;
  surplus: Num;
  rule: string | null;
  rule_active: boolean;
};

export type Hints = { from: string; active: boolean; items: Hint[] };

export type ExpiringLot = {
  lot_id: string;
  lot_number: string;
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  category: string | null;
  warehouse_name: string;
  expiry_date: string;
  quantity: Num;
  reserved: Num;
  value: Num;
  alert_days: number;
  days_left: number;
};

export type Expiry = {
  default_days: number;
  categories: { category_id: string; name: string; days: number }[];
  items: ExpiringLot[];
  totals: {
    lots: number;
    value: Num;
    week_lots: number;
    week_value: Num;
    expired_lots: number;
    expired_value: Num;
  };
  alerts: { open: Num; last_raised: string | null };
};

export type WasteSettings = {
  warehouse_id: string | null;
  expiry_days: number;
  heavy_waste_pct: Num;
  suggest_at: string;
  suggest_margin_pct: Num;
  updated_at: string | null;
  shop_warehouse_id: string | null;
  categories: { category_id: string; name: string; days: number }[];
};

export type ReportProduct = {
  item_id: string;
  sku: string;
  name: string;
  uom: string;
  waste_quantity: Num;
  waste_value: Num;
  sold_quantity: Num;
  waste_pct: Num;
  markdown_quantity: Num;
  markdown_amount: Num;
  reasons: Record<string, Num>;
};

export type Report = {
  from: string;
  to: string;
  group: 'day' | 'week' | 'month';
  headline: {
    money_lost: Num;
    waste_quantity: Num;
    sold_quantity: Num;
    waste_pct: Num;
    previous_money_lost: Num;
    change_pct: Num;
    markdown_amount: Num;
    markdown_quantity: Num;
    days: number;
  };
  trend: {
    period: string;
    label: string;
    waste_quantity: Num;
    waste_value: Num;
    sold_quantity: Num;
    waste_pct: Num;
  }[];
  reasons: { reason: string; label: string; quantity: Num; value: Num; value_pct: Num }[];
  products: ReportProduct[];
  top: ReportProduct[];
};

/** What the shop decided for one leftover lot: waste all of it, or carry it over (marked down or kept) after wasting
 * `waste` of it; `''` leaves it for later. */
export type Choice = { action: '' | 'WASTE' | 'MARKDOWN' | 'KEEP'; reason: string; waste: string };

/** The default decision: a day-old markdown when the product has a rule, otherwise waste it as expired. */
export function defaultChoice(lot: LeftoverLot): Choice {
  return { action: lot.markdown && !lot.carried ? 'MARKDOWN' : 'WASTE', reason: 'EXPIRED', waste: '' };
}

/**
 * The command lines of the leftovers decided so far: a waste line for all of a wasted lot, or for the part wasted
 * before a carry-over, then the carry-over of exactly the rest (as the server requires). Throws with the lot named when
 * a part to waste is not a number between zero and the lot's quantity.
 */
export function leftoverLines(
  lots: LeftoverLot[],
  choices: Record<string, Choice>,
  t: Translate = englishText,
) {
  const lines: { lotId: string; action: string; reason?: string; quantity: string }[] = [];
  for (const lot of lots) {
    const c = choices[lot.lot_id];
    if (!c?.action) continue;
    const quantity = num(lot.quantity);
    if (c.action === 'WASTE') {
      lines.push({ lotId: lot.lot_id, action: 'WASTE', reason: c.reason, quantity: String(lot.quantity) });
      continue;
    }
    const part = c.waste.trim() === '' ? 0 : Number(c.waste);
    if (!Number.isFinite(part) || part < 0 || part >= quantity)
      throw new Error(
        t('{item} ({lot}): waste less than the {quantity} left, or waste it all.', {
          item: lot.name,
          lot: lot.lot_number,
          quantity,
        }),
      );
    if (part > 0)
      lines.push({ lotId: lot.lot_id, action: 'WASTE', reason: c.reason, quantity: String(part) });
    lines.push({ lotId: lot.lot_id, action: c.action, quantity: trim(quantity - part) });
  }
  return lines;
}

/** A quantity to at most six decimals, without trailing zeros (the server's scale). */
const trim = (value: number) => String(Number(value.toFixed(6)));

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

export function useLeftovers(date: string, enabled = true, warehouseId = '') {
  return useQuery({
    queryKey: [WASTE, 'leftovers', date, ...(warehouseId ? [warehouseId] : [])],
    enabled,
    queryFn: get<Leftovers>('/waste/leftovers' + qs({ date, warehouseId })),
  });
}

export function useRules() {
  return useQuery({ queryKey: [WASTE, 'markdowns'], queryFn: get<Rules>('/waste/markdowns') });
}

export function useHints(enabled: boolean) {
  return useQuery({ queryKey: [WASTE, 'hints'], enabled, queryFn: get<Hints>('/waste/suggestions') });
}

export function useExpiry() {
  return useQuery({ queryKey: [WASTE, 'expiry'], queryFn: get<Expiry>('/waste/expiry') });
}

export function useWasteSettings() {
  return useQuery({ queryKey: [WASTE, 'settings'], queryFn: get<WasteSettings>('/waste/settings') });
}

export function useReport(from: string, to: string, group: string, warehouseId = '') {
  return useQuery({
    queryKey: [WASTE, 'report', from, to, group, ...(warehouseId ? [warehouseId] : [])],
    queryFn: get<Report>('/waste/report' + qs({ from, to, group, warehouseId })),
  });
}

export function useRecords(from: string, to: string) {
  return useQuery({
    queryKey: [WASTE, 'records', from, to],
    queryFn: get<{ from: string; to: string; items: WasteRecord[] }>('/waste/records' + qs({ from, to })),
  });
}

export function useRecord(id: string | null) {
  return useQuery({
    queryKey: [WASTE, 'record', id],
    enabled: !!id,
    queryFn: get<WasteRecord & { notes: string; lines: Row[] }>(`/waste/records/${id}`),
  });
}

/** The categories of the item master (the rule and expiry-window pickers). */
export function useItemCategories() {
  return useQuery({
    queryKey: ['item-categories'],
    queryFn: get<{ items: Row[] }>('/item-categories'),
  });
}

/** POSTs a waste command, then refreshes every waste read and the workspace state (overview card, attention). */
export function useWasteCommand() {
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
      await Promise.all([qc.invalidateQueries({ queryKey: [WASTE] }), refresh()]);
      if (success) notify(success);
      return result;
    } finally {
      setBusy(false);
    }
  }
  return { run, busy };
}
