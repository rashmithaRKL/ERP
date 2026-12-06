import { useState } from 'react';
import { ArrowDownToLine, LoaderCircle, Plus } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, money, text, today } from '../../lib/format';
import { download } from '../admin/api';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { ActionError } from '../quality/shared';
import { addDays, mondayOf, qs, useWorkforce, useWorkforceForm, WORKFORCE, weekLabel } from './api';
import type { Rec } from './api';

const hoursOf = (value: unknown) => `${fmt(value, 2)} h`;

/**
 * Labour cost (ADMIN, FINANCE): hourly rates per employee or grade with effective dates (append-only), and the report
 * of attended vs productive hours × rate by work center and week. A read model only: actual costing and the V51
 * standards are unchanged.
 */
export function LabourCostTab({ blocked }: { blocked?: string }) {
  const form = useWorkforceForm();
  const thisWeek = mondayOf(today());
  const [from, setFrom] = useState(addDays(thisWeek, -28));
  const [to, setTo] = useState(addDays(thisWeek, -7));
  const report = useWorkforce<{ from: string; to: string; items: Row[]; totals: Rec }>(
    `/workforce/labour-cost${qs({ from, to })}`,
    !!from && !!to,
  );
  const rates = useCursorPage([WORKFORCE, 'rates'], '/workforce/rates', {}, 25);
  const grades = ((rates.query.data as { grades?: string[] } | undefined)?.grades ?? []).join(', ');
  const addRate = () =>
    form.open({
      title: 'Add a grade rate',
      description:
        'Employees of the grade cost this much an hour from the date, unless they have a rate of their own.',
      submit: 'Add rate',
      fields: [
        { name: 'grade', label: 'Grade', hint: grades ? `Grades in use: ${grades}` : 'e.g. OP1' },
        { name: 'hourlyRate', label: 'Hourly rate (Rs.)', type: 'number', min: '0', step: '0.01' },
        { name: 'effectiveFrom', label: 'Effective from', type: 'date', defaultValue: today() },
        { name: 'note', label: 'Note', optional: true },
      ],
      url: '/workforce/rates',
      body: (v) => ({
        grade: v.grade.trim().toUpperCase(),
        hourlyRate: v.hourlyRate,
        effectiveFrom: v.effectiveFrom,
        note: v.note,
      }),
    });
  const totals = report.data?.totals;
  return (
    <>
      <div className="wf-toolbar">
        <label className="wf-week">
          From week{' '}
          <input
            type="date"
            value={from}
            onChange={(e) => setFrom(e.target.value && mondayOf(e.target.value))}
          />
        </label>
        <label className="wf-week">
          to week{' '}
          <input type="date" value={to} onChange={(e) => setTo(e.target.value && mondayOf(e.target.value))} />
        </label>
      </div>
      {report.isPending && (
        <div className="server-loading">
          <div className="skeleton" />
        </div>
      )}
      {report.isError && <ActionError message={(report.error as Error).message} />}
      {report.data && (
        <>
          {totals && (
            <div className="summary-strip">
              <div>
                <span>Attended</span>
                <strong>
                  {hoursOf(totals.attended_hours)} · {money(totals.attended_cost)}
                </strong>
              </div>
              <div>
                <span>Productive</span>
                <strong>
                  {hoursOf(totals.productive_hours)} · {money(totals.productive_cost)}
                </strong>
              </div>
              <div>
                <span>Idle cost</span>
                <strong>{money(totals.idle_cost)}</strong>
              </div>
              <div>
                <span>Hours without a rate</span>
                <strong>{hoursOf(totals.unrated_hours)}</strong>
              </div>
            </div>
          )}
          {report.data.items.length ? (
            <Table
              rows={report.data.items}
              compact
              label="Labour cost by work center and week"
              pageSize={20}
              columns={[
                { label: 'Week', render: (r) => weekLabel(text(r.week_start)) },
                {
                  label: 'Work center',
                  render: (r) =>
                    r.machine_code
                      ? `${text(r.machine_code)} · ${text(r.machine_name)}`
                      : text(r.machine_name),
                },
                { label: 'Attended', render: (r) => hoursOf(r.attended_hours) },
                { label: 'Attended cost', render: (r) => money(r.attended_cost) },
                { label: 'Productive', render: (r) => hoursOf(r.productive_hours) },
                { label: 'Productive cost', render: (r) => money(r.productive_cost) },
                {
                  label: 'No rate',
                  render: (r) => (Number(r.unrated_hours) ? hoursOf(r.unrated_hours) : ''),
                },
              ]}
            />
          ) : (
            <Empty
              title="No attendance in these weeks"
              body="Labour cost appears once attendance is recorded."
            />
          )}
        </>
      )}
      <div className="wf-section">
        <div className="wf-actions">
          <h3>Labour cost rates</h3>
          <span className="wf-spacer" />
          <button className="button secondary small" disabled={!!blocked} title={blocked} onClick={addRate}>
            <Plus size={14} /> Grade rate
          </button>
        </div>
        <p className="wf-private">
          Employee rates are added from the employee drawer. Rates are never edited; add a newer one.
        </p>
        <PageState paged={rates}>
          {rates.rows.length ? (
            <Table
              rows={rates.rows}
              compact
              label="Labour cost rates"
              pageSize={Math.max(rates.rows.length, 1)}
              columns={[
                {
                  label: 'For',
                  render: (r) => (r.employee_id ? text(r.employee_name) : `Grade ${text(r.grade)}`),
                },
                { label: 'Hourly rate', render: (r) => money(r.hourly_rate) },
                { label: 'From', render: (r) => date(r.effective_from) },
                { label: 'In force', render: (r) => (r.current ? 'Current' : '') },
                { label: 'Note', render: (r) => text(r.note) },
              ]}
            />
          ) : (
            <Empty
              title="No labour rates yet"
              body="Add a grade rate, or an employee rate from the employee drawer."
            />
          )}
          <PageFooter paged={rates} label="rates" />
        </PageState>
      </div>
    </>
  );
}

/**
 * Payroll preparation (ADMIN, HR, FINANCE): per employee the normal and overtime hours, approved leave days by type
 * and absences for a pay period, and the audited CSV. No statutory deductions are calculated.
 */
export function PayrollTab() {
  const { notify } = useWorkspace();
  const first = `${today().substring(0, 7)}-01`;
  const [from, setFrom] = useState(first);
  const [to, setTo] = useState(today());
  const [exporting, setExporting] = useState(false);
  const [error, setError] = useState('');
  const payroll = useWorkforce<{ label: string; leave_types: Row[]; items: Row[]; totals: Rec }>(
    `/workforce/payroll${qs({ from, to })}`,
    !!from && !!to,
  );
  async function exportCsv() {
    setExporting(true);
    setError('');
    try {
      await download(
        `/workforce/payroll/export${qs({ from, to })}`,
        `payroll-preparation-${from}-to-${to}.csv`,
      );
      notify('Payroll preparation data downloaded.');
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setExporting(false);
    }
  }
  const types = payroll.data?.leave_types ?? [];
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
        <button className="button primary small" disabled={exporting || !payroll.data} onClick={exportCsv}>
          {exporting ? <LoaderCircle className="spin" size={14} /> : <ArrowDownToLine size={14} />} Download
          CSV
        </button>
      </div>
      <p className="wf-note">
        <strong>Payroll preparation data — no statutory deductions calculated.</strong> Overtime follows the
        workspace rules; a week's weekly overtime counts in the period containing its Sunday. Every download
        is audited.
      </p>
      <ActionError message={error} />
      {payroll.isPending && (
        <div className="server-loading">
          <div className="skeleton" />
        </div>
      )}
      {payroll.isError && <ActionError message={(payroll.error as Error).message} />}
      {payroll.data &&
        (payroll.data.items.length ? (
          <Table
            rows={payroll.data.items}
            compact
            label="Payroll preparation"
            pageSize={25}
            columns={[
              {
                label: 'Employee',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.name)}</strong>
                    <span>
                      {text(r.number)} · {text(r.department)}
                    </span>
                  </div>
                ),
              },
              { label: 'Normal', render: (r) => hoursOf(r.normal_hours) },
              { label: 'Overtime', render: (r) => hoursOf(r.overtime_hours) },
              {
                label: 'Leave days',
                render: (r) =>
                  types
                    .map(
                      (t) =>
                        [
                          text(t.code),
                          Number((r.leave_days as unknown as Rec)?.[text(t.code)] ?? 0),
                        ] as const,
                    )
                    .filter(([, days]) => days > 0)
                    .map(([code, days]) => `${code} ${fmt(days, 1)}`)
                    .join(', ') || '—',
              },
              {
                label: 'Absences',
                render: (r) => (Number(r.absence_days) ? `${fmt(r.absence_days, 1)} d` : '—'),
              },
              { label: 'Approved weeks', render: (r) => `${fmt(r.approved_weeks)} of ${fmt(r.weeks)}` },
            ]}
          />
        ) : (
          <Empty
            title="Nothing in this period"
            body="Employees with rostered or attended time appear here."
          />
        ))}
    </>
  );
}
