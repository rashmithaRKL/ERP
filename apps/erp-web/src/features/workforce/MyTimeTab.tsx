import { useState } from 'react';
import { LoaderCircle, LogIn, LogOut } from 'lucide-react';
import { Badge, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, text, today } from '../../lib/format';
import { ActionError } from '../quality/shared';
import { clock, mondayOf, useWorkforceForm } from './api';
import type { Me } from './api';
import { leaveRequestForm, useLeaveTypes } from './forms';
import { TimesheetView, WeekPicker } from './TimesheetView';

/**
 * "My time & leave" for any user linked to an employee record (V52): clock in and out, the week's timesheet and its
 * submission, leave balances of the year, and the user's own leave requests (request and cancel).
 */
export function MyTimeTab({ me, blocked }: { me: Me; blocked?: string }) {
  const employee = me.employee!;
  const form = useWorkforceForm();
  const types = useLeaveTypes();
  const [week, setWeek] = useState(mondayOf(today()));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const open = me.open_entry;
  async function clockIn() {
    setBusy(true);
    setError('');
    try {
      await request('/workforce/attendance/clock-in', {});
      await form.reload();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  }
  const clockOut = () =>
    form.open({
      title: 'Clock out',
      description: `Clocked in at ${clock(open?.clock_in)}.`,
      submit: 'Clock out',
      fields: [
        {
          name: 'breakMinutes',
          label: 'Unpaid break (minutes)',
          type: 'number',
          defaultValue: '30',
          min: '0',
          step: '1',
        },
      ],
      url: `/workforce/attendance/${encodeURIComponent(text(open?.id))}/clock-out`,
      body: (v) => ({ breakMinutes: Number(v.breakMinutes || 0) }),
    });
  const balances = (employee.balances ?? []) as Row[];
  return (
    <>
      <div className="wf-clock">
        {open ? (
          <>
            <strong>Clocked in since {clock(open.clock_in)}</strong>
            <button className="button primary small" disabled={!!blocked} title={blocked} onClick={clockOut}>
              <LogOut size={14} /> Clock out
            </button>
          </>
        ) : (
          <>
            <strong>Not clocked in</strong>
            <button
              className="button primary small"
              disabled={busy || !!blocked}
              title={blocked}
              onClick={clockIn}
            >
              {busy ? <LoaderCircle className="spin" size={14} /> : <LogIn size={14} />} Clock in now
            </button>
          </>
        )}
        <span className="muted">
          {text(employee.name)} · {text(employee.number)} · {text(employee.department)}
        </span>
      </div>
      <ActionError message={error} />
      <div className="wf-toolbar">
        <WeekPicker week={week} onChange={setWeek} />
      </div>
      <div className="wf-section">
        <TimesheetView employeeId={employee.id} week={week} blocked={blocked} />
      </div>
      <div className="wf-section">
        <div className="wf-actions">
          <h3>Leave this year</h3>
          <span className="wf-spacer" />
          <button
            className="button secondary small"
            disabled={!!blocked || !types.data}
            title={blocked}
            onClick={() => form.open(leaveRequestForm(types.data?.items ?? [], null))}
          >
            Request leave
          </button>
        </div>
        <Table
          rows={balances.map((b) => ({ ...b, id: text(b.leave_type_id) }))}
          compact
          label="My leave balances"
          pageSize={10}
          columns={[
            { label: 'Type', render: (r) => text(r.name) },
            { label: 'Allowance', render: (r) => `${fmt(r.allowance, 1)} d` },
            { label: 'Approved', render: (r) => `${fmt(r.approved, 1)} d` },
            { label: 'Pending', render: (r) => `${fmt(r.pending, 1)} d` },
            { label: 'Remaining', render: (r) => <strong>{fmt(r.remaining, 1)} d</strong> },
          ]}
        />
        <h3>My requests</h3>
        {me.requests?.length ? (
          <Table
            rows={me.requests}
            compact
            label="My leave requests"
            pageSize={10}
            columns={[
              { label: 'Request', render: (r) => text(r.number) },
              { label: 'Type', render: (r) => text(r.type_name) },
              {
                label: 'Dates',
                render: (r) =>
                  `${date(r.start_date)}${r.start_half ? ' (pm)' : ''} – ${date(r.end_date)}${r.end_half ? ' (am)' : ''}`,
              },
              { label: 'Days', render: (r) => fmt(r.days, 1) },
              { label: 'Status', render: (r) => <Badge value={r.status} /> },
              {
                label: 'Action',
                render: (r) =>
                  r.status === 'PENDING' || (r.status === 'APPROVED' && text(r.start_date) >= today()) ? (
                    <button
                      className="button secondary small"
                      disabled={!!blocked}
                      title={blocked}
                      onClick={() =>
                        form.open({
                          title: `Cancel ${text(r.number)}`,
                          submit: 'Cancel request',
                          fields: [{ name: 'note', label: 'Reason', type: 'textarea', optional: true }],
                          url: `/workforce/leave/requests/${encodeURIComponent(r.id)}/cancel`,
                        })
                      }
                    >
                      Cancel
                    </button>
                  ) : (
                    ''
                  ),
              },
            ]}
          />
        ) : (
          <p className="muted">No leave requested yet.</p>
        )}
      </div>
    </>
  );
}
