import { useQuery, useQueryClient } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { readScoped, writeScoped } from '../../lib/browserStorage';
import type { DocumentSnapshot } from '../documents/snapshot';
import type { Requirement } from './cart';
import type { ShopText } from '../i18n/shop/keys';

/** Query-key prefix of every point-of-sale read (V84). Writes invalidate it and the workspace `state`. */
export const POS = 'pos';
export const SESSION_POLL_MS = 15_000;

/** Who rings up sales (ADMIN always). */
export const TILL_ROLES = ['SALES', 'CASHIER'];
/** Who reads sessions, receipts and returns (a CASHIER: their own). */
export const READERS = ['SALES', 'FINANCE', 'CASHIER'];
/** Who reads setup and reports (ADMIN always). */
export const BACK_OFFICE = ['SALES', 'FINANCE'];
/** Who sets up registers, prices and keys, approves overrides and reviews sessions (ADMIN always). */
export const MANAGERS = ['SALES'];

export type Rec = Record<string, Value>;
export type SessionCounts = { open: number; review: number; closed: number; stale: number };
export type Register = Row & { cashiers: Row[] };
export type Registers = { items: Register[]; users: Row[]; warehouses: Row[] };

export function useRegisters() {
  return useQuery({
    queryKey: [POS, 'registers'],
    queryFn: ({ signal }) => request<Registers>('/pos/registers', undefined, undefined, { signal }),
  });
}

/** The Point of sale tabs, in order. */
export const POS_VIEWS = {
  till: 'Till',
  sessions: 'Sessions',
  'pickup-monitor': 'Pickup monitor',
  'cake-calendar': 'Cake calendar',
  'online-cakes': 'Online cakes',
  deliveries: 'Deliveries',
  'cod-outstanding': 'COD outstanding',
  'bank-transfers': 'Bank transfers',
  'online-payments': 'Online payments',
  'card-settlements': 'Card settlements',
  receipts: 'Receipts',
  prices: 'Price book & quick keys',
  setup: 'Registers & payment methods',
  reports: 'Reports',
};
export type PosView = keyof typeof POS_VIEWS;

/**
 * The tabs a role opens: CASHIER the till and their own receipts; SALES and ADMIN the full POS; FINANCE the reports,
 * receipts, sessions and register configuration reads. V116: with cash on delivery switched on (`cod`), SALES and
 * ADMIN also run the Deliveries board, and SALES, FINANCE and ADMIN read the outstanding COD report. V118: bank
 * transfers for every reader. V127: online payments and card settlements for SALES, FINANCE and ADMIN. V131: online
 * cake requests and the order page for SALES, FINANCE and ADMIN.
 */
export function posViews(can: (...roles: string[]) => boolean, cod = false): PosView[] {
  const views: PosView[] = [];
  if (can(...TILL_ROLES)) views.push('till');
  if (can(...BACK_OFFICE)) views.push('sessions');
  if (can(...MANAGERS)) views.push('pickup-monitor', 'cake-calendar');
  if (can(...BACK_OFFICE)) views.push('online-cakes');
  if (cod && can(...MANAGERS)) views.push('deliveries');
  if (cod && can(...BACK_OFFICE)) views.push('cod-outstanding');
  // V118: Finance verifies bank transfers; sales managers follow them; a cashier sees their own.
  if (can(...READERS)) views.push('bank-transfers');
  // V127: PayHere and LankaQR payments, and card terminal batches, for sales managers and Finance.
  if (can(...BACK_OFFICE)) views.push('online-payments', 'card-settlements');
  if (can(...READERS)) views.push('receipts');
  if (can(...BACK_OFFICE)) views.push('prices', 'setup', 'reports');
  return views;
}

/** `GET /pos/till?registerId=`. */
export type Till = {
  registers: Row[];
  denominations: number[];
  pin_set: boolean;
  register?: Row | null;
  session: Rec | null;
  session_is_mine?: boolean;
  session_stale?: boolean;
  register_recovery_pending?: boolean;
  /** The register of the caller's own open shift among `registers`, or null. */
  own_session_register_id?: string | null;
  methods: Row[];
  quick_keys: Row[];
  parked: Row[];
  unprinted_receipt?: PendingReceipt | null;
  unprinted_receipts?: number;
};

export type PendingReceipt = {
  id: string;
  number: string;
  total_amount: Value;
  change_amount: Value;
  print_attempts: number;
};

/** `POST /pos/registers/{id}/quote`: the server's pricing of a cart. */
export type Quote = {
  customer: Rec | null;
  prices_include_tax: boolean;
  lines: Rec[];
  subtotal: Value;
  discount_total: Value;
  net_amount: Value;
  tax_amount: Value;
  total_amount: Value;
  overrides: Requirement[];
  store_credit?: Value;
  pickup_number?: string;
  pickup_advance?: Value;
  balance_due?: Value;
  /** V115 partial collection: the booking version to send back, whether this completes it, and what remains after. */
  pickup_version?: number;
  pickup_final?: boolean;
  pickup_lines?: { line_id: number; quantity: Value }[];
  pickup_remaining?: { line_id: number; remaining_quantity: Value }[];
  pickup_advance_remaining?: Value;
  business_date: string;
};

/** A receipt (`GET /pos/sales/{id}`, a completed sale, a reprint). */
export type Receipt = {
  copy: boolean;
  /** V123: printed by the till offline (marked OFFLINE SALE · WILL SYNC). */
  offline?: boolean;
  print_attempt?: number;
  sale: Rec;
  lines: Rec[];
  tenders: Rec[];
  tax: Rec[];
  returns: Rec[];
  /** V100: the seller, register, customer and lines as on the receipt when the sale completed. */
  snapshot?: DocumentSnapshot | null;
};

/** A return receipt (`GET /pos/returns/{id}`, a return or a post-void). */
export type ReturnReceipt = {
  return: Rec;
  lines: Rec[];
  refunds: Rec[];
  snapshot?: DocumentSnapshot | null;
};

/** `GET /pos/sessions/{id}`: the X report of an open session or the Z report of a counted one. */
export type SessionReport = {
  kind: 'X' | 'Z';
  blind: boolean;
  can_review: boolean;
  can_recover?: boolean;
  /** V101: an open shift of an earlier business date (its count is blind for everyone). */
  stale?: boolean;
  recovery_methods?: Row[];
  session: Rec;
  sales: Rec;
  returns: Rec;
  cash: Rec;
  voids?: Rec;
  parked?: Value;
  overrides?: Rec[];
  methods?: Rec[];
  expected_cash?: Value;
  tax?: Rec[];
  counts?: Rec[];
  /** V123: offline sales of the shift (synced, settled after the count, held, to review, waiting on the till). */
  offline?: Rec;
};

export const METHOD_TYPES: Record<string, string> = {
  CASH: 'Cash',
  CARD: 'Card',
  BANK: 'Bank transfer / QR',
  ON_ACCOUNT: 'On account',
  STORE_CREDIT: 'Store credit',
};

/** V135: English keys of the shop catalogs; screens show them through `t`. */
export const OVERRIDE_LABELS: Record<string, ShopText> = {
  DISCOUNT: 'Discount above the limit',
  PRICE_OVERRIDE: 'Price override',
  VOID_SALE: 'Post-void of a receipt',
  RETURN_NO_RECEIPT: 'Return without a receipt',
  RETURN_WITH_RECEIPT: 'Refund against a receipt',
  CANCEL_PICKUP: 'Cancel pickup order',
  CASH_OUT: 'Cash out above the limit',
  NO_SALE: 'No-sale',
  VOID_LINE: 'Line void',
  REFUND_TENDER_CHANGE: 'Cash refund above cash taken',
  COD_REMITTANCE: 'Courier remittance with a fee or cash difference',
};

export const SESSION_STATUS: Record<string, { label: string; tone: string }> = {
  OPEN: { label: 'open', tone: 'blue' },
  REVIEW: { label: 'to review', tone: 'amber' },
  CLOSED: { label: 'closed', tone: 'teal' },
};

export const SALE_STATUS: Record<string, { label: string; tone: string }> = {
  COMPLETED: { label: 'completed', tone: 'teal' },
  VOIDED: { label: 'voided', tone: 'red' },
};

/** `?a=1&b=x` from the defined, non-empty values. */
export function qs(values: Record<string, string | number | null | undefined>) {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(values))
    if (value !== undefined && value !== null && value !== '') search.set(key, String(value));
  const text = search.toString();
  return text ? `?${text}` : '';
}

/** Refreshes every point-of-sale read and the workspace state (attention counts) after a write. */
export function usePosRefresh() {
  const qc = useQueryClient();
  return () =>
    Promise.all([qc.invalidateQueries({ queryKey: [POS] }), qc.invalidateQueries({ queryKey: ['state'] })]);
}

/** The register the user last worked on (per workspace and user). Kept at sign-out so the till holding a pending payment reopens on its register. */
export function lastRegister(tenant: string, user: string): string {
  return readScoped('posRegister', { tenantId: tenant, userId: user }) ?? '';
}

/** Storage blocked: the first register is chosen next time. */
export function rememberRegister(tenant: string, user: string, id: string) {
  writeScoped('posRegister', { tenantId: tenant, userId: user }, id);
}
