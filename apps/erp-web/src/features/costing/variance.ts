import type { Value } from '../../lib/api';
import { fmt, num } from '../../lib/format';

/** Variance types in report order (as `VarianceEngine.TYPES`), with a label and what drives them. */
export const VARIANCE_TYPES: { key: string; label: string; hint: string }[] = [
  { key: 'MATERIAL_PRICE', label: 'Material price', hint: 'Actual issue cost against the standard price' },
  {
    key: 'MATERIAL_USAGE',
    label: 'Material usage',
    hint: 'Issued quantity against the standard for the gross output',
  },
  {
    key: 'SUBSTITUTION',
    label: 'Substitution',
    hint: 'Components issued that the standard does not contain',
  },
  {
    key: 'LABOUR_RATE',
    label: 'Labour & machine rate',
    hint: 'Conversion cost booked against the logged minutes at standard rates',
  },
  { key: 'SETUP_EFFICIENCY', label: 'Setup efficiency', hint: 'Setup minutes against the standard setup' },
  {
    key: 'RUN_EFFICIENCY',
    label: 'Run efficiency',
    hint: 'Run minutes against the standard for the gross output',
  },
  {
    key: 'OVERHEAD_EFFICIENCY',
    label: 'Overhead efficiency',
    hint: 'Overhead on the minutes over or under standard',
  },
  {
    key: 'OVERHEAD_SPENDING',
    label: 'Overhead spending',
    hint: 'Overhead absorbed by the standard but not booked in actual costing',
  },
  {
    key: 'LOT_SIZE',
    label: 'Lot size',
    hint: 'One setup spread over fewer or more units than the standard lot',
  },
  { key: 'YIELD', label: 'Yield / scrap', hint: 'Scrap above or below the standard allowance' },
  {
    key: 'UNEXPLAINED',
    label: 'Unexplained / rounding',
    hint: 'What the drivers do not explain; zero in normal cases',
  },
];

const LABELS = Object.fromEntries(VARIANCE_TYPES.map((t) => [t.key, t.label]));
export const typeLabel = (key: unknown) => LABELS[String(key ?? '')] ?? String(key ?? '');

/** Positive variances cost more than standard (unfavourable); negative ones are favourable. */
export function direction(value: Value | undefined): 'unfavourable' | 'favourable' | 'none' {
  const n = num(value);
  if (Math.abs(n) < 0.005) return 'none';
  return n > 0 ? 'unfavourable' : 'favourable';
}

/** `Rs. 1,234.50 U` / `Rs. 80.00 F` / `Rs. 0.00`: the amount without its sign and the direction letter. */
export function varianceText(value: Value | undefined) {
  const d = direction(value);
  const amount = `Rs. ${fmt(Math.abs(num(value)), 2)}`;
  return d === 'none' ? amount : `${amount} ${d === 'unfavourable' ? 'U' : 'F'}`;
}

/** `+12.4 %` / `−3.0 %` of standard, or an em dash without a standard. */
export function pctText(value: Value | undefined) {
  if (value === null || value === undefined || value === '') return '—';
  const n = num(value);
  return `${n > 0 ? '+' : n < 0 ? '−' : ''}${fmt(Math.abs(n), 1)} %`;
}

/** Bars of a diverging chart: each value's share of the largest absolute value (0–100). */
export function barWidths(values: number[]) {
  const top = Math.max(...values.map((v) => Math.abs(v)), 0);
  return values.map((v) => (top ? (Math.abs(v) / top) * 100 : 0));
}

/** The non-zero variance types of a `by_type` map, largest absolute first. */
export function drivers(byType: Record<string, Value> | undefined) {
  return VARIANCE_TYPES.map((t) => ({ ...t, amount: num(byType?.[t.key]) }))
    .filter((t) => Math.abs(t.amount) >= 0.005)
    .sort((a, b) => Math.abs(b.amount) - Math.abs(a.amount));
}

/** `yyyy-MM` of the current month and `months` back (for the default period). */
export function monthsBack(today: string, months: number) {
  const [y, m] = today.split('-').map(Number);
  const index = y * 12 + (m - 1) - months;
  return `${Math.floor(index / 12)}-${String((index % 12) + 1).padStart(2, '0')}`;
}

/** `2026-11` → `Nov 2026`. */
export function monthLabel(month: string) {
  const [y, m] = month.split('-').map(Number);
  if (!y || !m) return month;
  return new Date(Date.UTC(y, m - 1, 1)).toLocaleDateString('en-GB', {
    month: 'short',
    year: 'numeric',
    timeZone: 'UTC',
  });
}
