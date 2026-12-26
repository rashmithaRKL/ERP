import { useRef, useState } from 'react';
import { CheckCircle2, FileText, PackageCheck, Plus, Printer, ShieldAlert, X } from 'lucide-react';
import { Badge, Empty, Overlay, Table } from '../../components';
import { date, fmt, money, text, today } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { commandLines, tableRows } from '../branches/api';
import { LinesEditor, newLine } from '../branches/LinesEditor';
import type { EditorLine } from '../branches/LinesEditor';
import { noteHtml } from '../branches/notes';
import type { Paper } from '../branches/notes';
import { QueryState } from '../inventory/shared';
import { printHtml } from '../receivables/statement';
import { creditText, useOrder, useWholesaleCommand } from './api';
import type { Customer, OrderDetail, Overview } from './api';

/** The delivery note of a wholesale order: the lots delivered from the branch, for the customer to sign. */
export function deliveryNote(o: OrderDetail, paper: Paper) {
  return noteHtml(
    {
      title: 'Delivery note',
      number: text(o.delivery_note),
      company: o.company_name,
      from: { name: o.branch_name, address: o.branch_address, phone: o.branch_phone },
      to: { name: o.customer_name, address: o.delivery_address, phone: o.phone },
      day: o.delivery_date,
      reference: [o.number, o.customer_reference].filter(Boolean).join(' · '),
      lines: o.deliveries.map((d) => ({
        name: d.name,
        sku: d.sku,
        uom: d.uom,
        quantity: d.quantity,
        lot: d.expiry_date ? `${d.lot_number} exp ${date(d.expiry_date)}` : d.lot_number,
      })),
      by: o.delivered_by,
      notes: o.delivery_notes,
      signatures: ['Delivered by', 'Received by (name and signature)'],
    },
    paper,
  );
}

/**
 * The Orders tab of `/wholesale`: the day's wholesale orders. An order over the customer's credit limit is held until
 * finance overrides it with a reason; the warehouse delivers from the branch under one delivery note and finance
 * invoices it through receivables.
 */
export function OrdersTab({ data, day, onDay }: { data: Overview; day: string; onDay: (d: string) => void }) {
  const [creating, setCreating] = useState(false);
  const [open, setOpen] = useState<string | null>(null);
  return (
    <div className="branch-tab">
      <div className="bake-toolbar">
        <label className="field">
          <span>Delivery day</span>
          <input type="date" value={day} onChange={(e) => onDay(e.target.value || today())} />
        </label>
        <span className="bake-spacer" />
        {data.can.orders && data.customers.some((c) => c.active) && (
          <button type="button" className="button primary" onClick={() => setCreating(true)}>
            <Plus size={14} />
            New wholesale order
          </button>
        )}
      </div>
      {data.orders.length === 0 ? (
        <Empty
          title="No wholesale orders for this day"
          body="Standing orders make each delivery day's orders at 2 pm the day before; add one by hand any time."
        />
      ) : (
        <Table
          rows={tableRows(data.orders, (o) => o.id)}
          onRow={(r) => setOpen(r.id)}
          columns={[
            { label: 'Order', render: (r) => text(r.number) },
            { label: 'Customer', render: (r) => text(r.customer_name) },
            { label: 'Branch', render: (r) => text(r.branch_name) },
            { label: 'Total', render: (r) => money(r.total) },
            { label: 'Delivery note', render: (r) => text(r.delivery_note) || '—' },
            { label: 'Invoice', render: (r) => text(r.invoice_number) || '—' },
            { label: 'Status', render: (r) => <Badge value={r.status === 'HELD' ? 'On hold' : r.status} /> },
          ]}
        />
      )}
      {creating && (
        <NewOrder
          customers={data.customers.filter((c) => c.active)}
          day={day}
          onClose={() => setCreating(false)}
          onCreated={setOpen}
        />
      )}
      {open && <OrderView id={open} onClose={() => setOpen(null)} />}
    </div>
  );
}

function NewOrder({
  customers,
  day,
  onClose,
  onCreated,
}: {
  customers: Customer[];
  day: string;
  onClose: () => void;
  onCreated: (id: string) => void;
}) {
  const { run, busy } = useWholesaleCommand();
  const key = useRef(newRequestKey());
  const [customer, setCustomer] = useState(customers[0]?.id ?? '');
  const [delivery, setDelivery] = useState(day < today() ? today() : day);
  const [reference, setReference] = useState('');
  const [lines, setLines] = useState<EditorLine[]>([newLine()]);
  const [error, setError] = useState('');
  const chosen = customers.find((c) => c.id === customer);
  const credit = creditText(chosen?.credit);
  async function save() {
    try {
      const o = await run<{ id: string; status: string }>(
        '/wholesale/orders',
        {
          customerId: customer,
          deliveryDate: delivery,
          customerReference: reference.trim() || null,
          notes: null,
          lines: commandLines(lines),
        },
        undefined,
        key.current,
      );
      onClose();
      onCreated(o.id);
    } catch (e) {
      setError((e as Error).message);
    }
  }
  return (
    <Overlay
      title="New wholesale order"
      subtitle="Priced from the customer's price list"
      onClose={onClose}
      wide
    >
      <div className="branch-form">
        <label className="field">
          <span>Customer</span>
          <select value={customer} onChange={(e) => setCustomer(e.target.value)}>
            {customers.map((c) => (
              <option key={c.id} value={c.id}>
                {c.name}
              </option>
            ))}
          </select>
        </label>
        {chosen && (
          <p className={`wholesale-credit${credit.over ? ' over' : ''}`}>
            <strong>{credit.text}</strong>
            <small>
              {chosen.price_list_name ? `Price list ${chosen.price_list_name}` : 'Till prices'} ·{' '}
              {chosen.payment_days ? `${chosen.payment_days} days` : 'cash'} · from {chosen.branch_name}
            </small>
          </p>
        )}
        <label className="field">
          <span>Delivery day</span>
          <input
            type="date"
            value={delivery}
            min={today()}
            onChange={(e) => setDelivery(e.target.value || today())}
          />
        </label>
        <label className="field">
          <span>Customer reference (PO)</span>
          <input value={reference} maxLength={80} onChange={(e) => setReference(e.target.value)} />
        </label>
        <LinesEditor lines={lines} onChange={setLines} disabled={busy} />
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="branch-actions">
          <button
            type="button"
            className="button primary"
            disabled={busy || !customer}
            onClick={() => void save()}
          >
            Place order
          </button>
        </div>
      </div>
    </Overlay>
  );
}

function OrderView({ id, onClose }: { id: string; onClose: () => void }) {
  const order = useOrder(id);
  const o = order.data;
  return (
    <Overlay
      title={o ? `Wholesale order ${o.number}` : 'Wholesale order'}
      subtitle={o ? `${o.customer_name} · ${date(o.delivery_date)}` : undefined}
      onClose={onClose}
      wide
    >
      <QueryState pending={order.isPending} error={order.error} retry={() => void order.refetch()}>
        {o && <OrderBody key={`${o.id}:${o.status}:${o.override_at ?? ''}`} o={o} />}
      </QueryState>
    </Overlay>
  );
}

function OrderBody({ o }: { o: OrderDetail }) {
  const { run, busy } = useWholesaleCommand();
  const [reason, setReason] = useState('');
  const [error, setError] = useState('');
  const credit = creditText(o.credit);
  async function act(fn: () => Promise<unknown>) {
    try {
      await fn();
      setError('');
    } catch (e) {
      setError((e as Error).message);
    }
  }
  const held = o.status === 'HELD';
  return (
    <div className="branch-form">
      <p>
        <Badge value={held ? 'On hold' : o.status} /> {money(o.total)} · from {o.branch_name}
        {o.customer_reference && ` · PO ${o.customer_reference}`}
      </p>
      <p className={`wholesale-credit${credit.over ? ' over' : ''}`}>
        <strong>{credit.text}</strong>
        {o.override_reason && (
          <small>
            Credit override by {text(o.override_by)}: {o.override_reason}
          </small>
        )}
      </p>
      <Table
        rows={tableRows(o.lines, (l) => l.id)}
        compact
        columns={[
          { label: 'Product', render: (r) => text(r.name) },
          { label: 'Quantity', render: (r) => `${fmt(r.quantity, 3)} ${text(r.uom)}` },
          { label: 'Delivered', render: (r) => fmt(r.delivered, 3) },
          { label: 'Price', render: (r) => money(r.unit_price) },
          { label: 'Total', render: (r) => money(r.line_total) },
        ]}
      />
      {held && o.can.override && !o.override_reason && (
        <label className="field">
          <span>Override reason</span>
          <input value={reason} maxLength={400} onChange={(e) => setReason(e.target.value)} />
        </label>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      <div className="branch-actions">
        {o.delivery_note && (
          <>
            <button
              type="button"
              className="button secondary"
              onClick={() => printHtml(deliveryNote(o, '80'))}
            >
              <Printer size={14} />
              Delivery note 80 mm
            </button>
            <button
              type="button"
              className="button secondary"
              onClick={() => printHtml(deliveryNote(o, 'A4'))}
            >
              <Printer size={14} />
              Delivery note A4
            </button>
          </>
        )}
        <span className="bake-spacer" />
        {o.can.orders && (held || o.status === 'OPEN') && (
          <button
            type="button"
            className="button secondary"
            disabled={busy}
            onClick={() =>
              void act(() =>
                run(
                  `/wholesale/orders/${o.id}/cancel`,
                  { reason: 'Cancelled by the customer' },
                  'Order cancelled.',
                ),
              )
            }
          >
            <X size={14} />
            Cancel
          </button>
        )}
        {held && o.can.override && !o.override_reason && (
          <button
            type="button"
            className="button secondary"
            disabled={busy || reason.trim().length < 5}
            onClick={() =>
              void act(() =>
                run(
                  `/wholesale/orders/${o.id}/override`,
                  { reason: reason.trim() },
                  'Credit limit overridden.',
                ),
              )
            }
          >
            <ShieldAlert size={14} />
            Override credit limit
          </button>
        )}
        {held && o.can.orders && (
          <button
            type="button"
            className="button primary"
            disabled={busy}
            onClick={() => void act(() => run(`/wholesale/orders/${o.id}/confirm`, {}, 'Order confirmed.'))}
          >
            <CheckCircle2 size={14} />
            Confirm
          </button>
        )}
        {o.status === 'OPEN' && o.can.deliver && (
          <button
            type="button"
            className="button primary"
            disabled={busy}
            onClick={() => void act(() => run(`/wholesale/orders/${o.id}/deliver`, {}, 'Delivered.'))}
          >
            <PackageCheck size={14} />
            Deliver
          </button>
        )}
        {o.status === 'DELIVERED' && o.can.invoice && (
          <button
            type="button"
            className="button primary"
            disabled={busy}
            onClick={() =>
              void act(() =>
                run(`/wholesale/orders/${o.id}/invoice`, { invoiceDate: today() }, 'Invoice posted.'),
              )
            }
          >
            <FileText size={14} />
            Invoice
          </button>
        )}
      </div>
    </div>
  );
}
