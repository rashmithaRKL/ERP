import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Ban, FileText, Unlock } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { overdueText } from '../receivables/api';
import { Amount, Stats } from '../receivables/shared';
import { DUNNERS, levelLabel, useCustomerDunning } from './api';
import { BlockDialog, DisputeDialog } from './ExclusionDialogs';
import { EndBlockDialog, ResolveDisputeDialog, RowButton } from './ExclusionsView';
import { LiftHoldDialog } from './HoldsView';

type Dialog = { kind: 'lift' | 'end' | 'resolve' | 'dispute'; row: Row } | { kind: 'block' } | null;

/**
 * A customer's dunning history (`GET /dunning/customers/{id}`): the active credit hold and dunning block, the open
 * invoices with the level each has reached and any dispute, every letter sent and the hold and block history. Finance
 * and administrators lift the hold, block or unblock dunning and open or resolve disputes; invoices open the invoice
 * drawer and letters their run.
 */
export function CustomerDunningDrawer({
  customerId,
  onClose,
  onRun,
  onInvoice,
  onStatement,
}: {
  customerId: string;
  onClose: () => void;
  onRun: (runId: string) => void;
  onInvoice: (invoiceId: string) => void;
  onStatement: (customerId: string) => void;
}) {
  const { can } = useWorkspace();
  const actor = can(...DUNNERS);
  const query = useCustomerDunning(customerId);
  const [dialog, setDialog] = useState<Dialog>(null);
  const d = query.data;
  const c = d?.customer;
  const overdue = (d?.invoices ?? []).filter((i) => num(i.days_overdue) > 0);
  const overdueTotal = overdue.reduce((sum, i) => sum + num(i.open_amount), 0);
  const close = () => setDialog(null);
  return (
    <Overlay
      title={c ? `Dunning · ${text(c.name)}` : 'Dunning history'}
      subtitle="Letters sent, the level of each open invoice, credit holds, blocks and disputes"
      onClose={onClose}
      drawer
      wide
    >
      <div className="drawer-body">
        <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
          {d && c && (
            <>
              <div className="detail-product">
                <div>
                  <h2>{text(c.name)}</h2>
                  <p>
                    {c.email ? text(c.email) : 'No email address'}
                    {c.active === false ? ' · inactive' : ''}
                  </p>
                </div>
              </div>
              <Stats
                items={[
                  ['Overdue now', money(overdueTotal), overdueTotal > 0 ? 'rcv-overdue' : undefined],
                  ['Overdue invoices', fmt(overdue.length)],
                  ['Letters sent', fmt(d.letters.length)],
                  ['Credit hold', d.hold ? 'On hold' : 'No', d.hold ? 'rcv-overdue' : undefined],
                ]}
              />
              {d.hold && (
                <div className="dun-notice danger" role="note">
                  <p>
                    <strong>On credit hold</strong> since {date(d.hold.placed_at)}: the{' '}
                    {text(d.hold.level_name)} letter in {text(d.hold.run_number)}. Sales orders show a
                    warning; nothing is blocked.
                  </p>
                  {actor && (
                    <button
                      className="button secondary small"
                      onClick={() => setDialog({ kind: 'lift', row: d.hold! })}
                    >
                      <Unlock size={13} />
                      Lift hold
                    </button>
                  )}
                </div>
              )}
              {d.block ? (
                <div className="dun-notice" role="note">
                  <p>
                    <strong>Dunning blocked</strong> until {date(d.block.until_date)}: {text(d.block.reason)}
                  </p>
                  {actor && (
                    <button
                      className="button secondary small"
                      onClick={() => setDialog({ kind: 'end', row: d.block! })}
                    >
                      End block
                    </button>
                  )}
                </div>
              ) : null}
              <h3 className="dun-heading">Open invoices</h3>
              {d.invoices.length ? (
                <Table
                  rows={d.invoices}
                  compact
                  label="Open invoices with their dunning level"
                  pageSize={d.invoices.length}
                  onRow={(r) => onInvoice(r.id)}
                  columns={[
                    {
                      label: 'Invoice',
                      render: (r) => (
                        <div className="cell-stack">
                          <strong>{text(r.number)}</strong>
                          <span className={num(r.days_overdue) > 0 ? 'rcv-overdue' : undefined}>
                            {num(r.days_overdue) > 0
                              ? overdueText(r.days_overdue)
                              : `Due ${date(r.due_date)}`}
                          </span>
                        </div>
                      ),
                    },
                    { label: 'Open', render: (r) => <Amount value={r.open_amount} /> },
                    {
                      label: 'Level reached',
                      render: (r) => (num(r.level_no) ? `L${text(r.level_no)}` : '—'),
                    },
                    {
                      label: 'Dispute',
                      render: (r) =>
                        r.dispute_id ? (
                          <div className="cell-stack">
                            <span className="badge amber">
                              <i />
                              disputed
                            </span>
                            <span className="notes-cell">{text(r.dispute_note)}</span>
                          </div>
                        ) : (
                          <span className="muted">—</span>
                        ),
                    },
                    ...(actor
                      ? [
                          {
                            label: '',
                            render: (r: Row) =>
                              r.dispute_id ? (
                                <RowButton
                                  label="Resolve"
                                  onClick={() =>
                                    setDialog({
                                      kind: 'resolve',
                                      row: { ...r, id: text(r.dispute_id), note: r.dispute_note },
                                    })
                                  }
                                />
                              ) : (
                                <RowButton
                                  label="Dispute"
                                  onClick={() => setDialog({ kind: 'dispute', row: r })}
                                />
                              ),
                          },
                        ]
                      : []),
                  ]}
                />
              ) : (
                <p className="muted inv-small">No open invoice.</p>
              )}
              <h3 className="dun-heading">Letters</h3>
              {d.letters.length ? (
                <Table
                  rows={d.letters}
                  compact
                  label="Dunning letters sent to this customer"
                  pageSize={d.letters.length}
                  onRow={(r) => onRun(text(r.run_id))}
                  columns={[
                    {
                      label: 'Run',
                      render: (r) => (
                        <div className="cell-stack">
                          <strong>{text(r.run_number)}</strong>
                          <span>
                            As of {date(r.as_of)} · {text(r.created_by_name)}
                          </span>
                        </div>
                      ),
                    },
                    { label: 'Level', render: (r) => levelLabel(r.level_no, r.level_name) },
                    { label: 'Invoices', render: (r) => fmt(r.invoice_count) },
                    { label: 'Total', render: (r) => <Amount value={r.total_amount} dash={false} /> },
                    {
                      label: 'Credit hold',
                      render: (r) =>
                        r.hold_placed ? (
                          <span className="badge red">
                            <i />
                            placed
                          </span>
                        ) : (
                          <span className="muted">—</span>
                        ),
                    },
                  ]}
                />
              ) : (
                <Empty title="No letter yet" body="This customer has not been sent a dunning letter." />
              )}
              {d.holds.length > 0 && (
                <>
                  <h3 className="dun-heading">Credit hold history</h3>
                  <ul className="dun-list">
                    {d.holds.map((h) => (
                      <li key={h.id}>
                        <strong>{date(h.placed_at)}</strong> placed by the {text(h.level_name)} letter in{' '}
                        {text(h.run_number)}
                        {h.lifted_at
                          ? ` · lifted ${date(h.lifted_at)} by ${text(h.lifted_by_name)}: ${text(h.lift_reason)}`
                          : ' · active'}
                      </li>
                    ))}
                  </ul>
                </>
              )}
              {d.blocks.length > 0 && (
                <>
                  <h3 className="dun-heading">Block history</h3>
                  <ul className="dun-list">
                    {d.blocks.map((b) => (
                      <li key={b.id}>
                        <strong>{date(b.created_at)}</strong> until {date(b.until_date)} by{' '}
                        {text(b.created_by_name)}: {text(b.reason)}
                        {b.ended_at
                          ? ` · ended ${date(b.ended_at)} by ${text(b.ended_by_name)}: ${text(b.end_reason)}`
                          : b.active
                            ? ' · active'
                            : ' · expired'}
                      </li>
                    ))}
                  </ul>
                </>
              )}
            </>
          )}
        </QueryState>
      </div>
      {c && (
        <div className="dialog-footer detail-footer">
          <button className="button secondary" onClick={() => onStatement(customerId)}>
            <FileText size={15} />
            Statement
          </button>
          <span className="grow" />
          {actor && !d?.block && (
            <button className="button secondary" onClick={() => setDialog({ kind: 'block' })}>
              <Ban size={15} />
              Block dunning
            </button>
          )}
        </div>
      )}
      <AnimatePresence>
        {dialog?.kind === 'lift' && <LiftHoldDialog key="lift" hold={dialog.row} onClose={close} />}
        {dialog?.kind === 'end' && <EndBlockDialog key="end" block={dialog.row} onClose={close} />}
        {dialog?.kind === 'resolve' && (
          <ResolveDisputeDialog key="resolve" dispute={dialog.row} onClose={close} />
        )}
        {dialog?.kind === 'dispute' && (
          <DisputeDialog
            key="dispute"
            invoice={{ id: dialog.row.id, number: text(dialog.row.number), customer: text(c?.name) }}
            onClose={close}
          />
        )}
        {dialog?.kind === 'block' && <BlockDialog key="block" customerId={customerId} onClose={close} />}
      </AnimatePresence>
    </Overlay>
  );
}
