import { useQuery, useQueryClient } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { Value } from '../../lib/api';
import { POS, qs } from '../pos/api';
import type { Options, Rules } from './price';
import type { ShopText } from '../i18n/shop/keys';

export const ONLINE_CAKES = 'online-cakes';
/** The staff who read online requests, accept, decline and propose changes (ADMIN always). */
export const ONLINE_CAKE_ROLES = ['SALES', 'FINANCE'];
export const EDITOR_ROLES = ['SALES'];
export const REVIEWER_ROLES = ['FINANCE'];

export type RequestStatus =
  'REQUESTED' | 'CHANGE_PROPOSED' | 'AWAITING_DEPOSIT' | 'CONFIRMED' | 'DECLINED' | 'CANCELLED' | 'EXPIRED';

export const STATUS_LABEL: Record<RequestStatus, { label: ShopText; tone: string }> = {
  REQUESTED: { label: 'Requested', tone: 'amber' },
  CHANGE_PROPOSED: { label: 'Change proposed', tone: 'blue' },
  AWAITING_DEPOSIT: { label: 'Awaiting deposit', tone: 'blue' },
  CONFIRMED: { label: 'Cake order', tone: 'green' },
  DECLINED: { label: 'Declined', tone: 'red' },
  CANCELLED: { label: 'Cancelled', tone: 'gray' },
  EXPIRED: { label: 'Expired', tone: 'gray' },
};

// ------------------------------------------------------------------ the customer's pages (no session)

export type ShopRef = { slug?: string; token?: string };

export type ShopInfo = { name: string; intro?: string | null; logo?: string | null; color?: string | null };

export type PortalProduct = {
  id: string;
  code: string;
  name: string;
  description?: string | null;
  lead_days: number;
  options: Options;
  earliest: string | null;
  image: string | null;
};

export type PaymentOptions = {
  payhere: boolean;
  bank_transfer: {
    bank: string;
    instructions?: string | null;
    reference?: string;
    reported_at?: string | null;
  } | null;
};

export type ShopPage = {
  shop: ShopInfo;
  products: PortalProduct[];
  rules: Rules;
  message: { max: number; price: Value };
  deposit: { kind: 'PERCENT' | 'FIXED'; percent: Value; fixed: Value };
  payments: PaymentOptions;
  ticket: string;
  currency: string;
};

export type Submission = {
  shop: ShopRef;
  ticket: string;
  website: string;
  productId: string;
  size?: string;
  shape?: string;
  flavour?: string;
  filling?: string;
  icing?: string;
  message?: string;
  notes?: string;
  pickupDate: string;
  pickupTime: string;
  name: string;
  mobile: string;
  email?: string;
  language: string;
  expectedTotal: number;
  photos: string[];
  key: string;
};

export type Submitted = { id: string; number: string; token: string; status_url: string };

export type StatusPage = {
  shop: ShopInfo;
  currency: string;
  number: string;
  status: RequestStatus;
  product_name: string;
  selection: { parts?: { group: string; label: string; amount: Value; colour?: string }[] } & Record<
    string,
    unknown
  >;
  message?: string | null;
  notes?: string | null;
  pickup_at: string;
  customer_name: string;
  customer_mobile: string;
  language: string;
  price: Value;
  deposit_amount: Value;
  order: { number: string; status: string; stage: string } | null;
  paid: Value;
  balance: Value;
  proposal: { price: Value; pickup_at: string | null; note: string } | null;
  decision_note: string | null;
  payments: PaymentOptions | null;
  timeline: { kind: string; note?: string | null; created_at: string }[];
  photos: { position: number; data_url: string; width?: number; height?: number }[];
};

const PUBLIC = { refreshSessionOnError: false } as const;

export const loadShop = (shop: ShopRef, signal?: AbortSignal) =>
  request<ShopPage>('/public/cake-portal/shop', shop, undefined, { ...PUBLIC, signal });
export const sendRequest = (body: Submission) =>
  request<Submitted>('/public/cake-portal/requests', body, body.key, PUBLIC);
export const loadStatus = (token: string, signal?: AbortSignal) =>
  request<StatusPage>('/public/cake-portal/status', { token }, undefined, { ...PUBLIC, signal });
export const respond = (token: string, accept: boolean) =>
  request<{ status: RequestStatus }>('/public/cake-portal/respond', { token, accept }, undefined, PUBLIC);
export const payOnline = (token: string) =>
  request<{ link: string; amount: Value; sandbox: boolean }>(
    '/public/cake-portal/pay',
    { token },
    undefined,
    PUBLIC,
  );
export const reportTransfer = (token: string, reference: string) =>
  request<{ status: string }>('/public/cake-portal/transfer', { token, reference }, undefined, PUBLIC);

// ------------------------------------------------------------------ the shop's staff

export type PortalSettings = {
  enabled: boolean;
  slug: string | null;
  shop_name: string | null;
  intro: string | null;
  register_id: string | null;
  lead_days: number;
  max_days_ahead: number;
  open_days: string;
  opens_at: string;
  closes_at: string;
  slot_minutes: number;
  daily_limit: number | null;
  hourly_limit: number;
  deposit_kind: 'PERCENT' | 'FIXED';
  deposit_percent: Value;
  deposit_fixed: Value;
  message_max: number;
  message_price: Value;
  payhere: boolean;
  transfer_method_id: string | null;
  bank_instructions: string | null;
  version: number;
};

export type StaffProduct = {
  id: string;
  code: string;
  name: string;
  description?: string | null;
  item_id?: string | null;
  item_sku?: string | null;
  item_name?: string | null;
  lead_days?: number | null;
  options: Options;
  active: boolean;
  sort_order: number;
  has_image: boolean;
};

export type SetupView = {
  configured: boolean;
  settings: PortalSettings;
  slug_url: string | null;
  share_url: string | null;
  online_payments_ready: boolean;
  registers: { id: string; code: string; name: string; active: boolean; warehouse_name: string }[];
  transfer_methods: {
    id: string;
    name: string;
    enabled: boolean;
    bank_name: string;
    account_last4: string;
  }[];
  products: StaffProduct[];
};

export type RequestRow = {
  id: string;
  number: string;
  status: RequestStatus;
  product_name: string;
  customer_name: string;
  customer_phone: string;
  pickup_at: string;
  proposed_pickup_at: string | null;
  price: Value;
  proposed_price: Value;
  deposit_amount: Value;
  created_at: string;
  transfer_reported_at: string | null;
  paid_via: string | null;
  order_number: string | null;
  photos: number;
};

export type RequestPage = {
  items: RequestRow[];
  next: string;
  counts: Partial<Record<RequestStatus, number>>;
};

export type RequestDetail = {
  id: string;
  number: string;
  status: RequestStatus;
  product_name: string;
  product_code: string;
  selection: StatusPage['selection'];
  message?: string | null;
  notes?: string | null;
  pickup_at: string;
  customer_name: string;
  customer_phone: string;
  customer_email?: string | null;
  language: string;
  quoted_total: Value;
  price: Value;
  deposit_amount: Value;
  proposed_price: Value;
  proposed_pickup_at: string | null;
  proposal_note: string | null;
  decision_note: string | null;
  transfer_reported_at: string | null;
  transfer_reference: string | null;
  paid_via: string | null;
  bank_reference: string;
  created_at: string;
  status_url: string;
  photos: StatusPage['photos'];
  events: {
    kind: string;
    from_status?: string;
    to_status?: string;
    note?: string | null;
    created_at: string;
    actor?: string | null;
  }[];
  payments: { id: string; number: string; status: string; amount: Value; created_at: string }[];
  order: { id: string; number: string; status: string; cake_stage: string; advance_amount: Value } | null;
  transfer_method_id: string | null;
};

export type StatementLine = {
  id: string;
  date: string;
  description: string;
  reference: string | null;
  amount: Value;
  reference_matched: boolean;
  difference: Value;
  within_tolerance: boolean;
};

const BASE = '/pos/online-cakes';
const key = (...parts: unknown[]) => [POS, ONLINE_CAKES, ...parts];

export function useSetup(enabled = true) {
  return useQuery({
    queryKey: key('settings'),
    queryFn: ({ signal }) => request<SetupView>(`${BASE}/settings`, undefined, undefined, { signal }),
    enabled,
  });
}

export function useRequests(status: string, q: string) {
  return useQuery({
    queryKey: key('requests', status, q),
    queryFn: ({ signal }) =>
      request<RequestPage>(`${BASE}/requests${qs({ status, q, limit: 100 })}`, undefined, undefined, {
        signal,
      }),
  });
}

export function useRequest(id: string) {
  return useQuery({
    queryKey: key('request', id),
    queryFn: ({ signal }) =>
      request<RequestDetail>(`${BASE}/requests/${id}`, undefined, undefined, { signal }),
  });
}

export function useStatementLines(id: string, enabled: boolean) {
  return useQuery({
    queryKey: key('request', id, 'lines'),
    queryFn: ({ signal }) =>
      request<{ items: StatementLine[] }>(`${BASE}/requests/${id}/statement-lines`, undefined, undefined, {
        signal,
      }),
    enabled,
  });
}

/** Re-reads everything the online cake views and the cake order views show. */
export function useOnlineCakesRefresh() {
  const qc = useQueryClient();
  return () =>
    Promise.all([
      qc.invalidateQueries({ queryKey: [POS, ONLINE_CAKES] }),
      qc.invalidateQueries({ queryKey: ['state'] }),
      ...['pickup-monitor', 'pickup-calendar', 'cake-production'].map((view) =>
        qc.invalidateQueries({ queryKey: [POS, view] }),
      ),
    ]);
}

export type SettingsBody = {
  enabled: boolean;
  slug: string;
  shopName: string;
  intro: string;
  registerId: string;
  leadDays: number;
  maxDaysAhead: number;
  openDays: string;
  opensAt: string;
  closesAt: string;
  slotMinutes: number;
  dailyLimit: number | null;
  hourlyLimit: number;
  depositKind: string;
  depositPercent: number;
  depositFixed: number | null;
  messageMax: number;
  messagePrice: number;
  payhere: boolean;
  transferMethodId: string;
  bankInstructions: string;
};

export type ProductBody = {
  code: string;
  name: string;
  description: string;
  itemId: string;
  leadDays: number | null;
  options: Options;
  active: boolean;
  sortOrder: number;
};

export const saveSettings = (body: SettingsBody, idempotency: string) =>
  request(`${BASE}/settings`, body, idempotency);
export const rotateLink = (idempotency: string) => request(`${BASE}/settings/rotate-link`, {}, idempotency);
export const saveProduct = (id: string | null, body: ProductBody, idempotency: string) =>
  request(id ? `${BASE}/products/${id}` : `${BASE}/products`, body, idempotency);
export const acceptRequest = (id: string, note: string, idempotency: string) =>
  request(`${BASE}/requests/${id}/accept`, { note }, idempotency);
export const declineRequest = (id: string, reason: string, idempotency: string) =>
  request(`${BASE}/requests/${id}/decline`, { reason }, idempotency);
export const proposeChange = (
  id: string,
  body: { price: number | null; pickupDate: string | null; pickupTime: string | null; note: string },
  idempotency: string,
) => request(`${BASE}/requests/${id}/propose`, body, idempotency);
export const cancelRequest = (id: string, reason: string, idempotency: string) =>
  request(`${BASE}/requests/${id}/cancel`, { reason }, idempotency);
export const verifyTransfer = (id: string, statementLineId: string, note: string, idempotency: string) =>
  request(`${BASE}/requests/${id}/verify-transfer`, { statementLineId, note }, idempotency);
