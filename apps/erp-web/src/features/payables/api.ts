import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { invalidateTax } from '../tax/api';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { num, text } from '../../lib/format';
import { APPROVAL_POLICIES } from '../approvals/policies';
import { toCents } from '../accounting/cents';

/** Query-key prefix of every payables read (V27); one invalidation refreshes the whole Payables page. */
export const PAYABLES = 'payables';

/** Who posts invoices, debit notes and payments (ADMIN always). */
export const POST_ROLES = ['FINANCE'];
/** Who reads the Payables page (ADMIN always); planners and warehouse users read only. */
export const READ_ROLES = ['FINANCE', 'PLANNER', 'WAREHOUSE'];

export const METHOD_LABELS: Record<string, string> = {
  BANK_TRANSFER: 'Bank transfer',
  CHEQUE: 'Cheque',
  CASH: 'Cash',
  CARD: 'Card',
  OTHER: 'Other',
};

export const PAYMENT_STATUS_LABELS: Record<string, string> = {
  DRAFT: 'Draft',
  SUBMITTED: 'Awaiting approval',
  POSTED: 'Posted',
  REVERSED: 'Reversed',
  CANCELLED: 'Cancelled',
};
const PAYMENT_TONES: Record<string, string> = {
  DRAFT: 'gray',
  SUBMITTED: 'amber',
  POSTED: 'green',
  REVERSED: 'blue',
  CANCELLED: 'red',
};
export const paymentTone = (status: unknown) => PAYMENT_TONES[text(status)] || 'gray';

/** Settlement state of an invoice (`payment_status`, plus overdue). */
export const INVOICE_STATE_LABELS: Record<string, string> = {
  OPEN: 'Open',
  PARTIAL: 'Part paid',
  PAID: 'Paid',
  OVERDUE: 'Overdue',
};
export const invoiceState = (r: Row) => (r.overdue ? 'OVERDUE' : text(r.payment_status) || 'OPEN');
const INVOICE_TONES: Record<string, string> = {
  OPEN: 'blue',
  PARTIAL: 'amber',
  PAID: 'green',
  OVERDUE: 'red',
};
export const invoiceTone = (state: string) => INVOICE_TONES[state] || 'gray';

export type PaymentPolicy = {
  documentType: string;
  approvalRequired: boolean;
  amountThreshold: Value;
  approverRoles: string[];
  customized: boolean;
  updatedAt: Value;
  updatedBy: Value;
};

/** `GET /payables/invoices/{id}`. */
export type InvoiceDetail = {
  invoice: Row;
  lines: Row[];
  taxLines: Row[];
  debitNotes: Row[];
  settlements: Row[];
  pendingPayments: Row[];
  /** V48: write-offs of its remainder (any status). */
  writeOffs: Row[];
  entries: Row[];
  activity: Row[];
};

/** `GET /payables/payments/{id}`. */
export type PaymentDetail = {
  payment: Row;
  lines: Row[];
  allocations: Row[];
  /** V48: refunds received of its advance and write-offs of it. */
  refunds: Row[];
  writeOffs: Row[];
  entries: Row[];
  activity: Row[];
  mayApprove: boolean;
  approverRoles: string[];
};

/** `GET /payables/ageing`: per-supplier buckets as of a date, with totals. */
export type Ageing = { asOf: string; items: Row[]; totals: Record<string, Value> };

/** `GET /payables/payment-runs/proposal`. */
export type Proposal = {
  dueBy: string;
  total: Value;
  suppliers: { supplierId: string; supplier: string; total: Value; invoices: Row[] }[];
};

/** `GET /payables/payment-runs/{id}`: the run, its draft payments (one per supplier) and their invoice lines. */
export type RunDetail = { run: Row; payments: Row[]; lines: Row[] };

/** `GET /payables/suppliers/{id}/open-items`: what is open as of a date, with the balance and GRNI. */
export type OpenItems = {
  asOf: string;
  supplier: Row;
  invoices: Row[];
  debitNotes: Row[];
  advances: Row[];
  receipts: Row[];
  owed: Value;
  credits: Value;
  balance: Value;
  grni: Value;
};

/** `GET /payables/suppliers/{id}/statement`: opening balance, lines with a running balance, closing balance. */
export type Statement = {
  supplier: Row;
  from: string;
  to: string;
  opening: Value;
  lines: Row[];
  debits: Value;
  credits: Value;
  closing: Value;
  advanceBalance: Value;
  company: Row;
};

export const DEBIT_NOTE_KIND_LABELS: Record<string, string> = {
  ALLOWANCE: 'Price allowance',
  RETURN: 'Goods returned',
};

export const STATEMENT_KIND_LABELS: Record<string, string> = {
  INVOICE: 'Invoice',
  DEBIT_NOTE: 'Debit note',
  PAYMENT: 'Payment',
  ADVANCE_APPLIED: 'Advance applied',
  PAYMENT_REVERSAL: 'Payment reversed',
  REFUND: 'Refund received',
  REFUND_REVERSAL: 'Refund reversed',
  WRITE_OFF: 'Written off',
  WRITE_OFF_REVERSAL: 'Write-off reversed',
};

/** What a supplier refund gives back (V48). */
export const REFUND_SOURCE_LABELS: Record<string, string> = {
  ADVANCE: 'Advance',
  DEBIT_NOTE: 'Debit note',
};

/** What a supplier write-off clears (V48). */
export const WRITE_OFF_KIND_LABELS: Record<string, string> = {
  INVOICE: 'Invoice remainder',
  ADVANCE: 'Unused advance',
};

/** `GET /payables/refunds/{id}`: the refund, the credit it refunded (with what is open on it now), postings, activity. */
export type RefundDetail = { refund: Row; source: Row; entries: Row[]; activity: Row[] };

/** `GET /payables/write-offs/{id}`: the write-off, what it clears (open now), postings, activity, approval rights. */
export type WriteOffDetail = {
  writeOff: Row;
  target: Row;
  entries: Row[];
  activity: Row[];
  mayApprove: boolean;
  approverRoles: string[];
};

/** `GET /payables/write-offs/remainders`: part-paid invoices whose open remainder is at most `maxAmount`. */
export type Remainders = { maxAmount: Value; items: Row[]; total: Value; needApproval: number };

/** Ageing buckets of `GET /payables/ageing`, in display order. */
export const AGEING_BUCKETS: [string, string][] = [
  ['current', 'Not yet due'],
  ['days_1_30', '1–30 days'],
  ['days_31_60', '31–60 days'],
  ['days_61_90', '61–90 days'],
  ['days_over_90', 'Over 90 days'],
];

export function useInvoiceDetail(id: string) {
  return useQuery({
    queryKey: [PAYABLES, 'invoice', id],
    queryFn: () => request<InvoiceDetail>(`/payables/invoices/${id}`),
  });
}

export function usePaymentPolicy() {
  return useQuery({
    queryKey: [PAYABLES, 'policy'],
    queryFn: () => request<PaymentPolicy>('/payables/policy'),
  });
}

/** The SUPPLIER_WRITE_OFF approval policy (V48). */
export function useWriteOffPolicy() {
  return useQuery({
    queryKey: [PAYABLES, 'write-off-policy'],
    queryFn: () => request<PaymentPolicy>('/payables/write-offs/policy'),
  });
}

/** Settlement (bank, cash: active postable asset) and expense accounts for the forms. */
export function usePayablesAccounts() {
  return useQuery({
    queryKey: [PAYABLES, 'accounts'],
    queryFn: () => request<{ settlement: Row[]; expense: Row[] }>('/payables/accounts'),
    staleTime: 60_000,
  });
}

/** Open invoices of a supplier (oldest due first) with what other draft or submitted payments already plan. */
export function useOpenInvoices(supplierId: string, paymentId?: string) {
  return useQuery({
    queryKey: [PAYABLES, 'open-invoices', supplierId, paymentId ?? ''],
    queryFn: () =>
      request<{ items: Row[] }>(
        `/payables/open-invoices?supplierId=${encodeURIComponent(supplierId)}${
          paymentId ? `&paymentId=${encodeURIComponent(paymentId)}` : ''
        }`,
      ),
    enabled: !!supplierId,
  });
}

/**
 * Runs a payables command and refreshes everything that may show it: the Payables page (`payables` keys), purchasing
 * (invoices, receipts), the shared state (attention counts) and the approval-policy summaries.
 */
export function usePayablesCommand() {
  const qc = useQueryClient();
  const { notify, refresh } = useWorkspace();
  const [busy, setBusy] = useState(false);
  async function run<T = Row>(url: string, body: unknown, key: string, success?: string): Promise<T> {
    setBusy(true);
    try {
      const result = await request<T>(url, body ?? {}, key);
      await Promise.all([
        qc.invalidateQueries({ queryKey: [PAYABLES] }),
        qc.invalidateQueries({ queryKey: ['purchasing'] }),
        qc.invalidateQueries({ queryKey: APPROVAL_POLICIES }),
        invalidateTax(qc),
        refresh(),
      ]);
      if (success) notify(success);
      return result;
    } finally {
      setBusy(false);
    }
  }
  return { run, busy };
}

/** Suppliers of the shared state, active first, by name. */
export function suppliersOf(partners: Row[], includeInactive = false) {
  return partners
    .filter((p) => p.type === 'SUPPLIER' && (includeInactive || p.active !== false))
    .sort((a, b) => text(a.name).localeCompare(text(b.name)));
}

/**
 * Oldest-due-first allocation of `amount` (a decimal string) over `invoices` (their `available` amounts), in whole
 * cents. Returns invoice id → decimal string for every invoice that receives something.
 */
export function allocateOldestFirst(amount: string, invoices: Row[]): Record<string, string> {
  let rest = toCents(amount) ?? 0n;
  const out: Record<string, string> = {};
  for (const inv of invoices) {
    if (rest <= 0n) break;
    const available = decimalCents(inv.available ?? inv.open_amount);
    const take = available < rest ? available : rest;
    if (take > 0n) {
      out[inv.id] = centsText(take);
      rest -= take;
    }
  }
  return out;
}

/** A server decimal (up to 6 decimals) as whole cents, rounded down so an allocation never exceeds it. */
export function decimalCents(value: unknown): bigint {
  const raw = text(value).trim();
  const match = /^(-?)(\d+)(?:\.(\d+))?$/.exec(raw);
  if (!match) return BigInt(Math.floor(num(value) * 100));
  const cents = BigInt(match[2]) * 100n + BigInt((match[3] ?? '').padEnd(2, '0').substring(0, 2));
  return match[1] ? -cents : cents;
}

export const centsText = (cents: bigint) => {
  const negative = cents < 0n;
  const abs = negative ? -cents : cents;
  return `${negative ? '-' : ''}${abs / 100n}.${(abs % 100n).toString().padStart(2, '0')}`;
};

/** The first day of the month `iso` (yyyy-mm-dd) falls in. */
export const monthStart = (iso: string) => `${iso.substring(0, 7)}-01`;

/** Rounds like the server (6 decimal places) for the preview. */
export const round6 = (x: number) => Math.round(x * 1e6) / 1e6;

/**
 * The invoiceable receipt of an order line in the purchase unit when the open quantity converts exactly, else in the
 * item's base unit: `{ unit, quantity, price }` to start the line with.
 */
export function startLine(receipt: Row, line: Row | undefined) {
  const base = {
    unit: text(receipt.uom),
    quantity: String(num(receipt.invoiceable)),
    price: String(num(receipt.unit_cost)),
  };
  const factor = num(line?.factor);
  if (!line || !line.unit || line.unit === receipt.uom || factor <= 0) return base;
  const inUnit = round6(num(receipt.invoiceable) / factor);
  if (Math.abs(inUnit * factor - num(receipt.invoiceable)) > 1e-9) return base;
  return { unit: text(line.unit), quantity: String(inUnit), price: String(num(line.unit_cost)) };
}

/** `Rs. 1,234.5` for a bigint of cents. */
export { formatCents } from '../accounting/cents';

/** `?a=1&b=x` from the defined, non-empty values. */
export function qs(values: Record<string, string | number | undefined | null>) {
  const search = new URLSearchParams();
  for (const [k, v] of Object.entries(values))
    if (v !== undefined && v !== null && v !== '') search.set(k, String(v));
  const out = search.toString();
  return out ? `?${out}` : '';
}
