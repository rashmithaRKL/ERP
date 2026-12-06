import { useQuery } from '@tanstack/react-query';
import { request } from '../../../lib/api';
import type { Row, Value } from '../../../lib/api';
import { ACCOUNTING } from '../api';

/** V49 year-end close and annual statements (`/api/accounting/year-end/**`, FINANCE and ADMIN). */
export const YEAR_END = '/accounting/year-end';

export type YearStatus = 'OPEN' | 'CLOSING' | 'CLOSED' | 'REOPENED';
export const YEAR_STATUS_LABELS: Record<YearStatus, string> = {
  OPEN: 'Open',
  CLOSING: 'Awaiting approval',
  CLOSED: 'Closed',
  REOPENED: 'Reopened',
};
const YEAR_TONES: Record<YearStatus, string> = {
  OPEN: 'gray',
  CLOSING: 'amber',
  CLOSED: 'green',
  REOPENED: 'blue',
};
export const yearTone = (status: unknown) => YEAR_TONES[status as YearStatus] ?? 'gray';
export const CLOSING_STATUS_LABELS: Record<string, string> = {
  PENDING: 'Awaiting approval',
  POSTED: 'Posted',
  REVERSED: 'Reversed',
  CANCELLED: 'Cancelled',
};

export type FiscalYear = {
  key: number;
  label: string;
  start: string;
  end: string;
  status: YearStatus;
  current: boolean;
  ended: boolean;
  daysSinceEnd: number | null;
  entries: number;
  overdue: boolean;
  draft: boolean;
  latestClosed: boolean;
  closedAt: Value;
  closedBy: Value;
  reopenedAt: Value;
  reopenReason: Value;
  closing: Row | null;
};
export type YearSettings = {
  startMonth: number;
  startMonthName: string;
  default: number;
  changeable: boolean;
  lockedBy: string | null;
};
/** `GET /year-end/years`: newest year first. */
export type Years = {
  today: string;
  current: number;
  settings: YearSettings;
  items: FiscalYear[];
  latestClosed: number | null;
};

export type YearCheck = {
  code: string;
  title: string;
  detail: string;
  status: 'OK' | 'BLOCKING';
  count: number | null;
  amount: Value;
  link: { path: string; label: string } | null;
};
export type ClosingRecord = Row & {
  id: string;
  number: string;
  status: string;
  closing_date: string;
  profit: Value;
  line_count: number;
  total_debit: Value;
  note: string | null;
  entry_id: string | null;
  reversal_entry_id: string | null;
  prepared_by: string;
  prepared_by_name: string;
  prepared_at: Value;
  approved_by_name: Value;
  approved_at: Value;
  cancelled_by_name: Value;
  cancelled_at: Value;
  cancel_reason: Value;
  reversed_by_name: Value;
  reversed_at: Value;
  reversal_reason: Value;
};
/** `GET /year-end/years/{key}`: the close checklist, the closing journals (newest first) and allowed actions. */
export type YearDetail = {
  key: number;
  label: string;
  start: string;
  end: string;
  status: YearStatus;
  draft: boolean;
  today: string;
  checks: YearCheck[];
  summary: { ok: number; blocking: number; total: number };
  reasons: string[];
  closedAt: Value;
  closedBy: Value;
  reopenedAt: Value;
  reopenedBy: Value;
  reopenReason: Value;
  closing: ClosingRecord | null;
  history: ClosingRecord[];
  actions: {
    canPrepare: boolean;
    prepareBlocked: string | null;
    canApprove: boolean;
    approveBlocked: string | null;
    canCancel: boolean;
    canReopen: boolean;
    reopenBlocked: string | null;
  };
};
export type ClosingLine = {
  line_no?: number;
  account: string;
  name: string;
  account_type: 'INCOME' | 'EXPENSE' | 'EQUITY';
  balance: Value;
  debit: Value;
  credit: Value;
};
/** `GET /year-end/years/{key}/preview`: the stored lines once prepared, otherwise the lines computed now. */
export type ClosingPreview = {
  key: number;
  label: string;
  start: string;
  end: string;
  status: YearStatus;
  retainedEarnings: Row | null;
  prepared: boolean;
  number: string | null;
  closingStatus: string | null;
  lines: ClosingLine[];
  totals: { income: Value; expense: Value; profit: Value; debit: Value; credit: Value; lines: number };
};

export type StatementLine = {
  kind: 'section' | 'account' | 'group' | 'subtotal' | 'total' | 'note';
  label: string;
  code: string | null;
  depth: number;
  amount: Value;
  compare: Value;
  accounts?: { code: string; name: string; amount: Value; compare: Value }[];
};
export type AnnualStatement = { key: string; title: string; lines: StatementLine[] };
export type EquityYear = {
  key: number;
  label: string;
  rows: { key: string; label: string; values: Value[]; total: Value }[];
};
export type Reconciliation = {
  code: string;
  title: string;
  status: 'OK' | 'WARNING';
  amount: Value;
  compare: Value;
  detail: string;
};
type YearRef = { key: number; label: string; start: string; end: string; status: YearStatus };
/** `GET /year-end/years/{key}/statements`: the four statements, the year beside the previous one. */
export type AnnualStatements = {
  year: YearRef;
  previous: YearRef;
  draft: boolean;
  draftLabel: string | null;
  previousDraft: boolean;
  basis: string;
  zero: boolean;
  company: { name: string; currency?: string };
  statements: AnnualStatement[];
  changesInEquity: {
    key: string;
    title: string;
    columns: { key: string; label: string }[];
    years: EquityYear[];
  };
  reconciliations: Reconciliation[];
  warnings: string[];
  balanced: boolean;
};

export type CashFlowAccount = Row & {
  id: string;
  code: string;
  name: string;
  type: string;
  contra: boolean;
  postable: boolean;
  active: boolean;
  category: string | null;
  effective: string;
  automatic: boolean;
};
export type CashFlowCategories = { items: CashFlowAccount[]; categories: Record<string, string> };

export const MONTHS = [
  'January',
  'February',
  'March',
  'April',
  'May',
  'June',
  'July',
  'August',
  'September',
  'October',
  'November',
  'December',
];

export function useYears() {
  return useQuery({
    queryKey: [ACCOUNTING, 'year-end', 'years'],
    queryFn: () => request<Years>(`${YEAR_END}/years`),
  });
}

export function useYear(key: number | undefined) {
  return useQuery({
    queryKey: [ACCOUNTING, 'year-end', 'year', key],
    queryFn: () => request<YearDetail>(`${YEAR_END}/years/${key}`),
    enabled: key !== undefined,
  });
}

export function usePreview(key: number | undefined, enabled = true) {
  return useQuery({
    queryKey: [ACCOUNTING, 'year-end', 'preview', key],
    queryFn: () => request<ClosingPreview>(`${YEAR_END}/years/${key}/preview`),
    enabled: enabled && key !== undefined,
  });
}

export function useAnnualStatements(key: number | undefined, zero: boolean) {
  return useQuery({
    queryKey: [ACCOUNTING, 'year-end', 'statements', key, zero],
    queryFn: () => request<AnnualStatements>(`${YEAR_END}/years/${key}/statements?zero=${zero}`),
    enabled: key !== undefined,
  });
}

export function useCashFlowCategories(enabled = true) {
  return useQuery({
    queryKey: [ACCOUNTING, 'year-end', 'cash-flow'],
    queryFn: () => request<CashFlowCategories>(`${YEAR_END}/cash-flow-categories`),
    enabled,
  });
}

const twoDecimals = new Intl.NumberFormat('en-LK', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const exactDecimals = new Intl.NumberFormat('en-LK', { minimumFractionDigits: 2, maximumFractionDigits: 6 });

/** A ledger amount with every decimal it has (closing lines are exact, never rounded). */
export const exact = (value: Value) => exactDecimals.format(Number(value || 0));

/** A statement amount: blank for headings, brackets for negatives as accounts present them. */
export function statementAmount(value: Value, kind: StatementLine['kind'] = 'account') {
  if (kind === 'section' || kind === 'note' || value === null || value === undefined || value === '')
    return '';
  const n = Number(value);
  return n < 0 ? `(${twoDecimals.format(-n)})` : twoDecimals.format(n);
}

/** Rows for the print view and plain-text copies: label (indented) and both years. */
export function statementRows(statement: AnnualStatement): string[][] {
  return statement.lines.flatMap((line) => {
    const row = [
      `${'  '.repeat(Math.max(line.depth, 0))}${line.code ? `${line.code} · ` : ''}${line.label}`,
      statementAmount(line.amount, line.kind),
      statementAmount(line.compare, line.kind),
    ];
    const members = (line.accounts ?? []).map((account) => [
      `${'  '.repeat(line.depth + 1)}${account.code} · ${account.name}`,
      statementAmount(account.amount),
      statementAmount(account.compare),
    ]);
    return [row, ...members];
  });
}

/** The changes-in-equity matrix as rows: one heading per year, then opening, profit, other movements and closing. */
export function equityRows(equity: AnnualStatements['changesInEquity']): string[][] {
  return equity.years.flatMap((year) => [
    [year.label, ...equity.columns.map(() => ''), ''],
    ...year.rows.map((row) => [
      `  ${row.label}`,
      ...row.values.map((value) => statementAmount(value)),
      statementAmount(row.total),
    ]),
  ]);
}

/** Days since a year ended, as the attention item and the year list word it. */
export function endedAgo(days: number | null) {
  if (days === null) return 'In progress';
  if (days === 0) return 'Ended today';
  return days === 1 ? 'Ended 1 day ago' : `Ended ${days} days ago`;
}
