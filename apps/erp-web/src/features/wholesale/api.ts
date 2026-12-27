import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { num } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { englishText } from '../i18n/catalog';
import type { Translate } from '../i18n/LocaleProvider';

/** Query-key prefix of every wholesale read (V132). */
export const WHOLESALE = 'wholesale';

/** Who opens the wholesale page (ADMIN always). */
export const WHOLESALE_READERS = ['SALES', 'WAREHOUSE', 'FINANCE'];

export type Num = number | string | null;

export const WEEKDAYS: [number, string][] = [
  [1, 'Mon'],
  [2, 'Tue'],
  [3, 'Wed'],
  [4, 'Thu'],
  [5, 'Fri'],
  [6, 'Sat'],
  [7, 'Sun'],
];

export type Credit = {
  limit?: Num;
  receivables?: Num;
  open_orders?: Num;
  exposure?: Num;
  over_limit: boolean;
  on_hold: boolean;
  hold_level: string | null;
  blocked?: boolean;
};

export type PriceList = {
  id: string;
  code: string;
  name: string;
  active: boolean;
  updated_at: string;
  lines: {
    id: string;
    item_id: string;
    sku: string;
    name: string;
    uom: string;
    min_quantity: Num;
    unit_price: Num;
  }[];
};

export type Customer = {
  id: string;
  name: string;
  email: string | null;
  phone: string | null;
  payment_days: number | null;
  credit_limit?: Num;
  price_list_id: string | null;
  price_list_name: string | null;
  branch_id: string;
  branch_name: string;
  delivery_address: string | null;
  delivery_notes: string | null;
  active: boolean;
  credit: Credit;
};

export type StandingOrder = {
  id: string;
  number: string;
  customer_id: string;
  customer_name: string;
  weekdays: number[];
  start_date: string;
  end_date: string | null;
  active: boolean;
  notes: string | null;
  lines: { item_id: string; sku: string; name: string; uom: string; quantity: Num }[];
};

export type Order = {
  id: string;
  number: string;
  sales_order_id: string;
  customer_id: string;
  customer_name: string;
  branch_id: string;
  branch_name: string;
  delivery_date: string;
  status: 'HELD' | 'OPEN' | 'DELIVERED' | 'INVOICED' | 'CANCELLED';
  total: Num;
  delivery_note: string | null;
  delivered_at: string | null;
  invoice_id: string | null;
  invoice_number: string | null;
  override_reason: string | null;
  override_at: string | null;
  standing_order_number: string | null;
};

export type Can = {
  price_lists: boolean;
  customers: boolean;
  orders: boolean;
  override: boolean;
  deliver: boolean;
  invoice: boolean;
};

export type OrderDetail = Order & {
  customer_reference: string | null;
  phone: string | null;
  delivery_address: string | null;
  delivery_notes: string | null;
  payment_days: number | null;
  branch_address: string | null;
  branch_phone: string | null;
  company_name: string;
  delivered_by: string | null;
  override_by: string | null;
  lines: {
    id: string;
    item_id: string;
    sku: string;
    name: string;
    uom: string;
    quantity: Num;
    delivered: Num;
    unit_price: Num;
    line_total: Num;
  }[];
  deliveries: {
    id: string;
    reference: string;
    sku: string;
    name: string;
    uom: string;
    lot_number: string;
    expiry_date: string | null;
    quantity: Num;
  }[];
  credit: Credit;
  can: Can;
};

export type Overview = {
  date: string;
  price_lists: PriceList[];
  customers: Customer[];
  standing_orders: StandingOrder[];
  orders: Order[];
  can: Can;
};

/** The price a quantity gets on a list: the highest break at or under it, or null when the list does not price it. */
export function breakPrice(list: Pick<PriceList, 'lines'> | undefined, itemId: string, quantity: number) {
  let best: { min: number; price: number } | null = null;
  for (const l of list?.lines ?? [])
    if (l.item_id === itemId && num(l.min_quantity) <= quantity && (!best || num(l.min_quantity) > best.min))
      best = { min: num(l.min_quantity), price: num(l.unit_price) };
  return best?.price ?? null;
}

/** "Mon, Wed, Fri", "Every day" or "Weekdays" for a standing order's delivery days. */
export function weekdaysText(days: number[]) {
  const set = new Set(days);
  if (set.size === 7) return 'Every day';
  if (set.size === 5 && [1, 2, 3, 4, 5].every((d) => set.has(d))) return 'Weekdays';
  return WEEKDAYS.filter(([d]) => set.has(d))
    .map(([, l]) => l)
    .join(', ');
}

/** The credit line of a customer: exposure against the limit, or "No limit"; `over` when over it or on hold. */
export function creditText(c: Credit | undefined, t: Translate = englishText) {
  if (!c) return { text: '', over: false };
  const over = c.over_limit || c.on_hold;
  if (c.limit === undefined) return { text: over ? t('Over the credit limit') : t('Within credit'), over };
  if (!num(c.limit)) return { text: t('No credit limit'), over: c.on_hold };
  const rupees = (value: unknown) =>
    `Rs. ${num(value).toLocaleString('en-LK', { maximumFractionDigits: 0 })}`;
  return { text: t('{used} of {limit}', { used: rupees(c.exposure), limit: rupees(c.limit) }), over };
}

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

export function useOverview(date: string) {
  return useQuery({
    queryKey: [WHOLESALE, 'overview', date],
    queryFn: get<Overview>('/wholesale' + qs({ date })),
  });
}

export function useOrder(id: string | null) {
  return useQuery({
    queryKey: [WHOLESALE, 'order', id],
    enabled: !!id,
    queryFn: get<OrderDetail>(`/wholesale/orders/${id}`),
  });
}

/** POSTs a wholesale command, then refreshes every wholesale read, the branch reads and the workspace state. */
export function useWholesaleCommand() {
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
      await Promise.all([qc.invalidateQueries({ queryKey: [WHOLESALE] }), refresh()]);
      if (success) notify(success);
      return result;
    } finally {
      setBusy(false);
    }
  }
  return { run, busy };
}
