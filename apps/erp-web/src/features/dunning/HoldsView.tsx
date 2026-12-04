import { useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { Unlock } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, num, text } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { ReasonDialog } from '../receivables/ReasonDialog';
import { Amount } from '../receivables/shared';
import { DUNNERS, DUNNING, levelLabel, useDunningCommand } from './api';

/** Lifts a credit hold with a reason (`POST /dunning/holds/{id}/lift`). */
export function LiftHoldDialog({ hold, onClose }: { hold: Row; onClose: () => void }) {
  const { run } = useDunningCommand();
  return (
    <ReasonDialog
      title={`Lift credit hold · ${text(hold.customer)}`}
      subtitle={`Placed by the ${text(hold.level_name)} letter in ${text(hold.run_number)}`}
      submit="Lift hold"
      hint="For example: overdue balance paid, payment plan agreed. The hold and its lifting stay in the history."
      onClose={onClose}
      run={({ reason }, key) =>
        run(
          `/dunning/holds/${encodeURIComponent(hold.id)}/lift`,
          { reason },
          key,
          'Credit hold lifted successfully.',
        )
      }
    />
  );
}

/**
 * Credit holds placed by dunning letters (`GET /dunning/holds`), with what the customer has overdue now: a hold whose
 * customer has nothing overdue left is ready to lift. Finance and administrators lift a hold with a reason; rows open
 * the customer's dunning history.
 */
export function HoldsView({ onHistory }: { onHistory: (customerId: string) => void }) {
  const { can } = useWorkspace();
  const [all, setAll] = useState(false);
  const [lifting, setLifting] = useState<Row | null>(null);
  const holds = useQuery({
    queryKey: [...DUNNING, 'holds', all],
    queryFn: () => request<{ items: Row[] }>(`/dunning/holds?status=${all ? 'all' : 'active'}`),
    placeholderData: keepPreviousData,
  });
  const rows = holds.data?.items ?? [];
  const actor = can(...DUNNERS);
  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <label className="inv-check">
            <input type="checkbox" checked={all} onChange={(e) => setAll(e.target.checked)} />
            Include lifted holds
          </label>
        </div>
      </div>
      <QueryState pending={holds.isPending} error={holds.error} retry={() => holds.refetch()}>
        {rows.length ? (
          <Table
            rows={rows}
            compact
            label="Credit holds"
            pageSize={rows.length}
            onRow={(r) => onHistory(text(r.customer_id))}
            columns={[
              {
                label: 'Customer',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.customer)}</strong>
                    <span>
                      {levelLabel(r.level_no, r.level_name)} · {text(r.run_number)}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Placed',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{date(r.placed_at)}</span>
                    <span>{text(r.placed_by_name)}</span>
                  </div>
                ),
              },
              {
                label: 'Overdue now',
                render: (r) =>
                  num(r.overdue_amount) > 0 ? (
                    <span className="rcv-overdue">
                      <Amount value={r.overdue_amount} dash={false} />
                    </span>
                  ) : (
                    <span className="dun-clear">Nothing overdue</span>
                  ),
              },
              { label: 'Open balance', render: (r) => <Amount value={r.open_balance} /> },
              {
                label: 'Status',
                render: (r) =>
                  r.lifted_at ? (
                    <div className="cell-stack">
                      <span className="badge gray">
                        <i />
                        lifted {date(r.lifted_at)}
                      </span>
                      <span className="notes-cell">
                        {text(r.lifted_by_name)}: {text(r.lift_reason)}
                      </span>
                    </div>
                  ) : (
                    <span className="badge red">
                      <i />
                      on hold
                    </span>
                  ),
              },
              ...(actor
                ? [
                    {
                      label: '',
                      render: (r: Row) =>
                        r.lifted_at ? null : (
                          <button
                            className="button secondary small"
                            onClick={(e) => {
                              e.stopPropagation();
                              setLifting(r);
                            }}
                          >
                            <Unlock size={13} />
                            Lift
                          </button>
                        ),
                    },
                  ]
                : []),
            ]}
          />
        ) : (
          <Empty
            title={all ? 'No credit hold yet' : 'No customer is on credit hold'}
            body="A dunning level with “place on credit hold” puts the customer on hold when its letter is issued."
          />
        )}
      </QueryState>
      <AnimatePresence>
        {lifting && <LiftHoldDialog key="lift" hold={lifting} onClose={() => setLifting(null)} />}
      </AnimatePresence>
    </>
  );
}
