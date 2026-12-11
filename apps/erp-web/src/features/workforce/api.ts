import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import type { Field } from '../../components';
import { request } from '../../lib/api';
import type { Row, Value } from '../../lib/api';
import { fmt, num, text } from '../../lib/format';

/** Query-key prefix of every workforce read (V82); writes invalidate it. */
export const WORKFORCE = 'workforce';

/** Who keeps employee records, leave types and allowances (ADMIN always). */
export const HR = ['HR'];
/** Who rosters, records and corrects attendance and decides timesheets and leave (ADMIN always). */
export const SUPERVISORS = ['HR', 'PLANNER'];
/** Who keeps labour cost rates and reads the labour cost report (ADMIN always). */
export const RATES = ['FINANCE'];
/** Who prepares payroll data (ADMIN always). */
export const PAYROLL = ['HR', 'FINANCE'];

export type Rec = Record<string, Value>;

export type Me = {
  employee: (Rec & { id: string; balances?: Rec[] }) | null;
  open_entry?: Rec | null;
  requests?: Row[];
};

export const EMPLOYMENT_TYPES = [
  { value: 'FULL_TIME', label: 'Full time' },
  { value: 'PART_TIME', label: 'Part time' },
  { value: 'CONTRACT', label: 'Contract' },
  { value: 'TEMPORARY', label: 'Temporary' },
];

export const EMPLOYEE_STATUSES = [
  { value: 'ACTIVE', label: 'Active' },
  { value: 'ON_LEAVE', label: 'On leave' },
  { value: 'LEFT', label: 'Left' },
];

export const WEEKDAYS = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];

/** Tabs of the Workforce page and who sees each (ADMIN sees every tab; `mine` needs a linked employee record). */
export type WorkforceTab = 'mine' | 'employees' | 'rosters' | 'attendance' | 'leave' | 'cost' | 'payroll';

export function visibleTabs(role: string, linked: boolean): WorkforceTab[] {
  const admin = role === 'ADMIN';
  const tabs: WorkforceTab[] = [];
  if (linked) tabs.push('mine');
  tabs.push('employees', 'rosters');
  if (admin || SUPERVISORS.includes(role)) tabs.push('attendance', 'leave');
  if (admin || RATES.includes(role)) tabs.push('cost');
  if (admin || PAYROLL.includes(role)) tabs.push('payroll');
  return tabs;
}

export const TAB_LABELS: Record<WorkforceTab, string> = {
  mine: 'My time & leave',
  employees: 'Employees',
  rosters: 'Rosters',
  attendance: 'Attendance & timesheets',
  leave: 'Leave',
  cost: 'Labour cost',
  payroll: 'Payroll export',
};

// ------------------------------------------------------------------ dates (local ISO dates, Asia/Colombo business days)

const parse = (iso: string) => new Date(`${iso.substring(0, 10)}T12:00:00Z`);
const iso = (d: Date) => d.toISOString().substring(0, 10);

/** The Monday of the ISO week containing `day` (`yyyy-mm-dd`). */
export function mondayOf(day: string) {
  const d = parse(day);
  const weekday = (d.getUTCDay() + 6) % 7; // Monday = 0
  d.setUTCDate(d.getUTCDate() - weekday);
  return iso(d);
}

export function addDays(day: string, days: number) {
  const d = parse(day);
  d.setUTCDate(d.getUTCDate() + days);
  return iso(d);
}

/** "3 Mar – 9 Mar 2030" for the week starting `monday`. */
export function weekLabel(monday: string) {
  const options: Intl.DateTimeFormatOptions = { day: 'numeric', month: 'short', timeZone: 'UTC' };
  const end = parse(addDays(monday, 6));
  return `${parse(monday).toLocaleDateString('en-GB', options)} – ${end.toLocaleDateString('en-GB', {
    ...options,
    year: 'numeric',
  })}`;
}

/** Short weekday and day of month, e.g. "Mon 4". */
export function dayLabel(day: string) {
  const d = parse(day);
  return `${WEEKDAYS[(d.getUTCDay() + 6) % 7]} ${d.getUTCDate()}`;
}

/** Minutes as hours with up to two decimals ("7.5 h"); empty for zero when `blankZero`. */
export function hours(minutes: unknown, blankZero = false) {
  const value = num(minutes);
  if (blankZero && !value) return '';
  return `${fmt(value / 60, 2)} h`;
}

/** A clock time `HH:mm` of an ISO instant in Asia/Colombo. */
export function clock(value: unknown) {
  if (!value) return '—';
  return new Date(text(value)).toLocaleTimeString('en-GB', {
    hour: '2-digit',
    minute: '2-digit',
    timeZone: 'Asia/Colombo',
  });
}

/** `yyyy-MM-ddTHH:mm` (Asia/Colombo) of an ISO instant, for datetime-local inputs. */
export function localInput(value: unknown) {
  if (!value) return '';
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Colombo',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    hourCycle: 'h23',
  }).formatToParts(new Date(text(value)));
  const get = (type: string) => parts.find((p) => p.type === type)?.value ?? '';
  return `${get('year')}-${get('month')}-${get('day')}T${get('hour')}:${get('minute')}`;
}

/** Leave days of a request, as the server counts them (workspace leave weekdays, half days at either end). */
export function leaveDays(
  start: string,
  end: string,
  startHalf: boolean,
  endHalf: boolean,
  leaveWeekdays: number[] = [1, 2, 3, 4, 5, 6],
) {
  if (!start || !end || end < start) return 0;
  let total = 0;
  for (let d = start; d <= end; d = addDays(d, 1)) {
    const weekday = ((parse(d).getUTCDay() + 6) % 7) + 1;
    if (!leaveWeekdays.includes(weekday)) continue;
    total += (d === start && startHalf) || (d === end && endHalf) ? 0.5 : 1;
  }
  return total;
}

/** "Off", "Holiday", "DAY 06:00–14:00 · BM-01" for a roster day. */
export function shiftLabel(day: Rec) {
  if (day.kind === 'OFF') return 'Off';
  if (day.kind === 'HOLIDAY') return 'Holiday';
  if (day.kind !== 'SHIFT') return '';
  const where = day.machine_code ? ` · ${text(day.machine_code)}` : '';
  return `${text(day.pattern_code)} ${text(day.start)}–${text(day.end)}${where}`;
}

// ------------------------------------------------------------------ reads and writes

/** A workforce read under the {@link WORKFORCE} query-key prefix. */
export function useWorkforce<T>(path: string, enabled = true) {
  return useQuery({
    queryKey: [WORKFORCE, path],
    queryFn: () => request<T>(path),
    enabled,
  });
}

/**
 * Opens a form whose submit POSTs to `/workforce/...` with the dialog's idempotency key, then refreshes every workforce
 * read and `/api/state`. Writes are never queued offline (V43): a failed request shows its error in the form.
 */
export function useWorkforceForm() {
  const { openForm, refresh } = useWorkspace();
  const qc = useQueryClient();
  const reload = async () => {
    await qc.invalidateQueries({ queryKey: [WORKFORCE] });
    await refresh();
  };
  return {
    reload,
    open: (spec: {
      title: string;
      description?: string;
      submit?: string;
      fields: Field[];
      url: string | ((values: Record<string, string>) => string);
      body?: (values: Record<string, string>) => unknown;
    }) =>
      openForm({
        title: spec.title,
        description: spec.description,
        submit: spec.submit,
        fields: spec.fields,
        run: async (values, key) => {
          const url = typeof spec.url === 'function' ? spec.url(values) : spec.url;
          const result = await request(url, spec.body ? spec.body(values) : values, key);
          await reload();
          return result;
        },
      }),
  };
}

/** `?a=1&b=x` from the defined, non-empty values. */
export function qs(values: Record<string, string | number | undefined>) {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(values))
    if (value !== undefined && value !== '') search.set(key, String(value));
  const out = search.toString();
  return out ? `?${out}` : '';
}

/** Blank strings as null (optional JSON fields). */
export const blank = (value: string | undefined) => (value && value.trim() ? value.trim() : null);
