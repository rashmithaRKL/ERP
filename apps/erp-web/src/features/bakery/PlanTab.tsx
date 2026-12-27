import { useEffect, useMemo, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { useQuery } from '@tanstack/react-query';
import { CalendarDays, ClipboardCheck, Factory, Printer, ShoppingCart, Wheat, X } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, Overlay } from '../../components';
import { request } from '../../lib/api';
import { fmt, money, num, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { QueryState } from '../inventory/shared';
import { useDebounced } from '../quality/shared';
import { printHtml } from '../receivables/statement';
import { BAKERY, useBakeryCommand, usePlan } from './api';
import type { Ingredient, Plan, PlanView } from './api';
import {
  bakerSheetHtml,
  bySection,
  confirmBody,
  edited,
  planReason,
  qty,
  startingQuantities,
  validQuantity,
} from './plan';
import { useLocale } from '../i18n/LocaleProvider';

const addDays = (day: string, days: number) => {
  const d = new Date(`${day}T12:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().substring(0, 10);
};

/**
 * The Plan tab of `/bake-plan`: a day's suggestions with their reasoning, editable quantities, the ingredients they
 * need against stock, and confirming; once confirmed, the baker's sheet, recording the bake (own recipes), production
 * orders (BOM products, Manufacturing workspaces) and a draft purchase order for the shortages.
 */
export function PlanTab({
  date,
  setDate,
  today,
}: {
  date: string;
  setDate: (d: string) => void;
  today: string;
}) {
  const [warehouse, setWarehouse] = useState('');
  const view = usePlan(date, warehouse);
  return (
    <QueryState pending={view.isPending} error={view.error} retry={() => void view.refetch()}>
      {view.data && (
        <PlanEditor
          key={`${view.data.date}:${view.data.warehouse_id}:${view.data.plan?.version ?? 0}:${view.data.plan?.status ?? ''}`}
          view={view.data}
          date={date}
          today={today}
          setDate={setDate}
          setWarehouse={setWarehouse}
        />
      )}
    </QueryState>
  );
}

function PlanEditor({
  view,
  date,
  today,
  setDate,
  setWarehouse,
}: {
  view: PlanView;
  date: string;
  today: string;
  setDate: (d: string) => void;
  setWarehouse: (w: string) => void;
}) {
  const { locale, status, t } = useLocale();
  const { can, notify } = useWorkspace();
  const data = useStateData();
  const { run, busy } = useBakeryCommand();
  const [quantities, setQuantities] = useState(() => startingQuantities(view));
  const [notes, setNotes] = useState(view.plan?.notes ?? '');
  const [dialog, setDialog] = useState<'bake' | 'orders' | 'cancel' | null>(null);
  const [error, setError] = useState('');
  const confirmKey = useRef(newRequestKey());
  const plan = view.plan;
  const locked = !!plan && plan.status !== 'CONFIRMED';
  const lines = useMemo(() => new Map((plan?.lines ?? []).map((l) => [l.item_id, l])), [plan]);
  const invalid = view.suggestions.filter((s) => !validQuantity(quantities[s.item_id] ?? '', s.uom));
  const dirty =
    !plan ||
    view.suggestions.some((s) => num(quantities[s.item_id]) !== num(lines.get(s.item_id)?.planned_quantity));
  const needs = useNeeds(view, quantities, dirty && !locked);
  const ingredients = needs ?? view.ingredients;
  const short = ingredients.filter((i) => num(i.short) > 0);
  const products = view.suggestions.filter((s) => num(quantities[s.item_id]) > 0).length;
  const units = view.suggestions.reduce((total, s) => total + num(quantities[s.item_id]), 0);
  const ownRecipes = (plan?.lines ?? []).filter(
    (l) =>
      num(l.planned_quantity) > 0 &&
      view.suggestions.find((s) => s.item_id === l.item_id)?.recipe_source !== 'BOM',
  );
  const bomLines = (plan?.lines ?? []).filter(
    (l) => view.suggestions.find((s) => s.item_id === l.item_id)?.recipe_source === 'BOM',
  );
  const pendingBake = ownRecipes.some((l) => l.baked_quantity == null);
  const pendingOrders = bomLines.some((l) => num(l.planned_quantity) > 0 && !l.production_order_id);

  useEffect(() => setError(''), [quantities]);

  async function confirm() {
    if (invalid.length) {
      setError(
        t('Check the quantity of {items} (whole pieces, not negative).', {
          items: invalid.map((s) => s.name).join(', '),
        }),
      );
      return;
    }
    try {
      await run<Plan>(
        '/bakery/plans',
        confirmBody(view, quantities, notes),
        plan ? t('Bake plan updated.') : t('Bake plan confirmed.'),
        confirmKey.current,
      );
      confirmKey.current = newRequestKey();
    } catch (e) {
      setError((e as Error).message);
    }
  }

  async function purchaseDraft() {
    if (!plan) return;
    try {
      const result = await run<{ purchase_order: { number: string } }>(
        `/bakery/plans/${plan.id}/purchase-draft`,
        {},
      );
      notify(
        t('Draft purchase order {number} created for the shortages.', {
          number: result.purchase_order.number,
        }),
      );
    } catch (e) {
      setError((e as Error).message);
    }
  }

  function printSheet() {
    printHtml(
      bakerSheetHtml(
        {
          business: text(data.company?.name),
          date: view.date,
          label: view.calendar
            ? `${view.calendar.label} · ${t('busier day ×{multiplier}', { multiplier: fmt(view.calendar.multiplier, 2) })}`
            : null,
          number: plan
            ? `${plan.number}${plan.status === 'CONFIRMED' ? '' : ` · ${status(plan.status)}`}`
            : t('Not confirmed'),
          lines: view.suggestions.map((s) => ({
            section: s.section,
            name: s.name,
            uom: s.uom,
            quantity: quantities[s.item_id],
            note:
              num(s.orders_quantity) > 0
                ? t('includes {quantity} for {orders}', {
                    quantity: qty(s.orders_quantity, s.uom),
                    orders: s.other_orders?.length
                      ? s.other_orders.map((o) => `${o.label.toLowerCase()} ${fmt(o.quantity)}`).join(', ')
                      : t('cake orders'),
                  })
                : undefined,
          })),
        },
        t,
        locale,
      ),
    );
  }

  return (
    <div className="bake-plan">
      <div className="bake-toolbar">
        <label className="field">
          <span>{t('Bake day')}</span>
          <input
            type="date"
            value={date}
            min={addDays(today, -14)}
            max={addDays(today, 60)}
            onChange={(e) => e.target.value && setDate(e.target.value)}
          />
        </label>
        {view.warehouses.length > 1 && (
          <label className="field">
            <span>{t('Shop')}</span>
            <select value={view.warehouse_id ?? ''} onChange={(e) => setWarehouse(e.target.value)}>
              {view.warehouses.map((w) => (
                <option key={w.id} value={w.id}>
                  {text(w.name)}
                </option>
              ))}
            </select>
          </label>
        )}
        {view.calendar && (
          <span className="bake-chip" title={t('From the bake calendar')}>
            <CalendarDays size={14} />
            {view.calendar.label}
            {num(view.calendar.multiplier) !== 1 && ` ×${fmt(view.calendar.multiplier, 2)}`}
          </span>
        )}
        <span className="bake-spacer" />
        <button type="button" className="button secondary" onClick={printSheet} disabled={!products}>
          <Printer size={15} />
          {t('Baker’s sheet')}
        </button>
      </div>

      <p className="bake-status" role="status">
        {plan
          ? `${plan.number} · ${
              plan.status === 'CONFIRMED'
                ? t('confirmed by {name}', { name: text(plan.confirmed_by_name) })
                : plan.status === 'BAKED'
                  ? plan.baked_by_name
                    ? t('baked · recorded by {name}', { name: plan.baked_by_name })
                    : t('baked')
                  : t('cancelled')
            } · ${t('version {version}', { version: plan.version })}`
          : t(
              'Suggested from the sales of the same weekday, the cake orders due and the stock still good that day. Change any quantity, then confirm.',
            )}
      </p>

      {view.suggestions.length === 0 ? (
        <Empty
          title={t('Nothing to plan yet')}
          body={t('Add a recipe for each product you bake on the Recipes tab and keep it on the daily plan.')}
        />
      ) : (
        <>
          {bySection(view.suggestions, t).map((group) => (
            <section key={group.section} className="bake-section">
              <h3>{group.section}</h3>
              <div
                className="bake-table"
                role="table"
                aria-label={t('{section} bake plan', { section: group.section })}
              >
                <div className="bake-row bake-head" role="row">
                  <span role="columnheader">{t('Product')}</span>
                  <span role="columnheader">{t('Why')}</span>
                  <span role="columnheader" className="n">
                    {t('Suggested')}
                  </span>
                  <span role="columnheader" className="n">
                    {t('Bake')}
                  </span>
                </div>
                {group.rows.map((s) => {
                  const line = lines.get(s.item_id);
                  const changed = edited(view, quantities, s.item_id);
                  return (
                    <div key={s.item_id} className="bake-row" role="row">
                      <span role="cell">
                        <strong>{s.name}</strong>
                        <small>
                          {s.sku}
                          {s.recipe_source === 'BOM' && ` · ${t('BOM')}`}
                          {line?.baked_quantity != null &&
                            ` · ${t('baked {quantity}', { quantity: qty(line.baked_quantity, s.uom) })}`}
                          {line?.production_order && ` · ${line.production_order}`}
                        </small>
                      </span>
                      <span role="cell" className="bake-reason">
                        {locale === 'en-LK' ? s.reason : planReason(s, view.date, t, locale)}
                      </span>
                      <span role="cell" className="n">
                        {qty(s.suggested_quantity, s.uom)}
                      </span>
                      <span role="cell" className="n">
                        <input
                          className={`bake-qty${changed ? ' edited' : ''}`}
                          aria-label={t('Bake {item}', { item: s.name })}
                          inputMode="decimal"
                          value={quantities[s.item_id] ?? ''}
                          disabled={locked || busy || !can('PLANNER', 'SALES')}
                          aria-invalid={!validQuantity(quantities[s.item_id] ?? '', s.uom)}
                          onChange={(e) => setQuantities({ ...quantities, [s.item_id]: e.target.value })}
                        />
                      </span>
                    </div>
                  );
                })}
              </div>
            </section>
          ))}
          {!locked && (
            <div className="bake-confirm">
              <label className="field">
                <span>{t('Notes for the bakers')}</span>
                <input value={notes} maxLength={1000} onChange={(e) => setNotes(e.target.value)} />
              </label>
              <span className="bake-totals">
                {t('{products} products · {units} units', { products: fmt(products), units: fmt(units) })}
              </span>
              <button
                type="button"
                className="button primary"
                disabled={busy || !can('PLANNER', 'SALES') || (!!plan && !dirty && notes === plan.notes)}
                onClick={() => void confirm()}
              >
                <ClipboardCheck size={15} />
                {plan ? t('Save changes') : t('Confirm plan')}
              </button>
            </div>
          )}
        </>
      )}
      {error && (
        <div className="form-error" role="alert">
          {error}
        </div>
      )}

      {plan && plan.status === 'CONFIRMED' && (
        <div className="bake-actions">
          {pendingBake && (
            <button
              type="button"
              className="button primary"
              disabled={busy || dirty}
              onClick={() => setDialog('bake')}
            >
              <Wheat size={15} />
              {t('Record bake')}
            </button>
          )}
          {view.manufacturing && pendingOrders && can('PLANNER') && (
            <button
              type="button"
              className="button secondary"
              disabled={busy || dirty}
              onClick={() => setDialog('orders')}
            >
              <Factory size={15} />
              {t('Create production orders')}
            </button>
          )}
          <button
            type="button"
            className="button secondary"
            disabled={busy}
            onClick={() => setDialog('cancel')}
          >
            <X size={15} />
            {t('Cancel plan')}
          </button>
          {dirty && <span className="bake-note">{t('Save the changes before recording the bake.')}</span>}
        </div>
      )}

      <IngredientNeeds
        ingredients={ingredients}
        short={short.length}
        draft={
          plan?.status === 'CONFIRMED' && view.procurement && can('PLANNER') && short.length && !dirty
            ? () => void purchaseDraft()
            : undefined
        }
        busy={busy}
      />

      {dialog === 'bake' && plan && (
        <RecordBakeDialog
          plan={plan}
          lines={ownRecipes.filter((l) => l.baked_quantity == null)}
          onClose={() => setDialog(null)}
        />
      )}
      {dialog === 'orders' && plan && (
        <ProductionOrdersDialog plan={plan} machines={view.machines} onClose={() => setDialog(null)} />
      )}
      {dialog === 'cancel' && plan && <CancelDialog plan={plan} onClose={() => setDialog(null)} />}
    </div>
  );
}

/** Ingredient needs of the quantities being edited, from the server's recipe explosion (debounced). */
function useNeeds(view: PlanView, quantities: Record<string, string>, enabled: boolean) {
  const params = new URLSearchParams();
  for (const s of view.suggestions) {
    const q = quantities[s.item_id];
    if (q && validQuantity(q, s.uom) && num(q) > 0) {
      params.append('item', s.item_id);
      params.append('quantity', q);
    }
  }
  const query = useDebounced(params.toString(), 400);
  const needs = useQuery({
    queryKey: [BAKERY, 'needs', query],
    enabled: enabled && query !== '',
    queryFn: ({ signal }) =>
      request<{ ingredients: Ingredient[] }>(`/bakery/plan/needs?${query}`, undefined, undefined, { signal }),
  });
  if (!enabled) return undefined;
  if (query === '') return [];
  return needs.data?.ingredients;
}

function IngredientNeeds({
  ingredients,
  short,
  draft,
  busy,
}: {
  ingredients: Ingredient[];
  short: number;
  draft?: () => void;
  busy: boolean;
}) {
  const { t } = useLocale();
  if (!ingredients.length) return null;
  const shortValue = ingredients.reduce((total, i) => total + num(i.short_value), 0);
  return (
    <section className="bake-section bake-ingredients">
      <h3>
        {t('Ingredients')}
        <small>
          {short
            ? shortValue
              ? t('{count} short · about {amount} to buy', { count: fmt(short), amount: money(shortValue) })
              : t('{count} short', { count: fmt(short) })
            : t('Everything is in stock')}
        </small>
      </h3>
      <div className="bake-table" role="table" aria-label={t('Ingredients needed')}>
        <div className="bake-row bake-ing bake-head" role="row">
          <span role="columnheader">{t('Ingredient')}</span>
          <span role="columnheader" className="n">
            {t('Needed')}
          </span>
          <span role="columnheader" className="n">
            {t('In stock')}
          </span>
          <span role="columnheader" className="n">
            {t('Short')}
          </span>
        </div>
        {ingredients.map((i) => (
          <div key={i.item_id} className={`bake-row bake-ing${num(i.short) > 0 ? ' short' : ''}`} role="row">
            <span role="cell">
              <strong>{i.name}</strong>
              <small>{i.sku}</small>
            </span>
            <span role="cell" className="n">
              {qty(i.needed, i.uom)}
            </span>
            <span role="cell" className="n">
              {i.stocked ? qty(i.available, i.uom) : '—'}
            </span>
            <span role="cell" className="n">
              {num(i.short) > 0 ? qty(i.short, i.uom) : '—'}
            </span>
          </div>
        ))}
      </div>
      {draft && (
        <button type="button" className="button secondary" disabled={busy} onClick={draft}>
          <ShoppingCart size={15} />
          {t('Draft a purchase order for the shortages')}
        </button>
      )}
    </section>
  );
}

function RecordBakeDialog({
  plan,
  lines,
  onClose,
}: {
  plan: Plan;
  lines: Plan['lines'];
  onClose: () => void;
}) {
  const { t } = useLocale();
  const { run, busy } = useBakeryCommand();
  const key = useRef(newRequestKey());
  const [made, setMade] = useState<Record<string, string>>(() =>
    Object.fromEntries(lines.map((l) => [l.item_id, text(num(l.planned_quantity))])),
  );
  const [error, setError] = useState('');
  async function submit(e: FormEvent) {
    e.preventDefault();
    const bad = lines.filter((l) => !validQuantity(made[l.item_id] ?? '', l.uom));
    if (bad.length)
      return setError(t('Check the quantity of {items}.', { items: bad.map((l) => l.name).join(', ') }));
    try {
      await run(
        `/bakery/plans/${plan.id}/bake`,
        { lines: lines.map((l) => ({ itemId: l.item_id, quantity: made[l.item_id] })) },
        t('Bake recorded: products in stock, ingredients used.'),
        key.current,
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={t('Record the bake')}
      subtitle={t(
        "Enter what came out of the oven. The products go into the shop's stock and their ingredients are used from the store, at cost.",
      )}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="bake-dialog">
          {lines.map((l) => (
            <label key={l.item_id} className="field bake-made">
              <span>
                {l.name}{' '}
                <small>{t('planned {quantity}', { quantity: qty(l.planned_quantity, l.uom) })}</small>
              </span>
              <input
                inputMode="decimal"
                value={made[l.item_id] ?? ''}
                onChange={(e) => setMade({ ...made, [l.item_id]: e.target.value })}
                aria-invalid={!validQuantity(made[l.item_id] ?? '', l.uom)}
              />
            </label>
          ))}
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            {t('Cancel')}
          </button>
          <button className="button primary" disabled={busy}>
            {t('Record bake')}
          </button>
        </div>
      </form>
    </Overlay>
  );
}

function ProductionOrdersDialog({
  plan,
  machines,
  onClose,
}: {
  plan: Plan;
  machines: PlanView['machines'];
  onClose: () => void;
}) {
  const { t } = useLocale();
  const { run, busy } = useBakeryCommand();
  const key = useRef(newRequestKey());
  const [machine, setMachine] = useState(text(machines[0]?.id));
  const [error, setError] = useState('');
  async function submit(e: FormEvent) {
    e.preventDefault();
    try {
      await run(
        `/bakery/plans/${plan.id}/production-orders`,
        { machineId: machine },
        t('Production orders drafted.'),
        key.current,
      );
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={t('Create production orders')}
      subtitle={t(
        'One draft manufacturing order per product made from an approved BOM, due on the bake day.',
      )}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        <div className="bake-dialog">
          <label className="field">
            <span>{t('Work center')}</span>
            <select value={machine} required onChange={(e) => setMachine(e.target.value)}>
              {machines.map((m) => (
                <option key={m.id} value={m.id}>
                  {text(m.code)} · {text(m.name)}
                </option>
              ))}
            </select>
          </label>
          {error && (
            <div className="form-error" role="alert">
              {error}
            </div>
          )}
        </div>
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            {t('Cancel')}
          </button>
          <button className="button primary" disabled={busy || !machine}>
            {t('Create orders')}
          </button>
        </div>
      </form>
    </Overlay>
  );
}

function CancelDialog({ plan, onClose }: { plan: Plan; onClose: () => void }) {
  const { t } = useLocale();
  const { run, busy } = useBakeryCommand();
  const key = useRef(newRequestKey());
  const [error, setError] = useState('');
  async function submit(e: FormEvent) {
    e.preventDefault();
    try {
      await run(`/bakery/plans/${plan.id}/cancel`, {}, t('Bake plan cancelled.'), key.current);
      onClose();
    } catch (err) {
      setError((err as Error).message);
    }
  }
  return (
    <Overlay
      title={t('Cancel {number}?', { number: plan.number })}
      subtitle={t('The day goes back to the suggestions. Nothing was posted.')}
      onClose={() => !busy && onClose()}
    >
      <form onSubmit={submit}>
        {error && (
          <div className="form-error" role="alert">
            {error}
          </div>
        )}
        <div className="dialog-footer">
          <button type="button" className="button secondary" disabled={busy} onClick={onClose}>
            {t('Keep the plan')}
          </button>
          <button className="button primary danger" disabled={busy}>
            {t('Cancel plan')}
          </button>
        </div>
      </form>
    </Overlay>
  );
}
