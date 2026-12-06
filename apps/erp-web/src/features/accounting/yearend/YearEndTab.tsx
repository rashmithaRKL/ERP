import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Link } from 'react-router-dom';
import { useUrlParams } from '../../../app/urlState';
import { useStateData, useWorkspace } from '../../../app/workspace';
import { Empty, Table } from '../../../components';
import type { Row } from '../../../lib/api';
import { fmt, text } from '../../../lib/format';
import { dateTime } from '../../admin/api';
import { QueryState } from '../../inventory/shared';
import { writeBlock } from '../../subscription/subscription';
import { EntryDialog } from '../EntryDialog';
import { statementDate } from '../StatementTabs';
import { AnnualStatementsView } from './AnnualStatementsView';
import { CashFlowCategoriesView } from './CashFlowCategoriesView';
import { ClosingLines } from './ClosingLines';
import { YearActionDrawer } from './YearActionDrawer';
import type { YearAction } from './YearActionDrawer';
import {
  CLOSING_STATUS_LABELS,
  endedAgo,
  exact,
  usePreview,
  useYear,
  useYears,
  YEAR_STATUS_LABELS,
  yearTone,
} from './api';
import type { FiscalYear, YearDetail } from './api';
import '../statements.css';
import './yearend.css';

const VIEWS = [
  { value: 'close', label: 'Close' },
  { value: 'statements', label: 'Annual statements' },
  { value: 'cash-flow', label: 'Cash-flow categories' },
] as const;
type View = (typeof VIEWS)[number]['value'];
const checkTone = { OK: 'green', BLOCKING: 'red' };

/**
 * Accounting → Year-end (V49, FINANCE and ADMIN): fiscal years with their status, the close checklist, the closing
 * journal (prepare, independent approval, cancel; reopen by an administrator), annual statements with the previous
 * year beside them and the cash-flow category of each balance-sheet account (`?tab=year-end&year=<key>&yearView=
 * close|statements|cash-flow`).
 */
export function YearEndTab() {
  const { user } = useWorkspace();
  const state = useStateData();
  const blocked = writeBlock(state.licence, user.entitlements);
  const [params, update] = useUrlParams();
  const years = useYears();
  const items = years.data?.items ?? [];
  const requested = Number(params.get('year'));
  const selected = items.find((y) => y.key === requested) ?? items.find((y) => y.overdue) ?? items[0];
  const view: View = VIEWS.some((v) => v.value === params.get('yearView'))
    ? (params.get('yearView') as View)
    : 'close';

  return (
    <QueryState pending={years.isPending} error={years.error} retry={() => years.refetch()}>
      <div className="inv-toolbar">
        <div className="inv-filters">
          {view === 'close' && (
            <label className="inv-date">
              Fiscal year
              <select
                value={selected?.key ?? ''}
                onChange={(e) => update({ year: e.target.value })}
                disabled={!items.length}
              >
                {items.map((y) => (
                  <option key={y.key} value={y.key}>
                    {y.label} · {YEAR_STATUS_LABELS[y.status]}
                  </option>
                ))}
              </select>
            </label>
          )}
          <div className="ye-views" role="group" aria-label="Year-end views">
            {VIEWS.map((v) => (
              <button
                key={v.value}
                type="button"
                className={`button small ${view === v.value ? 'primary' : 'secondary'}`}
                aria-pressed={view === v.value}
                onClick={() => update({ yearView: v.value === 'close' ? null : v.value })}
              >
                {v.label}
              </button>
            ))}
          </div>
        </div>
      </div>
      {years.data && (
        <p className="muted ye-settings">
          Fiscal years start in {years.data.settings.startMonthName}.{' '}
          {years.data.settings.changeable
            ? 'Change the start month in Administration → Accounting periods.'
            : `The start month is fixed while fiscal year ${years.data.settings.lockedBy} is closed or being closed.`}
        </p>
      )}
      {!selected ? (
        <Empty title="No fiscal years" body="Fiscal years appear once the ledger has postings." />
      ) : view === 'statements' ? (
        <AnnualStatementsView year={selected} years={items} onYear={(key) => update({ year: String(key) })} />
      ) : view === 'cash-flow' ? (
        <CashFlowCategoriesView blocked={blocked} />
      ) : (
        <>
          <YearList items={items} selected={selected.key} onSelect={(key) => update({ year: String(key) })} />
          <YearClose key={selected.key} year={selected} blocked={blocked} />
        </>
      )}
    </QueryState>
  );
}

function YearList({
  items,
  selected,
  onSelect,
}: {
  items: FiscalYear[];
  selected: number;
  onSelect: (key: number) => void;
}) {
  const rows: Row[] = items.map((y) => ({
    id: String(y.key),
    key: y.key,
    label: y.label,
    start: y.start,
    end: y.end,
    status: y.status,
    entries: y.entries,
    overdue: y.overdue,
    daysSinceEnd: y.daysSinceEnd,
    current: y.current,
    closedAt: y.closedAt,
    closedBy: y.closedBy,
  }));
  return (
    <section className="ye-years" aria-label="Fiscal years">
      <Table
        label="Fiscal years"
        rows={rows}
        compact
        pageSize={Math.max(rows.length, 1)}
        onRow={(r) => onSelect(Number(r.key))}
        columns={[
          {
            label: 'Fiscal year',
            render: (r) => (
              <div className="cell-stack">
                <strong>{text(r.label)}</strong>
                <span>
                  {statementDate(text(r.start))} – {statementDate(text(r.end))}
                </span>
              </div>
            ),
          },
          {
            label: 'Status',
            render: (r) => (
              <span className="ye-badges">
                <span className={`badge ${yearTone(r.status)}`}>
                  {YEAR_STATUS_LABELS[r.status as FiscalYear['status']]}
                </span>
                {r.overdue && <span className="badge red">Overdue</span>}
                {Number(r.key) === selected && <span className="badge blue">Selected</span>}
              </span>
            ),
          },
          {
            label: 'Year end',
            render: (r) => (r.current ? 'Current year' : endedAgo(r.daysSinceEnd as number | null)),
          },
          { label: 'Postings', render: (r) => fmt(r.entries) },
          {
            label: 'Closed',
            render: (r) =>
              r.closedAt ? (
                <div className="cell-stack">
                  <strong>{text(r.closedBy) || '—'}</strong>
                  <span>{dateTime(r.closedAt)}</span>
                </div>
              ) : (
                '—'
              ),
          },
        ]}
      />
    </section>
  );
}

function YearClose({ year, blocked }: { year: FiscalYear; blocked?: string }) {
  const { can } = useWorkspace();
  const admin = can();
  const detail = useYear(year.key);
  const data = detail.data;
  const preview = usePreview(year.key, !!data);
  const [action, setAction] = useState<YearAction>();
  const [entry, setEntry] = useState<string>();
  const [, update] = useUrlParams();
  return (
    <QueryState pending={detail.isPending} error={detail.error} retry={() => detail.refetch()}>
      {data && (
        <div className="acc-close-content">
          <div className="acc-close-heading ye-heading">
            <h3>
              Fiscal year {data.label} · {statementDate(data.start)} – {statementDate(data.end)}
            </h3>
            <span className={`badge ${yearTone(data.status)}`}>{YEAR_STATUS_LABELS[data.status]}</span>
          </div>
          <YearStatusNote data={data} />
          <Actions data={data} admin={admin} blocked={blocked} onAction={setAction} />
          {data.reasons.length > 0 && data.status !== 'CLOSED' && (
            <div id="year-close-reasons" className="acc-close-reasons">
              <strong>Close unavailable</strong>
              <ul>
                {data.reasons.map((reason) => (
                  <li key={reason}>{reason}</li>
                ))}
              </ul>
            </div>
          )}
          <section>
            <h3>Close checklist</h3>
            <p className="muted">
              {data.summary.ok} of {data.summary.total} passed · {data.summary.blocking} blocking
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
                      {check.status === 'OK' ? 'Pass' : 'Fail'}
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
            <h3>Closing journal</h3>
            <ClosingLines query={preview} />
          </section>
          {data.history.length > 0 && (
            <section>
              <h3>Closing journals of this year</h3>
              <ul className="acc-close-list">
                {data.history.map((c) => (
                  <li key={c.id}>
                    <div>
                      <strong>{c.number}</strong>
                      <p className="muted">
                        Prepared by {c.prepared_by_name} · {dateTime(c.prepared_at)}
                        {c.approved_at &&
                          ` · approved by ${text(c.approved_by_name)} · ${dateTime(c.approved_at)}`}
                      </p>
                      {c.cancelled_at && (
                        <p className="muted">
                          Cancelled by {text(c.cancelled_by_name)} · {dateTime(c.cancelled_at)} ·{' '}
                          {text(c.cancel_reason)}
                        </p>
                      )}
                      {c.reversed_at && (
                        <p className="muted">
                          Reversed by {text(c.reversed_by_name)} · {dateTime(c.reversed_at)} ·{' '}
                          {text(c.reversal_reason)}
                        </p>
                      )}
                      {c.note && <p>{c.note}</p>}
                    </div>
                    <div>
                      <span className="badge gray">{CLOSING_STATUS_LABELS[c.status] ?? c.status}</span>
                      <span className="muted">
                        {Number(c.profit) < 0 ? 'Loss' : 'Profit'} {exact(Math.abs(Number(c.profit)))}
                      </span>
                      {c.entry_id && (
                        <button
                          type="button"
                          className="acc-statement-link"
                          onClick={() => setEntry(c.entry_id ?? undefined)}
                        >
                          Open entry {text(c.entry_reference)}
                        </button>
                      )}
                    </div>
                  </li>
                ))}
              </ul>
            </section>
          )}
        </div>
      )}
      <AnimatePresence>
        {action && data && (
          <YearActionDrawer
            key={action}
            action={action}
            year={data}
            blocked={blocked}
            onClose={() => setAction(undefined)}
          />
        )}
        {entry && (
          <EntryDialog
            key={entry}
            id={entry}
            onClose={() => setEntry(undefined)}
            onOpenJournal={(id) => {
              setEntry(undefined);
              update({ journal: id });
            }}
          />
        )}
      </AnimatePresence>
    </QueryState>
  );
}

function YearStatusNote({ data }: { data: YearDetail }) {
  if (data.status === 'CLOSED')
    return (
      <p className="muted">
        Closed {dateTime(data.closedAt)} by {text(data.closedBy)}. Nothing dated in this year can be posted.
      </p>
    );
  if (data.status === 'REOPENED')
    return (
      <p className="muted">
        Reopened {dateTime(data.reopenedAt)} by {text(data.reopenedBy)} · {text(data.reopenReason)}. Prepare a
        new closing journal to close it again.
      </p>
    );
  if (data.status === 'CLOSING' && data.closing)
    return (
      <p className="muted">
        Closing journal {data.closing.number} was prepared by {data.closing.prepared_by_name} and awaits
        approval by another finance user.
      </p>
    );
  return (
    <p className="muted">Draft — year not closed. Statements of this year are drafts until it closes.</p>
  );
}

function Actions({
  data,
  admin,
  blocked,
  onAction,
}: {
  data: YearDetail;
  admin: boolean;
  blocked?: string;
  onAction: (action: YearAction) => void;
}) {
  const a = data.actions;
  const buttons: {
    action: YearAction;
    label: string;
    enabled: boolean;
    why: string | null;
    show: boolean;
  }[] = [
    {
      action: 'prepare',
      label: 'Prepare closing journal',
      enabled: a.canPrepare,
      why: a.prepareBlocked,
      show: data.status === 'OPEN' || data.status === 'REOPENED',
    },
    {
      action: 'approve',
      label: 'Approve and close',
      enabled: a.canApprove,
      why: a.approveBlocked,
      show: data.status === 'CLOSING',
    },
    {
      action: 'cancel',
      label: 'Cancel closing journal',
      enabled: a.canCancel,
      why: null,
      show: data.status === 'CLOSING',
    },
    {
      action: 'reopen',
      label: 'Reopen year',
      enabled: a.canReopen,
      why: a.reopenBlocked,
      show: admin && data.status === 'CLOSED',
    },
  ];
  const shown = buttons.filter((b) => b.show);
  if (!shown.length) return null;
  return (
    <div className="ye-actions">
      {shown.map((b) => {
        const why = blocked ?? (b.enabled ? null : b.why);
        const hint = why ? `ye-why-${b.action}` : undefined;
        return (
          <div key={b.action} className="ye-action">
            <button
              type="button"
              className={`button small ${b.action === 'prepare' || b.action === 'approve' ? 'primary' : 'secondary'}`}
              disabled={!b.enabled || !!blocked}
              aria-describedby={hint}
              onClick={() => onAction(b.action)}
            >
              {b.label}
            </button>
            {why && (
              <span id={hint} className="muted">
                {why}
              </span>
            )}
          </div>
        );
      })}
    </div>
  );
}
