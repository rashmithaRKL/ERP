import { useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { money, text } from '../../lib/format';
import { formatCents } from '../accounting/cents';
import { RECEIVABLES } from './api';
import { entered, serverCents } from './money';

/**
 * V46 customer refunds and invoice write-offs: labels, the CUSTOMER_WRITE_OFF policy sentence, the to-the-cent limit
 * checks of the dialogs (the server repeats them) and the read hooks of `/receivables/refunds/**` and
 * `/receivables/write-offs/**` (FINANCE and ADMIN only).
 */

/** Shown wherever a write-off is made: the ledger posting leaves output tax alone. */
export const NO_TAX_RELIEF =
  'A write-off posts Dr bad-debt expense / Cr receivables for the amount written off, tax included. It does not reverse the output tax of the invoice: claim any bad-debt tax relief separately, as your tax rules allow.';

export const WRITE_OFF_STATUS: Record<string, string> = {
  DRAFT: 'Draft',
  SUBMITTED: 'Awaiting approval',
  POSTED: 'Posted',
  REVERSED: 'Reversed',
  CANCELLED: 'Cancelled',
};
const WRITE_OFF_TONES: Record<string, string> = {
  DRAFT: 'gray',
  SUBMITTED: 'amber',
  POSTED: 'green',
  REVERSED: 'red',
  CANCELLED: 'gray',
};
export const writeOffTone = (status: unknown) => WRITE_OFF_TONES[text(status)] || 'gray';
/** Lifecycle step of a write-off (cancelled ones show no lifecycle). */
export const WRITE_OFF_STEP: Record<string, number> = { DRAFT: 0, SUBMITTED: 1, POSTED: 2, REVERSED: 3 };

export const WRITE_OFF_KINDS: Record<string, string> = {
  BAD_DEBT: 'Bad debt',
  SMALL_BALANCE: 'Small balance',
};

/** `GET /receivables/write-offs/policy` (the CUSTOMER_WRITE_OFF approval policy). */
export type WriteOffPolicy = {
  documentType: string;
  approvalRequired: boolean;
  amountThreshold: Value;
  approverRoles: string[];
  customized: boolean;
  updatedAt: Value;
  updatedBy: Value;
};

/** `GET /receivables/refunds/{id}`. */
export type RefundDetail = { refund: Row; journal: Row[]; activity: Row[] };

/** `GET /receivables/write-offs/{id}`: `mayApprove` is decided by the server (role, policy and independence). */
export type WriteOffDetail = {
  writeOff: Row;
  mayApprove: boolean;
  policy: WriteOffPolicy;
  journal: Row[];
  /** Other write-offs of the same invoice (cancelled ones left out). */
  others: Row[];
  activity: Row[];
};

/** `GET /receivables/write-offs/small-balances`: the invoices a bulk write-off would settle (at most 200). */
export type SmallBalancePreview = {
  maxAmount: Value;
  date: string;
  items: Row[];
  count: number;
  total: Value;
  approvalRequired: number;
  more: boolean;
  policy: WriteOffPolicy;
};

/** Whether a write-off of `amount` needs a second person under `policy` (above the threshold, or any amount). */
export function needsApproval(policy: WriteOffPolicy | undefined, amount: unknown): boolean {
  if (!policy?.approvalRequired) return false;
  if (
    policy.amountThreshold === null ||
    policy.amountThreshold === undefined ||
    policy.amountThreshold === ''
  )
    return true;
  return serverCents(amount) > serverCents(policy.amountThreshold);
}

/** The policy in one sentence, for the Write-offs tab and the write-off dialogs. */
export function policyText(policy: WriteOffPolicy | undefined): string {
  if (!policy) return '';
  if (!policy.approvalRequired) return 'write-offs post when they are submitted (no second approval).';
  const who = [
    'an administrator',
    ...(policy.approverRoles.includes('FINANCE') ? ['a finance user'] : []),
  ].join(' or ');
  const when =
    policy.amountThreshold === null || policy.amountThreshold === undefined || policy.amountThreshold === ''
      ? 'every write-off needs a second person’s approval'
      : `write-offs above ${money(policy.amountThreshold)} need a second person’s approval; smaller ones post when submitted`;
  return `${when} (${who}, never the person who created, edited or submitted it).`;
}

/**
 * The problem with an entered amount against a limit in server units (the advance left on a receipt, or what an invoice
 * has open to write off), or '' when it is a positive amount to the cent within the limit.
 */
export function amountProblem(value: string, limit: unknown, what: string): string {
  const cents = entered(value);
  if (cents === null) return 'Enter the amount to the cent.';
  if (cents <= 0n) return 'Enter an amount above zero.';
  const max = serverCents(limit);
  if (cents > max) return `At most ${formatCents(max)} ${what}.`;
  return '';
}

/** Cents of the selected rows' `amount`. */
export function selectedTotal(items: Row[], selected: Set<string>): bigint {
  return items.reduce((sum, r) => (selected.has(text(r.id)) ? sum + serverCents(r.amount) : sum), 0n);
}

export function useRefund(id: string) {
  return useQuery({
    queryKey: [RECEIVABLES, 'refund', id],
    queryFn: () => request<RefundDetail>(`/receivables/refunds/${id}`),
  });
}

export function useWriteOff(id: string) {
  return useQuery({
    queryKey: [RECEIVABLES, 'write-off', id],
    queryFn: () => request<WriteOffDetail>(`/receivables/write-offs/${id}`),
  });
}

export function useWriteOffPolicy(enabled = true) {
  return useQuery({
    queryKey: [RECEIVABLES, 'write-off-policy'],
    queryFn: () => request<WriteOffPolicy>('/receivables/write-offs/policy'),
    enabled,
  });
}

/** Write-offs of one invoice (newest first; finance only), for the invoice drawer. */
export function useInvoiceWriteOffs(invoiceId: string, enabled: boolean) {
  return useQuery({
    queryKey: [RECEIVABLES, 'write-offs-of', invoiceId],
    queryFn: () =>
      request<{ items: Row[] }>(
        `/receivables/write-offs?status=all&limit=50&invoiceId=${encodeURIComponent(invoiceId)}`,
      ),
    enabled,
  });
}

/** Refunds of one receipt's advance (newest first; finance only), for the receipt drawer. */
export function useReceiptRefunds(receiptId: string, enabled: boolean) {
  return useQuery({
    queryKey: [RECEIVABLES, 'refunds-of', receiptId],
    queryFn: () =>
      request<{ items: Row[] }>(
        `/receivables/refunds?status=all&limit=50&receiptId=${encodeURIComponent(receiptId)}`,
      ),
    enabled,
  });
}
