import { useState } from 'react';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { Ban, MessageSquareWarning } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, text } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { ReasonDialog } from '../receivables/ReasonDialog';
import { Amount } from '../receivables/shared';
import { DUNNERS, DUNNING, useDunningCommand } from './api';
import { BlockDialog, DisputeDialog } from './ExclusionDialogs';

/** Ends a dunning block early with a reason (`POST /dunning/blocks/{id}/end`). */
export function EndBlockDialog({ block, onClose }: { block: Row; onClose: () => void }) {
  const { run } = useDunningCommand();
  return (
    <ReasonDialog
      title={`End dunning block · ${text(block.customer)}`}
      subtitle={`Blocked until ${date(block.until_date)}`}
      submit="End block"
      hint="The customer is included in the next dunning run."
      onClose={onClose}
      run={({ reason }, key) =>
        run(
          `/dunning/blocks/${encodeURIComponent(block.id)}/end`,
          { reason },
          key,
          'Dunning block ended successfully.',
        )
      }
    />
  );
}

/** Resolves an invoice dispute with a resolution (`POST /dunning/disputes/{id}/resolve`). */
export function ResolveDisputeDialog({ dispute, onClose }: { dispute: Row; onClose: () => void }) {
  const { run } = useDunningCommand();
  return (
    <ReasonDialog
      title={`Resolve dispute · ${text(dispute.number)}`}
      subtitle={text(dispute.note)}
      submit="Resolve dispute"
      hint="How it was settled, for example: credit note issued, delivery note received. The invoice is dunned again while it stays overdue."
      onClose={onClose}
      run={({ reason }, key) =>
        run(
          `/dunning/disputes/${encodeURIComponent(dispute.id)}/resolve`,
          { reason },
          key,
          'Invoice dispute resolved successfully.',
        )
      }
    />
  );
}

/** An action button inside a clickable table row (the click does not open the row). */
export function RowButton({ label, onClick }: { label: string; onClick: () => void }) {
  return (
    <button
      className="button secondary small"
      onClick={(e) => {
        e.stopPropagation();
        onClick();
      }}
    >
      {label}
    </button>
  );
}

/**
 * Dunning blocks (a customer left out of runs until a date) and invoice disputes (one invoice left out until it is
 * resolved): `GET /dunning/blocks` and `GET /dunning/disputes`, active or all. Finance and administrators add, end and
 * resolve them; rows open the customer's dunning history.
 */
export function ExclusionsView({ onHistory }: { onHistory: (customerId: string) => void }) {
  const { can } = useWorkspace();
  const actor = can(...DUNNERS);
  const [allBlocks, setAllBlocks] = useState(false);
  const [allDisputes, setAllDisputes] = useState(false);
  const [dialog, setDialog] = useState<
    { kind: 'block' } | { kind: 'dispute' } | { kind: 'end'; row: Row } | { kind: 'resolve'; row: Row } | null
  >(null);
  const blocks = useQuery({
    queryKey: [...DUNNING, 'blocks', allBlocks],
    queryFn: () => request<{ items: Row[] }>(`/dunning/blocks?status=${allBlocks ? 'all' : 'active'}`),
    placeholderData: keepPreviousData,
  });
  const disputes = useQuery({
    queryKey: [...DUNNING, 'disputes', allDisputes],
    queryFn: () => request<{ items: Row[] }>(`/dunning/disputes?status=${allDisputes ? 'all' : 'active'}`),
    placeholderData: keepPreviousData,
  });
  const blockRows = blocks.data?.items ?? [];
  const disputeRows = disputes.data?.items ?? [];
  const close = () => setDialog(null);
  return (
    <>
      <div className="dun-section-head">
        <h3>
          <Ban size={15} />
          Dunning blocks{blockRows.length ? ` (${fmt(blockRows.length)})` : ''}
        </h3>
        <div className="inv-filters">
          <label className="inv-check">
            <input type="checkbox" checked={allBlocks} onChange={(e) => setAllBlocks(e.target.checked)} />
            Include ended
          </label>
          {actor && (
            <button className="button primary small" onClick={() => setDialog({ kind: 'block' })}>
              Block a customer
            </button>
          )}
        </div>
      </div>
      <div className="dun-section">
        <QueryState pending={blocks.isPending} error={blocks.error} retry={() => blocks.refetch()}>
          {blockRows.length ? (
            <Table
              rows={blockRows}
              compact
              label="Dunning blocks"
              pageSize={blockRows.length}
              onRow={(r) => onHistory(text(r.customer_id))}
              columns={[
                {
                  label: 'Customer',
                  render: (r) => (
                    <div className="cell-stack">
                      <strong>{text(r.customer)}</strong>
                      <span>Until {date(r.until_date)}</span>
                    </div>
                  ),
                },
                { label: 'Reason', render: (r) => <span className="notes-cell">{text(r.reason)}</span> },
                {
                  label: 'Added',
                  render: (r) => (
                    <div className="cell-stack">
                      <span>{date(r.created_at)}</span>
                      <span>{text(r.created_by_name)}</span>
                    </div>
                  ),
                },
                {
                  label: 'Status',
                  render: (r) =>
                    r.active ? (
                      <span className="badge violet">
                        <i />
                        active
                      </span>
                    ) : (
                      <div className="cell-stack">
                        <span className="badge gray">
                          <i />
                          {r.ended_at ? `ended ${date(r.ended_at)}` : 'expired'}
                        </span>
                        {r.ended_at ? (
                          <span className="notes-cell">
                            {text(r.ended_by_name)}: {text(r.end_reason)}
                          </span>
                        ) : null}
                      </div>
                    ),
                },
                ...(actor
                  ? [
                      {
                        label: '',
                        render: (r: Row) =>
                          r.active ? (
                            <RowButton label="End" onClick={() => setDialog({ kind: 'end', row: r })} />
                          ) : null,
                      },
                    ]
                  : []),
              ]}
            />
          ) : (
            <Empty
              title={allBlocks ? 'No dunning block yet' : 'No active dunning block'}
              body="Block a customer to leave it out of dunning runs until a date, for example while a payment plan runs."
            />
          )}
        </QueryState>
      </div>
      <div className="dun-section-head">
        <h3>
          <MessageSquareWarning size={15} />
          Invoice disputes{disputeRows.length ? ` (${fmt(disputeRows.length)})` : ''}
        </h3>
        <div className="inv-filters">
          <label className="inv-check">
            <input type="checkbox" checked={allDisputes} onChange={(e) => setAllDisputes(e.target.checked)} />
            Include resolved
          </label>
          {actor && (
            <button className="button primary small" onClick={() => setDialog({ kind: 'dispute' })}>
              Open a dispute
            </button>
          )}
        </div>
      </div>
      <div className="dun-section">
        <QueryState pending={disputes.isPending} error={disputes.error} retry={() => disputes.refetch()}>
          {disputeRows.length ? (
            <Table
              rows={disputeRows}
              compact
              label="Invoice disputes"
              pageSize={disputeRows.length}
              onRow={(r) => onHistory(text(r.customer_id))}
              columns={[
                {
                  label: 'Invoice',
                  render: (r) => (
                    <div className="cell-stack">
                      <strong>{text(r.number)}</strong>
                      <span>{text(r.customer)}</span>
                    </div>
                  ),
                },
                {
                  label: 'Open',
                  render: (r) => (
                    <div className="cell-stack rcv-right">
                      <Amount value={r.open_amount} />
                      <span>Due {date(r.due_date)}</span>
                    </div>
                  ),
                },
                { label: 'Dispute', render: (r) => <span className="notes-cell">{text(r.note)}</span> },
                {
                  label: 'Opened',
                  render: (r) => (
                    <div className="cell-stack">
                      <span>{date(r.opened_at)}</span>
                      <span>{text(r.opened_by_name)}</span>
                    </div>
                  ),
                },
                {
                  label: 'Status',
                  render: (r) =>
                    r.resolved_at ? (
                      <div className="cell-stack">
                        <span className="badge green">
                          <i />
                          resolved {date(r.resolved_at)}
                        </span>
                        <span className="notes-cell">
                          {text(r.resolved_by_name)}: {text(r.resolution)}
                        </span>
                      </div>
                    ) : (
                      <span className="badge amber">
                        <i />
                        open
                      </span>
                    ),
                },
                ...(actor
                  ? [
                      {
                        label: '',
                        render: (r: Row) =>
                          r.resolved_at ? null : (
                            <RowButton
                              label="Resolve"
                              onClick={() => setDialog({ kind: 'resolve', row: r })}
                            />
                          ),
                      },
                    ]
                  : []),
              ]}
            />
          ) : (
            <Empty
              title={allDisputes ? 'No invoice dispute yet' : 'No open invoice dispute'}
              body="A disputed invoice is left out of dunning letters until the dispute is resolved."
            />
          )}
        </QueryState>
      </div>
      <AnimatePresence>
        {dialog?.kind === 'block' && <BlockDialog key="block" onClose={close} />}
        {dialog?.kind === 'dispute' && <DisputeDialog key="dispute" onClose={close} />}
        {dialog?.kind === 'end' && <EndBlockDialog key="end" block={dialog.row} onClose={close} />}
        {dialog?.kind === 'resolve' && (
          <ResolveDisputeDialog key="resolve" dispute={dialog.row} onClose={close} />
        )}
      </AnimatePresence>
    </>
  );
}
