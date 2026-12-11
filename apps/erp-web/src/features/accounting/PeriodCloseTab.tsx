import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Link } from 'react-router-dom';
import { useUrlParams } from '../../app/urlState';
import { Empty, FormDialog } from '../../components';
import type { FormSpec } from '../../components';
import { request } from '../../lib/api';
import { codeLabel, date } from '../../lib/format';
import { dateTime } from '../admin/api';
import { QueryState } from '../inventory/shared';
import { ACCOUNTING, useAccountingCommand } from './api';
import './statements.css';

const path = '/accounting/close';
type Period = { end: string; start: string | null; status: string; closedBy?: string; closedAt?: string };
type Task = { id: string; label: string; description: string; required: boolean; position: number };
type SignOff = Task & {
  retired: boolean;
  done: boolean;
  note: string;
  doneBy?: string;
  doneAt?: string;
  updatedBy?: string;
  updatedAt?: string;
};
type Template = Task & { active: boolean };
type Check = {
  code: string;
  title: string;
  detail: string;
  status: 'OK' | 'WARNING' | 'BLOCKING';
  link: { path: string; label: string } | null;
};
/** EP-1c: an override of failing blocking checks, requested by one finance user and approved by another. */
type CloseOverride = {
  id: string;
  status: 'REQUESTED' | 'APPROVED' | 'USED' | 'CANCELLED';
  reason: string;
  failing_checks: { code: string; title: string; detail: string }[];
  requested_by_name: string;
  requested_at: string;
  approved_by_name?: string | null;
  approved_at?: string | null;
  used_at?: string | null;
};
type Checklist = {
  period: Period;
  checks: Check[];
  tasks: SignOff[];
  summary: { ok: number; warning: number; blocking: number };
  reasons: string[];
  overridden?: string[];
  override?: CloseOverride | null;
  can: {
    signOff: boolean;
    close: boolean;
    editTasks: boolean;
    requestOverride?: boolean;
    approveOverride?: boolean;
  };
  closing: { note?: string } | null;
};

const checkTone = { OK: 'green', WARNING: 'amber', BLOCKING: 'red' };
const noteField = {
  name: 'note',
  label: 'Note',
  type: 'textarea',
  optional: true,
  hint: 'Up to 400 characters',
};
const yesNo = [
  { value: 'yes', label: 'Yes' },
  { value: 'no', label: 'No' },
];

export function PeriodCloseTab() {
  const [params, update] = useUrlParams();
  const [form, setForm] = useState<FormSpec>();
  const [manage, setManage] = useState(false);
  const { run, busy } = useAccountingCommand();
  const periods = useQuery({
    queryKey: [ACCOUNTING, 'close', 'periods'],
    queryFn: () => request<{ items: Period[]; suggested: string }>(`${path}/periods`),
  });
  const end = params.get('period') || periods.data?.suggested || '';
  const checklist = useQuery({
    queryKey: [ACCOUNTING, 'close', end],
    queryFn: () => request<Checklist>(`${path}/checklist?${new URLSearchParams({ end })}`),
    enabled: !!end,
  });
  const data = checklist.data;
  const templates = useQuery({
    queryKey: [ACCOUNTING, 'close', 'tasks'],
    queryFn: () => request<{ items: Template[] }>(`${path}/tasks`),
    enabled: manage && data?.can.editTasks === true,
  });
  const options = periods.data?.items ?? [];

  function signOff(task: SignOff) {
    const done = !task.done;
    setForm({
      title: done ? 'Sign off task' : 'Undo sign-off',
      description: task.label,
      submit: done ? 'Sign off' : 'Undo sign-off',
      fields: [{ ...noteField, defaultValue: task.note }],
      run: (values, key) =>
        run(
          `${path}/periods/${encodeURIComponent(end)}/tasks/${task.id}`,
          { done, note: values.note.trim() },
          key,
          done ? 'Task signed off.' : 'Sign-off undone.',
        ),
    });
  }

  function editTask(task?: Template) {
    setForm({
      title: task ? 'Edit close task' : 'Add close task',
      fields: [
        { name: 'label', label: 'Task name', defaultValue: task?.label, hint: '3–120 characters' },
        {
          name: 'description',
          label: 'Description',
          type: 'textarea',
          optional: true,
          defaultValue: task?.description,
          hint: 'Up to 400 characters',
        },
        {
          name: 'required',
          label: 'Required to close',
          options: yesNo,
          defaultValue: task?.required === false ? 'no' : 'yes',
        },
        {
          name: 'active',
          label: 'Active',
          options: yesNo,
          defaultValue: task?.active === false ? 'no' : 'yes',
        },
        {
          name: 'position',
          label: 'Position',
          type: 'number',
          min: '0',
          step: '1',
          defaultValue: String(task?.position ?? 100),
        },
      ],
      run: (values, key) =>
        run(
          task ? `${path}/tasks/${task.id}` : `${path}/tasks`,
          {
            label: values.label.trim(),
            description: values.description.trim(),
            required: values.required === 'yes',
            active: values.active === 'yes',
            position: Number(values.position),
          },
          key,
          task ? 'Close task updated.' : 'Close task added.',
        ),
    });
  }

  function requestOverride() {
    setForm({
      title: 'Request close override',
      description:
        'Closes the period although the blocking checks below fail. A different finance user or administrator must approve the override before the period can close.',
      submit: 'Request override',
      fields: [
        {
          name: 'reason',
          label: 'Reason',
          type: 'textarea',
          hint: '10–400 characters, kept with the override and the audit',
        },
      ],
      run: (values, key) =>
        run(
          `${path}/periods/${encodeURIComponent(end)}/override`,
          { reason: values.reason.trim() },
          key,
          'Close override requested.',
        ),
    });
  }

  function approveOverride(override: CloseOverride) {
    setForm({
      title: 'Approve close override',
      description: `${override.requested_by_name} asks to close through ${date(end)} although ${override.failing_checks
        .map((check) => check.title.toLowerCase())
        .join(', ')} fail: ${override.reason}`,
      submit: 'Approve override',
      fields: [],
      run: (_values, key) =>
        run(`${path}/overrides/${override.id}/approve`, {}, key, 'Close override approved.'),
    });
  }

  function closePeriod() {
    setForm({
      title: 'Close period',
      description: `Closing through ${date(end)} prevents new postings on or before that date.`,
      submit: 'Close period',
      fields: [noteField],
      run: (values, key) =>
        run(
          `${path}/periods/${encodeURIComponent(end)}/close`,
          { note: values.note.trim() },
          key,
          'Accounting period closed.',
        ),
    });
  }

  return (
    <QueryState pending={periods.isPending} error={periods.error} retry={() => periods.refetch()}>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <label className="inv-date">
            Period end
            <select value={end} onChange={(e) => update({ period: e.target.value })}>
              {end && !options.some((period) => period.end === end) && (
                <option value={end}>{date(end)}</option>
              )}
              {options.map((period) => (
                <option key={period.end} value={period.end}>
                  {date(period.end)} · {codeLabel(period.status)}
                </option>
              ))}
            </select>
          </label>
        </div>
        <div className="inv-actions">
          {data?.can.editTasks && (
            <button
              type="button"
              className="button secondary small"
              aria-expanded={manage}
              onClick={() => setManage(!manage)}
            >
              {manage ? 'Hide task settings' : 'Manage tasks'}
            </button>
          )}
          <button
            type="button"
            className="button primary small"
            disabled={!data?.can.close || busy}
            aria-describedby={data?.reasons.length ? 'close-reasons' : undefined}
            onClick={closePeriod}
          >
            Close period
          </button>
        </div>
      </div>
      {!end ? (
        <Empty title="No accounting periods" />
      ) : (
        <QueryState pending={checklist.isPending} error={checklist.error} retry={() => checklist.refetch()}>
          {data && (
            <div className="acc-close-content">
              <div className="acc-close-heading">
                <h3>
                  {data.period.start
                    ? `${date(data.period.start)} – ${date(data.period.end)}`
                    : `Through ${date(data.period.end)}`}
                </h3>
                <span className={`badge ${data.period.status === 'CLOSED' ? 'green' : 'gray'}`}>
                  {codeLabel(data.period.status)}
                </span>
              </div>
              {data.period.status === 'CLOSED' && data.period.closedAt && (
                <p className="muted">
                  Closed {dateTime(data.period.closedAt)} by {data.period.closedBy}
                  {data.closing?.note && ` · ${data.closing.note}`}
                </p>
              )}
              {data.reasons.length > 0 && (
                <div id="close-reasons" className="acc-close-reasons">
                  <strong>Close unavailable</strong>
                  <ul>
                    {data.reasons.map((reason) => (
                      <li key={reason}>{reason}</li>
                    ))}
                  </ul>
                </div>
              )}
              {(data.override || data.can.requestOverride) && (
                <section aria-label="Close override">
                  <div className="acc-close-heading">
                    <h3>Close override</h3>
                    {data.override && data.override.status !== 'CANCELLED' && (
                      <span
                        className={`badge ${data.override.status === 'REQUESTED' ? 'amber' : data.override.status === 'APPROVED' ? 'green' : 'gray'}`}
                      >
                        {codeLabel(data.override.status)}
                      </span>
                    )}
                  </div>
                  {data.override && data.override.status !== 'CANCELLED' ? (
                    <p className="muted">
                      Requested by {data.override.requested_by_name} · {dateTime(data.override.requested_at)}
                      {data.override.approved_by_name &&
                        ` · approved by ${data.override.approved_by_name} · ${dateTime(data.override.approved_at)}`}
                      {data.override.used_at && ` · used to close ${dateTime(data.override.used_at)}`}
                      <br />
                      {data.override.failing_checks.map((check) => check.title).join(', ')}:{' '}
                      {data.override.reason}
                    </p>
                  ) : (
                    <p className="muted">
                      A blocking check fails. If the period must close anyway, request an override with a
                      reason; a different finance user or administrator approves it.
                    </p>
                  )}
                  {(data.overridden?.length ?? 0) > 0 && (
                    <p className="muted">Covered by the approved override: {data.overridden?.join('; ')}</p>
                  )}
                  <div className="inv-actions">
                    {data.can.approveOverride && data.override && (
                      <button
                        type="button"
                        className="button primary small"
                        disabled={busy}
                        onClick={() => approveOverride(data.override as CloseOverride)}
                      >
                        Approve override
                      </button>
                    )}
                    {data.can.requestOverride && data.override?.status !== 'APPROVED' && (
                      <button
                        type="button"
                        className="button secondary small"
                        disabled={busy}
                        onClick={requestOverride}
                      >
                        {data.override?.status === 'REQUESTED' ? 'Request again' : 'Request override'}
                      </button>
                    )}
                  </div>
                </section>
              )}
              <section>
                <h3>Checks</h3>
                <p className="muted">
                  {data.summary.ok} passed · {data.summary.warning} warnings · {data.summary.blocking}{' '}
                  blocking
                </p>
                <ul className="acc-close-list">
                  {data.checks.map((check) => (
                    <li key={check.code}>
                      <div>
                        <strong>{check.title}</strong>
                        <p className="muted">{check.detail}</p>
                      </div>
                      <div>
                        <span className={`badge ${checkTone[check.status]}`}>
                          {check.status === 'OK' ? 'OK' : codeLabel(check.status)}
                        </span>
                        {check.link && (
                          <Link className="acc-statement-link" to={check.link.path}>
                            {check.link.label}
                          </Link>
                        )}
                      </div>
                    </li>
                  ))}
                </ul>
              </section>
              <section>
                <h3>Sign-offs</h3>
                {data.tasks.length === 0 ? (
                  <Empty title="No sign-offs for this period" />
                ) : (
                  <ul className="acc-close-list">
                    {data.tasks.map((task) => (
                      <li key={task.id}>
                        <div>
                          <strong>{task.label}</strong>
                          {task.description && <p className="muted">{task.description}</p>}
                          <p className="muted">
                            {task.required ? 'Required' : 'Optional'}
                            {task.retired && ' · Retired'}
                          </p>
                          {task.updatedAt && (
                            <p className="muted">
                              {task.done
                                ? `Signed off by ${task.doneBy} · ${dateTime(task.doneAt)}`
                                : `Updated by ${task.updatedBy} · ${dateTime(task.updatedAt)}`}
                            </p>
                          )}
                          {task.note && <p>{task.note}</p>}
                        </div>
                        <div>
                          <span className={`badge ${task.done ? 'green' : 'gray'}`}>
                            {task.done ? 'Complete' : 'Open'}
                          </span>
                          {data.can.signOff && !task.retired && (
                            <button
                              type="button"
                              className="button secondary small"
                              disabled={busy}
                              aria-label={`${task.done ? 'Undo sign-off for' : 'Sign off'} ${task.label}`}
                              onClick={() => signOff(task)}
                            >
                              {task.done ? 'Undo' : 'Sign off'}
                            </button>
                          )}
                        </div>
                      </li>
                    ))}
                  </ul>
                )}
              </section>
              {manage && data.can.editTasks && (
                <section>
                  <div className="acc-close-heading">
                    <h3>Task settings</h3>
                    <button type="button" className="button secondary small" onClick={() => editTask()}>
                      Add task
                    </button>
                  </div>
                  <QueryState
                    pending={templates.isPending}
                    error={templates.error}
                    retry={() => templates.refetch()}
                  >
                    {!templates.data?.items.length ? (
                      <Empty title="No tasks configured" />
                    ) : (
                      <ul className="acc-close-list">
                        {templates.data.items.map((task) => (
                          <li key={task.id}>
                            <div>
                              <strong>{task.label}</strong>
                              <p className="muted">
                                {task.required ? 'Required' : 'Optional'} ·{' '}
                                {task.active ? 'Active' : 'Retired'}
                              </p>
                            </div>
                            <button
                              type="button"
                              className="button secondary small"
                              aria-label={`Edit ${task.label}`}
                              onClick={() => editTask(task)}
                            >
                              Edit
                            </button>
                          </li>
                        ))}
                      </ul>
                    )}
                  </QueryState>
                </section>
              )}
            </div>
          )}
        </QueryState>
      )}
      {form && <FormDialog spec={form} onClose={() => setForm(undefined)} onSuccess={() => {}} />}
    </QueryState>
  );
}
