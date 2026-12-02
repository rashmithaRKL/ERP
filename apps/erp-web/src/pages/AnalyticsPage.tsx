import { useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ClipboardCheck, Factory, LoaderCircle, ShoppingCart, Truck } from 'lucide-react';
import { motion } from 'motion/react';
import { useUrlParams } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel, Stat } from '../components';
import { OperationsTrend } from '../features/analytics/OperationsTrend';
import {
  displayBusinessDate,
  loadOperations,
  readOperationsRange,
  validOperationsRange,
} from '../features/analytics/operations';
import type { DateRange } from '../features/analytics/operations';
import { businessDay } from '../features/performance/format';
import type { User } from '../lib/api';
import { fmt } from '../lib/format';
import { stagger } from '../motion/motion';
import '../features/analytics/operations.css';

function OperationsAnalytics({ user }: { user: User }) {
  const [params, update] = useUrlParams();
  const today = businessDay();
  const range = readOperationsRange(params, { from: businessDay(-13), to: today });
  const rangeKey = `${range.from}/${range.to}`;
  const [editing, setEditing] = useState<{ rangeKey: string; draft: DateRange; error?: string }>();
  const currentEdit = editing?.rangeKey === rangeKey ? editing : undefined;
  const draft = currentEdit?.draft ?? range;
  const report = useQuery({
    queryKey: ['analytics', 'operations', user.tenant.id, user.id, user.role, range],
    queryFn: () => loadOperations(range),
  });

  function applyRange(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!validOperationsRange(draft, today)) {
      setEditing({ rangeKey, draft, error: 'Choose a range of up to 366 days ending today or earlier.' });
      return;
    }
    update(draft);
    setEditing(undefined);
  }

  const data = report.data;
  const counts = data?.totals;
  const activity = counts && Object.values(counts).some((value) => value > 0);
  return (
    <div className="analytics-page">
      <Panel title="Reporting dates" subtitle="Asia/Colombo business dates. Choose up to 366 days.">
        <form className="analytics-dates" onSubmit={applyRange}>
          <label className="field">
            <span>From</span>
            <input
              type="date"
              required
              min="0001-01-01"
              max={draft.to || today}
              value={draft.from}
              onChange={(event) => setEditing({ rangeKey, draft: { ...draft, from: event.target.value } })}
            />
          </label>
          <label className="field">
            <span>To</span>
            <input
              type="date"
              required
              min={draft.from || '0001-01-01'}
              max={today}
              value={draft.to}
              onChange={(event) => setEditing({ rangeKey, draft: { ...draft, to: event.target.value } })}
            />
          </label>
          <button type="submit" className="button primary">
            Apply dates
          </button>
          {currentEdit?.error && (
            <div className="form-error" role="alert">
              {currentEdit.error}
            </div>
          )}
        </form>
      </Panel>
      {report.isPending && (
        <Panel>
          <div className="analytics-status" role="status">
            <LoaderCircle size={18} className="spin" aria-hidden="true" /> Loading operations activity…
          </div>
        </Panel>
      )}
      {report.isError && (
        <Panel title="Operations activity could not load">
          <div className="analytics-status" role="alert">
            <span>{report.error.message}</span>
            <button className="button secondary" onClick={() => void report.refetch()}>
              Try again
            </button>
          </div>
        </Panel>
      )}
      {data && counts && !report.isError && (
        <>
          <p className="analytics-window" role="status">
            {displayBusinessDate(data.from)} – {displayBusinessDate(data.to)}
            {data.to === today ? ' · Today so far' : ''}
          </p>
          <motion.div
            className="stats-grid analytics-stats"
            variants={stagger}
            initial="hidden"
            animate="visible"
          >
            <Stat
              label="Sales orders created"
              value={fmt(counts.salesOrders)}
              icon={ShoppingCart}
              note="All statuses"
            />
            <Stat
              label="Production postings"
              value={fmt(counts.productionPostings)}
              icon={Factory}
              note="Posted production records"
            />
            <Stat
              label="Delivery lines posted"
              value={fmt(counts.deliveryLines)}
              icon={Truck}
              note="One count per posted line and lot"
            />
            <Stat
              label="Inspection decisions"
              value={fmt(counts.inspectionsPassed + counts.inspectionsFailed)}
              icon={ClipboardCheck}
              note={`${fmt(counts.inspectionsPassed)} passed · ${fmt(counts.inspectionsFailed)} failed`}
            />
          </motion.div>
          {activity ? (
            <OperationsTrend report={data} />
          ) : (
            <Panel>
              <Empty
                title="No activity in this range"
                body="Choose other dates to review recorded activity."
              />
            </Panel>
          )}
        </>
      )}
    </div>
  );
}

export default function AnalyticsPage() {
  const { can, user } = useWorkspace();
  if (!can('PLANNER'))
    return (
      <Empty title="Operations analytics requires planner access" body="Ask an administrator for access." />
    );
  return <OperationsAnalytics key={user.id} user={user} />;
}
