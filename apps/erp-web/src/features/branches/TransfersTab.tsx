import { useRef, useState } from 'react';
import { PackageCheck, Plus, Printer, Truck, X } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Badge, Empty, Overlay, Table } from '../../components';
import { date, fmt, money, num, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState } from '../inventory/shared';
import { printHtml } from '../receivables/statement';
import {
  MOVERS,
  commandLines,
  fullReceipt,
  receiptLines,
  tableRows,
  useBranchCommand,
  useBranches,
  useTransfer,
  useTransfers,
} from './api';
import type { Branch, Receipt, TransferDetail } from './api';
import { LinesEditor, newLine } from './LinesEditor';
import type { EditorLine } from './LinesEditor';
import { noteHtml } from './notes';
import type { Paper } from './notes';

/** The dispatch note of a transfer, for the van: what was sent from which lots, signed by both branches. */
export function dispatchNote(t: TransferDetail, paper: Paper) {
  const lots = (lineId: string) =>
    t.lots
      .filter((l) => l.line_id === lineId)
      .map(
        (l) => `${l.source_lot} ×${fmt(l.quantity, 3)}${l.expiry_date ? ` exp ${date(l.expiry_date)}` : ''}`,
      )
      .join(', ');
  return noteHtml(
    {
      title: 'Dispatch note',
      number: t.number,
      company: t.company_name,
      from: { name: t.from_branch_name, address: t.from_address, phone: t.from_phone },
      to: { name: t.to_branch_name, address: t.to_address, phone: t.to_phone },
      day: t.delivery_date ?? (t.dispatched_at ? t.dispatched_at.substring(0, 10) : null),
      reference: t.branch_order_number ? `Order ${t.branch_order_number}` : null,
      lines: t.lines.map((l) => ({
        name: l.name,
        sku: l.sku,
        uom: l.uom,
        quantity: num(l.dispatched_quantity) > 0 ? l.dispatched_quantity : l.quantity,
        lot: lots(l.id) || null,
        note:
          t.status === 'RECEIVED' && num(l.short_quantity) + num(l.damaged_quantity) > 0
            ? `short ${fmt(l.short_quantity, 3)}, damaged ${fmt(l.damaged_quantity, 3)}: ${text(l.reason)}`
            : null,
      })),
      by: t.dispatched_by_name,
      notes: t.notes,
      signatures: ['Dispatched by', 'Driver', 'Received by'],
    },
    paper,
  );
}

/**
 * The Transfers tab of `/branches`: stock moving between branches. A transfer leaves the sender at dispatch and is in
 * transit (in the receiver's in-transit stock) until received; short and damaged quantities need a reason and are
 * written off at their cost. The dispatch note prints on the counter's 80 mm printer or on A4.
 */
export function TransfersTab({
  focus,
  onFocus,
}: {
  focus: string | null;
  onFocus: (id: string | null) => void;
}) {
  const { can } = useWorkspace();
  const [status, setStatus] = useState('open');
  const [branchId, setBranchId] = useState('');
  const [creating, setCreating] = useState(false);
  const branches = useBranches();
  const transfers = useTransfers(status, branchId);
  const list = branches.data?.branches ?? [];
  return (
    <div className="branch-tab">
      <div className="bake-toolbar">
        <label className="field">
          <span>Show</span>
          <select value={status} onChange={(e) => setStatus(e.target.value)}>
            <option value="open">Draft and in transit</option>
            <option value="all">All</option>
            <option value="received">Received</option>
            <option value="cancelled">Cancelled</option>
          </select>
        </label>
        {list.length > 1 && (
          <label className="field">
            <span>Branch</span>
            <select value={branchId} onChange={(e) => setBranchId(e.target.value)}>
              <option value="">All branches</option>
              {list.map((b) => (
                <option key={b.id} value={b.id}>
                  {b.name}
                </option>
              ))}
            </select>
          </label>
        )}
        <span className="bake-spacer" />
        {can(...MOVERS) && list.length > 1 && (
          <button type="button" className="button primary" onClick={() => setCreating(true)}>
            <Plus size={14} />
            New transfer
          </button>
        )}
      </div>
      <QueryState
        pending={transfers.isPending}
        error={transfers.error}
        retry={() => void transfers.refetch()}
      >
        {(transfers.data?.transfers.length ?? 0) === 0 ? (
          <Empty
            title="No transfers"
            body="Send stock from one branch to another, or make the transfer from a submitted branch order."
          />
        ) : (
          <Table
            rows={tableRows(transfers.data?.transfers ?? [], (r) => r.id)}
            onRow={(r) => onFocus(String(r.id))}
            columns={[
              { label: 'Transfer', render: (r) => text(r.number) },
              { label: 'From', render: (r) => text(r.from_branch_name) },
              { label: 'To', render: (r) => text(r.to_branch_name) },
              { label: 'Order', render: (r) => text(r.branch_order_number) || '—' },
              {
                label: 'Lost',
                render: (r) =>
                  r.loss_value === undefined ? '—' : num(r.loss_value) ? money(r.loss_value) : '—',
              },
              {
                label: 'Status',
                render: (r) => <Badge value={r.status === 'DISPATCHED' ? 'In transit' : r.status} />,
              },
            ]}
          />
        )}
      </QueryState>
      {creating && <NewTransfer branches={list} onClose={() => setCreating(false)} onCreated={onFocus} />}
      {focus && <TransferDetailView id={focus} onClose={() => onFocus(null)} />}
    </div>
  );
}

function NewTransfer({
  branches,
  onClose,
  onCreated,
}: {
  branches: Branch[];
  onClose: () => void;
  onCreated: (id: string) => void;
}) {
  const { run, busy } = useBranchCommand();
  const key = useRef(newRequestKey());
  const active = branches.filter((b) => b.active);
  const central = active.find((b) => b.kind === 'CENTRAL') ?? active[0];
  const [from, setFrom] = useState(central?.id ?? '');
  const [to, setTo] = useState(active.find((b) => b.id !== central?.id)?.id ?? '');
  const [notes, setNotes] = useState('');
  const [lines, setLines] = useState<EditorLine[]>([newLine()]);
  const [error, setError] = useState('');
  async function save() {
    try {
      const t = await run<{ id: string }>(
        '/branches/transfers',
        { fromBranchId: from, toBranchId: to, notes: notes.trim() || null, lines: commandLines(lines) },
        'Transfer drafted; dispatch it when the van leaves.',
        key.current,
      );
      onClose();
      onCreated(t.id);
    } catch (e) {
      setError((e as Error).message);
    }
  }
  const pick = (value: string, set: (v: string) => void, label: string) => (
    <label className="field">
      <span>{label}</span>
      <select value={value} onChange={(e) => set(e.target.value)}>
        {active.map((b) => (
          <option key={b.id} value={b.id}>
            {b.name}
          </option>
        ))}
      </select>
    </label>
  );
  return (
    <Overlay
      title="New transfer"
      subtitle="Stock from one branch to another, at its cost"
      onClose={onClose}
      wide
    >
      <div className="branch-form">
        {pick(from, setFrom, 'From')}
        {pick(to, setTo, 'To')}
        <LinesEditor lines={lines} onChange={setLines} disabled={busy} />
        <label className="field">
          <span>Notes</span>
          <input value={notes} maxLength={400} onChange={(e) => setNotes(e.target.value)} />
        </label>
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="branch-actions">
          <button
            type="button"
            className="button primary"
            disabled={busy || from === to}
            onClick={() => void save()}
          >
            Draft transfer
          </button>
        </div>
      </div>
    </Overlay>
  );
}

function TransferDetailView({ id, onClose }: { id: string; onClose: () => void }) {
  const transfer = useTransfer(id);
  const t = transfer.data;
  return (
    <Overlay
      title={t ? `Transfer ${t.number}` : 'Transfer'}
      subtitle={t ? `${t.from_branch_name} → ${t.to_branch_name}` : undefined}
      onClose={onClose}
      wide
    >
      <QueryState pending={transfer.isPending} error={transfer.error} retry={() => void transfer.refetch()}>
        {t && <TransferBody key={`${t.id}:${t.status}`} t={t} />}
      </QueryState>
    </Overlay>
  );
}

function TransferBody({ t }: { t: TransferDetail }) {
  const { run, busy } = useBranchCommand();
  const key = useRef(newRequestKey());
  const [receipts, setReceipts] = useState<Record<string, Receipt>>(() =>
    Object.fromEntries(t.lines.map((l) => [l.id, fullReceipt(l)])),
  );
  const [notes, setNotes] = useState('');
  const [error, setError] = useState('');
  const receiving = t.can.receive;
  const set = (line: string, patch: Partial<Receipt>) =>
    setReceipts((r) => ({ ...r, [line]: { ...r[line], ...patch } }));
  async function act(fn: () => Promise<unknown>) {
    try {
      await fn();
      setError('');
    } catch (e) {
      setError((e as Error).message);
    }
  }
  return (
    <div className="branch-form">
      <p>
        <Badge value={t.status === 'DISPATCHED' ? 'In transit' : t.status} />
        {t.branch_order_number && ` Order ${t.branch_order_number}`}
        {t.dispatched_by_name && ` · dispatched by ${t.dispatched_by_name}`}
        {t.received_by_name && ` · received by ${t.received_by_name}`}
        {t.loss_value !== undefined && num(t.loss_value) > 0 && (
          <strong className="acc-attention"> · {money(t.loss_value)} written off</strong>
        )}
      </p>
      <div className="waste-list" role="list" aria-label="Transfer lines">
        {t.lines.map((l) => {
          const r = receipts[l.id];
          const lost = receiving
            ? num(r?.short) + num(r?.damaged) > 0
            : num(l.short_quantity) + num(l.damaged_quantity) > 0;
          return (
            <div className="waste-row" role="listitem" key={l.id}>
              <div className="waste-row-name">
                <strong>{l.name}</strong>
                <small>
                  asked {fmt(l.quantity, 3)} {l.uom}
                  {num(l.dispatched_quantity) > 0 && ` · sent ${fmt(l.dispatched_quantity, 3)}`}
                  {t.status === 'RECEIVED' && ` · received ${fmt(l.received_quantity, 3)}`}
                  {!receiving && lost && (
                    <em className="acc-attention">
                      {` · short ${fmt(l.short_quantity, 3)}, damaged ${fmt(l.damaged_quantity, 3)}: ${text(l.reason)}`}
                    </em>
                  )}
                </small>
              </div>
              {receiving && r && (
                <fieldset className="branch-receipt" disabled={busy}>
                  <legend className="sr-only">What arrived of {l.name}</legend>
                  <label className="field">
                    <span>Good</span>
                    <input
                      inputMode="decimal"
                      value={r.received}
                      onChange={(e) => set(l.id, { received: e.target.value })}
                    />
                  </label>
                  <label className="field">
                    <span>Short</span>
                    <input
                      inputMode="decimal"
                      value={r.short}
                      onChange={(e) => set(l.id, { short: e.target.value })}
                    />
                  </label>
                  <label className="field">
                    <span>Damaged</span>
                    <input
                      inputMode="decimal"
                      value={r.damaged}
                      onChange={(e) => set(l.id, { damaged: e.target.value })}
                    />
                  </label>
                  {lost && (
                    <label className="field branch-reason">
                      <span>Reason</span>
                      <input
                        value={r.reason}
                        maxLength={400}
                        onChange={(e) => set(l.id, { reason: e.target.value })}
                      />
                    </label>
                  )}
                </fieldset>
              )}
            </div>
          );
        })}
      </div>
      {receiving && (
        <label className="field">
          <span>Receiving notes</span>
          <input value={notes} maxLength={400} onChange={(e) => setNotes(e.target.value)} />
        </label>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      <div className="branch-actions">
        <button type="button" className="button secondary" onClick={() => printHtml(dispatchNote(t, '80'))}>
          <Printer size={14} />
          Print 80 mm
        </button>
        <button type="button" className="button secondary" onClick={() => printHtml(dispatchNote(t, 'A4'))}>
          <Printer size={14} />
          Print A4
        </button>
        <span className="bake-spacer" />
        {t.can.cancel && (
          <button
            type="button"
            className="button secondary"
            disabled={busy}
            onClick={() =>
              void act(() =>
                run(
                  `/branches/transfers/${t.id}/cancel`,
                  { reason: 'Not sent after all' },
                  'Transfer cancelled.',
                ),
              )
            }
          >
            <X size={14} />
            Cancel
          </button>
        )}
        {t.can.dispatch && (
          <button
            type="button"
            className="button primary"
            disabled={busy}
            onClick={() =>
              void act(() => run(`/branches/transfers/${t.id}/dispatch`, {}, 'Transfer dispatched.'))
            }
          >
            <Truck size={14} />
            Dispatch
          </button>
        )}
        {receiving && (
          <button
            type="button"
            className="button primary"
            disabled={busy}
            onClick={() =>
              void act(async () => {
                await run(
                  `/branches/transfers/${t.id}/receive`,
                  { notes: notes.trim() || null, lines: receiptLines(t.lines, receipts) },
                  'Transfer received.',
                  key.current,
                );
                key.current = newRequestKey();
              })
            }
          >
            <PackageCheck size={14} />
            Receive
          </button>
        )}
      </div>
    </div>
  );
}
