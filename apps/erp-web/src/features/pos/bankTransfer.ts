import { useQuery } from '@tanstack/react-query';
import { request } from '../../lib/api';
import type { PosTransferSummary, Value } from '../../lib/api';
import { text } from '../../lib/format';
import { POS, qs } from './api';

/**
 * V118 bank-transfer verification (Bakery POS, contract `docs/api/bakery-bank-transfer.md`). A tender on a verifying
 * bank method posts to `POS_TRANSFER_CLEARING` and opens a PENDING transfer; Finance (or ADMIN), never the cashier who
 * took it, verifies it against an imported bank credit, rejects it, or expires it after `expires_on`.
 */

/** Who lists transfers (ADMIN always; a CASHIER sees their own). */
export const TRANSFER_READERS = ['SALES', 'FINANCE', 'CASHIER'];
/** Who verifies, rejects, expires and configures (ADMIN always). Their endpoints need the Finance module. */
export const TRANSFER_DECIDERS = ['FINANCE'];

/** Hours after which a pending transfer is flagged as waiting (the server flags `overdue` after `expires_on`). */
export const AGE_WARN_HOURS = 24;

export type TransferStatus = 'PENDING' | 'VERIFIED' | 'REJECTED' | 'EXPIRED' | 'REFUNDED';
export type TransferFilter = TransferStatus | 'OVERDUE' | 'ALL';

/** A row of `GET /pos/bank-transfers`. */
export type BankTransfer = {
  id: string;
  number: string;
  status: TransferStatus;
  overdue: boolean;
  amount: Value;
  reference: string;
  business_date: string;
  expires_on: string;
  created_at: string;
  sale_id: string;
  sale_number: string;
  session_id?: string;
  session_number?: string;
  register_id?: string;
  register_code?: string;
  register_name: string;
  method_id: string;
  method_name: string;
  cashier_id: string;
  cashier_name: string;
  bank_account_id?: string;
  bank_name: string;
  account_last4: string;
  decided_by_name?: string | null;
  decided_at?: string | null;
  decided_on?: string | null;
  note?: string | null;
  statement_line_id?: string | null;
  bank_amount?: Value;
  difference?: Value;
  reference_matched?: boolean | null;
};

export type TransferPage = { items: BankTransfer[]; next?: string | null };

/** `GET /pos/bank-transfers/{id}`. */
export type TransferDetail = BankTransfer & {
  statement_line?: {
    id: string;
    txn_date: string;
    description: string;
    reference: string;
    amount: Value;
  } | null;
  entry_reference?: string | null;
  journal?: { account: string; debit: Value; credit: Value }[];
  may_decide?: boolean;
};

/** An unmatched credit of the transfer's bank account (`GET /banking/pos-transfers/{id}/candidates`). */
export type Candidate = {
  id: string;
  txn_date: string;
  description: string;
  reference: string;
  amount: Value;
  difference: Value;
  days: number;
  reference_matched: boolean;
  score: number;
};

export type Candidates = {
  window: { from: string; to: string };
  tolerance: Value;
  items: Candidate[];
};

/** A verifying bank method at the till (`GET /pos/bank-transfer-methods?sessionId=`). */
export type TransferMethod = {
  method_id: string;
  code: string;
  name: string;
  bank_account_id: string;
  bank_name: string;
  account_last4: string;
  reference_format: string;
  reference_hint: string;
  suggested_reference: string | null;
};

/** One BANK method's settings (`GET /banking/pos-transfer-settings`). */
export type TransferSetting = {
  method_id: string;
  code: string;
  name: string;
  active: boolean;
  account?: string;
  enabled: boolean;
  bank_account_id: string | null;
  bank_name: string | null;
  account_last4: string | null;
  settle_account?: string | null;
  reference_format: string;
  reference_hint: string;
  amount_tolerance: Value;
  match_window_days: number;
  expiry_days: number;
  loss_account: string;
  updated_at?: string | null;
  pending: number;
};

export type TransferSettings = {
  items: TransferSetting[];
  bank_accounts: { id: string; bank_name: string; account_last4: string; account_code: string }[];
  loss_accounts: { code: string; name: string }[];
};

/** `/api/state` → `pos_transfers`. */
export type TransferState = PosTransferSummary;

export const TRANSFER_STATUS: Record<TransferStatus, { label: string; tone: string }> = {
  PENDING: { label: 'pending verification', tone: 'amber' },
  VERIFIED: { label: 'verified', tone: 'teal' },
  REJECTED: { label: 'rejected', tone: 'red' },
  EXPIRED: { label: 'expired', tone: 'red' },
  REFUNDED: { label: 'refunded', tone: 'gray' },
};

export const TRANSFER_FILTERS: { value: TransferFilter; label: string }[] = [
  { value: 'PENDING', label: 'Pending' },
  { value: 'OVERDUE', label: 'Overdue' },
  { value: 'VERIFIED', label: 'Verified' },
  { value: 'REJECTED', label: 'Rejected' },
  { value: 'EXPIRED', label: 'Expired' },
  { value: 'REFUNDED', label: 'Refunded' },
  { value: 'ALL', label: 'All transfers' },
];

export const DEFAULT_REFERENCE_FORMAT = '{REGISTER}-{DATE}-{SEQ}';

// ------------------------------------------------------------------ pure rules

/** `Bank ····1234`. */
export function accountLabel(bank: string | null | undefined, last4: string | null | undefined): string {
  return [text(bank), last4 ? `····${last4}` : ''].filter(Boolean).join(' ');
}

/** The reference format, as the server checks it: '' (no suggestion), or A–Z 0–9 / - and the parts, with {SEQ}. */
export function referenceFormatProblem(format: string): string {
  if (format === '') return '';
  if (format.length > 40) return 'Keep the reference format to 40 characters.';
  if (!/^([A-Z0-9/-]|\{REGISTER\}|\{DATE\}|\{SEQ\})+$/.test(format))
    return 'Use capital letters, digits, / and - with {REGISTER}, {DATE} and {SEQ}.';
  if (!format.includes('{SEQ}')) return 'Include {SEQ} so every transfer gets its own reference.';
  return '';
}

/** The format rendered for a sample register and day (the server renders the real one at the till). */
export function referenceExample(format: string): string {
  if (!format) return 'no suggestion';
  return format.replaceAll('{REGISTER}', 'FC').replaceAll('{DATE}', '261223').replaceAll('{SEQ}', '004');
}

/** Rupees, two decimals, 0 to 1,000. */
export function toleranceProblem(value: string): string {
  const raw = value.trim();
  if (!/^\d+(\.\d{1,2})?$/.test(raw)) return 'Enter the tolerance in rupees, for example 0 or 5.00.';
  if (Number(raw) > 1000) return 'The tolerance cannot be more than Rs. 1,000.00.';
  return '';
}

/** A whole number of days within `min`–`max`. */
export function daysProblem(label: string, value: string, min: number, max: number): string {
  const raw = value.trim();
  if (!/^\d+$/.test(raw) || Number(raw) < min || Number(raw) > max)
    return `${label} is a whole number of days from ${min} to ${max}.`;
  return '';
}

/** A reason or note of 3 to 400 characters, or ''. */
export function noteProblem(value: string, what = 'reason'): string {
  const length = value.trim().length;
  if (length < 3) return `Give the ${what} in at least 3 characters.`;
  if (length > 400) return `Keep the ${what} to 400 characters.`;
  return '';
}

/** Hours since `iso` at `now`. */
export function ageHours(iso: string, now: number = Date.now()): number {
  const at = Date.parse(iso);
  return Number.isFinite(at) ? Math.max(0, (now - at) / 3_600_000) : 0;
}

export type AgeWarning = { level: 'none' | 'warn' | 'overdue'; label: string };

/** How long a transfer has waited: a warning after a day, overdue once the server says it passed `expires_on`. */
export function ageWarning(
  transfer: Pick<BankTransfer, 'status' | 'created_at' | 'overdue'>,
  now = Date.now(),
): AgeWarning {
  const hours = ageHours(transfer.created_at, now);
  const label =
    hours < 1 ? 'under an hour' : hours < 48 ? `${Math.floor(hours)} h` : `${Math.floor(hours / 24)} days`;
  if (transfer.status !== 'PENDING') return { level: 'none', label };
  if (transfer.overdue) return { level: 'overdue', label };
  if (hours >= AGE_WARN_HOURS) return { level: 'warn', label };
  return { level: 'none', label };
}

export type Review =
  { allowed: true } | { allowed: false; reason: 'self' | 'role' | 'status'; message: string };

/**
 * Whether `userId` may verify or reject: only while pending, never the cashier who took it (the database's rule too),
 * only Finance or an administrator with the Finance module. The server's `may_decide` wins when present.
 */
export function reviewRule(transfer: TransferDetail, userId: string, decider: boolean): Review {
  if (transfer.status !== 'PENDING')
    return {
      allowed: false,
      reason: 'status',
      message: `This transfer is ${TRANSFER_STATUS[transfer.status]?.label ?? transfer.status.toLowerCase()}.`,
    };
  if (transfer.cashier_id === userId)
    return {
      allowed: false,
      reason: 'self',
      message: 'You took this payment at the till, so a different finance user must verify or reject it.',
    };
  if (!decider || transfer.may_decide === false)
    return {
      allowed: false,
      reason: 'role',
      message: 'Finance verifies bank transfers against the imported bank statement.',
    };
  return { allowed: true };
}

/** The navigation badge: what awaits this reviewer (Finance/ADMIN), else every pending transfer. */
export function badgeCount(state: Partial<TransferState> | undefined, decider: boolean): number {
  if (!state) return 0;
  return (decider ? state.awaiting_my_review : state.pending) ?? 0;
}

/** The receipt note on a bank tender: "Transfer pending verification" until Finance verifies it. */
export function tenderVerificationNote(tender: Record<string, Value>): string {
  switch (text(tender.transfer_status)) {
    case 'PENDING':
      return 'Transfer pending verification';
    case 'VERIFIED':
      return 'Transfer verified';
    case 'REJECTED':
    case 'EXPIRED':
      return 'Transfer not received';
    default:
      return '';
  }
}

// ------------------------------------------------------------------ reads

export const transferKey = (...rest: unknown[]) => [POS, 'bank-transfers', ...rest];

export function useTransfers(
  filter: { status: TransferFilter; q: string; registerId: string; before: string },
  enabled = true,
) {
  return useQuery({
    queryKey: transferKey('list', filter),
    queryFn: ({ signal }) =>
      request<TransferPage>(
        '/pos/bank-transfers' +
          qs({
            status: filter.status,
            q: filter.q,
            registerId: filter.registerId,
            before: filter.before,
            limit: 25,
          }),
        undefined,
        undefined,
        { signal },
      ),
    enabled,
    refetchInterval: 30_000,
  });
}

export function useTransferMethods(sessionId: string | null | undefined, enabled = true) {
  return useQuery({
    queryKey: transferKey('methods', sessionId ?? ''),
    queryFn: ({ signal }) =>
      request<{ items: TransferMethod[] }>(
        '/pos/bank-transfer-methods' + qs({ sessionId }),
        undefined,
        undefined,
        { signal },
      ),
    enabled,
  });
}

export function useTransferSettings(enabled = true) {
  return useQuery({
    queryKey: transferKey('settings'),
    queryFn: ({ signal }) =>
      request<TransferSettings>('/banking/pos-transfer-settings', undefined, undefined, { signal }),
    enabled,
  });
}

// ------------------------------------------------------------------ writes

const banking = (id: string, action: string) => `/banking/pos-transfers/${encodeURIComponent(id)}/${action}`;

export function verifyTransfer(id: string, statementLineId: string, note: string, key: string) {
  return request(banking(id, 'verify'), { statementLineId, note: note.trim() || null }, key);
}

export function rejectTransfer(id: string, reason: string, key: string) {
  return request(banking(id, 'reject'), { reason: reason.trim() }, key);
}

export function expireOverdue(note: string, key: string) {
  return request<{ expired: number; skipped_own: number; numbers: string[] }>(
    '/banking/pos-transfers/expire',
    { note: note.trim() || null },
    key,
  );
}

export type SettingBody = {
  enabled: boolean;
  bankAccountId: string | null;
  referenceFormat: string;
  referenceHint: string;
  amountTolerance: string;
  matchWindowDays: number;
  expiryDays: number;
  lossAccount: string;
};

export function saveTransferSetting(methodId: string, body: SettingBody, key: string) {
  return request<TransferSetting>(
    `/banking/pos-transfer-settings/${encodeURIComponent(methodId)}`,
    body,
    key,
  );
}
