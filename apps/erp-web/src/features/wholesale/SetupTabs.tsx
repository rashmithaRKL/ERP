import { useRef, useState } from 'react';
import { CalendarPlus, FileText, Pencil, Plus, Trash2 } from 'lucide-react';
import { useStateData } from '../../app/workspace';
import { Badge, Empty, FormDialog, LookupPicker, Overlay, Table, lookupField } from '../../components';
import type { FormSpec } from '../../components';
import { request } from '../../lib/api';
import { fmt, money, num, text, today } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { commandLines, tableRows, useBranches } from '../branches/api';
import { LinesEditor, newLine } from '../branches/LinesEditor';
import type { EditorLine } from '../branches/LinesEditor';
import type { Statement } from '../receivables/api';
import { printHtml, statementHtml } from '../receivables/statement';
import { WEEKDAYS, creditText, useWholesaleCommand, weekdaysText } from './api';
import type { Customer, Overview, PriceList, StandingOrder } from './api';

const addDays = (day: string, days: number) => {
  const d = new Date(`${day}T12:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().substring(0, 10);
};

/** The Customers tab of `/wholesale`: cafés, supermarkets and other trade customers with their price list, branch and credit. */
export function CustomersTab({ data }: { data: Overview }) {
  const { run } = useWholesaleCommand();
  const branches = useBranches();
  const state = useStateData();
  const [form, setForm] = useState<FormSpec>();
  const [error, setError] = useState('');

  function edit(c?: Customer) {
    const list = branches.data?.branches ?? [];
    const central = list.find((b) => b.kind === 'CENTRAL') ?? list[0];
    setForm({
      title: c ? `Edit ${c.name}` : 'Add a wholesale customer',
      description: c
        ? undefined
        : "Payment terms and the credit limit are the customer's own (Sales → Customers); the price list and branch are set here.",
      submit: 'Save customer',
      fields: [
        c
          ? {
              name: 'customerId',
              label: 'Customer',
              defaultValue: c.id,
              options: [{ value: c.id, label: c.name }],
            }
          : lookupField(
              'customerId',
              'Customer',
              'partners',
              { type: 'CUSTOMER', active: true },
              'customers',
            ),
        {
          name: 'priceListId',
          label: 'Price list',
          optional: true,
          defaultValue: c?.price_list_id ?? '',
          options: [
            { value: '', label: 'Till prices' },
            ...data.price_lists.filter((l) => l.active).map((l) => ({ value: l.id, label: l.name })),
          ],
        },
        {
          name: 'branchId',
          label: 'Supplied from',
          defaultValue: c?.branch_id ?? central?.id ?? '',
          options: list.map((b) => ({ value: b.id, label: b.name })),
        },
        {
          name: 'deliveryAddress',
          label: 'Delivery address',
          optional: true,
          defaultValue: c?.delivery_address ?? '',
        },
        {
          name: 'deliveryNotes',
          label: 'Delivery notes',
          optional: true,
          defaultValue: c?.delivery_notes ?? '',
        },
        {
          name: 'active',
          label: 'Status',
          defaultValue: c && !c.active ? 'false' : 'true',
          options: [
            { value: 'true', label: 'Active' },
            { value: 'false', label: 'Stopped' },
          ],
        },
      ],
      run: (v, key) =>
        run(
          '/wholesale/customers',
          {
            customerId: v.customerId,
            priceListId: v.priceListId || null,
            branchId: v.branchId,
            deliveryAddress: v.deliveryAddress.trim() || null,
            deliveryNotes: v.deliveryNotes.trim() || null,
            active: v.active === 'true',
          },
          'Wholesale customer saved.',
          key,
        ),
    });
  }

  async function statement(c: Customer) {
    try {
      const st = await request<Statement>(`/wholesale/customers/${c.id}/statement`);
      printHtml(statementHtml(st, text(state.company?.name)));
      setError('');
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <div className="branch-tab">
      {data.can.customers && (
        <div className="bake-toolbar">
          <span className="bake-spacer" />
          <button type="button" className="button primary" onClick={() => edit()}>
            <Plus size={14} />
            Add customer
          </button>
        </div>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}
      {data.customers.length === 0 ? (
        <Empty
          title="No wholesale customers"
          body="Add a café, supermarket or caterer that buys in bulk on credit."
        />
      ) : (
        <Table
          rows={tableRows(data.customers, (c) => c.id)}
          columns={[
            {
              label: 'Customer',
              render: (r) => (
                <span>
                  {text(r.name)} {!r.active && <Badge value="stopped" />}
                </span>
              ),
            },
            { label: 'Price list', render: (r) => text(r.price_list_name) || 'Till prices' },
            { label: 'Terms', render: (r) => (num(r.payment_days) ? `${fmt(r.payment_days)} days` : 'Cash') },
            {
              label: 'Credit',
              render: (r) => {
                const c = data.customers.find((x) => x.id === r.id);
                const t = creditText(c?.credit);
                return (
                  <span className={`wholesale-credit${t.over ? ' over' : ''}`}>
                    {t.over ? <strong>{t.text}</strong> : t.text}
                  </span>
                );
              },
            },
            { label: 'From', render: (r) => text(r.branch_name) },
            {
              label: '',
              render: (r) => {
                const c = data.customers.find((x) => x.id === r.id)!;
                return (
                  <span className="branch-actions">
                    {data.can.customers && (
                      <button type="button" className="text-button" onClick={() => edit(c)}>
                        <Pencil size={13} />
                        Edit
                      </button>
                    )}
                    {(data.can.customers || data.can.invoice) && (
                      <button type="button" className="text-button" onClick={() => void statement(c)}>
                        <FileText size={13} />
                        Statement
                      </button>
                    )}
                  </span>
                );
              },
            },
          ]}
        />
      )}
      {form && <FormDialog spec={form} onClose={() => setForm(undefined)} onSuccess={() => {}} />}
    </div>
  );
}

type Break = { key: string; item_id: string; name: string; min: string; price: string };
let breaks = 0;
const newBreak = (patch: Partial<Break> = {}): Break => ({
  key: `break-${++breaks}`,
  item_id: '',
  name: '',
  min: '1',
  price: '',
  ...patch,
});

/** A price list's rows to command lines; a product may have several breaks, each at a different minimum quantity. */
export function priceLines(rows: Break[]) {
  const seen = new Set<string>();
  const out: { itemId: string; minQuantity: string; unitPrice: string }[] = [];
  for (const r of rows) {
    if (!r.item_id) continue;
    const min = Number(r.min);
    const price = Number(r.price);
    if (!Number.isFinite(min) || min <= 0)
      throw new Error(`${r.name || 'A product'}: the minimum quantity must be above zero.`);
    if (!Number.isFinite(price) || price < 0) throw new Error(`${r.name || 'A product'}: enter the price.`);
    const k = `${r.item_id}@${min}`;
    if (seen.has(k)) throw new Error(`${r.name || 'A product'} has two prices from ${min}.`);
    seen.add(k);
    out.push({ itemId: r.item_id, minQuantity: String(min), unitPrice: String(price) });
  }
  if (!out.length) throw new Error('Add at least one price.');
  return out;
}

/** The Price lists tab of `/wholesale`: trade prices per product with quantity breaks (50 and over at a lower price). */
export function PriceListsTab({ data }: { data: Overview }) {
  const [editing, setEditing] = useState<PriceList | 'new' | null>(null);
  return (
    <div className="branch-tab">
      {data.can.price_lists && (
        <div className="bake-toolbar">
          <span className="bake-spacer" />
          <button type="button" className="button primary" onClick={() => setEditing('new')}>
            <Plus size={14} />
            New price list
          </button>
        </div>
      )}
      {data.price_lists.length === 0 ? (
        <Empty title="No price lists" body="Without a price list a wholesale customer pays the till price." />
      ) : (
        <div className="branch-cards">
          {data.price_lists.map((l) => (
            <article key={l.id} className="branch-card">
              <header>
                <strong>{l.name}</strong>
                <small>{l.code}</small>
                {!l.active && <Badge value="stopped" />}
              </header>
              <dl>
                {l.lines.map((x) => (
                  <div key={x.id} style={{ display: 'contents' }}>
                    <dt>
                      {x.name}
                      {num(x.min_quantity) > 1 ? ` ${fmt(x.min_quantity)}+` : ''}
                    </dt>
                    <dd>{money(x.unit_price)}</dd>
                  </div>
                ))}
              </dl>
              {data.can.price_lists && (
                <footer>
                  <button type="button" className="text-button" onClick={() => setEditing(l)}>
                    <Pencil size={13} />
                    Edit
                  </button>
                </footer>
              )}
            </article>
          ))}
        </div>
      )}
      {editing && (
        <PriceListEditor list={editing === 'new' ? null : editing} onClose={() => setEditing(null)} />
      )}
    </div>
  );
}

function PriceListEditor({ list, onClose }: { list: PriceList | null; onClose: () => void }) {
  const { run, busy } = useWholesaleCommand();
  const key = useRef(newRequestKey());
  const [code, setCode] = useState(list?.code ?? '');
  const [name, setName] = useState(list?.name ?? '');
  const [active, setActive] = useState(list?.active ?? true);
  const [rows, setRows] = useState<Break[]>(() =>
    list?.lines.length
      ? list.lines.map((l) =>
          newBreak({
            item_id: l.item_id,
            name: l.name,
            min: String(num(l.min_quantity)),
            price: String(num(l.unit_price)),
          }),
        )
      : [newBreak()],
  );
  const [error, setError] = useState('');
  const set = (k: string, patch: Partial<Break>) =>
    setRows((r) => r.map((x) => (x.key === k ? { ...x, ...patch } : x)));
  async function save() {
    try {
      await run(
        list ? `/wholesale/price-lists/${list.id}` : '/wholesale/price-lists',
        { code: code.trim().toUpperCase(), name: name.trim(), active, lines: priceLines(rows) },
        'Price list saved.',
        key.current,
      );
      onClose();
    } catch (e) {
      setError((e as Error).message);
    }
  }
  return (
    <Overlay title={list ? `Edit ${list.name}` : 'New price list'} onClose={onClose} wide>
      <div className="branch-form">
        <label className="field">
          <span>Code</span>
          <input value={code} maxLength={20} onChange={(e) => setCode(e.target.value)} />
        </label>
        <label className="field">
          <span>Name</span>
          <input value={name} maxLength={120} onChange={(e) => setName(e.target.value)} />
        </label>
        <label>
          <input type="checkbox" checked={active} onChange={(e) => setActive(e.target.checked)} /> Active
        </label>
        <fieldset className="branch-lines" disabled={busy}>
          <legend>Prices (a lower price from a larger quantity is a break)</legend>
          {rows.map((r, i) => (
            <div className="branch-line wholesale-break" key={r.key}>
              <LookupPicker
                kind="items"
                label={`Product ${i + 1}`}
                filter={{ type: 'FINISHED_GOOD', active: true }}
                value={r.item_id}
                onChange={(id, row) => set(r.key, { item_id: id, name: text(row?.name) })}
                placeholder="Search a product"
              />
              <input
                aria-label={`From quantity ${i + 1}`}
                inputMode="decimal"
                value={r.min}
                onChange={(e) => set(r.key, { min: e.target.value })}
              />
              <input
                aria-label={`Price ${i + 1}`}
                inputMode="decimal"
                placeholder="Rs."
                value={r.price}
                onChange={(e) => set(r.key, { price: e.target.value })}
              />
              <button
                type="button"
                className="icon-button"
                aria-label={`Remove price ${i + 1}`}
                onClick={() => setRows((x) => x.filter((y) => y.key !== r.key))}
              >
                <Trash2 size={15} />
              </button>
            </div>
          ))}
          <button type="button" className="text-button" onClick={() => setRows((x) => [...x, newBreak()])}>
            <Plus size={13} />
            Add price
          </button>
        </fieldset>
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="branch-actions">
          <button type="button" className="button primary" disabled={busy} onClick={() => void save()}>
            Save price list
          </button>
        </div>
      </div>
    </Overlay>
  );
}

/** The Standing orders tab of `/wholesale`: the same order on chosen weekdays, made into each delivery day's order. */
export function StandingOrdersTab({ data }: { data: Overview }) {
  const { run, busy } = useWholesaleCommand();
  const [editing, setEditing] = useState<StandingOrder | 'new' | null>(null);
  const [error, setError] = useState('');
  const tomorrow = addDays(today(), 1);
  return (
    <div className="branch-tab">
      {data.can.orders && (
        <div className="bake-toolbar">
          <span className="bake-spacer" />
          <button
            type="button"
            className="button secondary"
            disabled={busy || !data.standing_orders.some((s) => s.active)}
            onClick={() =>
              void run<{ orders: unknown[] }>('/wholesale/standing-orders/run', { date: tomorrow })
                .then((r) => setError(r.orders.length ? '' : 'Tomorrow’s orders were already made.'))
                .catch((e: Error) => setError(e.message))
            }
          >
            <CalendarPlus size={14} />
            Make tomorrow’s orders
          </button>
          <button type="button" className="button primary" onClick={() => setEditing('new')}>
            <Plus size={14} />
            New standing order
          </button>
        </div>
      )}
      {error && <p className="bake-note">{error}</p>}
      {data.standing_orders.length === 0 ? (
        <Empty
          title="No standing orders"
          body="A café's 30 tea buns every morning: set it once and each day's order is made at 2 pm the day before."
        />
      ) : (
        <Table
          rows={tableRows(data.standing_orders, (s) => s.id)}
          onRow={
            data.can.orders
              ? (r) => setEditing(data.standing_orders.find((s) => s.id === r.id) ?? null)
              : undefined
          }
          columns={[
            { label: 'Standing order', render: (r) => text(r.number) },
            { label: 'Customer', render: (r) => text(r.customer_name) },
            {
              label: 'Days',
              render: (r) => weekdaysText(data.standing_orders.find((s) => s.id === r.id)?.weekdays ?? []),
            },
            {
              label: 'Products',
              render: (r) =>
                (data.standing_orders.find((s) => s.id === r.id)?.lines ?? [])
                  .map((l) => `${l.name} ${fmt(l.quantity)}`)
                  .join(', '),
            },
            { label: 'Status', render: (r) => <Badge value={r.active ? 'active' : 'stopped'} /> },
          ]}
        />
      )}
      {editing && (
        <StandingOrderEditor
          order={editing === 'new' ? null : editing}
          customers={data.customers.filter((c) => c.active)}
          onClose={() => setEditing(null)}
        />
      )}
    </div>
  );
}

function StandingOrderEditor({
  order,
  customers,
  onClose,
}: {
  order: StandingOrder | null;
  customers: Customer[];
  onClose: () => void;
}) {
  const { run, busy } = useWholesaleCommand();
  const key = useRef(newRequestKey());
  const [customer, setCustomer] = useState(order?.customer_id ?? customers[0]?.id ?? '');
  const [days, setDays] = useState<number[]>(order?.weekdays ?? [1, 2, 3, 4, 5, 6, 7]);
  const [start, setStart] = useState(order?.start_date ?? today());
  const [end, setEnd] = useState(order?.end_date ?? '');
  const [active, setActive] = useState(order?.active ?? true);
  const [notes, setNotes] = useState(order?.notes ?? '');
  const [lines, setLines] = useState<EditorLine[]>(() =>
    order?.lines.length
      ? order.lines.map((l) =>
          newLine({ item_id: l.item_id, name: l.name, quantity: String(num(l.quantity)) }),
        )
      : [newLine()],
  );
  const [error, setError] = useState('');
  async function save() {
    try {
      if (!days.length) throw new Error('Choose at least one delivery day.');
      await run(
        order ? `/wholesale/standing-orders/${order.id}` : '/wholesale/standing-orders',
        {
          customerId: customer,
          weekdays: [...days].sort(),
          startDate: start,
          endDate: end || null,
          notes: notes.trim() || null,
          active,
          lines: commandLines(lines),
        },
        'Standing order saved.',
        key.current,
      );
      onClose();
    } catch (e) {
      setError((e as Error).message);
    }
  }
  return (
    <Overlay title={order ? `Standing order ${order.number}` : 'New standing order'} onClose={onClose} wide>
      <div className="branch-form">
        <label className="field">
          <span>Customer</span>
          <select value={customer} disabled={!!order} onChange={(e) => setCustomer(e.target.value)}>
            {(order && !customers.some((c) => c.id === order.customer_id)
              ? [{ id: order.customer_id, name: order.customer_name }]
              : customers
            ).map((c) => (
              <option key={c.id} value={c.id}>
                {c.name}
              </option>
            ))}
          </select>
        </label>
        <fieldset className="waste-choice">
          <legend>Delivery days</legend>
          {WEEKDAYS.map(([d, label]) => (
            <label key={d}>
              <input
                type="checkbox"
                checked={days.includes(d)}
                onChange={(e) => setDays((x) => (e.target.checked ? [...x, d] : x.filter((y) => y !== d)))}
              />
              {label}
            </label>
          ))}
        </fieldset>
        <label className="field">
          <span>From</span>
          <input type="date" value={start} onChange={(e) => setStart(e.target.value || today())} />
        </label>
        <label className="field">
          <span>Until (optional)</span>
          <input type="date" value={end} min={start} onChange={(e) => setEnd(e.target.value)} />
        </label>
        <LinesEditor lines={lines} onChange={setLines} disabled={busy} />
        <label className="field">
          <span>Notes</span>
          <input value={notes} maxLength={400} onChange={(e) => setNotes(e.target.value)} />
        </label>
        <label>
          <input type="checkbox" checked={active} onChange={(e) => setActive(e.target.checked)} /> Active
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
            disabled={busy || !customer}
            onClick={() => void save()}
          >
            Save standing order
          </button>
        </div>
      </div>
    </Overlay>
  );
}
