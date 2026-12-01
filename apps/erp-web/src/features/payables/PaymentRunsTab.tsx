import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ListChecks } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { date, money, num, text } from '../../lib/format';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { METHOD_LABELS, PAYABLES, POST_ROLES } from './api';
import { PaymentRunDialog } from './PaymentRunDialog';

/** Payment runs (`GET /payables/payment-runs`), newest first; rows open the run drawer. */
export function PaymentRunsTab({ onOpen }: { onOpen: (id: string) => void }) {
  const { can } = useWorkspace();
  const [creating, setCreating] = useState(false);
  const paged = useCursorPage([PAYABLES, 'runs'], '/payables/payment-runs', {}, 25);
  const finance = can(...POST_ROLES);
  return (
    <>
      <div className="inv-toolbar">
        <p className="muted inv-small">
          A run pays every open invoice due by a date in one step: one draft payment per supplier.
        </p>
        {finance && (
          <div className="inv-actions">
            <button className="button primary small" onClick={() => setCreating(true)}>
              <ListChecks size={14} />
              New payment run
            </button>
          </div>
        )}
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Payment runs"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Run',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>
                      Due by {date(r.due_by)}
                      {r.supplier ? ` · ${text(r.supplier)} only` : ''}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Payment',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{date(r.payment_date)}</span>
                    <span>
                      {METHOD_LABELS[text(r.method)] ?? text(r.method)} from {text(r.settlement_account)}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Payments',
                render: (r) => (
                  <div className="cell-stack">
                    <span>
                      {text(r.payment_count)} {num(r.payment_count) === 1 ? 'payment' : 'payments'}
                    </span>
                    <span>
                      {text(r.posted)} posted{num(r.pending) ? ` · ${text(r.pending)} to approve` : ''}
                    </span>
                  </div>
                ),
              },
              {
                label: 'By',
                render: (r) => text(r.created_by_name),
              },
              { label: 'Total', render: (r) => <span className="acc-amount">{money(r.total)}</span> },
            ]}
          />
        ) : (
          <Empty
            title="No payment runs yet"
            body={finance ? 'Start a run to pay everything due by a date in one step.' : ''}
          />
        )}
        <PageFooter paged={paged} label="runs" />
      </PageState>
      <AnimatePresence>
        {creating && <PaymentRunDialog key="new" onClose={() => setCreating(false)} onSaved={onOpen} />}
      </AnimatePresence>
    </>
  );
}
