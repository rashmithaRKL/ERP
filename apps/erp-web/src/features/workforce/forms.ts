import type { Field } from '../../components';
import type { Row } from '../../lib/api';
import { fmt, text, today } from '../../lib/format';
import { blank, EMPLOYEE_STATUSES, EMPLOYMENT_TYPES, useWorkforce, WEEKDAYS } from './api';
import type { Rec } from './api';

/** Shape accepted by `useWorkforceForm().open`. */
export type WorkforceFormSpec = {
  title: string;
  description?: string;
  submit?: string;
  fields: Field[];
  url: string | ((values: Record<string, string>) => string);
  body?: (values: Record<string, string>) => unknown;
};

export const useLeaveTypes = () => useWorkforce<{ items: Row[] }>('/workforce/leave/types');

const yesNo = [
  { value: 'false', label: 'No' },
  { value: 'true', label: 'Yes' },
];

/** Request leave: for the signed-in employee (`employeeId` null) or, by a supervisor, for another employee. */
export function leaveRequestForm(
  types: Row[],
  employeeId: string | null,
  employees?: Row[],
): WorkforceFormSpec {
  const fields: Field[] = [];
  if (employees)
    fields.push({
      name: 'employeeId',
      label: 'Employee',
      options: employees.map((e) => ({ value: e.id, label: text(e.name) })),
      defaultValue: employeeId ?? '',
    });
  fields.push(
    {
      name: 'leaveTypeId',
      label: 'Leave type',
      options: types
        .filter((t) => t.active)
        .map((t) => ({ value: t.id, label: `${text(t.name)} (${fmt(t.yearly_days, 1)} d a year)` })),
    },
    { name: 'startDate', label: 'First day', type: 'date', defaultValue: today() },
    { name: 'startHalf', label: 'First day from midday (half day)', options: yesNo, defaultValue: 'false' },
    { name: 'endDate', label: 'Last day', type: 'date', defaultValue: today() },
    { name: 'endHalf', label: 'Last day until midday (half day)', options: yesNo, defaultValue: 'false' },
    { name: 'reason', label: 'Reason', type: 'textarea', optional: true },
  );
  return {
    title: employees ? 'Request leave for an employee' : 'Request leave',
    description:
      'Leave days count the workspace leave weekdays; a supervisor who did not request it approves it.',
    submit: 'Request leave',
    fields,
    url: '/workforce/leave/requests',
    body: (v) => ({
      employeeId: employees ? v.employeeId : employeeId,
      leaveTypeId: v.leaveTypeId,
      startDate: v.startDate,
      endDate: v.endDate,
      startHalf: v.startHalf === 'true',
      endHalf: v.endHalf === 'true',
      reason: v.reason,
    }),
  };
}

/** Create or edit an employee record (ADMIN, HR). No national ID, bank, salary or birth date fields by design. */
export function employeeForm(existing: Rec | null, users: Row[]): WorkforceFormSpec {
  const userOptions = [
    ...(existing?.user_id
      ? [
          {
            value: text(existing.user_id),
            label: `${text(existing.user_name)} (${text(existing.user_email)})`,
          },
        ]
      : []),
    ...users.map((u) => ({ value: u.id, label: `${text(u.name)} (${text(u.email)}, ${text(u.role)})` })),
  ];
  return {
    title: existing ? `Edit ${text(existing.name)}` : 'New employee',
    description:
      'Only what HR needs: no national ID numbers, bank details, salary or date of birth are kept.',
    submit: existing ? 'Save employee' : 'Create employee',
    fields: [
      {
        name: 'number',
        label: 'Employee number',
        defaultValue: text(existing?.number),
        hint: 'Capitals, digits and dashes, e.g. E-016',
      },
      { name: 'name', label: 'Name', defaultValue: text(existing?.name) },
      { name: 'department', label: 'Department', defaultValue: text(existing?.department) },
      { name: 'position', label: 'Position', defaultValue: text(existing?.position), optional: true },
      {
        name: 'employmentType',
        label: 'Employment type',
        options: EMPLOYMENT_TYPES,
        defaultValue: text(existing?.employment_type || 'FULL_TIME'),
      },
      {
        name: 'grade',
        label: 'Grade (for labour rates)',
        defaultValue: text(existing?.grade),
        optional: true,
      },
      {
        name: 'hireDate',
        label: 'Hire date',
        type: 'date',
        defaultValue: text(existing?.hire_date || today()).substring(0, 10),
      },
      {
        name: 'endDate',
        label: 'End date',
        type: 'date',
        defaultValue: text(existing?.end_date).substring(0, 10),
        optional: true,
      },
      {
        name: 'status',
        label: 'Status',
        options: EMPLOYEE_STATUSES,
        defaultValue: text(existing?.status || 'ACTIVE'),
      },
      {
        name: 'phone',
        label: 'Contact phone',
        type: 'tel',
        defaultValue: text(existing?.phone),
        optional: true,
      },
      {
        name: 'userId',
        label: 'User account',
        options: userOptions,
        defaultValue: text(existing?.user_id),
        optional: true,
      },
    ],
    url: existing ? `/workforce/employees/${encodeURIComponent(text(existing.id))}` : '/workforce/employees',
    body: (v) => ({
      number: v.number.trim().toUpperCase(),
      name: v.name,
      department: v.department,
      position: v.position,
      employmentType: v.employmentType,
      grade: blank(v.grade?.toUpperCase()),
      hireDate: v.hireDate,
      endDate: blank(v.endDate),
      status: v.status,
      phone: blank(v.phone),
      userId: blank(v.userId),
    }),
  };
}

/** Weekday checkboxes are not part of FormDialog; a roster uses the pattern's own days or a comma list. */
export const weekdaysHint = `Leave empty for the shift's own days, or list ISO weekdays (1 = ${WEEKDAYS[0]} … 7 = ${WEEKDAYS[6]}), e.g. 1,2,3`;

export function parseWeekdays(value: string | undefined) {
  if (!value || !value.trim()) return null;
  return value
    .split(/[\s,]+/)
    .filter(Boolean)
    .map(Number);
}
