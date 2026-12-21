import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { text } from '../../lib/format';
import { ACCOUNTING } from '../accounting/api';
import type { Chart } from '../accounting/api';
import type { DocumentSnapshot } from '../documents/snapshot';

/** Query-key prefix of every receivables read (V26); one invalidation refreshes the whole Receivables page. */
export const RECEIVABLES = 'receivables';

/** Who posts invoices, credit notes and receipts (ADMIN always). */
export const POSTERS = ['FINANCE'];
/** Who prepares draft invoices and reads receivables (ADMIN always). */
export const READERS = ['FINANCE', 'SALES'];

export const INVOICE_STATUS: Record<string, string> = {
  DRAFT: 'Draft',
  POSTED: 'Posted',
  PARTLY_PAID: 'Partly paid',
  PAID: 'Paid',
  CREDITED: 'Credited',
  CANCELLED: 'Cancelled',
};
const INVOICE_TONES: Record<string, string> = {
  DRAFT: 'gray',
  POSTED: 'blue',
  PARTLY_PAID: 'amber',
  PAID: 'green',
  CREDITED: 'teal',
  CANCELLED: 'red',
};
export const invoiceTone = (status: unknown) => INVOICE_TONES[text(status)] || 'gray';

export const METHODS: Record<string, string> = {
  BANK_TRANSFER: 'Bank transfer',
  CHEQUE: 'Cheque',
  CASH: 'Cash',
  CARD: 'Card',
  OTHER: 'Other',
};

export const ALLOCATION_KINDS: Record<string, string> = {
  RECEIPT: 'With the receipt',
  ADVANCE: 'Advance applied',
  REVERSAL: 'Reversed',
};

export const STATEMENT_TYPES: Record<string, string> = {
  INVOICE: 'Invoice',
  CREDIT_NOTE: 'Credit note',
  RECEIPT: 'Receipt',
  RECEIPT_REVERSAL: 'Receipt reversed',
  // V46
  REFUND: 'Refund',
  REFUND_REVERSAL: 'Refund reversed',
  WRITE_OFF: 'Write-off',
  WRITE_OFF_REVERSAL: 'Write-off reversed',
};

/** A keyset page of a receivables list: `next` is the cursor of the following page ("" on the last page). */
export type ListPage = { items: Row[]; next: string; counts: Record<string, Value> };

/** `GET /receivables/invoices/{id}`. */
export type InvoiceDetail = {
  invoice: Row;
  lines: Row[];
  /** Recorded tax per code and component once posted (empty for drafts). */
  taxes: Row[];
  /** Live figures of a draft (`error` when they cannot be calculated now). */
  preview?: InvoicePreview | { error: string };
  creditNotes: Row[];
  allocations: Row[];
  /** Customer returns of the invoice's deliveries that can still be credited. */
  returns: Row[];
  journal: Row[];
  activity: Row[];
  /** V100: the details as posted; `null` for a draft or a cancelled draft. */
  snapshot?: DocumentSnapshot | null;
};

/** `POST /receivables/invoices/preview` and the draft responses (InvoiceService.describe). */
export type InvoicePreview = {
  customer_id: string;
  customer: string;
  invoice_date: string;
  due_date: string;
  prices_include_tax: boolean;
  net_amount: Value;
  tax_amount: Value;
  gross_amount: Value;
  delivered_net: Value;
  revenue_adjustment: Value;
  charges_net: Value;
  lines: Row[];
  taxes: Row[];
  warnings: string[];
};

/** `GET /receivables/uninvoiced`. */
export type Uninvoiced = { customers: Row[]; items: Row[] };

/** `GET /receivables/customers/{id}/open-items`. */
export type OpenItems = { customer: Row; invoices: Row[]; receipts: Row[] };

export type CreditNoteDetail = {
  creditNote: Row;
  lines: Row[];
  taxes: Row[];
  journal: Row[];
  snapshot?: DocumentSnapshot | null;
};
export type ReceiptDetail = {
  receipt: Row;
  allocations: Row[];
  journal: Row[];
  activity: Row[];
  snapshot?: DocumentSnapshot | null;
};

/** `GET /receivables/customers`: ageing per customer as of `asOf`, with totals over every matching customer. */
export type Ageing = { asOf: string; items: Row[]; next: string; totals: Record<string, Value> };

/** `GET /receivables/customers/{id}/statement`. */
export type Statement = {
  customer: Row;
  from: string;
  to: string;
  opening: Value;
  lines: Row[];
  debits: Value;
  credits: Value;
  closing: Value;
  ageing: Row | null;
  reconciliation: {
    statement_balance: Value;
    uninvoiced: Value;
    returns_awaiting_credit: Value;
    ledger_balance: Value;
  };
};

/** One invoice line as the commands take it (camelCase; null = the server's default). */
export type InvoiceLineBody = {
  deliveryId: string | null;
  description: string | null;
  quantity: string | null;
  unit: string | null;
  unitPrice: string | null;
  discountPct: string | null;
  taxCodeId: string | null;
  incomeAccount: string | null;
};
export type InvoiceBody = {
  customerId: string;
  invoiceDate: string;
  dueDate: string | null;
  customerReference: string | null;
  notes: string;
  lines: InvoiceLineBody[];
};

/** `?a=1&b=x` from the defined, non-empty values. */
export function qs(values: Record<string, string | number | boolean | undefined | null>) {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(values))
    if (value !== undefined && value !== null && value !== '' && value !== false)
      search.set(key, String(value));
  const s = search.toString();
  return s ? `?${s}` : '';
}

export function useInvoice(id: string) {
  return useQuery({
    queryKey: [RECEIVABLES, 'invoice', id],
    queryFn: () => request<InvoiceDetail>(`/receivables/invoices/${id}`),
  });
}

/**
 * The chart of accounts (same query as the Accounting page) for account pickers, only for finance users: SALES may not
 * read the general ledger.
 */
export function usePostableAccounts(type: string, enabled: boolean) {
  const chart = useQuery({
    queryKey: [ACCOUNTING, 'accounts', ''],
    queryFn: () => request<Chart>('/accounting/accounts'),
    enabled,
  });
  return (chart.data?.items ?? []).filter((a) => a.type === type && a.postable && a.active && !a.contra);
}

export function useOpenItems(customerId: string) {
  return useQuery({
    queryKey: [RECEIVABLES, 'open-items', customerId],
    queryFn: () => request<OpenItems>(`/receivables/customers/${customerId}/open-items`),
    enabled: !!customerId,
  });
}

/**
 * Runs a receivables command and refreshes everything that may show it: the Receivables page (`receivables` keys),
 * the general ledger (`accounting` keys), the shared state (attention counts) and sales order drawers.
 */
export function useReceivablesCommand() {
  const qc = useQueryClient();
  const { notify, refresh } = useWorkspace();
  const [busy, setBusy] = useState(false);
  async function run<T = Row>(url: string, body: unknown, key: string, success?: string): Promise<T> {
    setBusy(true);
    try {
      const result = await request<T>(url, body ?? {}, key);
      await Promise.all([
        qc.invalidateQueries({ queryKey: [RECEIVABLES] }),
        qc.invalidateQueries({ queryKey: [ACCOUNTING] }),
        qc.invalidateQueries({ queryKey: ['sales'] }),
        qc.invalidateQueries({ queryKey: ['partners'] }),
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

/** Days overdue in words: `12 days overdue`. */
export const overdueText = (days: unknown) => {
  const n = Number(days || 0);
  return n > 0 ? `${n} ${n === 1 ? 'day' : 'days'} overdue` : '';
};
