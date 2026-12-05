import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { date, fmt, num, text } from '../../lib/format';
import { dateTime } from '../admin/api';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { Amount } from '../receivables/shared';
import { DUNNERS, DUNNING } from './api';

/** Issued dunning runs, newest first (`GET /dunning/runs`, server paged); rows open the run with its letters. */
export function RunsView({ onRun }: { onRun: (id: string) => void }) {
  const { can } = useWorkspace();
  const paged = useCursorPage([...DUNNING, 'runs'], '/dunning/runs', {}, 25);
  return (
    <PageState paged={paged}>
      {paged.rows.length ? (
        <Table
          rows={paged.rows}
          compact
          label="Dunning runs"
          pageSize={Math.max(paged.rows.length, 1)}
          onRow={(r) => onRun(r.id)}
          columns={[
            {
              label: 'Run',
              render: (r) => (
                <div className="cell-stack">
                  <strong>{text(r.number)}</strong>
                  <span>
                    {text(r.created_by_name)} · {dateTime(r.created_at)}
                  </span>
                </div>
              ),
            },
            { label: 'As of', render: (r) => date(r.as_of) },
            { label: 'Letters', render: (r) => fmt(r.letter_count) },
            { label: 'Overdue total', render: (r) => <Amount value={r.total_amount} dash={false} /> },
            {
              label: 'Credit holds',
              render: (r) =>
                num(r.holds_placed) ? (
                  <span className="badge red">
                    <i />
                    {fmt(r.holds_placed)} placed
                  </span>
                ) : (
                  <span className="muted">—</span>
                ),
            },
            { label: 'Notes', render: (r) => <span className="notes-cell">{text(r.notes) || '—'}</span> },
          ]}
        />
      ) : (
        <Empty
          title="No dunning run yet"
          body={
            can(...DUNNERS)
              ? 'Preview the customers due now and issue the first run.'
              : 'Finance issues dunning runs; each run and its letters appear here.'
          }
        />
      )}
      <PageFooter paged={paged} label="runs" />
    </PageState>
  );
}
