import { useState } from 'react';
import { ChevronLeft, ChevronRight, LoaderCircle } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Badge } from '../../components';
import { request } from '../../lib/api';
import { date, fmt, text, today } from '../../lib/format';
import { ActionError } from '../quality/shared';
import {
  addDays,
  clock,
  dayLabel,
  hours,
  shiftLabel,
  SUPERVISORS,
  useWorkforce,
  useWorkforceForm,
  weekLabel,
} from './api';
import type { Rec } from './api';

type Timesheet = {
  employee: Rec;
  week_start: string;
  days: (Rec & { date: string; entries: Rec[]; leave: Rec[] })[];
  totals: Rec;
  timesheet: Rec | null;
  settings: { dailyOvertimeMinutes: number; weeklyOvertimeMinutes: number };
  can_approve: boolean;
};

/** Previous/next week buttons around "3 Mar – 9 Mar 2030". */
export function WeekPicker({ week, onChange }: { week: string; onChange: (week: string) => void }) {
  return (
    <div className="wf-week" role="group" aria-label="Week">
      <button className="icon-button" aria-label="Previous week" onClick={() => onChange(addDays(week, -7))}>
        <ChevronLeft size={16} />
      </button>
      <strong aria-live="polite">{weekLabel(week)}</strong>
      <button className="icon-button" aria-label="Next week" onClick={() => onChange(addDays(week, 7))}>
        <ChevronRight size={16} />
      </button>
    </div>
  );
}

/**
 * One employee's week (`GET /workforce/timesheets/{employee}?week=`): each day's roster, approved or pending leave,
 * attended, productive, idle and overtime hours, the week's totals and its approval. The employee or a supervisor
 * submits; a supervisor who is not the employee approves or returns it.
 */
export function TimesheetView({
  employeeId,
  week,
  blocked,
}: {
  employeeId: string;
  week: string;
  blocked?: string;
}) {
  const { can, user } = useWorkspace();
  const form = useWorkforceForm();
  const query = useWorkforce<Timesheet>(
    `/workforce/timesheets/${encodeURIComponent(employeeId)}?week=${week}`,
  );
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  if (query.isPending)
    return (
      <div className="server-loading">
        <div className="skeleton" />
      </div>
    );
  if (query.isError)
    return (
      <div className="form-error" role="alert">
        {(query.error as Error).message}
        <div>
          <button className="button secondary small" onClick={() => query.refetch()}>
            Retry
          </button>
        </div>
      </div>
    );
  const t = query.data;
  const sheet = t.timesheet;
  const status = text(sheet?.status);
  const started = week <= today();
  const canSubmit = started && status !== 'SUBMITTED' && status !== 'APPROVED' && !t.totals.open;
  async function submit() {
    setBusy(true);
    setError('');
    try {
      await request('/workforce/timesheets/submit', { employeeId, weekStart: week });
      await form.reload();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  const decide = (action: 'approve' | 'return') =>
    form.open({
      title: action === 'approve' ? 'Approve timesheet' : 'Return timesheet',
      description: `${text(t.employee.name)}, week of ${weekLabel(week)}.`,
      submit: action === 'approve' ? 'Approve' : 'Return to employee',
      fields: [
        {
          name: 'note',
          label: action === 'approve' ? 'Note' : 'What needs fixing',
          type: 'textarea',
          optional: action === 'approve',
        },
      ],
      url: `/workforce/timesheets/${encodeURIComponent(text(sheet?.id))}/${action}`,
    });
  return (
    <>
      <div className="wf-facts">
        <div>
          <span>Status</span>
          <strong>{sheet ? <Badge value={status} /> : 'Not submitted'}</strong>
        </div>
        <div>
          <span>Rostered</span>
          <strong>{hours(t.totals.rostered_minutes)}</strong>
        </div>
        <div>
          <span>Attended</span>
          <strong>{hours(t.totals.attended_minutes)}</strong>
        </div>
        <div>
          <span>Productive (operation time)</span>
          <strong>{hours(t.totals.productive_minutes)}</strong>
        </div>
        <div>
          <span>Overtime (daily + weekly)</span>
          <strong>
            {hours(t.totals.overtime_minutes)} ({hours(t.totals.daily_overtime_minutes)} +{' '}
            {hours(t.totals.weekly_overtime_minutes)})
          </strong>
        </div>
        <div>
          <span>Leave</span>
          <strong>{fmt(t.totals.leave_days, 1)} days</strong>
        </div>
      </div>
      <p className="wf-private">
        Overtime after {hours(t.settings.dailyOvertimeMinutes)} a day and{' '}
        {hours(t.settings.weeklyOvertimeMinutes)} a week (the workspace rules).
        {sheet?.decision_note ? ` Note: ${text(sheet.decision_note)}` : ''}
      </p>
      <div className="wf-days-scroll">
        <table className="wf-days" aria-label={`Timesheet of ${text(t.employee.name)}`}>
          <thead>
            <tr>
              <th scope="col">Day</th>
              <th scope="col">Roster</th>
              <th scope="col">Clocked</th>
              <th scope="col">Rostered</th>
              <th scope="col">Attended</th>
              <th scope="col">Productive</th>
              <th scope="col">Idle</th>
              <th scope="col">Overtime</th>
            </tr>
          </thead>
          <tbody>
            {t.days.map((d) => (
              <tr key={d.date}>
                <td>{dayLabel(d.date)}</td>
                <td className="wf-left">
                  {shiftLabel(d) || '—'}
                  {d.leave.map((l) => (
                    <div key={text(l.request_id)} className="wf-leave">
                      {text(l.type_name)} {fmt(l.fraction, 1)} d ({text(l.status).toLowerCase()})
                    </div>
                  ))}
                </td>
                <td className="wf-left">
                  {d.entries.length
                    ? d.entries
                        .map((e) => `${clock(e.clock_in)}–${e.clock_out ? clock(e.clock_out) : 'open'}`)
                        .join(', ')
                    : '—'}
                </td>
                <td>{hours(d.rostered_minutes, true)}</td>
                <td>{hours(d.attended_minutes, true)}</td>
                <td>{hours(d.productive_minutes, true)}</td>
                <td>{hours(d.idle_minutes, true)}</td>
                <td>{hours(d.overtime_minutes, true)}</td>
              </tr>
            ))}
          </tbody>
          <tfoot>
            <tr>
              <td colSpan={3}>Week</td>
              <td>{hours(t.totals.rostered_minutes)}</td>
              <td>{hours(t.totals.attended_minutes)}</td>
              <td>{hours(t.totals.productive_minutes)}</td>
              <td>{hours(t.totals.idle_minutes)}</td>
              <td>{hours(t.totals.overtime_minutes)}</td>
            </tr>
          </tfoot>
        </table>
      </div>
      <ActionError message={error} />
      <div className="wf-actions">
        {canSubmit && (
          <button
            className="button primary small"
            disabled={busy || !!blocked}
            title={blocked}
            onClick={submit}
          >
            {busy && <LoaderCircle className="spin" size={14} />}
            {status === 'RETURNED' ? 'Resubmit week' : 'Submit week for approval'}
          </button>
        )}
        {t.totals.open ? <span className="muted">Clock out before submitting the week.</span> : null}
        {status === 'SUBMITTED' && t.can_approve && can(...SUPERVISORS) && (
          <>
            <button
              className="button primary small"
              disabled={!!blocked}
              title={blocked}
              onClick={() => decide('approve')}
            >
              Approve
            </button>
            <button
              className="button secondary small"
              disabled={!!blocked}
              title={blocked}
              onClick={() => decide('return')}
            >
              Return
            </button>
          </>
        )}
        {status === 'SUBMITTED' && !t.can_approve && (
          <span className="muted">
            {text(t.employee.user_id) === user.id || t.employee.self
              ? 'A different supervisor approves your own week.'
              : 'Awaiting a supervisor.'}
          </span>
        )}
        {sheet?.decided_at ? (
          <span className="muted">
            {status === 'APPROVED' ? 'Approved' : 'Returned'} by {text(sheet.decided_by_name)} on{' '}
            {date(sheet.decided_at)}
          </span>
        ) : null}
      </div>
    </>
  );
}
