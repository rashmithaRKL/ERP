import { useRef, useState } from 'react';
import { Plus, Send, Truck, X } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Badge, Empty, Overlay, Table } from '../../components';
import { dateIn, fmt, text, today } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState } from '../inventory/shared';
import {
  ORDERERS,
  commandLines,
  tableRows,
  useBranchCommand,
  useBranchOrder,
  useBranchOrders,
  useBranches,
  useDemand,
} from './api';
import type { Branch } from './api';
import { LinesEditor, newLine } from './LinesEditor';
import type { EditorLine } from './LinesEditor';
import { useLocale } from '../i18n/LocaleProvider';

const tomorrow = () => {
  const d = new Date(`${today()}T12:00:00Z`);
  d.setUTCDate(d.getUTCDate() + 1);
  return d.toISOString().substring(0, 10);
};

/**
 * The Branch orders tab of `/branches`: each shop's daily order to its central bakery (draft until submitted; a
 * submitted order counts on the central bake plan), the central's demand for a day, and the transfer that fills an
 * order.
 */
export function OrdersTab({ onTransfer }: { onTransfer: (id: string) => void }) {
  const { locale, t } = useLocale();
  const { can } = useWorkspace();
  const [status, setStatus] = useState('open');
  const [branchId, setBranchId] = useState('');
  const [open, setOpen] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const branches = useBranches();
  const orders = useBranchOrders(status, branchId);
  const day = tomorrow();
  const demand = useDemand(day);
  const shops = (branches.data?.branches ?? []).filter((b) => b.supplied_by && b.active);
  return (
    <div className="branch-tab">
      <div className="bake-toolbar">
        <label className="field">
          <span>{t('Show')}</span>
          <select value={status} onChange={(e) => setStatus(e.target.value)}>
            <option value="open">{t('Open')}</option>
            <option value="all">{t('All')}</option>
            <option value="received">{t('Received')}</option>
            <option value="cancelled">{t('Cancelled')}</option>
          </select>
        </label>
        {(branches.data?.branches.length ?? 0) > 1 && (
          <label className="field">
            <span>{t('Branch')}</span>
            <select value={branchId} onChange={(e) => setBranchId(e.target.value)}>
              <option value="">{t('All branches')}</option>
              {branches.data?.branches.map((b) => (
                <option key={b.id} value={b.id}>
                  {b.name}
                </option>
              ))}
            </select>
          </label>
        )}
        <span className="bake-spacer" />
        {can(...ORDERERS) && shops.length > 0 && (
          <button type="button" className="button primary" onClick={() => setCreating(true)}>
            <Plus size={14} />
            {t('New branch order')}
          </button>
        )}
      </div>
      {demand.data && demand.data.centrals.some((c) => c.lines.length) && (
        <div className="branch-demand" aria-label={t('Central demand')}>
          {demand.data.centrals
            .filter((c) => c.lines.length)
            .map((c) => (
              <div key={c.branch_id}>
                <strong>
                  {t('{branch} bakes for {date}', {
                    branch: c.branch_name,
                    date: dateIn(demand.data.date, locale),
                  })}
                </strong>
                <small>
                  {c.lines
                    .map((l) => `${l.name} ${fmt(l.quantity, 1)} ${l.uom} (${l.branch_name})`)
                    .join(' · ')}
                </small>
              </div>
            ))}
        </div>
      )}
      <QueryState pending={orders.isPending} error={orders.error} retry={() => void orders.refetch()}>
        {(orders.data?.orders.length ?? 0) === 0 ? (
          <Empty
            title={t('No branch orders')}
            body={t(
              "A shop supplied by a central bakery orders tomorrow's products here; a submitted order counts on the central's bake plan.",
            )}
          />
        ) : (
          <Table
            rows={tableRows(orders.data?.orders ?? [], (r) => r.id)}
            onRow={(r) => setOpen(String(r.id))}
            columns={[
              { label: t('Order'), render: (r) => text(r.number) },
              { label: t('Branch'), render: (r) => text(r.branch_name) },
              { label: t('From'), render: (r) => text(r.supplier_name) },
              { label: t('For'), render: (r) => dateIn(r.delivery_date, locale) },
              { label: t('Lines'), render: (r) => fmt(r.lines) },
              { label: t('Status'), render: (r) => <Badge value={r.status} /> },
            ]}
          />
        )}
      </QueryState>
      {creating && <NewOrder shops={shops} day={day} onClose={() => setCreating(false)} />}
      {open && <OrderDetail id={open} onClose={() => setOpen(null)} onTransfer={onTransfer} />}
    </div>
  );
}

function NewOrder({ shops, day, onClose }: { shops: Branch[]; day: string; onClose: () => void }) {
  const { t } = useLocale();
  const { run, busy } = useBranchCommand();
  const key = useRef(newRequestKey());
  const [branch, setBranch] = useState(shops[0]?.id ?? '');
  const [delivery, setDelivery] = useState(day);
  const [notes, setNotes] = useState('');
  const [lines, setLines] = useState<EditorLine[]>([newLine()]);
  const [error, setError] = useState('');
  async function save(submit: boolean) {
    try {
      const order = await run<{ id: string }>(
        '/branches/orders',
        {
          branchId: branch,
          deliveryDate: delivery,
          notes: notes.trim() || null,
          lines: commandLines(lines, t),
        },
        submit ? undefined : t('Branch order saved as a draft.'),
        key.current,
      );
      if (submit) await run(`/branches/orders/${order.id}/submit`, {}, t('Branch order submitted.'));
      onClose();
    } catch (e) {
      setError((e as Error).message);
    }
  }
  return (
    <Overlay
      title={t('New branch order')}
      subtitle={t('What the shop needs from its central bakery')}
      onClose={onClose}
      wide
    >
      <div className="branch-form">
        <label className="field">
          <span>{t('Branch')}</span>
          <select value={branch} onChange={(e) => setBranch(e.target.value)}>
            {shops.map((s) => (
              <option key={s.id} value={s.id}>
                {t('{branch} (from {supplier})', { branch: s.name, supplier: text(s.supplied_by_name) })}
              </option>
            ))}
          </select>
        </label>
        <label className="field">
          <span>{t('Delivery day')}</span>
          <input
            type="date"
            value={delivery}
            min={today()}
            onChange={(e) => setDelivery(e.target.value || day)}
          />
        </label>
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
          <button type="button" className="button secondary" disabled={busy} onClick={() => void save(false)}>
            {t('Save draft')}
          </button>
          <button type="button" className="button primary" disabled={busy} onClick={() => void save(true)}>
            <Send size={14} />
            {t('Submit order')}
          </button>
        </div>
      </div>
    </Overlay>
  );
}

function OrderDetail({
  id,
  onClose,
  onTransfer,
}: {
  id: string;
  onClose: () => void;
  onTransfer: (id: string) => void;
}) {
  const { locale, status, t } = useLocale();
  const order = useBranchOrder(id);
  const { run, busy } = useBranchCommand();
  const [error, setError] = useState('');
  const o = order.data;
  async function act(fn: () => Promise<unknown>) {
    try {
      await fn();
      setError('');
    } catch (e) {
      setError((e as Error).message);
    }
  }
  return (
    <Overlay
      title={o ? t('Branch order {number}', { number: o.number }) : t('Branch order')}
      subtitle={o?.branch_name}
      onClose={onClose}
      wide
    >
      <QueryState pending={order.isPending} error={order.error} retry={() => void order.refetch()}>
        {o && (
          <div className="branch-form">
            <p>
              <Badge value={o.status} />{' '}
              {t('{branch} from {supplier} for {date}', {
                branch: o.branch_name,
                supplier: o.supplier_name,
                date: dateIn(o.delivery_date, locale),
              })}
              {o.notes ? ` · ${o.notes}` : ''}
            </p>
            <Table
              rows={tableRows(o.lines, (r) => String(r.id ?? r.item_id))}
              compact
              columns={[
                { label: t('Product'), render: (r) => text(r.name) },
                { label: t('SKU'), render: (r) => text(r.sku) },
                { label: t('Quantity'), render: (r) => `${fmt(r.quantity, 3)} ${text(r.uom)}` },
              ]}
            />
            {o.transfer && (
              <button type="button" className="text-button" onClick={() => onTransfer(o.transfer!.id)}>
                <Truck size={13} />
                {t('Transfer {number} ({status})', {
                  number: o.transfer.number,
                  status: status(o.transfer.status === 'DISPATCHED' ? 'IN_TRANSIT' : o.transfer.status),
                })}
              </button>
            )}
            {error && (
              <div className="form-error" role="alert">
                {error}
              </div>
            )}
            <div className="branch-actions">
              {o.can.cancel && (
                <button
                  type="button"
                  className="button secondary"
                  disabled={busy}
                  onClick={() =>
                    void act(() =>
                      run(
                        `/branches/orders/${id}/cancel`,
                        { reason: 'Cancelled by the branch' },
                        t('Order cancelled.'),
                      ),
                    )
                  }
                >
                  <X size={14} />
                  {t('Cancel order')}
                </button>
              )}
              {o.can.submit && (
                <button
                  type="button"
                  className="button primary"
                  disabled={busy}
                  onClick={() =>
                    void act(() => run(`/branches/orders/${id}/submit`, {}, t('Branch order submitted.')))
                  }
                >
                  <Send size={14} />
                  {t('Submit')}
                </button>
              )}
              {o.can.fill && (
                <button
                  type="button"
                  className="button primary"
                  disabled={busy}
                  onClick={() =>
                    void act(async () => {
                      const made = await run<{ id: string }>(
                        '/branches/transfers',
                        { branchOrderId: id, notes: null, lines: [] },
                        t('Transfer made from the order.'),
                      );
                      onTransfer(made.id);
                    })
                  }
                >
                  <Truck size={14} />
                  {t('Make the transfer')}
                </button>
              )}
            </div>
          </div>
        )}
      </QueryState>
    </Overlay>
  );
}
