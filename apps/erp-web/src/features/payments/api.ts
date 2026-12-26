import { useQuery, useQueryClient } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { Value } from '../../lib/api';
import { POS, qs } from '../pos/api';

/**
 * V127 payments (Phase B4): PayHere payment links for cake order deposits, cash-on-delivery orders and invoices,
 * LankaQR at the till, card terminal batches and the payments log. Contract: `docs/api/API.md` (Payments) and
 * `docs/security/PAYMENTS.md`.
 */
export const PAYMENTS = 'payments';

/** Who issues and follows payment links (ADMIN always). */
export const LINK_ROLES = ['SALES', 'CASHIER', 'FINANCE'];
/** Who reads the payments log and records card batches (ADMIN always). */
export const LOG_ROLES = ['SALES', 'FINANCE'];
/** Who records refunds and payouts (ADMIN always). */
export const FINANCE_ROLES = ['FINANCE'];

export type IntentStatus = 'CREATED' | 'PENDING' | 'SUCCEEDED' | 'FAILED' | 'EXPIRED' | 'REFUNDED';
export type Provider = 'PAYHERE' | 'LANKAQR';
export type Purpose = 'DEPOSIT' | 'INVOICE' | 'POS_SALE' | 'PORTAL_DEPOSIT';

export const STATUS_LABEL: Record<IntentStatus, { label: string; tone: string }> = {
  CREATED: { label: 'Link sent', tone: 'blue' },
  PENDING: { label: 'Pending', tone: 'amber' },
  SUCCEEDED: { label: 'Paid', tone: 'teal' },
  FAILED: { label: 'Failed', tone: 'red' },
  EXPIRED: { label: 'Expired', tone: 'gray' },
  REFUNDED: { label: 'Refunded', tone: 'gray' },
};

export const PURPOSE_LABEL: Record<Purpose, string> = {
  DEPOSIT: 'Order deposit',
  INVOICE: 'Invoice',
  POS_SALE: 'Till sale',
  // V131: the deposit on a cake requested on the shop's online order page.
  PORTAL_DEPOSIT: 'Online cake deposit',
};

export const ATTENTION_LABEL: Record<string, string> = {
  ORDER_CLOSED: 'Order closed before payment: kept as customer credit',
  AMOUNT_MISMATCH: 'A notification reported another amount',
  DUPLICATE_PAYMENT: 'Paid twice: refund the second payment',
  CHARGEBACK: 'Charge-back reported by the provider',
};

export type Intent = {
  id: string;
  number: string;
  provider: Provider;
  purpose: Purpose;
  amount: Value;
  currency: string;
  status: IntentStatus;
  recorded_status?: IntentStatus;
  attention?: string | null;
  reference?: string | null;
  provider_payment_id?: string | null;
  provider_method?: string | null;
  created_at: string;
  succeeded_at?: string | null;
  expires_at?: string | null;
  refunded_at?: string | null;
  refund_reference?: string | null;
  payout_id?: string | null;
  customer?: string | null;
  created_by?: string | null;
  receipt_number?: string | null;
};

export type IntentEvent = {
  id: string;
  source: string;
  outcome: 'CHANGED' | 'NOTED' | 'IGNORED' | 'REJECTED';
  from_status?: string | null;
  to_status?: string | null;
  provider_status?: string | null;
  amount?: Value;
  detail: string;
  created_at: string;
  actor?: string | null;
};

export type IntentDetail = Intent & {
  events: IntentEvent[];
  link: string | null;
  status_note?: string | null;
  pickup_number?: string | null;
  invoice_number?: string | null;
  sale_number?: string | null;
  transfer_number?: string | null;
  payout_number?: string | null;
  refund_note?: string | null;
};

export type IntentPage = {
  items: Intent[];
  totals: { succeeded: Value; awaiting_payout: Value };
};

export type IntentFilter = {
  status: string;
  provider: string;
  purpose: string;
  attention: boolean;
  from: string;
  to: string;
  q: string;
};

export type ProviderStatus = {
  provider: string;
  name: string;
  configured: boolean;
  mode: 'sandbox' | 'live' | 'simulated' | null;
  merchant: string | null;
  checkout_url: string | null;
  simulated: boolean;
};

export type PaymentSettings = {
  lankaqr_enabled: boolean;
  lankaqr_method_id: string | null;
  lankaqr_account_tag: string;
  lankaqr_gui: string | null;
  lankaqr_merchant_id: string | null;
  lankaqr_merchant_name: string | null;
  lankaqr_merchant_city: string | null;
  lankaqr_mcc: string;
  lankaqr_static_only: boolean;
  online_enabled: boolean;
  deposit_percent: Value;
  link_valid_hours: number;
};

export type SettingsView = {
  settings: PaymentSettings;
  currency: string;
  providers: ProviderStatus[];
  lankaqr_methods: { id: string; code: string; name: string; bank_name: string; account_last4: string }[];
  methods: { id: string; code: string; name: string; type: string; active: boolean }[];
  registers: { id: string; code: string; name: string; method_ids: string[] }[];
};

export type LinkResult = {
  id: string;
  number: string;
  amount: Value;
  currency: string;
  status: IntentStatus;
  sandbox: boolean;
  link: string;
};

export type LankaQrConfig = {
  enabled: boolean;
  /** Payment links are on and PayHere is configured. */
  online_links?: boolean;
  method_id?: string;
  static_only?: boolean;
  merchant_name?: string;
  merchant_city?: string;
  payload?: string;
  dynamic?: boolean;
  reference?: string | null;
};

export type CardPreview = {
  register: { id: string; code: string; name: string };
  business_date: string;
  till_total: Value;
  till_count: number;
  terminals: string[];
  current: Record<string, Value> | null;
};

export type CardSettlement = {
  id: string;
  number: string;
  register_code: string;
  register_name: string;
  business_date: string;
  terminal_id: string;
  batch_number: string;
  batch_total: Value;
  batch_count: number;
  till_total: Value;
  till_count: number;
  difference: Value;
  status: 'MATCHED' | 'DIFFERENCE' | 'SUPERSEDED';
  note?: string | null;
  recorded_by?: string | null;
  recorded_at: string;
};

export type Payout = {
  id: string;
  number: string;
  payout_date: string;
  gross: Value;
  fees: Value;
  net: Value;
  reference: string;
  intents: number;
  bank_name: string;
  account_last4: string;
  created_by?: string | null;
};

const key = (...parts: unknown[]) => [POS, PAYMENTS, ...parts];

export function usePaymentSettings(enabled = true) {
  return useQuery({
    queryKey: key('settings'),
    queryFn: ({ signal }) => request<SettingsView>('/payments/settings', undefined, undefined, { signal }),
    enabled,
  });
}

export function useIntents(filter: IntentFilter, enabled = true) {
  return useQuery({
    queryKey: key('intents', filter),
    queryFn: ({ signal }) =>
      request<IntentPage>(
        '/payments/intents' +
          qs({
            status: filter.status,
            provider: filter.provider,
            purpose: filter.purpose,
            attention: filter.attention ? 'true' : '',
            from: filter.from,
            to: filter.to,
            q: filter.q.trim(),
          }),
        undefined,
        undefined,
        { signal },
      ),
    enabled,
    refetchInterval: 30_000,
  });
}

export function useIntent(id: string | null) {
  return useQuery({
    queryKey: key('intent', id),
    queryFn: ({ signal }) =>
      request<IntentDetail>(`/payments/intents/${encodeURIComponent(id ?? '')}`, undefined, undefined, {
        signal,
      }),
    enabled: !!id,
  });
}

export function usePayouts(enabled = true) {
  return useQuery({
    queryKey: key('payouts'),
    queryFn: ({ signal }) =>
      request<{ items: Payout[] }>('/payments/payouts', undefined, undefined, { signal }),
    enabled,
  });
}

/** The till's LankaQR: without an amount, whether it is on and which method carries it; with one, the payload. */
export function useLankaQr(sessionId: string | undefined, amount?: string, reference?: string) {
  return useQuery({
    queryKey: key('lankaqr', sessionId, amount ?? '', reference ?? ''),
    queryFn: ({ signal }) =>
      request<LankaQrConfig>('/pos/lankaqr' + qs({ sessionId, amount, reference }), undefined, undefined, {
        signal,
      }),
    enabled: !!sessionId,
    staleTime: 60_000,
  });
}

/** Whether payment links are on and the provider configured (`GET /pos/lankaqr`, till roles). */
export function useOnlineLinks(enabled: boolean) {
  const config = useQuery({
    queryKey: key('lankaqr', 'links'),
    queryFn: ({ signal }) => request<LankaQrConfig>('/pos/lankaqr', undefined, undefined, { signal }),
    enabled,
    staleTime: 60_000,
  });
  return config.data?.online_links === true;
}

export function useCardSettlements(registerId: string, enabled = true) {
  return useQuery({
    queryKey: key('cards', registerId),
    queryFn: ({ signal }) =>
      request<{ items: CardSettlement[] }>(
        '/pos/card-settlements' + qs({ registerId }),
        undefined,
        undefined,
        {
          signal,
        },
      ),
    enabled,
  });
}

export function useCardPreview(registerId: string, businessDate: string) {
  return useQuery({
    queryKey: key('card-preview', registerId, businessDate),
    queryFn: ({ signal }) =>
      request<CardPreview>(
        '/pos/card-settlements/preview' + qs({ registerId, businessDate }),
        undefined,
        undefined,
        {
          signal,
        },
      ),
    enabled: !!registerId && !!businessDate,
  });
}

/** Refreshes the payments reads (and the rest of the point of sale) after a write. */
export function usePaymentsRefresh() {
  const qc = useQueryClient();
  return () =>
    Promise.all([qc.invalidateQueries({ queryKey: [POS] }), qc.invalidateQueries({ queryKey: ['state'] })]);
}

// ------------------------------------------------------------------ writes

export type SettingsBody = {
  lankaqrEnabled: boolean;
  lankaqrMethodId: string | null;
  lankaqrAccountTag: string | null;
  lankaqrGui: string | null;
  lankaqrMerchantId: string | null;
  lankaqrMerchantName: string | null;
  lankaqrMerchantCity: string | null;
  lankaqrMcc: string | null;
  lankaqrStaticOnly: boolean;
  onlineEnabled: boolean;
  depositPercent: string;
  linkValidHours: number;
};

export const saveSettings = (body: SettingsBody, idempotency: string) =>
  request('/payments/settings', body, idempotency);

export const saveRegisterMethods = (registerId: string, methodIds: string[], idempotency: string) =>
  request(`/payments/registers/${encodeURIComponent(registerId)}/methods`, { methodIds }, idempotency);

export const depositLink = (pickupId: string, amount: string | null, idempotency: string) =>
  request<LinkResult>('/payments/deposit-links', { pickupId, amount: amount || null }, idempotency);

export const invoiceLink = (invoiceId: string, amount: string | null, idempotency: string) =>
  request<LinkResult>('/payments/invoice-links', { invoiceId, amount: amount || null }, idempotency);

const intent = (id: string, action: string) => `/payments/intents/${encodeURIComponent(id)}/${action}`;

export const renewLink = (id: string, idempotency: string) =>
  request<LinkResult>(intent(id, 'renew'), {}, idempotency);

export const cancelLink = (id: string, reason: string, idempotency: string) =>
  request(intent(id, 'cancel'), { reason: reason.trim() }, idempotency);

export const recordRefund = (id: string, reference: string, note: string, idempotency: string) =>
  request(intent(id, 'refund'), { reference: reference.trim(), note: note.trim() }, idempotency);

export const recordPayout = (
  body: { intentIds: string[]; payoutDate: string; bankAccountId: string; net: string; reference: string },
  idempotency: string,
) => request<Payout>('/payments/payouts', body, idempotency);

export const recordCardSettlement = (
  body: {
    registerId: string;
    businessDate: string;
    terminalId: string;
    batchNumber: string;
    batchTotal: string;
    batchCount: number;
    note: string | null;
  },
  idempotency: string,
) => request<{ status: string; difference: Value }>('/pos/card-settlements', body, idempotency);

// ------------------------------------------------------------------ checks (mirror the server)

/** First problem with the LankaQR merchant data in words, or ''. */
export function lankaQrProblem(s: {
  enabled: boolean;
  methodId: string;
  gui: string;
  merchantId: string;
  name: string;
  city: string;
  mcc: string;
  accountTag: string;
}): string {
  if (s.accountTag && !/^(2[6-9]|[34][0-9]|5[01])$/.test(s.accountTag))
    return 'The account template tag is 26 to 51 (your bank gives it).';
  if (s.gui && !/^[A-Za-z0-9.-]{1,32}$/.test(s.gui))
    return 'The network identifier is letters, digits, dots.';
  if (s.merchantId && !/^[A-Za-z0-9.-]{1,32}$/.test(s.merchantId))
    return 'The merchant ID is letters, digits, dots and dashes.';
  if (s.name && !/^[ -~]{1,25}$/.test(s.name)) return 'The merchant name is up to 25 plain characters.';
  if (s.city && !/^[ -~]{1,15}$/.test(s.city)) return 'The city is up to 15 plain characters.';
  if (s.mcc && !/^\d{4}$/.test(s.mcc)) return 'The merchant category code is 4 digits.';
  if (s.enabled && (!s.methodId || !s.gui || !s.merchantId || !s.name || !s.city))
    return 'Choose the LankaQR method and enter the merchant data from your bank before turning it on.';
  return '';
}

/** First problem with a card terminal batch in words, or ''. */
export function batchProblem(b: {
  terminalId: string;
  batchNumber: string;
  total: string;
  count: string;
  differs: boolean;
  note: string;
}): string {
  if (!/^[A-Za-z0-9_-]{1,20}$/.test(b.terminalId.trim())) return 'Enter the terminal ID from the batch slip.';
  if (!/^[A-Za-z0-9_-]{1,20}$/.test(b.batchNumber.trim())) return 'Enter the batch number from the slip.';
  if (!/^\d{1,12}(\.\d{1,2})?$/.test(b.total.trim())) return 'Enter the batch total.';
  if (!/^\d{1,6}$/.test(b.count.trim())) return 'Enter the number of card payments in the batch.';
  if (b.differs && b.note.trim().length < 3) return 'Explain the difference with the till in a note.';
  return '';
}

/** The token of a `/pay#<token>` address, or null. */
export function parsePayToken(hash: string): string | null {
  const token = hash.replace(/^#/, '').trim();
  return /^[A-Za-z0-9_-]{40,64}$/.test(token) ? token : null;
}
