import { useState } from 'react';
import { CalendarPlus, Copy } from 'lucide-react';
import { useUrlParams } from '../../app/urlState';
import { useWorkspace } from '../../app/workspace';
import { Empty } from '../../components';
import type { Row } from '../../lib/api';
import { fmt, text, today } from '../../lib/format';
import {
  addDays,
  dayLabel,
  mondayOf,
  shiftLabel,
  SUPERVISORS,
  useWorkforce,
  useWorkforceForm,
  weekLabel,
} from './api';
import type { Rec } from './api';
import { skillList } from './EmployeesTab';
import { parseWeekdays, weekdaysHint } from './forms';
import { WeekPicker } from './TimesheetView';

type RosterDay = Rec & { date: string; leave: Rec[] };
type RosterRow = Rec & { employee_id: string; days: RosterDay[] };
type Roster = {
  week_start: string;
  days: string[];
  rows: RosterRow[];
  gaps: Rec[];
  work_centers: Rec[];
  calendars: Rec[];
  shifts: Rec[];
};

/**
 * Weekly roster on the V10 shift calendars (`GET /workforce/rosters?week=&machineId=`): one row per rostered employee
 * with skills, each day's shift (or off/holiday) and leave, and the crew gaps where routings define a crew. The grid
 * scrolls sideways inside its own container. Supervisors assign shifts, copy a week and change single days; rosters
 * never change the calendars the scheduler and OEE read.
 */
export function RostersTab({
  onOpenEmployee,
  blocked,
}: {
  onOpenEmployee: (id: string) => void;
  blocked?: string;
}) {
  const { can } = useWorkspace();
  const supervisor = can(...SUPERVISORS);
  const form = useWorkforceForm();
  const [params, update] = useUrlParams();
  const [week, setWeek] = useState(params.get('week') || mondayOf(today()));
  const machine = params.get('machine') || '';
  const roster = useWorkforce<Roster>(
    `/workforce/rosters?week=${week}${machine ? `&machineId=${encodeURIComponent(machine)}` : ''}`,
  );
  const employees = useWorkforce<{ items: Row[] }>(
    '/workforce/employees?limit=200&status=current',
    supervisor,
  );
  const data = roster.data;
  const shiftOptions = (calendar: unknown) =>
    (data?.shifts ?? [])
      .filter((s) => s.calendar_id === calendar)
      .map((s) => ({
        value: text(s.id),
        label: `${text(s.code)} ${text(s.start_time).substring(0, 5)}–${text(s.end_time).substring(0, 5)}`,
      }));
  const centerOptions = (data?.work_centers ?? []).map((w) => ({
    value: text(w.id),
    label: `${text(w.code)} · ${text(w.name)}${Number(w.required_crew) ? ` (crew ${fmt(w.required_crew)})` : ''}`,
  }));
  const calendarOf = (machineId: string) => data?.work_centers.find((w) => w.id === machineId)?.calendar_id;
  const allShifts = (data?.work_centers ?? []).length
    ? Array.from(new Map((data?.shifts ?? []).map((s) => [text(s.id), s])).values()).map((s) => ({
        value: text(s.id),
        label: `${text(s.code)} ${text(s.start_time).substring(0, 5)}–${text(s.end_time).substring(0, 5)}`,
      }))
    : [];
  const people = (employees.data?.items ?? []).map((e) => ({ value: e.id, label: text(e.name) }));

  const assign = (employeeId?: string, machineId?: string, patternId?: string) =>
    form.open({
      title: `Assign a shift · week of ${weekLabel(week)}`,
      description:
        'The shift must belong to the work center’s calendar. Holidays on that calendar are kept free automatically.',
      submit: 'Assign shift',
      fields: [
        { name: 'employeeId', label: 'Employee', options: people, defaultValue: employeeId ?? '' },
        {
          name: 'machineId',
          label: 'Work center',
          options: centerOptions,
          defaultValue: machineId ?? machine,
        },
        { name: 'patternId', label: 'Shift', options: allShifts, defaultValue: patternId ?? '' },
        { name: 'weekdays', label: 'Days', optional: true, hint: weekdaysHint },
      ],
      url: '/workforce/rosters',
      body: (v) => ({
        employeeId: v.employeeId,
        weekStart: week,
        machineId: v.machineId,
        patternId: v.patternId,
        weekdays: parseWeekdays(v.weekdays),
      }),
    });
  const changeDay = (row: RosterRow, day: RosterDay) =>
    form.open({
      title: `${text(row.name)} on ${dayLabel(day.date)}`,
      description: 'Give the day off, or a different shift on a work center, for this date only.',
      submit: 'Save day',
      fields: [
        {
          name: 'kind',
          label: 'Change',
          options: [
            { value: 'OFF', label: 'Day off' },
            { value: 'SHIFT', label: 'Different shift' },
          ],
          defaultValue: 'OFF',
        },
        {
          name: 'machineId',
          label: 'Work center (for a different shift)',
          options: centerOptions,
          optional: true,
          defaultValue: text(row.machine_id),
        },
        {
          name: 'patternId',
          label: 'Shift (for a different shift)',
          options: shiftOptions(calendarOf(text(row.machine_id))).length
            ? shiftOptions(calendarOf(text(row.machine_id)))
            : allShifts,
          optional: true,
        },
        { name: 'reason', label: 'Reason', defaultValue: day.kind === 'OFF' ? text(day.note) : '' },
      ],
      url: '/workforce/roster-exceptions',
      body: (v) => ({
        employeeId: row.employee_id,
        day: day.date,
        kind: v.kind,
        machineId: v.kind === 'SHIFT' ? v.machineId || null : null,
        patternId: v.kind === 'SHIFT' ? v.patternId || null : null,
        reason: v.reason,
      }),
    });
  const copyWeek = () =>
    form.open({
      title: `Copy the roster into the week of ${weekLabel(week)}`,
      description:
        'Every assignment of the chosen week is copied; employees already rostered this week keep theirs.',
      submit: 'Copy week',
      fields: [
        {
          name: 'fromWeek',
          label: 'Copy from the week starting (Monday)',
          type: 'date',
          defaultValue: addDays(week, -7),
        },
      ],
      url: '/workforce/rosters/copy',
      body: (v) => ({ fromWeek: mondayOf(v.fromWeek), toWeek: week }),
    });

  return (
    <>
      <div className="wf-toolbar">
        <WeekPicker
          week={week}
          onChange={(w) => {
            setWeek(w);
            update({ week: w });
          }}
        />
        <select
          aria-label="Work center"
          value={machine}
          onChange={(e) => update({ machine: e.target.value })}
        >
          <option value="">All work centers</option>
          {(data?.work_centers ?? []).map((w) => (
            <option key={text(w.id)} value={text(w.id)}>
              {text(w.code)} · {text(w.name)}
            </option>
          ))}
        </select>
        <span className="wf-spacer" />
        {supervisor && (
          <>
            <button
              className="button secondary small"
              disabled={!!blocked}
              title={blocked}
              onClick={copyWeek}
            >
              <Copy size={14} /> Copy a week
            </button>
            <button
              className="button primary small"
              disabled={!!blocked || !data || !employees.data}
              title={blocked}
              onClick={() => assign()}
            >
              <CalendarPlus size={14} /> Assign shift
            </button>
          </>
        )}
      </div>
      {roster.isPending && (
        <div className="server-loading">
          <div className="skeleton" />
        </div>
      )}
      {roster.isError && (
        <div className="form-error server-error" role="alert">
          {(roster.error as Error).message}
          <div>
            <button className="button secondary small" onClick={() => roster.refetch()}>
              Retry
            </button>
          </div>
        </div>
      )}
      {data && (
        <>
          {data.gaps.length > 0 && (
            <div className="wf-gaps" role="status">
              <span className="wf-gap-label">
                {fmt(data.gaps.length)} crew {data.gaps.length === 1 ? 'gap' : 'gaps'}
              </span>{' '}
              where fewer people are rostered than the routings need:
              <ul>
                {data.gaps.slice(0, 12).map((g) => (
                  <li key={`${text(g.machine_id)}-${text(g.pattern_id)}-${text(g.date)}`}>
                    {dayLabel(text(g.date))}: {text(g.machine_code)} {text(g.pattern_code)},{' '}
                    {fmt(g.scheduled)} of {fmt(g.required)} rostered (missing {fmt(g.missing)})
                  </li>
                ))}
              </ul>
            </div>
          )}
          {data.rows.length ? (
            <div
              className="wf-grid-scroll"
              tabIndex={0}
              role="region"
              aria-label={`Roster, week of ${weekLabel(week)}`}
            >
              <table className="wf-grid">
                <thead>
                  <tr>
                    <th scope="col">Employee</th>
                    {data.days.map((d) => (
                      <th scope="col" key={d}>
                        {dayLabel(d)}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {data.rows.map((row) => (
                    <tr key={row.employee_id}>
                      <th scope="row">
                        <button className="link" onClick={() => onOpenEmployee(row.employee_id)}>
                          {text(row.name)}
                        </button>
                        <div className="wf-skills">{skillList(row.skills) || text(row.department)}</div>
                        {supervisor && row.roster_id ? (
                          <button
                            className="link muted"
                            disabled={!!blocked}
                            onClick={() =>
                              assign(row.employee_id, text(row.machine_id), text(row.pattern_id))
                            }
                          >
                            Change week
                          </button>
                        ) : null}
                      </th>
                      {row.days.map((day) => {
                        const label = shiftLabel(day);
                        const content = (
                          <div className="wf-cell">
                            {label ? (
                              <span
                                className={
                                  day.kind === 'SHIFT'
                                    ? `wf-shift${day.exception ? ' wf-changed' : ''}`
                                    : 'wf-off'
                                }
                              >
                                {label}
                              </span>
                            ) : (
                              <span className="wf-off">—</span>
                            )}
                            {day.leave.map((l, i) => (
                              <span key={i} className="wf-leave">
                                Leave: {text(l.type_name)}
                                {Number(l.fraction) < 1 ? ' (half day)' : ''}
                                {l.status === 'PENDING' ? ' (pending)' : ''}
                              </span>
                            ))}
                          </div>
                        );
                        return (
                          <td key={day.date}>
                            {supervisor && !blocked ? (
                              <button
                                className="link"
                                aria-label={`Change ${text(row.name)} on ${dayLabel(day.date)}: ${label || 'not rostered'}`}
                                onClick={() => changeDay(row, day)}
                              >
                                {content}
                              </button>
                            ) : (
                              content
                            )}
                          </td>
                        );
                      })}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          ) : (
            <Empty
              title="Nobody is rostered this week"
              body={
                supervisor
                  ? 'Assign shifts, or copy last week’s roster.'
                  : 'Supervisors publish the roster here.'
              }
            />
          )}
          <p className="wf-note">
            Shifts come from the work center calendars under Routings &amp; shifts; crews come from the
            current routings. The roster never changes scheduling or OEE planned time.
          </p>
        </>
      )}
    </>
  );
}
