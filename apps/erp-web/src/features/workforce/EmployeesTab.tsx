import { useState } from 'react';
import { UserPlus } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Badge, Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { text } from '../../lib/format';
import { SearchBox } from '../inventory/shared';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { useDebounced } from '../quality/shared';
import { EMPLOYEE_STATUSES, HR, shiftLabel, useWorkforce, useWorkforceForm, WORKFORCE } from './api';
import type { Rec } from './api';
import { employeeForm } from './forms';

/** Skills as "EBM 3, QCS 2". */
export const skillList = (skills: unknown) =>
  ((skills as Rec[] | undefined) ?? []).map((s) => `${text(s.code)} ${text(s.level)}`).join(', ');

/** Today's availability: the shift, "Off", or the approved leave. */
export function availability(today: unknown) {
  const t = (today ?? {}) as Rec;
  if (t.leave) return `On leave (${text(t.leave)})`;
  return shiftLabel(t) || 'Not rostered';
}

/**
 * Employees (`GET /workforce/employees`): name, department, skills and today's availability for everyone; number,
 * position and employment type only for ADMIN/HR (the server sends personal fields to them and to the employee alone).
 */
export function EmployeesTab({ onOpen, blocked }: { onOpen: (id: string) => void; blocked?: string }) {
  const { can } = useWorkspace();
  const form = useWorkforceForm();
  const hr = can(...HR);
  const [search, setSearch] = useState('');
  const [status, setStatus] = useState('current');
  const [department, setDepartment] = useState('');
  const q = useDebounced(search);
  const paged = useCursorPage(
    [WORKFORCE, 'employees'],
    '/workforce/employees',
    { q, status, department },
    25,
  );
  const departments = (paged.query.data as { departments?: string[] } | undefined)?.departments ?? [];
  const users = useWorkforce<{ items: Row[] }>('/workforce/linkable-users', hr);
  return (
    <>
      <div className="wf-toolbar">
        <SearchBox value={search} onChange={setSearch} placeholder="Search name, number or position…" />
        <select aria-label="Employee status" value={status} onChange={(e) => setStatus(e.target.value)}>
          <option value="current">Current (not left)</option>
          {EMPLOYEE_STATUSES.map((s) => (
            <option key={s.value} value={s.value}>
              {s.label}
            </option>
          ))}
          <option value="all">All</option>
        </select>
        <select aria-label="Department" value={department} onChange={(e) => setDepartment(e.target.value)}>
          <option value="">All departments</option>
          {departments.map((d) => (
            <option key={d} value={d}>
              {d}
            </option>
          ))}
        </select>
        <span className="wf-spacer" />
        {hr && (
          <button
            className="button primary small"
            disabled={!!blocked || !users.data}
            title={blocked}
            onClick={() => form.open(employeeForm(null, users.data?.items ?? []))}
          >
            <UserPlus size={14} /> New employee
          </button>
        )}
      </div>
      {!hr && (
        <p className="wf-note">
          You see names, departments, skills and availability. Personal details are visible to HR and to each
          employee.
        </p>
      )}
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Employees"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Employee',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.name)}</strong>
                    {r.personal ? (
                      <span>
                        {text(r.number)}
                        {r.position ? ` · ${text(r.position)}` : ''}
                      </span>
                    ) : null}
                  </div>
                ),
              },
              { label: 'Department', render: (r) => text(r.department) },
              { label: 'Skills', render: (r) => skillList(r.skills) || '—' },
              { label: 'Today', render: (r) => availability(r.today) },
              { label: 'Status', render: (r) => <Badge value={r.status} /> },
            ]}
          />
        ) : (
          <Empty
            title="No employees found"
            body={
              hr ? 'Add employees and link them to user accounts.' : 'HR has not added employee records yet.'
            }
          />
        )}
        <PageFooter paged={paged} label="employees" />
      </PageState>
    </>
  );
}
