import { useRef, useState } from 'react';
import { PackageCheck, Plus, Printer, Truck, X } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Badge, Empty, Overlay, Table } from '../../components';
import { dateIn, fmt, money, num, text } from '../../lib/format';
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
import { useLocale } from '../i18n/LocaleProvider';
import type { Translate } from '../i18n/LocaleProvider';
import { englishText } from '../i18n/catalog';
import type { Locale } from '../i18n/locale';

/** The dispatch note of a transfer, for the van: what was sent from which lots, signed by both branches. */
export function dispatchNote(d: TransferDetail, paper: Paper, t: Translate = englishText, locale?: Locale) {
  const lots = (lineId: string) =>
    d.lots
      .filter((l) => l.line_id === lineId)
      .map(
        (l) =>
          `${l.source_lot} ×${fmt(l.quantity, 3)}${l.expiry_date ? ` ${t('exp {date}', { date: dateIn(l.expiry_date, locale) })}` : ''}`,
      )
      .join(', ');
  return noteHtml(
    {
      title: t('Dispatch note'),
      number: d.number,
      company: d.company_name,
      from: { name: d.from_branch_name, address: d.from_address, phone: d.from_phone },
      to: { name: d.to_branch_name, address: d.to_address, phone: d.to_phone },
      day: d.delivery_date ?? (d.dispatched_at ? d.dispatched_at.substring(0, 10) : null),
      reference: d.branch_order_number ? t('Order {number}', { number: d.branch_order_number }) : null,
      lines: d.lines.map((l) => ({
        name: l.name,
        sku: l.sku,
        uom: l.uom,
        quantity: num(l.dispatched_quantity) > 0 ? l.dispatched_quantity : l.quantity,
        lot: lots(l.id) || null,
        note:
          d.status === 'RECEIVED' && num(l.short_quantity) + num(l.damaged_quantity) > 0
            ? t('short {short}, damaged {damaged}: {reason}', {
                short: fmt(l.short_quantity, 3),
                damaged: fmt(l.damaged_quantity, 3),
                reason: text(l.reason),
              })
            : null,
      })),
      by: d.dispatched_by_name,
      notes: d.notes,
      signatures: [t('Dispatched by'), t('Driver'), t('Received by')],
    },
    paper,
    t,
    locale,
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
  const { t } = useLocale();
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
          <span>{t('Show')}</span>
          <select value={status} onChange={(e) => setStatus(e.target.value)}>
            <option value="open">{t('Draft and in transit')}</option>
            <option value="all">{t('All')}</option>
            <option value="received">{t('Received')}</option>
            <option value="cancelled">{t('Cancelled')}</option>
          </select>
        </label>
        {list.length > 1 && (
          <label className="field">
            <span>{t('Branch')}</span>
            <select value={branchId} onChange={(e) => setBranchId(e.target.value)}>
              <option value="">{t('All branches')}</option>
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
            {t('New transfer')}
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
            title={t('No transfers')}
            body={t(
              'Send stock from one branch to another, or make the transfer from a submitted branch order.',
            )}
          />
        ) : (
          <Table
            rows={tableRows(transfers.data?.transfers ?? [], (r) => r.id)}
            onRow={(r) => onFocus(String(r.id))}
            columns={[
              { label: t('Transfer'), render: (r) => text(r.number) },
              { label: t('From'), render: (r) => text(r.from_branch_name) },
              { label: t('To'), render: (r) => text(r.to_branch_name) },
              { label: t('Order'), render: (r) => text(r.branch_order_number) || '—' },
              {
                label: t('Lost'),
                render: (r) =>
                  r.loss_value === undefined ? '—' : num(r.loss_value) ? money(r.loss_value) : '—',
              },
              {
                label: t('Status'),
                render: (r) => <Badge value={r.status === 'DISPATCHED' ? 'IN_TRANSIT' : r.status} />,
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
  const { t } = useLocale();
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
      const created = await run<{ id: string }>(
        '/branches/transfers',
        { fromBranchId: from, toBranchId: to, notes: notes.trim() || null, lines: commandLines(lines, t) },
        t('Transfer drafted; dispatch it when the van leaves.'),
        key.current,
      );
      onClose();
      onCreated(created.id);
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
      title={t('New transfer')}
      subtitle={t('Stock from one branch to another, at its cost')}
      onClose={onClose}
      wide
    >
      <div className="branch-form">
        {pick(from, setFrom, t('From'))}
        {pick(to, setTo, t('To'))}
        <LinesEditor lines={lines} onChange={setLines} disabled={busy} />
        <label className="field">
          <span>{t('Notes')}</span>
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
            {t('Draft transfer')}
          </button>
        </div>
      </div>
    </Overlay>
  );
}

function TransferDetailView({ id, onClose }: { id: string; onClose: () => void }) {
  const { t } = useLocale();
  const transfer = useTransfer(id);
  const d = transfer.data;
  return (
    <Overlay
      title={d ? t('Transfer {number}', { number: d.number }) : t('Transfer')}
      subtitle={d ? `${d.from_branch_name} → ${d.to_branch_name}` : undefined}
      onClose={onClose}
      wide
    >
      <QueryState pending={transfer.isPending} error={transfer.error} retry={() => void transfer.refetch()}>
        {d && <TransferBody key={`${d.id}:${d.status}`} d={d} />}
      </QueryState>
    </Overlay>
  );
}

function TransferBody({ d }: { d: TransferDetail }) {
  const { locale, t } = useLocale();
  const { run, busy } = useBranchCommand();
  const key = useRef(newRequestKey());
  const [receipts, setReceipts] = useState<Record<string, Receipt>>(() =>
    Object.fromEntries(d.lines.map((l) => [l.id, fullReceipt(l)])),
  );
  const [notes, setNotes] = useState('');
  const [error, setError] = useState('');
  const receiving = d.can.receive;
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
        <Badge value={d.status === 'DISPATCHED' ? 'IN_TRANSIT' : d.status} />
        {d.branch_order_number && ` ${t('Order {number}', { number: d.branch_order_number })}`}
        {d.dispatched_by_name && ` · ${t('dispatched by {name}', { name: d.dispatched_by_name })}`}
        {d.received_by_name && ` · ${t('received by {name}', { name: d.received_by_name })}`}
        {d.loss_value !== undefined && num(d.loss_value) > 0 && (
          <strong className="acc-attention">
            {' '}
            · {t('{amount} written off', { amount: money(d.loss_value) })}
          </strong>
        )}
      </p>
      <div className="waste-list" role="list" aria-label={t('Transfer lines')}>
        {d.lines.map((l) => {
          const r = receipts[l.id];
          const lost = receiving
            ? num(r?.short) + num(r?.damaged) > 0
            : num(l.short_quantity) + num(l.damaged_quantity) > 0;
          return (
            <div className="waste-row" role="listitem" key={l.id}>
              <div className="waste-row-name">
                <strong>{l.name}</strong>
                <small>
                  {t('asked {quantity}', { quantity: `${fmt(l.quantity, 3)} ${l.uom}` })}
                  {num(l.dispatched_quantity) > 0 &&
                    ` · ${t('sent {quantity}', { quantity: fmt(l.dispatched_quantity, 3) })}`}
                  {d.status === 'RECEIVED' &&
                    ` · ${t('received {quantity}', { quantity: fmt(l.received_quantity, 3) })}`}
                  {!receiving && lost && (
                    <em className="acc-attention">
                      {` · ${t('short {short}, damaged {damaged}: {reason}', {
                        short: fmt(l.short_quantity, 3),
                        damaged: fmt(l.damaged_quantity, 3),
                        reason: text(l.reason),
                      })}`}
                    </em>
                  )}
                </small>
              </div>
              {receiving && r && (
                <fieldset className="branch-receipt" disabled={busy}>
                  <legend className="sr-only">{t('What arrived of {item}', { item: l.name })}</legend>
                  <label className="field">
                    <span>{t('Good')}</span>
                    <input
                      inputMode="decimal"
                      value={r.received}
                      onChange={(e) => set(l.id, { received: e.target.value })}
                    />
                  </label>
                  <label className="field">
                    <span>{t('Short')}</span>
                    <input
                      inputMode="decimal"
                      value={r.short}
                      onChange={(e) => set(l.id, { short: e.target.value })}
                    />
                  </label>
                  <label className="field">
                    <span>{t('Damaged')}</span>
                    <input
                      inputMode="decimal"
                      value={r.damaged}
                      onChange={(e) => set(l.id, { damaged: e.target.value })}
                    />
                  </label>
                  {lost && (
                    <label className="field branch-reason">
                      <span>{t('Reason')}</span>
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
          <span>{t('Receiving notes')}</span>
          <input value={notes} maxLength={400} onChange={(e) => setNotes(e.target.value)} />
        </label>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      <div className="branch-actions">
        <button
          type="button"
          className="button secondary"
          onClick={() => printHtml(dispatchNote(d, '80', t, locale))}
        >
          <Printer size={14} />
          {t('Print 80 mm')}
        </button>
        <button
          type="button"
          className="button secondary"
          onClick={() => printHtml(dispatchNote(d, 'A4', t, locale))}
        >
          <Printer size={14} />
          {t('Print A4')}
        </button>
        <span className="bake-spacer" />
        {d.can.cancel && (
          <button
            type="button"
            className="button secondary"
            disabled={busy}
            onClick={() =>
              void act(() =>
                run(
                  `/branches/transfers/${d.id}/cancel`,
                  { reason: 'Not sent after all' },
                  t('Transfer cancelled.'),
                ),
              )
            }
          >
            <X size={14} />
            {t('Cancel')}
          </button>
        )}
        {d.can.dispatch && (
          <button
            type="button"
            className="button primary"
            disabled={busy}
            onClick={() =>
              void act(() => run(`/branches/transfers/${d.id}/dispatch`, {}, t('Transfer dispatched.')))
            }
          >
            <Truck size={14} />
            {t('Dispatch')}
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
                  `/branches/transfers/${d.id}/receive`,
                  { notes: notes.trim() || null, lines: receiptLines(d.lines, receipts, t) },
                  t('Transfer received.'),
                  key.current,
                );
                key.current = newRequestKey();
              })
            }
          >
            <PackageCheck size={14} />
            {t('Receive')}
          </button>
        )}
      </div>
    </div>
  );
}
