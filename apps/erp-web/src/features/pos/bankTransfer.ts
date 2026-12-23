import { useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { num, text } from '../../lib/format';
import { serverCents } from '../receivables/money';
import { POS, qs } from './api';

/**
 * V118 bank-transfer verification (Bakery POS). A bank tender on a method that requires verification completes the
 * sale with the payment pending; Finance or a POS manager other than the cashier verifies it against an imported bank
 * credit, or rejects it with a reason.
 */

/** Who reviews pending transfers (ADMIN always). */
export const BANK_REVIEWERS = ['FINANCE', 'SALES'];
/** Who changes the bank-payment settings (ADMIN only). */
export const BANK_SETTINGS_EDITORS: string[] = [];

/** Age warnings on a pending transfer, in hours. */
export const AGE_WARN_HOURS = 24;
export const AGE_OVERDUE_HOURS = 72;

export type TransferStatus = 'PENDING' | 'VERIFIED' | 'REJECTED' | 'CANCELLED';

/** An imported bank credit the server suggests for a pending transfer. */
export type BankCredit = {
  statement_line_id: string;
  date: string;
  amount: Value;
  reference: string;
  description?: string;
  bank_account_name?: string;
};

/** A row of `GET /pos/bank-transfers`. */
export type BankTransfer = {
  id: string;
  status: TransferStatus;
  amount: Value;
  reference: string;
  method_id: string;
  method_name: string;
  register_name: string;
  session_id: string;
  sale_id?: string | null;
  receipt_number?: string | null;
  requested_by: string;
  requested_by_name?: string;
  created_at: string;
  decision_reason?: string;
  reviewed_by_name?: string | null;
  reviewed_at?: string | null;
  statement_line_id?: string | null;
  /** The server's answer to "may this reader verify it" (false for the cashier who took it). */
  can_review?: boolean;
  suggestions?: BankCredit[];
};

export type TransferList = {
  items: BankTransfer[];
  next?: string;
  counts?: { pending: number; overdue?: number };
};

/** One bank method's verification settings (`GET /pos/bank-payment-settings`). */
export type BankSetting = {
  method_id: string;
  method_name: string;
  active?: boolean;
  required: boolean;
  bank_account_id: string | null;
  bank_account_name?: string | null;
  bank_name?: string | null;
  account_number?: string | null;
  reference_format: string;
  tolerance: Value;
};

export type BankAccountOption = { id: string; name: string; bank_name?: string; account_number?: string };
export type BankSettings = { items: BankSetting[]; accounts: BankAccountOption[] };

export const TRANSFER_STATUS: Record<TransferStatus, { label: string; tone: string }> = {
  PENDING: { label: 'pending verification', tone: 'amber' },
  VERIFIED: { label: 'verified', tone: 'teal' },
  REJECTED: { label: 'rejected', tone: 'red' },
  CANCELLED: { label: 'cancelled', tone: 'gray' },
};

export const DEFAULT_REFERENCE_FORMAT = '{REGISTER}-{DATE}-{CODE}';
export const REFERENCE_TOKENS = ['{REGISTER}', '{DATE}', '{CODE}'] as const;

// ------------------------------------------------------------------ pure rules

/** True when a till method needs the transfer verified before the money counts. */
export function needsVerification(method: Row | Record<string, Value>): boolean {
  return method.type === 'BANK' && method.bank_verification_required === true;
}

/** The shop's account as the customer should see it, from a till method row. */
export function payeeAccount(method: Row | Record<string, Value>) {
  return {
    holder: text(method.account_holder) || text(method.bank_account_name),
    bank: text(method.bank_name),
    number: text(method.account_number),
  };
}

/** A problem with a reference format, or '' when it is usable. */
export function referenceFormatProblem(format: string): string {
  const value = format.trim();
  if (!value) return 'Enter a reference format.';
  if (value.length > 40) return 'Keep the reference format to 40 characters.';
  if (!value.includes('{CODE}')) return 'Include {CODE} so every payment gets its own reference.';
  const unknown = value
    .match(/\{[^}]*\}/g)
    ?.find((token) => !(REFERENCE_TOKENS as readonly string[]).includes(token));
  if (unknown) return `${unknown} is not a known part. Use ${REFERENCE_TOKENS.join(', ')}.`;
  if (/[^A-Za-z0-9{}\-/_.]/.test(value)) return 'Use letters, digits and - / _ . only.';
  return '';
}

/**
 * The reference the customer quotes: the format with the register code, the business date (YYMMDD) and a short code.
 * The server's own reference wins when it sends one.
 */
export function transferReference(
  format: string,
  parts: { register: string; date: string; code: string },
): string {
  const usable = referenceFormatProblem(format) ? DEFAULT_REFERENCE_FORMAT : format.trim();
  const date = parts.date.replaceAll('-', '').slice(2, 8);
  const register = parts.register.replace(/[^A-Za-z0-9]/g, '').toUpperCase() || 'POS';
  return usable
    .replaceAll('{REGISTER}', register)
    .replaceAll('{DATE}', date)
    .replaceAll('{CODE}', parts.code.toUpperCase())
    .slice(0, 80);
}

/** A tolerance entry (Rs., two decimals, 0 to 1,000), or '' when it is usable. */
export function toleranceProblem(value: string): string {
  const raw = value.trim();
  if (!/^\d+(\.\d{1,2})?$/.test(raw)) return 'Enter the tolerance in rupees, for example 0 or 5.00.';
  if (Number(raw) > 1000) return 'The tolerance cannot be more than Rs. 1,000.00.';
  return '';
}

/** Hours since `iso` at `now`. */
export function ageHours(iso: string, now: number = Date.now()): number {
  const at = Date.parse(iso);
  return Number.isFinite(at) ? Math.max(0, (now - at) / 3_600_000) : 0;
}

export type AgeWarning = { level: 'none' | 'warn' | 'overdue'; label: string };

/** How long a pending transfer has waited, with a warning after a day and an overdue mark after three. */
export function ageWarning(
  transfer: Pick<BankTransfer, 'status' | 'created_at'>,
  now = Date.now(),
): AgeWarning {
  const hours = ageHours(transfer.created_at, now);
  const label =
    hours < 1 ? 'under an hour' : hours < 48 ? `${Math.floor(hours)} h` : `${Math.floor(hours / 24)} days`;
  if (transfer.status !== 'PENDING') return { level: 'none', label };
  if (hours >= AGE_OVERDUE_HOURS) return { level: 'overdue', label };
  if (hours >= AGE_WARN_HOURS) return { level: 'warn', label };
  return { level: 'none', label };
}

export type Review =
  { allowed: true } | { allowed: false; reason: 'self' | 'role' | 'status'; message: string };

/**
 * Whether `userId` may verify or reject the transfer: never the cashier who took it (the server's rule too), only a
 * reviewer role, and only while pending. The server's `can_review` wins when present.
 */
export function reviewRule(transfer: BankTransfer, userId: string, reviewer: boolean): Review {
  if (transfer.status !== 'PENDING')
    return {
      allowed: false,
      reason: 'status',
      message: `This transfer is already ${transfer.status.toLowerCase()}.`,
    };
  if (transfer.requested_by === userId)
    return {
      allowed: false,
      reason: 'self',
      message: 'You took this payment, so another finance user or manager must verify it.',
    };
  if (!reviewer || transfer.can_review === false)
    return { allowed: false, reason: 'role', message: 'Finance or a POS manager verifies bank transfers.' };
  return { allowed: true };
}

export type CreditMatch = {
  credit: BankCredit;
  exactAmount: boolean;
  withinTolerance: boolean;
  reference: boolean;
};

/**
 * The suggested credits, best first: matching reference and exact amount, then within the tolerance. Credits outside
 * the tolerance are dropped (the server refuses them).
 */
export function rankCredits(
  transfer: Pick<BankTransfer, 'amount' | 'reference'>,
  credits: BankCredit[],
  tolerance: Value,
) {
  const want = serverCents(transfer.amount);
  const slack = serverCents(tolerance ?? 0);
  const ref = normalise(transfer.reference);
  return credits
    .map((credit): CreditMatch => {
      const diff = serverCents(credit.amount) - want;
      const gap = diff < 0n ? -diff : diff;
      return {
        credit,
        exactAmount: gap === 0n,
        withinTolerance: gap <= slack,
        reference: !!ref && normalise(credit.reference + ' ' + text(credit.description)).includes(ref),
      };
    })
    .filter((match) => match.withinTolerance)
    .sort((a, b) => score(b) - score(a));
}

const normalise = (value: string) => value.replace(/[^A-Za-z0-9]/g, '').toUpperCase();
const score = (match: CreditMatch) => (match.reference ? 2 : 0) + (match.exactAmount ? 1 : 0);

/** A rejection reason (3 to 200 characters), or ''. */
export function rejectReasonProblem(reason: string): string {
  const value = reason.trim();
  if (value.length < 3) return 'Give the reason in at least 3 characters.';
  if (value.length > 200) return 'Keep the reason to 200 characters.';
  return '';
}

/** The pending count for the navigation badge: the queue's own count, else the workspace state. */
export function pendingCount(
  queue: TransferList | undefined,
  state: { pending_bank_transfers?: number } | undefined,
): number {
  return queue?.counts?.pending ?? num(state?.pending_bank_transfers);
}

/** The tender note on a receipt: "pending verification" until Finance verifies it. */
export function tenderVerificationNote(tender: Record<string, Value>): string {
  const status = text(tender.verification_status);
  if (status === 'PENDING') return 'pending verification';
  if (status === 'REJECTED') return 'transfer rejected';
  if (status === 'VERIFIED') return 'verified';
  return '';
}

// ------------------------------------------------------------------ reads

export const transferKey = (...rest: unknown[]) => [POS, 'bank-transfers', ...rest];

export function useTransfers(status: TransferStatus | 'ALL', enabled = true, after = '') {
  return useQuery({
    queryKey: transferKey('list', status, after),
    queryFn: ({ signal }) =>
      request<TransferList>(
        '/pos/bank-transfers' + qs({ status: status === 'ALL' ? null : status, after, limit: 30 }),
        undefined,
        undefined,
        { signal },
      ),
    enabled,
    refetchInterval: 30_000,
  });
}

export function useBankSettings(enabled = true) {
  return useQuery({
    queryKey: transferKey('settings'),
    queryFn: ({ signal }) =>
      request<BankSettings>('/pos/bank-payment-settings', undefined, undefined, { signal }),
    enabled,
  });
}

// ------------------------------------------------------------------ writes

export function verifyTransfer(id: string, statementLineId: string, key: string) {
  return request(
    `/pos/bank-transfers/${encodeURIComponent(id)}/review`,
    { decision: 'VERIFIED', statementLineId },
    key,
  );
}

export function rejectTransfer(id: string, reason: string, key: string) {
  return request(
    `/pos/bank-transfers/${encodeURIComponent(id)}/review`,
    { decision: 'REJECTED', reason },
    key,
  );
}

export function saveBankSetting(
  methodId: string,
  body: { required: boolean; bankAccountId: string | null; referenceFormat: string; tolerance: string },
  key: string,
) {
  return request(`/pos/payment-methods/${encodeURIComponent(methodId)}/bank-verification`, body, key);
}
