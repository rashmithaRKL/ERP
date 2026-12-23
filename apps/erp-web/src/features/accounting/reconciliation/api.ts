import { useQuery } from '@tanstack/react-query';
import type { User, Value } from '../../../lib/api';
import { request } from '../../../lib/api';
import { codeLabel, fmt, money, num, text } from '../../../lib/format';
import { hasModule } from '../../subscription/modules';
import { ACCOUNTING, FINANCE_ROLES } from '../api';

/** MB-27f: `GET /accounting/reconciliation/daily?date=` and its CSV export. */
export const RECONCILIATION = '/accounting/reconciliation/daily';

/** One document behind a differing line (at most 20 per line; `reference_count` is the total). */
export type ReconReference = { type: string; number: Value; entry_id: string | null; date: string | null };

/** One check: the subledger (`source`) against the general-ledger control (`ledger`); difference = source − ledger. */
export type ReconLine = {
  section: string;
  code: string;
  title: string;
  basis: string;
  unit: string;
  scope: Record<string, Value> | null;
  accounts: string[];
  source: Value;
  ledger: Value;
  difference: Value;
  flagged: boolean;
  detail: string;
  references: ReconReference[];
  reference_count: number;
  link: { path: string; label: string } | null;
};

export type ReconSection = { code: string; title: string; flagged: number; lines: ReconLine[] };

export type DailyReconciliation = {
  date: string;
  today: string;
  workspace: { id: string; name: string; currency: string };
  summary: { lines: number; flagged: number; balanced: boolean };
  coverage: { stock_balances?: string; provider_settlements?: string };
  sections: ReconSection[];
};

/** FINANCE or ADMIN, and a plan with the Finance and accounting module. */
export function canReconcile(user: User, can: (...roles: string[]) => boolean) {
  return can(...FINANCE_ROLES) && hasModule(user, 'FINANCE');
}

export function useDailyReconciliation(day: string, enabled = true) {
  return useQuery({
    queryKey: [ACCOUNTING, 'reconciliation', day],
    queryFn: ({ signal }) =>
      request<DailyReconciliation>(`${RECONCILIATION}${day ? `?date=${day}` : ''}`, undefined, undefined, {
        signal,
      }),
    enabled,
  });
}

export const isCount = (line: ReconLine) => line.unit === 'COUNT';

/** A figure in the line's unit: a count, or an amount in the workspace currency. */
export function figure(line: ReconLine, value: Value) {
  if (isCount(line)) return fmt(value);
  if (!line.unit || line.unit === 'LKR') return money(value);
  return `${line.unit} ${fmt(value, 2)}`;
}

/** A signed difference: `+` when the subledger is above the ledger. */
export function signedFigure(line: ReconLine, value: Value) {
  const n = num(value);
  if (n === 0) return figure(line, 0);
  return `${n > 0 ? '+' : '−'}${figure(line, Math.abs(n))}`;
}

const BASIS: Record<string, string> = {
  DAY: "The day's movements",
  BALANCE: 'Balance at the end of the day',
  LIVE: 'Live balance (today only)',
};
export const basisLabel = (basis: string) => BASIS[basis] ?? codeLabel(basis);

/** What the two sides are called: counts compare checked items with matching items. */
export function sideLabels(line: ReconLine) {
  return isCount(line)
    ? { source: 'Checked', ledger: 'Matching' }
    : { source: 'Subledger', ledger: 'General ledger' };
}

/** `Till T1 · Front counter`, `BANK · Bank current account` or `Whole workspace`. */
export function scopeLabel(scope: ReconLine['scope']) {
  if (!scope) return '';
  const type = text(scope.type);
  if (type === 'REGISTER')
    return [`Till ${text(scope.code)}`, text(scope.name), text(scope.warehouse)].filter(Boolean).join(' · ');
  if (type === 'ACCOUNT')
    return [text(scope.code), text(scope.name), text(scope.bank)].filter(Boolean).join(' · ');
  if (type === 'WORKSPACE') return 'Whole workspace';
  return codeLabel(type);
}

const REFERENCE_PAGES: [RegExp, string][] = [
  [/^POS_(SALE|RETURN)$/, '/pos?tab=receipts'],
  [/^POS_/, '/pos?tab=sessions'],
  [/^CUSTOMER_REFUND/, '/receivables?tab=refunds'],
  [/^CUSTOMER_RECEIPT/, '/receivables?tab=receipts'],
  [/^(SALES_INVOICE|CUSTOMER_INVOICE|INVOICE)$/, '/receivables?tab=invoices'],
  [/^CREDIT_NOTE/, '/receivables?tab=credit-notes'],
  [/^SUPPLIER_PAYMENT/, '/payables?tab=payments'],
  [/^SUPPLIER_REFUND/, '/payables?tab=refunds'],
  [/^(SUPPLIER_INVOICE|PURCHASE_INVOICE)/, '/payables?tab=invoices'],
  [/^DEBIT_NOTE/, '/payables?tab=debit-notes'],
  [/^PAYMENT_RUN/, '/payables?tab=runs'],
  [/^LOT$/, '/inventory?tab=lots'],
];

/**
 * The page listing a reference's document: its own list when the type is known, otherwise the line's page. A journal
 * entry with no document (`UNMATCHED_ENTRY`) has none; its entry opens in place.
 */
export function referencePage(reference: ReconReference, line: ReconLine) {
  if (reference.type === 'UNMATCHED_ENTRY') return null;
  return REFERENCE_PAGES.find(([pattern]) => pattern.test(reference.type))?.[1] ?? line.link?.path ?? null;
}

export const referenceTypeLabel = (type: string) =>
  type === 'UNMATCHED_ENTRY' ? 'Journal entry without a document' : codeLabel(type);

/** Coverage notes worth showing next to the summary. */
export function coverageNotes(report: DailyReconciliation) {
  const notes: string[] = [];
  if (report.coverage.stock_balances === 'NO_HISTORICAL_SNAPSHOT')
    notes.push(
      'Lot balances are only kept live, so the lot-by-lot check runs on today’s report only. Stock value is still checked for this day.',
    );
  if (report.coverage.provider_settlements === 'UNAVAILABLE')
    notes.push('Card and wallet provider settlements are not compared yet; they need settlement imports.');
  return notes;
}
