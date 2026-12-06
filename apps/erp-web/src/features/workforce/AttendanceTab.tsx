import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ClipboardPlus, Settings2 } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { Badge, Empty, Overlay, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, text, today } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import {
  clock,
  HR,
  hours,
  localInput,
  mondayOf,
  useWorkforce,
  useWorkforceForm,
  WEEKDAYS,
  WORKFORCE,
  weekLabel,
} from './api';
import { TimesheetView, WeekPicker } from './TimesheetView';

const STATUSES = [
  { value: 'all', label: 'All' },
  { value: 'SUBMITTED', label: 'Awaiting approval' },
  { value: 'NONE', label: 'Not submitted' },
  { value: 'RETURNED', label: 'Returned' },
  { value: 'APPROVED', label: 'Approved' },
];

/**
 * Attendance & timesheets (supervisors: ADMIN, HR, PLANNER). Timesheets of a week with totals and approval status
 * (rows open the week; approval never by the employee), attendance entries with append-only corrections and voids,
 * entries recorded from sign-in sheets, clock-in for a colleague, and the workspace overtime rules (HR).
 */
export function AttendanceTab({ blocked }: { blocked?: string }) {
  const [params, update] = useUrlParams();
  const [view, setView] = useState(params.get('view') === 'entries' ? 'entries' : 'timesheets');
  const [week, setWeek] = useState(params.get('week') || mondayOf(today()));
  const open = params.get('timesheet');
  return (
    <>
      <Tabs
        compact
        label="Attendance views"
        items={[
          { value: 'timesheets', label: 'Timesheets' },
          { value: 'entries', label: 'Attendance entries' },
        ]}
        value={view}
        onChange={(v) => {
          setView(v);
          update({ view: v === 'entries' ? v : null });
        }}
      />
      {view === 'timesheets' ? (
        <Timesheets
          week={week}
          onWeek={(w) => {
            setWeek(w);
            update({ week: w });
          }}
          onOpen={(id) => update({ timesheet: id, week })}
          blocked={blocked}
        />
      ) : (
        <Entries blocked={blocked} />
      )}
      <AnimatePresence>
        {open && (
          <Overlay
            wide
            title="Timesheet"
            subtitle={`Week of ${weekLabel(params.get('week') || week)}`}
            onClose={() => update({ timesheet: null })}
          >
            <div className="wf-section">
              <TimesheetView employeeId={open} week={params.get('week') || week} blocked={blocked} />
            </div>
          </Overlay>
        )}
      </AnimatePresence>
    </>
  );
}

function Timesheets({
  week,
  onWeek,
  onOpen,
  blocked,
}: {
  week: string;
  onWeek: (week: string) => void;
  onOpen: (employeeId: string) => void;
  blocked?: string;
}) {
  const { can } = useWorkspace();
  const form = useWorkforceForm();
  const [status, setStatus] = useState('all');
  const paged = useCursorPage([WORKFORCE, 'timesheets'], '/workforce/timesheets', { week, status }, 50);
  const counts = (paged.query.data?.counts ?? {}) as Record<string, number>;
  const settings = useWorkforce<{
    dailyOvertimeMinutes: number;
    weeklyOvertimeMinutes: number;
    leaveWeekdays: number[];
  }>('/workforce/settings');
  const rules = () =>
    form.open({
      title: 'Overtime and leave rules',
      description:
        'Daily overtime counts above the daily hours; weekly overtime above the weekly hours, net of daily overtime.',
      submit: 'Save rules',
      fields: [
        {
          name: 'daily',
          label: 'Overtime after (hours a day)',
          type: 'number',
          min: '1',
          step: '0.25',
          defaultValue: String((settings.data?.dailyOvertimeMinutes ?? 480) / 60),
        },
        {
          name: 'weekly',
          label: 'Overtime after (hours a week)',
          type: 'number',
          min: '1',
          step: '0.25',
          defaultValue: String((settings.data?.weeklyOvertimeMinutes ?? 2700) / 60),
        },
        {
          name: 'leaveWeekdays',
          label: 'Leave counts on (ISO weekdays)',
          defaultValue: (settings.data?.leaveWeekdays ?? [1, 2, 3, 4, 5, 6]).join(','),
          hint: `1 = ${WEEKDAYS[0]} … 7 = ${WEEKDAYS[6]}`,
        },
      ],
      url: '/workforce/settings',
      body: (v) => ({
        dailyOvertimeMinutes: Math.round(Number(v.daily) * 60),
        weeklyOvertimeMinutes: Math.round(Number(v.weekly) * 60),
        leaveWeekdays: v.leaveWeekdays
          .split(/[\s,]+/)
          .filter(Boolean)
          .map(Number),
      }),
    });
  return (
    <>
      <div className="wf-toolbar">
        <WeekPicker week={week} onChange={onWeek} />
        <select aria-label="Timesheet status" value={status} onChange={(e) => setStatus(e.target.value)}>
          {STATUSES.map((s) => (
            <option key={s.value} value={s.value}>
              {s.label}
            </option>
          ))}
        </select>
        <span className="wf-spacer" />
        {can(...HR) && (
          <button
            className="button secondary small"
            disabled={!!blocked || !settings.data}
            title={blocked}
            onClick={rules}
          >
            <Settings2 size={14} /> Overtime rules
          </button>
        )}
      </div>
      <p className="wf-note">
        {fmt(counts.submitted)} awaiting approval · {fmt(counts.approved)} approved · {fmt(counts.returned)}{' '}
        returned.
        {settings.data
          ? ` Overtime after ${hours(settings.data.dailyOvertimeMinutes)} a day and ${hours(settings.data.weeklyOvertimeMinutes)} a week.`
          : ''}
      </p>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Timesheets"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Employee',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.name)}</strong>
                    <span>{text(r.department)}</span>
                  </div>
                ),
              },
              { label: 'Rostered', render: (r) => hours(r.rostered_minutes) },
              { label: 'Attended', render: (r) => hours(r.attended_minutes) },
              { label: 'Productive', render: (r) => hours(r.productive_minutes) },
              { label: 'Overtime', render: (r) => hours(r.overtime_minutes) },
              { label: 'Leave', render: (r) => `${fmt(r.leave_days, 1)} d` },
              {
                label: 'Status',
                render: (r) =>
                  r.status ? <Badge value={r.status} /> : <span className="muted">Not submitted</span>,
              },
              { label: '', render: (r) => (r.can_approve ? 'You can approve' : '') },
            ]}
          />
        ) : (
          <Empty title="No timesheets for this filter" body="Employees employed in this week appear here." />
        )}
        <PageFooter paged={paged} label="employees" />
      </PageState>
    </>
  );
}

function Entries({ blocked }: { blocked?: string }) {
  const form = useWorkforceForm();
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const paged = useCursorPage([WORKFORCE, 'attendance'], '/workforce/attendance', { from, to }, 50);
  const employees = useWorkforce<{ items: Row[] }>('/workforce/employees?limit=200&status=current');
  const people = (employees.data?.items ?? []).map((e) => ({ value: e.id, label: text(e.name) }));
  const record = () =>
    form.open({
      title: 'Record attendance',
      description: 'A complete entry from a sign-in sheet (local time). Overlapping entries are refused.',
      submit: 'Record',
      fields: [
        { name: 'employeeId', label: 'Employee', options: people },
        { name: 'clockIn', label: 'Clock-in', type: 'datetime-local' },
        { name: 'clockOut', label: 'Clock-out', type: 'datetime-local' },
        {
          name: 'breakMinutes',
          label: 'Unpaid break (minutes)',
          type: 'number',
          min: '0',
          step: '1',
          defaultValue: '30',
        },
        { name: 'note', label: 'Note', optional: true },
      ],
      url: '/workforce/attendance',
      body: (v) => ({ ...v, breakMinutes: Number(v.breakMinutes || 0) }),
    });
  const clockInFor = () =>
    form.open({
      title: 'Clock in an employee',
      description: 'Leave the time empty for now.',
      submit: 'Clock in',
      fields: [
        { name: 'employeeId', label: 'Employee', options: people },
        { name: 'at', label: 'Clock-in time', type: 'datetime-local', optional: true },
        { name: 'note', label: 'Note', optional: true },
      ],
      url: '/workforce/attendance/clock-in',
      body: (v) => ({ employeeId: v.employeeId, at: v.at || null, note: v.note }),
    });
  const correct = (r: Row, voidEntry: boolean) =>
    form.open({
      title: voidEntry ? `Void ${text(r.name)}'s entry` : `Correct ${text(r.name)}'s entry`,
      description: voidEntry
        ? 'The entry stays in the history as voided; it no longer counts.'
        : 'A correction replaces the entry; the original stays in the history. The reason is audited.',
      submit: voidEntry ? 'Void entry' : 'Save correction',
      fields: voidEntry
        ? [{ name: 'reason', label: 'Reason', type: 'textarea' }]
        : [
            {
              name: 'clockIn',
              label: 'Clock-in',
              type: 'datetime-local',
              defaultValue: localInput(r.clock_in),
            },
            {
              name: 'clockOut',
              label: 'Clock-out',
              type: 'datetime-local',
              defaultValue: localInput(r.clock_out),
            },
            {
              name: 'breakMinutes',
              label: 'Unpaid break (minutes)',
              type: 'number',
              min: '0',
              step: '1',
              defaultValue: text(r.break_minutes),
            },
            { name: 'reason', label: 'Reason', type: 'textarea' },
          ],
      url: `/workforce/attendance/${encodeURIComponent(r.id)}/correct`,
      body: (v) =>
        voidEntry
          ? { voidEntry: true, reason: v.reason }
          : {
              voidEntry: false,
              clockIn: v.clockIn,
              clockOut: v.clockOut,
              breakMinutes: Number(v.breakMinutes || 0),
              reason: v.reason,
            },
    });
  const clockOut = (r: Row) =>
    form.open({
      title: `Clock out ${text(r.name)}`,
      submit: 'Clock out',
      fields: [
        { name: 'at', label: 'Clock-out time', type: 'datetime-local', optional: true, hint: 'Empty = now' },
        {
          name: 'breakMinutes',
          label: 'Unpaid break (minutes)',
          type: 'number',
          min: '0',
          step: '1',
          defaultValue: '30',
        },
      ],
      url: `/workforce/attendance/${encodeURIComponent(r.id)}/clock-out`,
      body: (v) => ({ at: v.at || null, breakMinutes: Number(v.breakMinutes || 0) }),
    });
  return (
    <>
      <div className="wf-toolbar">
        <label className="wf-week">
          From <input type="date" value={from} onChange={(e) => setFrom(e.target.value)} />
        </label>
        <label className="wf-week">
          To <input type="date" value={to} onChange={(e) => setTo(e.target.value)} />
        </label>
        <span className="wf-spacer" />
        <button
          className="button secondary small"
          disabled={!!blocked || !employees.data}
          title={blocked}
          onClick={clockInFor}
        >
          Clock in an employee
        </button>
        <button
          className="button primary small"
          disabled={!!blocked || !employees.data}
          title={blocked}
          onClick={record}
        >
          <ClipboardPlus size={14} /> Record attendance
        </button>
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Attendance entries"
            pageSize={Math.max(paged.rows.length, 1)}
            columns={[
              {
                label: 'Employee',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.name)}</strong>
                    <span>{date(r.work_date)}</span>
                  </div>
                ),
              },
              {
                label: 'Time',
                render: (r) =>
                  `${clock(r.clock_in)} – ${r.clock_out ? clock(r.clock_out) : 'open'} (break ${fmt(r.break_minutes)} min)`,
              },
              { label: 'Attended', render: (r) => (r.clock_out ? hours(r.attended_minutes) : '—') },
              {
                label: 'Entry',
                render: (r) => (
                  <div className="cell-stack">
                    <span>
                      {r.voided
                        ? 'Void'
                        : r.source === 'CORRECTION'
                          ? 'Correction'
                          : r.source === 'SELF'
                            ? 'Self clock-in'
                            : 'By supervisor'}
                      {r.superseded ? ' · replaced' : ''}
                    </span>
                    <span>
                      {text(r.created_by_name)}
                      {r.note ? ` · ${text(r.note)}` : ''}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Week',
                render: (r) => (r.timesheet_status ? <Badge value={r.timesheet_status} /> : ''),
              },
              {
                label: 'Action',
                render: (r) =>
                  r.timesheet_status === 'APPROVED' || r.voided || r.superseded ? (
                    ''
                  ) : !r.clock_out ? (
                    <button
                      className="button secondary small"
                      disabled={!!blocked}
                      title={blocked}
                      onClick={() => clockOut(r)}
                    >
                      Clock out
                    </button>
                  ) : (
                    <span className="wf-actions">
                      <button
                        className="button secondary small"
                        disabled={!!blocked}
                        title={blocked}
                        onClick={() => correct(r, false)}
                      >
                        Correct
                      </button>
                      <button
                        className="button secondary small"
                        disabled={!!blocked}
                        title={blocked}
                        onClick={() => correct(r, true)}
                      >
                        Void
                      </button>
                    </span>
                  ),
              },
            ]}
          />
        ) : (
          <Empty title="No attendance yet" body="Clock-ins, recorded entries and corrections appear here." />
        )}
        <PageFooter paged={paged} label="entries" />
      </PageState>
    </>
  );
}
