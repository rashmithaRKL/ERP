import { useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { FilePlus2, LoaderCircle } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, LookupPicker, Table } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text } from '../../lib/format';
import { newRequestKey } from '../../lib/idempotency';
import { Tabs } from '../../motion/motion';
import { LoadMore, QueryState, SearchBox, WarehouseFilter } from '../inventory/shared';
import { useDebounced } from '../inventory/api';
import { invalidatePurchasing } from '../purchasing/api';
import { hasModule } from '../subscription/modules';
import {
  draftOrderFor,
  groupId,
  groupValue,
  PROCUREMENT_MODULE,
  SOURCING_READ_ROLES,
  SOURCING_WRITE_ROLES,
  useReorderSuggestions,
  useStockLevels,
} from './api';
import type { ReorderFilters, ReorderGroup, ReorderSuggestions } from './api';
import { LifecycleBadge } from './LifecycleBadge';

const priceSources: Record<string, string> = {
  AGREED: 'agreed price',
  LAST: 'last purchase price',
  STANDARD: 'standard cost',
};
const skippedLabels: Record<string, string> = {
  phase_out: 'phase-out',
  discontinued: 'discontinued',
  blocked: 'blocked',
  inactive: 'inactive',
  not_purchasable: 'not purchasable',
};

/** Whether the role and plan can open the Reorder tab (suggestions need the procurement module). */
export function reorderViews(role: { allowed: (roles: string[]) => boolean }, procurement: boolean) {
  if (!role.allowed(SOURCING_READ_ROLES)) return [];
  return procurement ? ['suggestions', 'levels'] : ['levels'];
}

/**
 * MB-6d Inventory → Reorder: reorder suggestions grouped by supplier (`GET /api/purchases/reorder-suggestions`) with a
 * draft purchase order per group (`POST /api/purchases/orders`), and every per-warehouse stock level
 * (`GET /api/items/stock-levels`). Suggestions need the sales and procurement module.
 */
export function ReorderTab() {
  const workspace = useWorkspace();
  const views = reorderViews(workspace, hasModule(workspace.user, PROCUREMENT_MODULE));
  const [view, setView] = useState(views[0] || 'levels');
  if (!views.length)
    return (
      <Empty title="Not available for your role" body="Planners and the warehouse see reorder levels." />
    );
  return (
    <>
      {views.length > 1 && (
        <div className="sourcing-subtabs">
          <Tabs
            compact
            label="Reorder views"
            items={[
              { value: 'suggestions', label: 'Suggestions' },
              { value: 'levels', label: 'Stock levels' },
            ]}
            value={view}
            onChange={setView}
          />
        </div>
      )}
      {view === 'suggestions' && views.includes('suggestions') ? <Suggestions /> : <Levels />}
    </>
  );
}

function Suggestions() {
  const { warehouses } = useStateData();
  const [filters, setFilters] = useState<ReorderFilters>({
    warehouseId: '',
    supplierId: '',
    includePhaseOut: false,
  });
  const set = (patch: Partial<ReorderFilters>) => setFilters((f) => ({ ...f, ...patch }));
  const query = useReorderSuggestions(filters);
  const result = query.data;
  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <WarehouseFilter
            warehouses={warehouses.filter((w) => w.active !== false)}
            value={filters.warehouseId}
            onChange={(warehouseId) => set({ warehouseId })}
          />
          <div className="sourcing-supplier-filter">
            <LookupPicker
              kind="partners"
              label="Supplier"
              value={filters.supplierId}
              onChange={(supplierId) => set({ supplierId })}
              filter={{ type: 'SUPPLIER' }}
              emptyLabel="All suppliers"
              noun="suppliers"
            />
          </div>
          <label className="inv-check">
            <input
              type="checkbox"
              checked={filters.includePhaseOut}
              onChange={(e) => set({ includePhaseOut: e.target.checked })}
            />
            Include phase-out items
          </label>
        </div>
        {result && (
          <p className="muted inv-small">
            {fmt(result.lineCount)} {result.lineCount === 1 ? 'line' : 'lines'} as of {date(result.asOf)}
            {result.truncated &&
              ` · the first ${fmt(result.lineCount)} of ${fmt(result.totalLineCount)}; filter by warehouse or supplier for the rest`}
            {query.isFetching && <LoaderCircle size={12} className="spin" />}
          </p>
        )}
      </div>
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {result && <SuggestionGroups result={result} />}
      </QueryState>
    </>
  );
}

type Choice = { include: boolean; quantity: string };

function SuggestionGroups({ result }: { result: ReorderSuggestions }) {
  const { can, refresh, notify } = useWorkspace();
  const qc = useQueryClient();
  const buyer = can(...SOURCING_WRITE_ROLES);
  const [choices, setChoices] = useState<Record<string, Choice>>({});
  const [creating, setCreating] = useState('');
  const [errors, setErrors] = useState<Record<string, string>>({});
  const keys = useRef<Record<string, string>>({});
  const choice = (line: Row): Choice =>
    choices[text(line.key)] ?? { include: true, quantity: text(num(line.suggested_purchase_quantity)) };
  const include = (line: Row) => choice(line).include;
  const quantities = (group: ReorderGroup) =>
    Object.fromEntries(group.lines.map((l) => [text(l.key), choice(l).quantity]));
  function update(group: ReorderGroup, line: Row, patch: Partial<Choice>) {
    setChoices((all) => ({ ...all, [text(line.key)]: { ...choice(line), ...patch } }));
    delete keys.current[groupId(group)];
  }
  const skipped = Object.entries(result.skipped || {}).filter(([, n]) => num(n) > 0);

  async function createDraft(group: ReorderGroup) {
    const id = groupId(group);
    const body = draftOrderFor(group, result.asOf, include, quantities(group));
    if (!body) {
      setErrors((e) => ({ ...e, [id]: 'Choose at least one line with a quantity above zero.' }));
      return;
    }
    setCreating(id);
    setErrors((e) => ({ ...e, [id]: '' }));
    try {
      keys.current[id] ??= newRequestKey();
      const created = await request<Row>('/purchases/orders', body, keys.current[id]);
      delete keys.current[id];
      await Promise.all([invalidatePurchasing(qc), refresh()]);
      notify(
        `Draft purchase order ${text(created.number)} for ${group.supplier || 'a supplier to be chosen'} created successfully. Review and submit it in Purchasing.`,
      );
    } catch (problem) {
      setErrors((e) => ({ ...e, [id]: (problem as Error).message }));
    } finally {
      setCreating('');
    }
  }

  if (!result.groups.length)
    return (
      <>
        <Empty
          title="Nothing to reorder"
          body="Every item with a reorder point has enough stock and open orders. Set levels in an item's Suppliers & reorder tab."
        />
        {skipped.length > 0 && <Skipped skipped={skipped} />}
      </>
    );
  return (
    <div className="sourcing-groups">
      {skipped.length > 0 && <Skipped skipped={skipped} />}
      {result.groups.map((group) => {
        const id = groupId(group);
        const chosen = group.lines.filter(include).length;
        return (
          <section key={id} className="sourcing-group" aria-label={group.supplier || 'No supplier known'}>
            <header>
              <div className="cell-stack">
                <strong>{group.supplier || 'No supplier known'}</strong>
                <span>
                  {fmt(group.line_count)} {group.line_count === 1 ? 'line' : 'lines'} · estimated{' '}
                  {money(groupValue(group, include, quantities(group)))}
                  {!group.supplier_id && ' · the draft needs a supplier before it is submitted'}
                </span>
              </div>
              {buyer && (
                <button
                  className="button primary small"
                  disabled={!!creating || !chosen}
                  onClick={() => void createDraft(group)}
                >
                  {creating === id ? <LoaderCircle className="spin" size={13} /> : <FilePlus2 size={13} />}
                  Create draft PO{chosen !== group.lines.length ? ` (${chosen})` : ''}
                </button>
              )}
            </header>
            {errors[id] && (
              <p className="form-error" role="alert">
                {errors[id]}
              </p>
            )}
            <Table
              compact
              pageSize={100}
              label={`Suggestions for ${group.supplier || 'no supplier'}`}
              rows={group.lines.map((l) => ({ ...l, id: text(l.key) }))}
              columns={[
                ...(buyer
                  ? [
                      {
                        label: 'Order',
                        render: (r: Row) => (
                          <input
                            type="checkbox"
                            aria-label={`Include ${text(r.sku)}${r.warehouse ? ` in ${text(r.warehouse)}` : ''}`}
                            checked={include(r)}
                            onChange={(e) => update(group, r, { include: e.target.checked })}
                          />
                        ),
                      },
                    ]
                  : []),
                {
                  label: 'Item',
                  render: (r) => (
                    <div className="cell-stack">
                      <strong>
                        {text(r.name)} <LifecycleBadge status={r.lifecycle_status} quiet />
                      </strong>
                      <span>
                        {text(r.sku)} · {r.scope === 'ITEM' ? 'all warehouses' : text(r.warehouse)}
                        {r.supplier_source === 'ALTERNATE' &&
                          ' · preferred supplier inactive, next supplier used'}
                      </span>
                      {r.link_warning && <span className="negative">{text(r.link_warning)}</span>}
                    </div>
                  ),
                },
                {
                  label: 'Position',
                  render: (r) => (
                    <div className="cell-stack">
                      <strong className={r.below_min ? 'negative' : undefined}>
                        {fmt(r.position, 3)} {text(r.uom)}
                      </strong>
                      <span>
                        {fmt(r.available, 3)} available
                        {num(r.on_order) > 0 && ` + ${fmt(r.on_order, 3)} on order`}
                        {num(r.pending) > 0 && ` + ${fmt(r.pending, 3)} in drafts`}
                      </span>
                    </div>
                  ),
                },
                {
                  label: 'Levels',
                  render: (r) => (
                    <div className="cell-stack">
                      <strong>Reorder at {fmt(r.reorder_point, 3)}</strong>
                      <span>
                        min {fmt(r.min_qty, 3)}
                        {r.max_qty == null
                          ? ` · order ${fmt(r.reorder_qty, 3)}`
                          : ` · max ${fmt(r.max_qty, 3)}`}
                        {r.below_min ? ' · below minimum' : ''}
                      </span>
                    </div>
                  ),
                },
                {
                  label: 'Suggested',
                  render: (r) =>
                    buyer ? (
                      <label className="sourcing-qty">
                        <input
                          type="number"
                          min="0"
                          step="any"
                          inputMode="decimal"
                          aria-label={`Purchase quantity of ${text(r.sku)}`}
                          value={choice(r).quantity}
                          disabled={!include(r)}
                          onChange={(e) => update(group, r, { quantity: e.target.value })}
                        />
                        <span>
                          {text(r.purchase_unit)}
                          {text(r.purchase_unit) !== text(r.uom) &&
                            ` · ${fmt(r.suggested_quantity, 3)} ${text(r.uom)} suggested`}
                        </span>
                      </label>
                    ) : (
                      <div className="cell-stack">
                        <strong>
                          {fmt(r.suggested_purchase_quantity, 3)} {text(r.purchase_unit)}
                        </strong>
                        <span>
                          {fmt(r.suggested_quantity, 3)} {text(r.uom)}
                        </span>
                      </div>
                    ),
                },
                {
                  label: 'Price',
                  render: (r) => (
                    <div className="cell-stack">
                      <strong>{money(r.po_unit_cost)}</strong>
                      <span>
                        {priceSources[text(r.price_source)] || 'no price'}
                        {text(r.currency) && text(r.currency) !== result.currency
                          ? ` · ${text(r.currency)} ${fmt(r.unit_price, 2)}`
                          : ''}
                      </span>
                    </div>
                  ),
                },
                {
                  label: 'Expected',
                  render: (r) => (
                    <div className="cell-stack">
                      <strong>{date(r.expected_date)}</strong>
                      <span>{r.lead_time_days == null ? '—' : `${fmt(r.lead_time_days)} days`}</span>
                    </div>
                  ),
                },
              ]}
            />
          </section>
        );
      })}
    </div>
  );
}

function Skipped({ skipped }: { skipped: [string, number][] }) {
  return (
    <p className="sourcing-skipped muted">
      Left out:{' '}
      {skipped.map(([k, n]) => (
        <span key={k} className="chip">
          <strong>{fmt(n)}</strong> {skippedLabels[k] || k}
        </span>
      ))}
    </p>
  );
}

function Levels() {
  const { warehouses } = useStateData();
  const [warehouseId, setWarehouseId] = useState('');
  const [search, setSearch] = useState('');
  const [belowOnly, setBelowOnly] = useState(false);
  const q = useDebounced(search);
  const query = useStockLevels({ warehouseId, q, belowOnly });
  const rows = (query.data?.pages || []).flatMap((p) => p.items);
  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search SKU or name…" />
          <WarehouseFilter warehouses={warehouses} value={warehouseId} onChange={setWarehouseId} />
          <label className="inv-check">
            <input type="checkbox" checked={belowOnly} onChange={(e) => setBelowOnly(e.target.checked)} />
            At or below reorder point
          </label>
        </div>
      </div>
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {!rows.length ? (
          <Empty
            title={belowOnly ? 'Nothing at or below its reorder point' : 'No stock levels yet'}
            body="Set min, reorder point and max per warehouse in an item's Suppliers & reorder tab (Products)."
          />
        ) : (
          <Table
            rows={rows}
            compact
            pageSize={Math.max(rows.length, 1)}
            label="Stock levels"
            columns={[
              {
                label: 'Item',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>
                      {text(r.name)} <LifecycleBadge status={r.lifecycle_status} quiet />
                    </strong>
                    <span>{text(r.sku)}</span>
                  </div>
                ),
              },
              { label: 'Warehouse', render: (r) => text(r.warehouse) || text(r.warehouse_code) },
              { label: 'Minimum', render: (r) => fmt(r.min_qty, 3) },
              { label: 'Reorder point', render: (r) => fmt(r.reorder_point ?? r.min_qty, 3) },
              {
                label: 'Max / order qty',
                render: (r) =>
                  r.max_qty == null ? `order ${fmt(r.reorder_qty, 3)}` : `max ${fmt(r.max_qty, 3)}`,
              },
              {
                label: 'Available',
                render: (r) => {
                  const low = num(r.available) <= num(r.reorder_point ?? r.min_qty);
                  return (
                    <div className="cell-stack">
                      <strong className={low ? 'negative' : undefined}>
                        {fmt(r.available, 3)} {text(r.uom)}
                      </strong>
                      <span>{fmt(r.on_hand, 3)} on hand</span>
                    </div>
                  );
                },
              },
            ]}
          />
        )}
        <LoadMore query={query} count={rows.length} />
      </QueryState>
    </>
  );
}
