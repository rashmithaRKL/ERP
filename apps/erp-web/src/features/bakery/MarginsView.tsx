import { useMemo, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { BellRing, Calculator, Plus, RefreshCw, Tag, Trash2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Overlay } from '../../components';
import { date, fmt, money, num, text, today } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState } from '../inventory/shared';
import { PRICE_KEEPERS, useBakeryCommand, useBakerySettings, useMargins, useWhatIf } from './api';
import type { Margin, Margins, WhatIfIngredient } from './api';
import { qty, sortMargins, sparkline } from './plan';
import type { MarginSort } from './plan';
import { COST_METHOD } from './SettingsTab';

const SORTS: [MarginSort, string][] = [
  ['margin', 'Lowest margin first'],
  ['margin-desc', 'Highest margin first'],
  ['cost', 'Highest cost first'],
  ['name', 'Name'],
];

const pct = (value: unknown) => (value == null ? '—' : `${fmt(value, 1)} %`);

/**
 * `/margins`: each recipe product's cost per unit (ingredients at the chosen cost method, sub-recipes rolled up,
 * labour and overhead per batch), its till price net of tax, the margin and its recent history; open margin alerts;
 * recording a supplier's new price (which recomputes every product that uses the ingredient); and the what-if.
 */
export function MarginsView() {
  const { can, notify } = useWorkspace();
  const [method, setMethod] = useState('');
  const margins = useMargins(method);
  const [sort, setSort] = useState<MarginSort>('margin');
  const [open, setOpen] = useState('');
  const [dialog, setDialog] = useState<'price' | 'thresholds' | null>(null);
  const { run, busy } = useBakeryCommand();
  const m = margins.data;
  const rows = useMemo(() => (m ? sortMargins(m.products, sort) : []), [m, sort]);
  const keeper = can(...PRICE_KEEPERS);
  const below = m?.products.filter((p) => p.below_threshold).length ?? 0;
  const openAlerts = m?.alerts.filter((a) => a.status === 'OPEN') ?? [];

  return (
    <QueryState pending={margins.isPending} error={margins.error} retry={() => void margins.refetch()}>
      {m && (
        <div className="bake-margins">
          <div className="summary-strip">
            <div>
              <span>Products costed</span>
              <strong>{fmt(m.products.length)}</strong>
            </div>
            <div>
              <span>Below target margin</span>
              <strong className={below ? 'acc-attention' : undefined}>{fmt(below)}</strong>
            </div>
            <div>
              <span>Target margin</span>
              <strong>{pct(m.threshold_pct)}</strong>
            </div>
          </div>
          {openAlerts.length > 0 && (
            <section className="bake-alerts" aria-label="Margin alerts">
              {openAlerts.map((a) => (
                <p key={a.id}>
                  <BellRing size={15} />
                  <span>
                    <strong>{a.name}</strong> is at {pct(a.margin_pct)}, under its {pct(a.threshold_pct)}{' '}
                    target: cost {money(a.unit_cost)}, price {money(a.price)}.<small>{a.cause}</small>
                  </span>
                </p>
              ))}
            </section>
          )}
          <div className="bake-toolbar">
            <label className="field">
              <span>Sort</span>
              <select value={sort} onChange={(e) => setSort(e.target.value as MarginSort)}>
                {SORTS.map(([value, label]) => (
                  <option key={value} value={value}>
                    {label}
                  </option>
                ))}
              </select>
            </label>
            <label className="field">
              <span>Ingredient cost</span>
              <select value={method || m.method} onChange={(e) => setMethod(e.target.value)}>
                {Object.entries(COST_METHOD).map(([value, label]) => (
                  <option key={value} value={value}>
                    {label}
                  </option>
                ))}
              </select>
            </label>
            <span className="bake-spacer" />
            {keeper && (
              <>
                <button type="button" className="button secondary" onClick={() => setDialog('thresholds')}>
                  <Tag size={15} />
                  Targets by category
                </button>
                <button
                  type="button"
                  className="button secondary"
                  disabled={busy}
                  onClick={() =>
                    void run('/bakery/margins/recompute', {}, 'Margins recomputed.').catch((e: Error) =>
                      notify(e.message),
                    )
                  }
                >
                  <RefreshCw size={15} />
                  Recompute
                </button>
                <button type="button" className="button primary" onClick={() => setDialog('price')}>
                  <Plus size={15} />
                  Supplier price
                </button>
              </>
            )}
          </div>
          {rows.length === 0 ? (
            <Empty
              title="No recipes yet"
              body="Add recipes on the Bake plan page to see what each product costs to make."
            />
          ) : (
            <div className="bake-table" role="table" aria-label="Product margins">
              <div className="bake-row bake-margin bake-head" role="row">
                <span role="columnheader">Product</span>
                <span role="columnheader" className="n">
                  Cost
                </span>
                <span role="columnheader" className="n">
                  Price
                </span>
                <span role="columnheader" className="n">
                  Margin
                </span>
                <span role="columnheader">Trend</span>
              </div>
              {rows.map((p) => (
                <MarginRow
                  key={p.item_id}
                  margin={p}
                  open={open === p.item_id}
                  toggle={() => setOpen(open === p.item_id ? '' : p.item_id)}
                />
              ))}
            </div>
          )}
          <WhatIfPanel margins={m} method={method || m.method} />
          {dialog === 'price' && <PriceDialog ingredients={m.ingredients} onClose={() => setDialog(null)} />}
          {dialog === 'thresholds' && <ThresholdsDialog onClose={() => setDialog(null)} />}
        </div>
      )}
    </QueryState>
  );
}

function MarginRow({ margin: p, open, toggle }: { margin: Margin; open: boolean; toggle: () => void }) {
  const points = sparkline(p.history);
  return (
    <>
      <button
        type="button"
        className={`bake-row bake-margin bake-row-button${p.below_threshold ? ' below' : ''}`}
        aria-expanded={open}
        onClick={toggle}
      >
        <span>
          <strong>{p.name}</strong>
          <small>
            {p.sku}
            {p.category && ` · ${p.category}`}
          </small>
        </span>
        <span className="n">{money(p.unit_cost)}</span>
        <span className="n">{p.price == null ? 'no price' : money(p.price)}</span>
        <span className="n">
          <strong className={p.below_threshold ? 'acc-attention' : undefined}>{pct(p.margin_pct)}</strong>
          <small>{p.margin_amount == null ? '' : money(p.margin_amount)}</small>
        </span>
        <span>
          {points ? (
            <svg
              className="bake-spark"
              viewBox="0 0 80 22"
              width="80"
              height="22"
              role="img"
              aria-label={`Margin history of ${p.name}`}
            >
              <polyline points={points} fill="none" stroke="currentColor" strokeWidth="1.6" />
            </svg>
          ) : (
            <small>—</small>
          )}
        </span>
      </button>
      {open && (
        <div className="bake-breakdown">
          <ul>
            {p.parts.map((part) => (
              <li key={part.item_id}>
                <span>
                  {part.name}{' '}
                  <small>
                    {qty(part.per_unit)} at {money(part.unit_cost)}
                  </small>
                </span>
                <span>{money(part.cost)}</span>
              </li>
            ))}
            {num(p.labour_overhead) > 0 && (
              <li>
                <span>Labour and overhead</span>
                <span>{money(p.labour_overhead)}</span>
              </li>
            )}
          </ul>
          <p>
            Target {pct(p.threshold_pct)}
            {p.gross_price != null &&
              num(p.gross_price) !== num(p.price) &&
              ` · till price ${money(p.gross_price)} with tax`}
            {p.history.length > 0 &&
              ` · last change ${date(p.history[p.history.length - 1].at)}: ${p.history[p.history.length - 1].cause}`}
          </p>
        </div>
      )}
    </>
  );
}

function WhatIfPanel({ margins, method }: { margins: Margins; method: string }) {
  const [changes, setChanges] = useState<{ itemId: string; cost: string }[]>([{ itemId: '', cost: '' }]);
  const [target, setTarget] = useState('');
  const result = useWhatIf(changes, target, method);
  const ingredient = (id: string) => margins.ingredients.find((i) => i.item_id === id);
  const rows = result.data?.products ?? [];
  return (
    <section className="bake-section bake-whatif">
      <h3>
        What if
        <small>
          Try an ingredient price and see every product it reaches, with the price for the target margin.
        </small>
      </h3>
      <div className="bake-whatif-form">
        {changes.map((c, index) => {
          const i = ingredient(c.itemId);
          return (
            <div key={index} className="bake-line">
              <select
                aria-label={`What-if ingredient ${index + 1}`}
                value={c.itemId}
                onChange={(e) =>
                  setChanges(changes.map((x, n) => (n === index ? { ...x, itemId: e.target.value } : x)))
                }
              >
                <option value="">Choose an ingredient…</option>
                {margins.ingredients.map((x) => (
                  <option key={x.item_id} value={x.item_id}>
                    {x.name} (now {money(x.unit_cost)}/{x.uom})
                  </option>
                ))}
              </select>
              <input
                aria-label={`New price ${index + 1}`}
                inputMode="decimal"
                placeholder={i ? `Rs. per ${i.uom}` : 'New price'}
                value={c.cost}
                onChange={(e) =>
                  setChanges(changes.map((x, n) => (n === index ? { ...x, cost: e.target.value } : x)))
                }
              />
              {changes.length > 1 && (
                <button
                  type="button"
                  className="icon-button"
                  aria-label={`Remove what-if ingredient ${index + 1}`}
                  onClick={() => setChanges(changes.filter((_, n) => n !== index))}
                >
                  <Trash2 size={14} />
                </button>
              )}
            </div>
          );
        })}
        <div className="bake-line">
          <button
            type="button"
            className="button secondary small"
            disabled={changes.length >= 10}
            onClick={() => setChanges([...changes, { itemId: '', cost: '' }])}
          >
            <Plus size={13} />
            Another ingredient
          </button>
          <label className="field bake-target">
            <span>Target margin %</span>
            <input
              inputMode="decimal"
              placeholder={`each product's (${fmt(margins.threshold_pct, 0)} %)`}
              value={target}
              onChange={(e) => setTarget(e.target.value)}
            />
          </label>
        </div>
      </div>
      {changes.some((c) => c.itemId && c.cost !== '') && (
        <QueryState pending={result.isPending} error={result.error} retry={() => void result.refetch()}>
          {rows.length === 0 ? (
            <p className="bake-note">No product uses this ingredient.</p>
          ) : (
            <div className="bake-table" role="table" aria-label="What-if impact">
              <div className="bake-row bake-whatif-row bake-head" role="row">
                <span role="columnheader">Product</span>
                <span role="columnheader" className="n">
                  Cost now → then
                </span>
                <span role="columnheader" className="n">
                  Margin now → then
                </span>
                <span role="columnheader" className="n">
                  Suggested price
                </span>
              </div>
              {rows.map((r) => (
                <div
                  key={r.item_id}
                  className={`bake-row bake-whatif-row${r.below_target ? ' below' : ''}`}
                  role="row"
                >
                  <span role="cell">
                    <strong>{r.name}</strong>
                    <small>{r.sku}</small>
                  </span>
                  <span role="cell" className="n">
                    {money(r.unit_cost)} → {money(r.new_unit_cost)}
                  </span>
                  <span role="cell" className="n">
                    {pct(r.margin_pct)} →{' '}
                    <strong className={r.below_target ? 'acc-attention' : undefined}>
                      {pct(r.new_margin_pct)}
                    </strong>
                  </span>
                  <span role="cell" className="n">
                    {r.suggested_price == null ? (
                      '—'
                    ) : r.below_target ? (
                      money(r.suggested_price)
                    ) : (
                      <small>keep {money(r.gross_price)}</small>
                    )}
                  </span>
                </div>
              ))}
            </div>
          )}
        </QueryState>
      )}
    </section>
  );
}

function PriceDialog({ ingredients, onClose }: { ingredients: WhatIfIngredient[]; onClose: () => void }) {
  const { notify } = useWorkspace();
  const { run, busy } = useBakeryCommand();
  const key = useRef(newRequestKey());
  const [itemId, setItemId] = useState('');
  const [error, setError] = useState('');
  const i = ingredients.find((x) => x.item_id === itemId);
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const v = (name: string) => text(form.get(name)).trim();
    try {
      const result = await run<{ margins: { raised: number; snapshots: number } }>(
        '/bakery/ingredient-prices',
        { itemId, unitCost: v('unitCost'), effectiveFrom: v('effectiveFrom') || null, note: v('note') },
        undefined,
        key.current,
      );
      const raised = num(result.margins?.raised);
      notify(
        raised
          ? `Price recorded. ${raised} product${raised === 1 ? '' : 's'} fell below the target margin.`
          : 'Price recorded; margins updated.',
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title="Supplier price"
      subtitle="A supplier's new price of an ingredient. Every product that uses it, directly or through a sub-recipe, is costed again; a margin below its target raises an alert."
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="bake-dialog">
          <label className="field">
            <span>Ingredient</span>
            <select value={itemId} required onChange={(e) => setItemId(e.target.value)}>
              <option value="">Choose an ingredient…</option>
              {ingredients.map((x) => (
                <option key={x.item_id} value={x.item_id}>
                  {x.name} · used in {fmt(x.used_in)}
                </option>
              ))}
            </select>
          </label>
          <label className="field">
            <span>Price per {i?.uom ?? 'unit'} (Rs.)</span>
            <input
              name="unitCost"
              required
              inputMode="decimal"
              pattern="[0-9]+(\.[0-9]{1,6})?"
              placeholder={i ? text(num(i.unit_cost)) : ''}
            />
          </label>
          <label className="field">
            <span>From</span>
            <input name="effectiveFrom" type="date" max={today()} defaultValue={today()} />
          </label>
          <label className="field">
            <span>Note</span>
            <input name="note" maxLength={200} placeholder="Supplier, invoice…" />
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy || !itemId}>
            <Calculator size={15} />
            Record price
          </button>
        </div>
      </form>
    </Overlay>
  );
}

function ThresholdsDialog({ onClose }: { onClose: () => void }) {
  const settings = useBakerySettings();
  const { run, busy } = useBakeryCommand();
  const [values, setValues] = useState<Record<string, string>>({});
  const [error, setError] = useState('');
  const categories = settings.data?.categories ?? [];
  const value = (id: string, current: unknown) => values[id] ?? (current == null ? '' : text(num(current)));
  async function save(e: FormEvent) {
    e.preventDefault();
    try {
      for (const c of categories) {
        const next = value(c.id, c.threshold_pct).trim();
        const before = c.threshold_pct == null ? '' : text(num(c.threshold_pct));
        if (next === before) continue;
        await run('/bakery/margin-thresholds', { categoryId: c.id, thresholdPct: next === '' ? null : next });
      }
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title="Target margin by category"
      subtitle={`Empty uses the workspace target (${fmt(settings.data?.margin_threshold_pct, 0)} %). Celebration cakes can carry a higher one than bread.`}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={save}>
        <QueryState pending={settings.isPending} error={settings.error} retry={() => void settings.refetch()}>
          <div className="bake-dialog">
            {categories.length === 0 && (
              <p className="bake-note">The workspace has no product categories yet.</p>
            )}
            {categories.map((c) => (
              <label key={c.id} className="field">
                <span>{c.name}</span>
                <input
                  inputMode="decimal"
                  pattern="[0-9]{1,2}(\.[0-9]{1,6})?"
                  value={value(c.id, c.threshold_pct)}
                  onChange={(e) => setValues({ ...values, [c.id]: e.target.value })}
                />
              </label>
            ))}
            {error && (
              <div className="form-error" role="alert">
                {error}
              </div>
            )}
          </div>
        </QueryState>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            Cancel
          </button>
          <button className="button primary" disabled={busy}>
            Save targets
          </button>
        </div>
      </form>
    </Overlay>
  );
}
