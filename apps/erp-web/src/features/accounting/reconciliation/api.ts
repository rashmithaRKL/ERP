import { useQuery } from '@tanstack/react-query';
import type { User, Value } from '../../../lib/api';
import { request } from '../../../lib/api';
import { codeLabel, fmt, money, num, text } from '../../../lib/format';
import { hasModule } from '../../subscription/modules';
import { ACCOUNTING, FINANCE_ROLES } from '../api';

/** MB-27f: `GET /accounting/reconciliation/daily?date=` and its CSV export. */
export const RECONCILIATION = '/accounting/reconciliation/daily';

/**
 * One record behind a line (at most 20 per line; `reference_count` is the total). `document_id` opens the record; it is
 * null only for `STOCK_REFERENCE` (absent from the first draft).
 */
export type ReconReference = {
  type: string;
  number: Value;
  entry_id: string | null;
  date: string | null;
  document_id?: string | null;
};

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
  /** Named parts of `source`, such as the ageing buckets. */
  components?: { label: string; amount: Value }[];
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
  coverage: { stock_balances?: string; serial_units?: string; provider_settlements?: string };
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

const JOURNAL_TYPES = new Set(['JOURNAL_ENTRY', 'UNMATCHED_ENTRY']);

/** The journal entry a reference opens: its own entry, or the record itself for journal references. */
export function referenceEntry(reference: ReconReference) {
  return reference.entry_id || (JOURNAL_TYPES.has(reference.type) ? reference.document_id || null : null);
}

/** Pages that open one record from the URL (`list` without an id, `open` with one); `open` absent: the list only. */
const REFERENCE_PAGES: [RegExp, string, ((id: string) => string)?][] = [
  [/^POS_SESSION$/, '/pos?tab=sessions', (id) => `/pos?tab=sessions&shift=${id}`],
  [/^POS_(SALE|RETURN)$/, '/pos?tab=receipts'],
  [/^POS_/, '/pos?tab=sessions'],
  [/^CUSTOMER_RECEIPT/, '/receivables?tab=receipts', (id) => `/receivables?tab=receipts&receipt=${id}`],
  [/^CUSTOMER_REFUND/, '/receivables?tab=refunds', (id) => `/receivables?tab=refunds&refund=${id}`],
  [/^(CUSTOMER|SALES)_INVOICE$/, '/receivables', (id) => `/receivables?invoice=${id}`],
  [
    /^(CUSTOMER_)?CREDIT_NOTE$/,
    '/receivables?tab=credit-notes',
    (id) => `/receivables?tab=credit-notes&credit=${id}`,
  ],
  [/^SUPPLIER_PAYMENT/, '/payables?tab=payments', (id) => `/payables?tab=payments&payment=${id}`],
  [/^SUPPLIER_REFUND/, '/payables?tab=refunds', (id) => `/payables?tab=refunds&refund=${id}`],
  [/^(SUPPLIER|PURCHASE)_INVOICE$/, '/payables', (id) => `/payables?invoice=${id}`],
  [/^(SUPPLIER_)?DEBIT_NOTE$/, '/payables?tab=debit-notes'],
  [/^PAYMENT_RUN$/, '/payables?tab=runs', (id) => `/payables?tab=runs&run=${id}`],
  [/^LOT$/, '/inventory?tab=lots'],
  [/^(SERIAL_UNIT|WARRANTY_REGISTRATION)$/, '/inventory?tab=serials'],
];

/**
 * The page for a reference: the record itself where its page opens one from the URL, else that page's list, else the
 * line's page. Journal references open in place (the entry), so they have none.
 */
export function referencePage(reference: ReconReference, line: ReconLine) {
  if (JOURNAL_TYPES.has(reference.type)) return null;
  const match = REFERENCE_PAGES.find(([pattern]) => pattern.test(reference.type));
  if (!match) return line.link?.path ?? null;
  const [, list, open] = match;
  return open && reference.document_id ? open(encodeURIComponent(reference.document_id)) : list;
}

export const referenceTypeLabel = (type: string) =>
  type === 'UNMATCHED_ENTRY'
    ? 'Journal entry without a document'
    : type === 'JOURNAL_ENTRY'
      ? 'Manual journal or reversal'
      : codeLabel(type);

/** Coverage notes worth showing next to the summary. */
export function coverageNotes(report: DailyReconciliation) {
  const notes: string[] = [];
  if (
    report.coverage.stock_balances === 'NO_HISTORICAL_SNAPSHOT' ||
    report.coverage.serial_units === 'NO_HISTORICAL_SNAPSHOT'
  )
    notes.push(
      'Lot balances and serial units are only kept live, so their checks run on today’s report only. Stock value is still checked for this day.',
    );
  if (report.coverage.provider_settlements === 'UNAVAILABLE')
    notes.push('Card and wallet provider settlements are not compared yet; they need settlement imports.');
  return notes;
}
