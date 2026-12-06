import { useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useStateData, useWorkspace } from '../../app/workspace';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { text } from '../../lib/format';
import { ACCOUNTING } from '../accounting/api';
import { writeBlock } from '../subscription/subscription';
import type { Mapping } from './csv';

/** Query-key prefix of every V50 bank reconciliation read. */
export const BANKING = 'banking';

/** One row of `GET /banking/accounts`. */
export type BankAccount = Row & {
  bank_name: string;
  account_last4: string;
  account_code: string;
  account_name: string;
  opening_date: string;
  opening_balance: Value;
  active: boolean;
  last_reconciled: string | null;
  open_reconciliation_id: string | null;
  open_reconciliation: string | null;
  open_status: string | null;
  unmatched_lines: number;
  statement_to: string | null;
  book_balance: Value;
  days_since_reconciled: number;
  stale: boolean;
};

/** `GET /banking/accounts/{id}`. */
export type BankAccountDetail = {
  id: string;
  bankName: string;
  accountLast4: string;
  accountCode: string;
  accountName: string;
  currency: string;
  openingDate: string;
  openingBalance: Value;
  active: boolean;
  glAccountId: string;
  importTemplate: Mapping | null;
  lastReconciled: string | null;
  hasFinalised: boolean;
  today: Figures;
};

export type Figures = {
  endDate: string;
  bookBalance: Value;
  statementBalance: Value;
  statementBalanceSource?: string;
  statementLinesBalance?: Value;
  outstandingDeposits: Value;
  unpresentedPayments: Value;
  unrecordedItems: Value;
  adjustedBank: Value;
  adjustedBook: Value;
  difference: Value;
  openingDifference?: Value;
  statementGap?: Value;
};

/** `GET /banking/reconciliations/{id}`. */
export type ReconciliationDetail = {
  reconciliation: Row;
  account: Row;
  company: string;
  figures: Figures;
  frozen: boolean;
  deposits: Row[];
  payments: Row[];
  unrecorded: Row[];
  adjustments: Row[];
  locked: number;
  can: {
    edit: boolean;
    finalise: boolean;
    delete: boolean;
    approve: boolean;
    return: boolean;
    reopen: boolean;
  };
};

/** `POST /banking/accounts/{id}/imports/preview`. */
export type ImportPreview = {
  ok: boolean;
  total: number;
  importable: number;
  skipped: number;
  skippedByReason: Record<string, number>;
  errors: string[];
  warnings: string[];
  periodFrom: string | null;
  periodTo: string | null;
  openingBalance: Value;
  closingBalance: Value;
  balanceSource: string;
  rows: Row[];
};

export const SKIP_LABELS: Record<string, string> = {
  ZERO: 'no amount',
  DUPLICATE: 'already imported',
  BEFORE_OPENING: 'on or before the opening date',
  RECONCILED: 'inside a finalised reconciliation',
};

export const REC_STATUS: Record<string, { label: string; tone: string }> = {
  OPEN: { label: 'Open', tone: 'blue' },
  PENDING_APPROVAL: { label: 'Awaiting approval', tone: 'amber' },
  FINALISED: { label: 'Finalised', tone: 'green' },
};

export const RULE_LABELS: Record<string, string> = {
  AMOUNT_REFERENCE: 'Amount and reference',
  AMOUNT_DATE: 'Amount and date',
};

/** `Lanka Bank ··4821`. */
export const bankLabel = (b: { [key: string]: unknown }) =>
  `${text(b.bank_name ?? b.bankName)} ··${text(b.account_last4 ?? b.accountLast4)}`;

/** Why writes are refused (V36 licence, V42 ended trial), or undefined. */
export function useWriteBlock() {
  const data = useStateData();
  const { user } = useWorkspace();
  return writeBlock(data.licence, user.entitlements);
}

export function useBankAccounts() {
  return useQuery({
    queryKey: [BANKING, 'accounts'],
    queryFn: () => request<{ items: BankAccount[]; staleDays: number }>('/banking/accounts'),
  });
}

export function useBankAccount(id: string) {
  return useQuery({
    queryKey: [BANKING, 'account', id],
    queryFn: () => request<BankAccountDetail>(`/banking/accounts/${encodeURIComponent(id)}`),
    enabled: !!id,
  });
}

/**
 * Runs a bank reconciliation command and refreshes the banking reads, the general ledger (journals from statement
 * lines) and the shared state (attention items).
 */
export function useBankingCommand() {
  const qc = useQueryClient();
  const { notify, refresh } = useWorkspace();
  const [busy, setBusy] = useState(false);
  async function run<T = Row>(url: string, body: unknown, key: string, success?: string): Promise<T> {
    setBusy(true);
    try {
      const result = await request<T>(url, body ?? {}, key);
      await Promise.all([
        qc.invalidateQueries({ queryKey: [BANKING] }),
        qc.invalidateQueries({ queryKey: [ACCOUNTING] }),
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

/** A tone badge (`badge green` …) with a label. */
export function toneClass(tone: string) {
  return `badge ${tone}`;
}
