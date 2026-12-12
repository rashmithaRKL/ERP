import { useQuery } from '@tanstack/react-query';
import { useWorkspace } from '../../app/workspace';
import { Badge, Overlay, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, text } from '../../lib/format';
import { Facts } from '../quality/shared';
import { EMPLOYMENT_TYPES, HR, RATES, SUPERVISORS, useWorkforce, useWorkforceForm } from './api';
import type { Rec } from './api';
import { availability } from './EmployeesTab';
import { employeeForm } from './forms';

type Employee = Rec & {
  id: string;
  skills?: Rec[];
  today?: Rec;
  balances?: Rec[];
  personal?: boolean;
  self?: boolean;
};

/**
 * Employee drawer (`?employee=`): public fields, skills and today's availability for everyone; personal fields (number,
 * position, employment, dates, phone, linked account) and leave balances for ADMIN/HR and the employee; actions by
 * role (HR edits, supervisors set skills, finance adds labour rates).
 */
export function EmployeeDrawer({
  id,
  onClose,
  blocked,
}: {
  id: string;
  onClose: () => void;
  blocked?: string;
}) {
  const { can } = useWorkspace();
  const form = useWorkforceForm();
  const query = useWorkforce<Employee>(`/workforce/employees/${encodeURIComponent(id)}`);
  const users = useWorkforce<{ items: Row[] }>('/workforce/linkable-users', can(...HR));
  const skills = useQuery({
    queryKey: ['skills', 'catalogue'],
    queryFn: () => request<{ skills: Row[] }>('/skills'),
    enabled: can(...SUPERVISORS),
  });
  const e = query.data;
  const type = EMPLOYMENT_TYPES.find((t) => t.value === e?.employment_type)?.label;
  return (
    <Overlay
      drawer
      title={e ? text(e.name) : 'Employee'}
      subtitle={e ? text(e.department) : undefined}
      onClose={onClose}
    >
      {query.isPending && (
        <div className="server-loading">
          <div className="skeleton" />
        </div>
      )}
      {query.isError && (
        <div className="form-error" role="alert">
          {(query.error as Error).message}
        </div>
      )}
      {e && (
        <div className="wf-section">
          <Facts
            items={[
              ['Status', <Badge key="status" value={e.status} />],
              ['Today', availability(e.today)],
              ...(e.personal
                ? ([
                    ['Number', text(e.number)],
                    ['Position', text(e.position) || '—'],
                    ['Employment', type ?? text(e.employment_type)],
                    ['Grade', text(e.grade) || '—'],
                    ['Hired', date(e.hire_date)],
                    ['Ended', e.end_date ? date(e.end_date) : '—'],
                    ['Phone', text(e.phone) || '—'],
                    [
                      'User account',
                      e.user_id ? `${text(e.user_name)} (${text(e.user_role)})` : 'Not linked',
                    ],
                  ] as [string, string][])
                : []),
            ]}
          />
          {!e.personal && (
            <p className="wf-private">Personal details are visible to HR and to the employee only.</p>
          )}
          <div className="wf-actions">
            {can(...HR) && (
              <button
                className="button primary small"
                disabled={!!blocked || !users.data}
                title={blocked}
                onClick={() => form.open(employeeForm(e, users.data?.items ?? []))}
              >
                Edit employee
              </button>
            )}
            {can(...SUPERVISORS) && (
              <button
                className="button secondary small"
                disabled={!!blocked || !skills.data}
                title={blocked}
                onClick={() =>
                  form.open({
                    title: `Set a skill of ${text(e.name)}`,
                    description:
                      'Levels 1 (learning) to 5 (expert). Skills of a linked user account also count.',
                    submit: 'Save skill',
                    fields: [
                      {
                        name: 'skillId',
                        label: 'Skill',
                        options: (skills.data?.skills ?? [])
                          .filter((s) => s.active !== false)
                          .map((s) => ({ value: s.id, label: `${text(s.code)} · ${text(s.name)}` })),
                      },
                      {
                        name: 'level',
                        label: 'Level',
                        type: 'number',
                        min: '1',
                        step: '1',
                        defaultValue: '2',
                      },
                    ],
                    url: `/workforce/employees/${encodeURIComponent(e.id)}/skills`,
                    body: (v) => ({ skillId: v.skillId, level: Number(v.level) }),
                  })
                }
              >
                Set skill
              </button>
            )}
            {can(...RATES) && e.personal !== undefined && (
              <button
                className="button secondary small"
                disabled={!!blocked}
                title={blocked}
                onClick={() =>
                  form.open({
                    title: `Labour rate of ${text(e.name)}`,
                    description: 'Applies from its date until a later rate; overrides the grade rate.',
                    submit: 'Add rate',
                    fields: [
                      {
                        name: 'hourlyRate',
                        label: 'Hourly rate (Rs.)',
                        type: 'number',
                        min: '0',
                        step: '0.01',
                      },
                      { name: 'effectiveFrom', label: 'Effective from', type: 'date' },
                      { name: 'note', label: 'Note', optional: true },
                    ],
                    url: '/workforce/rates',
                    body: (v) => ({
                      employeeId: e.id,
                      hourlyRate: v.hourlyRate,
                      effectiveFrom: v.effectiveFrom,
                      note: v.note,
                    }),
                  })
                }
              >
                Add labour rate
              </button>
            )}
          </div>
          <h3>Skills</h3>
          {e.skills?.length ? (
            <Table
              rows={e.skills.map((s) => ({ ...s, id: text(s.skill_id) }))}
              compact
              label="Skills"
              pageSize={20}
              columns={[
                { label: 'Skill', render: (r) => `${text(r.code)} · ${text(r.name)}` },
                { label: 'Level', render: (r) => text(r.level) },
                { label: 'Source', render: (r) => (r.own ? 'Employee record' : 'User account') },
                {
                  label: '',
                  render: (r) =>
                    r.own && can(...SUPERVISORS) ? (
                      <button
                        className="button secondary small"
                        disabled={!!blocked}
                        title={blocked}
                        onClick={(ev) => {
                          ev.stopPropagation();
                          form.open({
                            title: `Remove ${text(r.code)} from ${text(e.name)}`,
                            submit: 'Remove skill',
                            fields: [],
                            url: `/workforce/employees/${encodeURIComponent(e.id)}/skills/remove`,
                            body: () => ({ skillId: r.id }),
                          });
                        }}
                      >
                        Remove
                      </button>
                    ) : (
                      ''
                    ),
                },
              ]}
            />
          ) : (
            <p className="muted">No skills recorded.</p>
          )}
          {e.balances && (
            <>
              <h3>Leave balances {new Date().getFullYear()}</h3>
              <Table
                rows={e.balances.map((b) => ({ ...b, id: text(b.leave_type_id) }))}
                compact
                label="Leave balances"
                pageSize={10}
                columns={[
                  { label: 'Type', render: (r) => text(r.name) },
                  { label: 'Allowance', render: (r) => `${fmt(r.allowance, 1)} d` },
                  { label: 'Approved', render: (r) => `${fmt(r.approved, 1)} d` },
                  { label: 'Pending', render: (r) => `${fmt(r.pending, 1)} d` },
                  { label: 'Remaining', render: (r) => `${fmt(r.remaining, 1)} d` },
                ]}
              />
              {can(...HR) && (
                <div className="wf-actions">
                  <button
                    className="button secondary small"
                    disabled={!!blocked}
                    title={blocked}
                    onClick={() =>
                      form.open({
                        title: `Leave allowance of ${text(e.name)}`,
                        description:
                          'Replaces the leave type default for that year; it cannot go below what is used.',
                        submit: 'Save allowance',
                        fields: [
                          {
                            name: 'leaveTypeId',
                            label: 'Leave type',
                            options: (e.balances ?? []).map((b) => ({
                              value: text(b.leave_type_id),
                              label: text(b.name),
                            })),
                          },
                          {
                            name: 'year',
                            label: 'Year',
                            type: 'number',
                            defaultValue: String(new Date().getFullYear()),
                            step: '1',
                          },
                          { name: 'days', label: 'Days', type: 'number', min: '0', step: '0.5' },
                          { name: 'note', label: 'Note', optional: true },
                        ],
                        url: '/workforce/leave/allowances',
                        body: (v) => ({
                          employeeId: e.id,
                          leaveTypeId: v.leaveTypeId,
                          year: Number(v.year),
                          days: v.days,
                          note: v.note,
                        }),
                      })
                    }
                  >
                    Set allowance
                  </button>
                </div>
              )}
            </>
          )}
        </div>
      )}
    </Overlay>
  );
}
