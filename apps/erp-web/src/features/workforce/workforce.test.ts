import { describe, expect, it } from 'vitest';
import type { State, WorkforceSummary } from '../../lib/api';
import { buildAttention } from '../attention/attention';
import { auditLabel } from '../audit/auditLabel';
import { pageModule } from '../subscription/modules';
import { addDays, dayLabel, hours, leaveDays, mondayOf, shiftLabel, visibleTabs, weekLabel } from './api';
import { employeeForm, leaveRequestForm, parseWeekdays } from './forms';

function state(workforce: WorkforceSummary | undefined): State {
  return {
    company: { id: 't' },
    factories: [],
    warehouses: [],
    partners: [],
    machines: [],
    items: [],
    orders: [],
    boms: [],
    bomLines: [],
    sales: [],
    purchases: [],
    lots: [],
    inspections: [],
    mrp: [],
    trend: [],
    metrics: { id: 'metrics', overdue: 0, pending_qc: 0 },
    sync: { id: 'sync' },
    workforce,
  };
}

const summary = (overrides: Partial<WorkforceSummary> = {}): WorkforceSummary => ({
  timesheets_awaiting: 0,
  timesheets_awaiting_my_approval: 0,
  timesheets: [],
  leave_awaiting: 0,
  leave_awaiting_my_approval: 0,
  leave: [],
  week_start: '2026-11-30',
  roster_gaps: 0,
  gaps: [],
  ...overrides,
});

describe('workforce dates and figures (V82)', () => {
  it('finds ISO weeks and labels days', () => {
    expect(mondayOf('2026-12-06')).toBe('2026-11-30');
    expect(mondayOf('2026-11-30')).toBe('2026-11-30');
    expect(addDays('2026-12-28', 7)).toBe('2027-01-04');
    expect(dayLabel('2026-12-04')).toBe('Fri 4');
    expect(weekLabel('2026-11-30')).toBe('30 Nov – 6 Dec 2026');
    expect(hours(450)).toBe('7.5 h');
    expect(hours(0, true)).toBe('');
  });

  it('counts leave days like the server: leave weekdays and half days at either end', () => {
    // Wednesday afternoon to Friday morning.
    expect(leaveDays('2030-03-06', '2030-03-08', true, true)).toBe(2);
    // Monday to Sunday: Sunday is no leave day by default.
    expect(leaveDays('2030-03-04', '2030-03-10', false, false)).toBe(6);
    expect(leaveDays('2030-03-04', '2030-03-10', false, false, [1, 2, 3, 4, 5])).toBe(5);
    expect(leaveDays('2030-03-08', '2030-03-04', false, false)).toBe(0);
  });

  it('describes roster days in words, not colour alone', () => {
    expect(
      shiftLabel({ kind: 'SHIFT', pattern_code: 'DAY', start: '06:00', end: '14:00', machine_code: 'PK-01' }),
    ).toBe('DAY 06:00–14:00 · PK-01');
    expect(shiftLabel({ kind: 'OFF' })).toBe('Off');
    expect(shiftLabel({ kind: 'HOLIDAY' })).toBe('Holiday');
    expect(shiftLabel({ kind: 'NONE' })).toBe('');
  });
});

describe('workforce tabs by role (V82)', () => {
  it('gives every linked employee their own time, and the rest by role', () => {
    expect(visibleTabs('OPERATOR', true)).toEqual(['mine', 'employees', 'rosters']);
    expect(visibleTabs('VIEWER', false)).toEqual(['employees', 'rosters']);
    expect(visibleTabs('PLANNER', true)).toEqual(['mine', 'employees', 'rosters', 'attendance', 'leave']);
    expect(visibleTabs('HR', true)).toEqual([
      'mine',
      'employees',
      'rosters',
      'attendance',
      'leave',
      'payroll',
    ]);
    expect(visibleTabs('FINANCE', false)).toEqual(['employees', 'rosters', 'cost', 'payroll']);
    expect(visibleTabs('ADMIN', false)).toEqual([
      'employees',
      'rosters',
      'attendance',
      'leave',
      'cost',
      'payroll',
    ]);
  });

  it('belongs to the WORKFORCE plan module', () => {
    expect(pageModule('/workforce')).toBe('WORKFORCE');
  });
});

describe('workforce forms (V82)', () => {
  it('collects no national ID, bank, salary or birth date', () => {
    const names = employeeForm(null, []).fields.map((f) => f.name.toLowerCase());
    expect(names).toContain('phone');
    expect(names.some((n) => /nic|national|bank|salary|birth/.test(n))).toBe(false);
  });

  it('sends half days as booleans and the employee only for supervisors', () => {
    const own = leaveRequestForm(
      [{ id: 'annual', name: 'Annual leave', yearly_days: 14, active: true }],
      null,
    );
    expect(own.fields.map((f) => f.name)).not.toContain('employeeId');
    expect(
      own.body!({
        leaveTypeId: 'annual',
        startDate: '2030-03-06',
        endDate: '2030-03-08',
        startHalf: 'true',
        endHalf: 'false',
        reason: '',
      }),
    ).toEqual({
      employeeId: null,
      leaveTypeId: 'annual',
      startDate: '2030-03-06',
      endDate: '2030-03-08',
      startHalf: true,
      endHalf: false,
      reason: '',
    });
    const forOther = leaveRequestForm([], null, [{ id: 'e1', name: 'Anura' }]);
    expect(forOther.fields[0].name).toBe('employeeId');
    expect(parseWeekdays('1, 2,3')).toEqual([1, 2, 3]);
    expect(parseWeekdays('')).toBeNull();
  });
});

describe('workforce attention and audit labels (V82)', () => {
  const attention = (w: WorkforceSummary, canOpen: (path: string) => boolean = () => true) =>
    buildAttention({
      data: state(w),
      user: { id: 'u-hr', role: 'HR' },
      today: '2026-12-06',
      purchaseApprovers: ['PLANNER'],
      canOpen,
    });

  it('lists timesheets and leave the viewer may decide, and this week’s gaps', () => {
    const result = attention(
      summary({
        timesheets_awaiting: 2,
        timesheets_awaiting_my_approval: 1,
        timesheets: [
          {
            id: 't1',
            employee_id: 'e1',
            name: 'Kasun Silva',
            week_start: '2026-11-23',
            attended_minutes: 3060,
            overtime_minutes: 360,
          },
        ],
        leave_awaiting: 1,
        leave_awaiting_my_approval: 1,
        leave: [
          {
            id: 'l1',
            name: 'Kasun Silva',
            type_name: 'Annual leave',
            start_date: '2026-12-10',
            end_date: '2026-12-11',
            days: 1.5,
          },
        ],
        roster_gaps: 1,
        gaps: [
          {
            machine_id: 'pk01',
            machine_code: 'PK-01',
            pattern_id: 'p',
            pattern_code: 'DAY',
            date: '2026-12-04',
            scheduled: 1,
            required: 2,
          },
        ],
      }),
    );
    const sheets = result.groups.find((g) => g.key === 'workforce-timesheets')!;
    expect(sheets.title).toBe('1 timesheet awaits your approval');
    expect(sheets.items[0].title).toBe('Kasun Silva: week of 2026-11-23');
    expect(sheets.items[0].body).toBe('51 h attended · 6 h overtime');
    expect(sheets.items[0].path).toBe('/workforce?tab=attendance&week=2026-11-23&timesheet=e1');
    const leave = result.groups.find((g) => g.key === 'workforce-leave')!;
    expect(leave.items[0].body).toBe('2026-12-10 – 2026-12-11 · 1.5 days');
    const gaps = result.groups.find((g) => g.key === 'workforce-gaps')!;
    expect(gaps.title).toBe('1 shift is short of crew this week');
    expect(gaps.items[0].body).toBe('1 of 2 rostered');
  });

  it('stays quiet when nothing awaits the viewer or the page is not open to them', () => {
    expect(
      attention(summary({ timesheets_awaiting: 3 })).groups.filter((g) => g.key.startsWith('workforce')),
    ).toEqual([]);
    expect(
      attention(summary({ timesheets_awaiting_my_approval: 1 }), (p) => p !== '/workforce').groups.filter(
        (g) => g.key.startsWith('workforce'),
      ),
    ).toEqual([]);
  });

  it('labels every V82 audit code', () => {
    expect(auditLabel('PAYROLL_PREPARATION_EXPORTED')).toBe('Payroll preparation data exported');
    expect(auditLabel('ATTENDANCE_CORRECTED')).toBe('Attendance corrected');
    expect(auditLabel('TIMESHEET_APPROVED')).toBe('Timesheet approved');
  });
});
