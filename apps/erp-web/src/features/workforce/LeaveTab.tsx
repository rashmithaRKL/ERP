import { useState } from 'react';
import { CalendarPlus } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Badge, Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { HR, useWorkforce, useWorkforceForm, WORKFORCE } from './api';
import { leaveRequestForm, useLeaveTypes } from './forms';

const STATUSES = [
  { value: 'PENDING', label: 'Pending' },
  { value: 'APPROVED', label: 'Approved' },
  { value: 'REJECTED', label: 'Rejected' },
  { value: 'CANCELLED', label: 'Cancelled' },
  { value: 'all', label: 'All' },
];

const yesNo = [
  { value: 'true', label: 'Yes' },
  { value: 'false', label: 'No' },
];

/**
 * Leave (supervisors): requests by status with approve, reject and cancel (never decided by the requester or the
 * employee; `can_decide` comes from the server), requests on behalf of an employee, and the leave types with their
 * yearly entitlements (HR keeps them).
 */
export function LeaveTab({ blocked }: { blocked?: string }) {
  const { can } = useWorkspace();
  const form = useWorkforceForm();
  const [status, setStatus] = useState('PENDING');
  const paged = useCursorPage([WORKFORCE, 'leave'], '/workforce/leave/requests', { status }, 50);
  const types = useLeaveTypes();
  const employees = useWorkforce<{ items: Row[] }>('/workforce/employees?limit=200&status=current');
  const pending = Number((paged.query.data as { pending?: number } | undefined)?.pending ?? 0);
  const decide = (r: Row, action: 'approve' | 'reject' | 'cancel') =>
    form.open({
      title: `${action === 'approve' ? 'Approve' : action === 'reject' ? 'Reject' : 'Cancel'} ${text(r.number)}`,
      description: `${text(r.name)}: ${text(r.type_name)}, ${date(r.start_date)} – ${date(r.end_date)} (${fmt(r.days, 1)} days).`,
      submit: action === 'approve' ? 'Approve leave' : action === 'reject' ? 'Reject leave' : 'Cancel leave',
      fields: [
        {
          name: 'note',
          label: action === 'reject' ? 'Reason' : 'Note',
          type: 'textarea',
          optional: action !== 'reject',
        },
      ],
      url: `/workforce/leave/requests/${encodeURIComponent(r.id)}/${action}`,
    });
  const typeForm = (t: Row | null) =>
    form.open({
      title: t ? `Edit ${text(t.name)}` : 'New leave type',
      description: 'The yearly entitlement applies to every employee unless HR sets a personal allowance.',
      submit: t ? 'Save leave type' : 'Create leave type',
      fields: [
        { name: 'code', label: 'Code', defaultValue: text(t?.code), hint: 'Capitals, e.g. MATERNITY' },
        { name: 'name', label: 'Name', defaultValue: text(t?.name) },
        {
          name: 'yearlyDays',
          label: 'Days a year',
          type: 'number',
          min: '0',
          step: '0.5',
          defaultValue: text(t?.yearly_days ?? ''),
        },
        { name: 'paid', label: 'Paid', options: yesNo, defaultValue: t ? String(!!t.paid) : 'true' },
        { name: 'active', label: 'Active', options: yesNo, defaultValue: t ? String(!!t.active) : 'true' },
      ],
      url: t ? `/workforce/leave/types/${encodeURIComponent(t.id)}` : '/workforce/leave/types',
      body: (v) => ({
        code: v.code.trim().toUpperCase(),
        name: v.name,
        yearlyDays: v.yearlyDays,
        paid: v.paid === 'true',
        active: v.active === 'true',
      }),
    });
  return (
    <>
      <Tabs
        compact
        label="Leave status"
        items={STATUSES.map((s) => ({ ...s, count: s.value === 'PENDING' && pending ? pending : undefined }))}
        value={status}
        onChange={setStatus}
      />
      <div className="wf-toolbar">
        <span className="wf-spacer" />
        <button
          className="button primary small"
          disabled={!!blocked || !types.data || !employees.data}
          title={blocked}
          onClick={() =>
            form.open(leaveRequestForm(types.data?.items ?? [], null, employees.data?.items ?? []))
          }
        >
          <CalendarPlus size={14} /> Request leave for an employee
        </button>
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Leave requests"
            pageSize={Math.max(paged.rows.length, 1)}
            columns={[
              {
                label: 'Request',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.name)}</strong>
                    <span>
                      {text(r.number)} · requested by {text(r.requested_by_name)}
                    </span>
                  </div>
                ),
              },
              { label: 'Type', render: (r) => text(r.type_name) },
              {
                label: 'Dates',
                render: (r) =>
                  `${date(r.start_date)}${r.start_half ? ' (from midday)' : ''} – ${date(r.end_date)}${r.end_half ? ' (until midday)' : ''}`,
              },
              { label: 'Days', render: (r) => fmt(r.days, 1) },
              {
                label: 'Status',
                render: (r) => (
                  <div className="cell-stack">
                    <Badge value={r.status} />
                    {r.decided_by_name ? <span>by {text(r.decided_by_name)}</span> : null}
                  </div>
                ),
              },
              {
                label: 'Action',
                render: (r) => (
                  <span className="wf-actions">
                    {r.can_decide ? (
                      <>
                        <button
                          className="button primary small"
                          disabled={!!blocked}
                          title={blocked}
                          onClick={() => decide(r, 'approve')}
                        >
                          Approve
                        </button>
                        <button
                          className="button secondary small"
                          disabled={!!blocked}
                          title={blocked}
                          onClick={() => decide(r, 'reject')}
                        >
                          Reject
                        </button>
                      </>
                    ) : r.status === 'PENDING' ? (
                      <span className="muted">Another supervisor decides</span>
                    ) : null}
                    {r.can_cancel ? (
                      <button
                        className="button secondary small"
                        disabled={!!blocked}
                        title={blocked}
                        onClick={() => decide(r, 'cancel')}
                      >
                        Cancel
                      </button>
                    ) : null}
                  </span>
                ),
              },
            ]}
          />
        ) : (
          <Empty title="No leave requests" body="Requests from employees and supervisors appear here." />
        )}
        <PageFooter paged={paged} label="requests" />
      </PageState>
      <div className="wf-section">
        <div className="wf-actions">
          <h3>Leave types</h3>
          <span className="wf-spacer" />
          {can(...HR) && (
            <button
              className="button secondary small"
              disabled={!!blocked}
              title={blocked}
              onClick={() => typeForm(null)}
            >
              New leave type
            </button>
          )}
        </div>
        <Table
          rows={types.data?.items ?? []}
          compact
          label="Leave types"
          pageSize={20}
          onRow={can(...HR) && !blocked ? (t) => typeForm(t) : undefined}
          columns={[
            { label: 'Code', render: (t) => text(t.code) },
            { label: 'Name', render: (t) => text(t.name) },
            { label: 'Days a year', render: (t) => fmt(t.yearly_days, 1) },
            { label: 'Paid', render: (t) => (t.paid ? 'Paid' : 'Unpaid') },
            { label: 'Status', render: (t) => (t.active ? 'Active' : 'Inactive') },
          ]}
        />
      </div>
    </>
  );
}
