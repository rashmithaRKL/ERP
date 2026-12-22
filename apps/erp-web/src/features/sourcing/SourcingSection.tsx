import { useQueryClient } from '@tanstack/react-query';
import { AlertTriangle, LoaderCircle, Pencil, Plus, RefreshCw, Star, Trash2 } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, lookupField, selectField, Table } from '../../components';
import type { Field } from '../../components';
import { request } from '../../lib/api';
import type { Row } from '../../lib/api';
import { date, fmt, humanizeText, money, num, text } from '../../lib/format';
import { isStockedType, neverPurchasedTypes } from '../products/itemMaster';
import type { ItemDetail } from '../products/itemMaster';
import {
  ITEM_MASTER_ROLES,
  invalidateSourcing,
  lifecycleActions,
  lifecycleEffects,
  lifecycleLabels,
  lifecycleNeedsReason,
  lifecycleTakesReplacement,
  lifecycleTargets,
  openLinesWarning,
  orNull,
  priceLabel,
  SOURCING_READ_ROLES,
  SOURCING_WRITE_ROLES,
  stockLevelBody,
  stockLevelProblem,
  supplierLinkBody,
  useItemSourcing,
} from './api';
import type { ItemSourcing } from './api';
import { LifecycleBadge } from './LifecycleBadge';

const yesNo = [
  { value: 'true', label: 'Yes' },
  { value: 'false', label: 'No' },
];

/**
 * MB-6d "Suppliers & reorder" tab of the item drawer (`GET /api/items/{id}/sourcing`): lifecycle, supplier links with
 * the preferred flag, per-warehouse min / reorder point / max, substitutes and compatibility. Supplier links and stock
 * levels are written by planners and the warehouse; substitutes, compatibility and lifecycle by planners.
 */
export function SourcingSection({
  data,
  onOpenItem,
}: {
  data: ItemDetail;
  onOpenItem?: (id: string) => void;
}) {
  const { allowed } = useWorkspace();
  const readable = allowed(SOURCING_READ_ROLES);
  const sourcing = useItemSourcing(data.item.id, readable);
  if (!readable)
    return (
      <div className="drawer-section">
        <Empty title="Not available for your role" body="Planners and the warehouse manage item sourcing." />
      </div>
    );
  if (sourcing.isPending)
    return (
      <div className="drawer-section item-list-state" role="status">
        <LoaderCircle className="spin" />
        <span className="sr-only">Loading suppliers and reorder levels…</span>
      </div>
    );
  if (sourcing.isError)
    return (
      <div className="drawer-section">
        <div className="form-error" role="alert">
          {(sourcing.error as Error).message}
        </div>
        <button className="button secondary small" onClick={() => sourcing.refetch()}>
          <RefreshCw size={13} />
          Try again
        </button>
      </div>
    );
  return <SourcingBody detail={data} sourcing={sourcing.data} onOpenItem={onOpenItem} />;
}

function useSourcingActions(itemId: string) {
  const qc = useQueryClient();
  const workspace = useWorkspace();
  /** A FormDialog `run` that posts the built body, then refreshes the sourcing reads. */
  const post =
    (path: string, build: (values: Record<string, string>) => unknown) =>
    async (values: Record<string, string>, key: string) => {
      const result = await request(path, build(values), key);
      await invalidateSourcing(qc);
      return result;
    };
  /** A bodiless command (`{}`) from a row button. */
  const command = async (path: string) => {
    await workspace.mutate(path, {});
    await invalidateSourcing(qc);
  };
  return { ...workspace, post, command, base: `/items/${itemId}` };
}

function SourcingBody({
  detail,
  sourcing,
  onOpenItem,
}: {
  detail: ItemDetail;
  sourcing: ItemSourcing;
  onOpenItem?: (id: string) => void;
}) {
  const { can } = useWorkspace();
  const sourcer = can(...SOURCING_WRITE_ROLES);
  const master = can(...ITEM_MASTER_ROLES);
  return (
    <div className="sourcing">
      <Lifecycle sourcing={sourcing} editable={master} onOpenItem={onOpenItem} />
      <Suppliers detail={detail} sourcing={sourcing} editable={sourcer} />
      <StockLevels detail={detail} sourcing={sourcing} editable={sourcer} />
      <Substitutes sourcing={sourcing} editable={master} onOpenItem={onOpenItem} />
      <Compatibility sourcing={sourcing} editable={master} onOpenItem={onOpenItem} />
    </div>
  );
}

function ItemCell({
  row,
  onOpenItem,
  idKey,
}: {
  row: Row;
  onOpenItem?: (id: string) => void;
  idKey: string;
}) {
  const id = text(row[idKey]);
  return (
    <div className="cell-stack">
      {onOpenItem && id ? (
        <button className="text-button" onClick={() => onOpenItem(id)}>
          {text(row.name)}
        </button>
      ) : (
        <strong>{text(row.name)}</strong>
      )}
      <span>{text(row.sku)}</span>
    </div>
  );
}

/* Lifecycle */

function Lifecycle({
  sourcing,
  editable,
  onOpenItem,
}: {
  sourcing: ItemSourcing;
  editable: boolean;
  onOpenItem?: (id: string) => void;
}) {
  const { openForm, post, base } = useSourcingActions(sourcing.item.id);
  const item = sourcing.item;
  const status = text(item.lifecycle_status) || 'ACTIVE';
  function change(target: string) {
    const warning = openLinesWarning(target, num(sourcing.openPurchaseLines));
    const fields: Field[] = [
      {
        name: 'reason',
        label: 'Reason',
        type: 'textarea',
        optional: !lifecycleNeedsReason(target),
        hint: 'Shown on the item and in its history (up to 400 characters).',
      },
      ...(lifecycleTakesReplacement(target)
        ? [
            {
              ...lookupField('replacementItemId', 'Replacement item', 'items', { active: true }, 'items'),
              optional: true,
              hint: 'An active item that takes over; substitutes and planners see it.',
            },
          ]
        : []),
    ];
    openForm({
      title: `${lifecycleActions[target]} ${text(item.sku)}`,
      description: [lifecycleEffects[target], warning].filter(Boolean).join(' '),
      fields,
      submit: lifecycleActions[target],
      run: post(`${base}/lifecycle`, (v) => {
        if (lifecycleNeedsReason(target) && !orNull(v.reason))
          throw new Error(`Give a reason for marking the item ${lifecycleLabels[target].toLowerCase()}.`);
        if (v.replacementItemId && v.replacementItemId === item.id)
          throw new Error('The replacement must be another item.');
        return {
          status: target,
          reason: orNull(v.reason),
          replacementItemId: lifecycleTakesReplacement(target) ? orNull(v.replacementItemId) : null,
        };
      }),
    });
  }
  return (
    <div className="drawer-section">
      <h3>
        <span>Lifecycle</span>
        {editable && (
          <span className="sourcing-actions" role="group" aria-label="Change lifecycle">
            {lifecycleTargets(status).map((target) => (
              <button
                key={target}
                className={`button small ${target === 'BLOCKED' ? 'danger-ghost' : 'secondary'}`}
                onClick={() => change(target)}
              >
                {lifecycleActions[target]}
              </button>
            ))}
          </span>
        )}
      </h3>
      <div className={`sourcing-lifecycle tone-${status.toLowerCase()}`}>
        <LifecycleBadge status={status} />
        <div>
          <p>{lifecycleEffects[status]}</p>
          {item.lifecycle_reason && <p className="muted">Reason: {humanizeText(item.lifecycle_reason)}</p>}
          {item.lifecycle_replacement_id && (
            <p>
              Replacement:{' '}
              {onOpenItem ? (
                <button
                  className="text-button"
                  onClick={() => onOpenItem(text(item.lifecycle_replacement_id))}
                >
                  {text(item.lifecycle_replacement_name)} · {text(item.lifecycle_replacement_sku)}
                </button>
              ) : (
                <strong>
                  {text(item.lifecycle_replacement_name)} · {text(item.lifecycle_replacement_sku)}
                </strong>
              )}
            </p>
          )}
          {item.lifecycle_changed_at && (
            <small className="muted">
              Changed by {text(item.lifecycle_changed_by_name) || 'a user'} on{' '}
              {date(item.lifecycle_changed_at)}
            </small>
          )}
        </div>
      </div>
      {status !== 'ACTIVE' && num(sourcing.openPurchaseLines) > 0 && (
        <div className="lock-note">
          <AlertTriangle size={14} />
          <span>
            {openLinesWarning(status, num(sourcing.openPurchaseLines)) ||
              `${fmt(sourcing.openPurchaseLines)} open purchase-order lines have this item.`}
          </span>
        </div>
      )}
      {sourcing.lifecycleHistory.length > 0 && (
        <details className="sourcing-history">
          <summary>History ({sourcing.lifecycleHistory.length})</summary>
          <Table
            compact
            pageSize={20}
            label="Lifecycle history"
            rows={sourcing.lifecycleHistory}
            columns={[
              { label: 'When', render: (r) => date(r.changed_at) },
              {
                label: 'Change',
                render: (r) => (
                  <span className="sourcing-change">
                    <LifecycleBadge status={r.from_status} /> → <LifecycleBadge status={r.to_status} />
                  </span>
                ),
              },
              {
                label: 'Reason',
                render: (r) => (
                  <div className="cell-stack">
                    <span>{humanizeText(r.reason) || '—'}</span>
                    {r.replacement_sku && <span>Replacement {text(r.replacement_sku)}</span>}
                  </div>
                ),
              },
              { label: 'By', render: (r) => text(r.changed_by_name) || '—' },
            ]}
          />
        </details>
      )}
    </div>
  );
}

/* Suppliers */

function Suppliers({
  detail,
  sourcing,
  editable,
}: {
  detail: ItemDetail;
  sourcing: ItemSourcing;
  editable: boolean;
}) {
  const { openForm, post, command, busy, base } = useSourcingActions(sourcing.item.id);
  const item = sourcing.item;
  const uom = text(item.uom);
  const purchasable = !neverPurchasedTypes.includes(text(item.type)) && item.purchasable !== false;
  const units = detail.units.filter((u) => u.source === 'BASE' || (u.source === 'ITEM' && u.purchase));
  const unitOptions = (
    units.length ? units : [{ code: uom, name: text(item.unit_name) || uom, factor: 1 }]
  ).map((u) => ({
    value: u.code,
    label: u.code === uom ? `${u.code} (base unit)` : `${u.code} = ${fmt(u.factor, 6)} ${uom}`,
  }));
  function edit(link?: Row) {
    const fields: Field[] = [
      link
        ? selectField('supplierId', 'Supplier', [
            { value: text(link.supplier_id), label: text(link.supplier) },
          ])
        : lookupField('supplierId', 'Supplier', 'partners', { type: 'SUPPLIER', active: true }, 'suppliers'),
      {
        name: 'supplierItemCode',
        label: "Supplier's item code",
        optional: true,
        defaultValue: text(link?.supplier_item_code),
      },
      selectField(
        'purchaseUnit',
        'Purchase unit',
        link && !unitOptions.some((o) => o.value === link.purchase_unit)
          ? [...unitOptions, { value: text(link.purchase_unit), label: text(link.purchase_unit) }]
          : unitOptions,
        text(link?.purchase_unit) || uom,
      ),
      {
        name: 'packSize',
        label: 'Pack size (purchase units per pack)',
        type: 'number',
        min: '0.000001',
        step: 'any',
        optional: true,
        defaultValue: link ? text(num(link.pack_size)) : '1',
      },
      {
        name: 'minOrderQty',
        label: 'Minimum order (purchase units)',
        type: 'number',
        min: '0',
        step: 'any',
        optional: true,
        defaultValue: link ? text(num(link.min_order_qty)) : '0',
      },
      {
        name: 'agreedPrice',
        label: 'Agreed price per purchase unit',
        type: 'number',
        min: '0',
        step: 'any',
        optional: true,
        defaultValue: link?.agreed_price == null ? '' : text(link.agreed_price),
        hint: 'Leave empty to price suggestions at the last purchase price.',
      },
      {
        name: 'currency',
        label: 'Currency',
        optional: true,
        defaultValue: text(link?.currency) || sourcing.currency,
        hint: 'Three letters, for example LKR.',
      },
      {
        name: 'leadTimeDays',
        label: 'Lead time (days)',
        type: 'number',
        min: '0',
        step: '1',
        optional: true,
        defaultValue: link ? text(link.lead_time_days ?? '') : text(item.lead_time_days ?? ''),
      },
      selectField(
        'preferred',
        'Preferred supplier',
        yesNo,
        link ? String(!!link.preferred) : sourcing.suppliers.length ? 'false' : 'true',
      ),
      { name: 'notes', label: 'Notes', type: 'textarea', optional: true, defaultValue: text(link?.notes) },
    ];
    openForm({
      title: link ? `Edit supplier ${text(link.supplier)}` : `Add a supplier for ${text(item.sku)}`,
      description: link?.preferred
        ? 'This is the preferred supplier: reorder suggestions and the item’s primary supplier use it. Mark another supplier preferred to move the flag.'
        : sourcing.suppliers.length
          ? 'Marking this supplier preferred moves the flag from the current preferred supplier.'
          : 'The first supplier of an item is always its preferred supplier.',
      fields,
      submit: link ? 'Save supplier' : 'Add supplier',
      run: post(link ? `${base}/suppliers/${link.id}` : `${base}/suppliers`, (v) => {
        if (!v.supplierId) throw new Error('Choose a supplier.');
        if (orNull(v.currency) && !/^[A-Za-z]{3}$/.test(v.currency.trim()))
          throw new Error('The currency is a three-letter code, for example LKR.');
        if (link?.preferred && v.preferred === 'false')
          throw new Error('Mark another supplier preferred instead of clearing the flag here.');
        return supplierLinkBody(v);
      }),
    });
  }
  return (
    <div className="drawer-section">
      <h3>
        <span>Suppliers</span>
        {editable && purchasable && (
          <button className="button secondary small" onClick={() => edit()}>
            <Plus size={13} />
            Add supplier
          </button>
        )}
      </h3>
      {!purchasable ? (
        <p className="muted">This item is not purchased, so it has no suppliers.</p>
      ) : sourcing.suppliers.length ? (
        <Table
          compact
          pageSize={50}
          label="Item suppliers"
          rows={sourcing.suppliers}
          columns={[
            {
              label: 'Supplier',
              render: (r) => (
                <div className="cell-stack">
                  <strong>
                    {text(r.supplier)}
                    {r.preferred && <span className="chip sourcing-preferred">Preferred</span>}
                  </strong>
                  <span>
                    {r.supplier_item_code ? `Their code ${text(r.supplier_item_code)}` : 'No supplier code'}
                    {r.supplier_active === false ? ' · inactive supplier' : ''}
                  </span>
                </div>
              ),
            },
            {
              label: 'Unit and pack',
              render: (r) => (
                <div className="cell-stack">
                  <strong>
                    {text(r.purchase_unit)}
                    {text(r.purchase_unit) !== uom && ` = ${fmt(r.purchase_factor, 6)} ${uom}`}
                  </strong>
                  <span>
                    Pack {fmt(r.pack_size, 3)} · min {fmt(r.min_order_qty, 3)}
                  </span>
                </div>
              ),
            },
            {
              label: 'Price',
              render: (r) => (
                <div className="cell-stack">
                  <strong>
                    {r.agreed_price == null
                      ? 'No agreed price'
                      : priceLabel(r.agreed_price, r.currency, sourcing.currency)}
                  </strong>
                  <span>
                    {r.last_price == null
                      ? 'Not bought yet'
                      : [
                          `Last ${money(r.last_price)}${r.last_unit ? ` / ${text(r.last_unit)}` : ''}`,
                          text(r.last_order_number),
                          r.last_price_at ? date(r.last_price_at) : '',
                        ]
                          .filter(Boolean)
                          .join(' · ')}
                  </span>
                </div>
              ),
            },
            {
              label: 'Lead time',
              render: (r) => (r.lead_time_days == null ? '—' : `${fmt(r.lead_time_days)} days`),
            },
            ...(editable
              ? [
                  {
                    label: '',
                    render: (r: Row) => (
                      <span className="row-actions">
                        {!r.preferred && (
                          <button
                            className="icon-button"
                            aria-label={`Make ${text(r.supplier)} preferred`}
                            title="Make preferred"
                            disabled={busy}
                            onClick={() => void command(`${base}/suppliers/${r.id}/preferred`)}
                          >
                            <Star size={14} />
                          </button>
                        )}
                        <button
                          className="icon-button"
                          aria-label={`Edit supplier ${text(r.supplier)}`}
                          onClick={() => edit(r)}
                        >
                          <Pencil size={14} />
                        </button>
                        <button
                          className="icon-button"
                          aria-label={`Remove supplier ${text(r.supplier)}`}
                          title={
                            r.preferred
                              ? 'Removing the preferred supplier promotes the oldest remaining one'
                              : undefined
                          }
                          disabled={busy}
                          onClick={() => void command(`${base}/suppliers/${r.id}/remove`)}
                        >
                          <Trash2 size={14} />
                        </button>
                      </span>
                    ),
                  },
                ]
              : []),
          ]}
        />
      ) : (
        <Empty
          title="No suppliers yet"
          body={
            editable
              ? 'Add the suppliers you buy this item from; the preferred one drives reorder suggestions.'
              : 'A planner or the warehouse adds the suppliers this item is bought from.'
          }
        />
      )}
    </div>
  );
}

/* Stock levels */

function StockLevels({
  detail,
  sourcing,
  editable,
}: {
  detail: ItemDetail;
  sourcing: ItemSourcing;
  editable: boolean;
}) {
  const { openForm, post, command, busy, base, data } = useSourcingActions(sourcing.item.id);
  const item = sourcing.item;
  const uom = text(item.uom);
  const stocked = isStockedType(item.type);
  const used = new Set(sourcing.stockLevels.map((l) => text(l.warehouse_id)));
  const warehouses = (data?.warehouses || []).filter((w) => w.active !== false && !used.has(w.id));
  function edit(level?: Row) {
    const options = level
      ? [{ value: text(level.warehouse_id), label: text(level.warehouse) }]
      : warehouses.map((w) => ({ value: w.id, label: text(w.name) }));
    const fields: Field[] = [
      selectField('warehouseId', 'Warehouse', options, options[0]?.value),
      {
        name: 'minQty',
        label: `Minimum (${uom})`,
        type: 'number',
        min: '0',
        step: 'any',
        defaultValue: level ? text(num(level.min_qty)) : '0',
        hint: 'Below this the item is short.',
      },
      {
        name: 'reorderPoint',
        label: `Reorder point (${uom})`,
        type: 'number',
        min: '0',
        step: 'any',
        optional: true,
        defaultValue: level?.reorder_point == null ? '' : text(num(level.reorder_point)),
        hint: 'Suggest an order when stock plus open orders falls to this. Empty means the minimum.',
      },
      {
        name: 'maxQty',
        label: `Maximum (${uom})`,
        type: 'number',
        min: '0',
        step: 'any',
        optional: true,
        defaultValue: level?.max_qty == null ? '' : text(num(level.max_qty)),
        hint: 'Order up to this level. Leave empty to order a fixed reorder quantity instead.',
      },
      {
        name: 'reorderQty',
        label: `Reorder quantity (${uom})`,
        type: 'number',
        min: '0',
        step: 'any',
        optional: true,
        defaultValue: level?.reorder_qty == null ? '' : text(num(level.reorder_qty)),
      },
    ];
    openForm({
      title: level ? `Stock levels in ${text(level.warehouse)}` : `Set stock levels for ${text(item.sku)}`,
      description: `Quantities are in the base unit (${uom}). Supplier minimums and pack sizes round the suggested quantity up.`,
      fields,
      submit: 'Save levels',
      run: post(`${base}/stock-levels`, (v) => {
        const body = stockLevelBody(v);
        if (!body.warehouseId) throw new Error('Choose a warehouse.');
        const problem = stockLevelProblem(body);
        if (problem) throw new Error(problem);
        return body;
      }),
    });
  }
  if (!stocked)
    return (
      <div className="drawer-section">
        <h3>Stock levels</h3>
        <p className="muted">This item keeps no stock, so it has no reorder levels.</p>
      </div>
    );
  return (
    <div className="drawer-section">
      <h3>
        <span>Stock levels by warehouse</span>
        {editable && (
          <button
            className="button secondary small"
            disabled={!warehouses.length}
            title={warehouses.length ? undefined : 'Every active warehouse already has levels'}
            onClick={() => edit()}
          >
            <Plus size={13} />
            Set levels
          </button>
        )}
      </h3>
      {sourcing.stockLevels.length ? (
        <Table
          compact
          pageSize={50}
          label="Stock levels by warehouse"
          rows={sourcing.stockLevels}
          columns={[
            {
              label: 'Warehouse',
              render: (r) => (
                <div className="cell-stack">
                  <strong>{text(r.warehouse)}</strong>
                  <span>{text(r.warehouse_code)}</span>
                </div>
              ),
            },
            {
              label: 'Min · reorder · max',
              render: (r) => (
                <div className="cell-stack">
                  <strong>
                    {fmt(r.min_qty, 3)} · {fmt(r.reorder_point ?? r.min_qty, 3)} ·{' '}
                    {r.max_qty == null ? '—' : fmt(r.max_qty, 3)}
                  </strong>
                  <span>
                    {r.max_qty == null ? `Order ${fmt(r.reorder_qty, 3)} ${uom}` : `Order up to max`}
                  </span>
                </div>
              ),
            },
            {
              label: 'Available',
              render: (r) => {
                const low = num(r.available) <= num(r.reorder_point ?? r.min_qty);
                return (
                  <div className="cell-stack">
                    <strong className={low ? 'negative' : undefined}>
                      {fmt(r.available, 3)} {uom}
                    </strong>
                    <span>
                      {fmt(r.on_hand, 3)} on hand · {fmt(r.reserved, 3)} reserved
                      {low ? ' · at or below reorder point' : ''}
                    </span>
                  </div>
                );
              },
            },
            ...(editable
              ? [
                  {
                    label: '',
                    render: (r: Row) => (
                      <span className="row-actions">
                        <button
                          className="icon-button"
                          aria-label={`Edit levels in ${text(r.warehouse)}`}
                          onClick={() => edit(r)}
                        >
                          <Pencil size={14} />
                        </button>
                        <button
                          className="icon-button"
                          aria-label={`Remove levels in ${text(r.warehouse)}`}
                          disabled={busy}
                          onClick={() => void command(`${base}/stock-levels/${r.warehouse_id}/remove`)}
                        >
                          <Trash2 size={14} />
                        </button>
                      </span>
                    ),
                  },
                ]
              : []),
          ]}
        />
      ) : (
        <p className="muted">
          No warehouse levels: reorder suggestions use the item’s own reorder point (
          {fmt(detail.item.reorder_point ?? detail.item.reorder_level, 3)} {uom}) and reorder quantity (
          {fmt(detail.item.reorder_qty, 3)} {uom}) across all warehouses.
        </p>
      )}
    </div>
  );
}

/* Substitutes */

function Substitutes({
  sourcing,
  editable,
  onOpenItem,
}: {
  sourcing: ItemSourcing;
  editable: boolean;
  onOpenItem?: (id: string) => void;
}) {
  const { openForm, post, command, busy, base } = useSourcingActions(sourcing.item.id);
  const item = sourcing.item;
  function edit(entry?: Row) {
    openForm({
      title: entry ? `Edit substitute ${text(entry.sku)}` : `Add a substitute for ${text(item.sku)}`,
      description:
        'One-way: the substitute may replace this item, not the other way round. It must be active and neither discontinued nor blocked.',
      fields: [
        entry
          ? selectField('substituteItemId', 'Substitute', [
              { value: text(entry.substitute_item_id), label: `${text(entry.name)} · ${text(entry.sku)}` },
            ])
          : lookupField('substituteItemId', 'Substitute', 'items', { active: true }, 'items'),
        {
          name: 'priority',
          label: 'Priority (1 is tried first)',
          type: 'number',
          min: '1',
          step: '1',
          defaultValue: entry ? text(entry.priority) : String(sourcing.substitutes.length + 1),
        },
        { name: 'notes', label: 'Notes', type: 'textarea', optional: true, defaultValue: text(entry?.notes) },
      ],
      submit: entry ? 'Save substitute' : 'Add substitute',
      run: post(entry ? `${base}/substitutes/${entry.id}` : `${base}/substitutes`, (v) => {
        if (!v.substituteItemId) throw new Error('Choose the substitute item.');
        if (v.substituteItemId === item.id) throw new Error('An item cannot substitute itself.');
        return { substituteItemId: v.substituteItemId, priority: orNull(v.priority), notes: orNull(v.notes) };
      }),
    });
  }
  return (
    <div className="drawer-section">
      <h3>
        <span>Substitutes</span>
        {editable && (
          <button className="button secondary small" onClick={() => edit()}>
            <Plus size={13} />
            Add substitute
          </button>
        )}
      </h3>
      {sourcing.substitutes.length ? (
        <Table
          compact
          pageSize={50}
          label="Substitutes"
          rows={sourcing.substitutes}
          columns={[
            { label: 'Priority', render: (r) => fmt(r.priority) },
            {
              label: 'Substitute',
              render: (r) => <ItemCell row={r} idKey="substitute_item_id" onOpenItem={onOpenItem} />,
            },
            {
              label: 'Available',
              render: (r) => `${fmt(r.available, 3)} ${text(r.uom)}`,
            },
            {
              label: 'Status',
              render: (r) =>
                r.active === false ? (
                  <span className="badge gray">
                    <i />
                    inactive
                  </span>
                ) : (
                  <LifecycleBadge status={r.lifecycle_status} />
                ),
            },
            { label: 'Notes', render: (r) => text(r.notes) || '—' },
            ...(editable
              ? [
                  {
                    label: '',
                    render: (r: Row) => (
                      <span className="row-actions">
                        <button
                          className="icon-button"
                          aria-label={`Edit substitute ${text(r.sku)}`}
                          onClick={() => edit(r)}
                        >
                          <Pencil size={14} />
                        </button>
                        <button
                          className="icon-button"
                          aria-label={`Remove substitute ${text(r.sku)}`}
                          disabled={busy}
                          onClick={() => void command(`${base}/substitutes/${r.id}/remove`)}
                        >
                          <Trash2 size={14} />
                        </button>
                      </span>
                    ),
                  },
                ]
              : []),
          ]}
        />
      ) : (
        <p className="muted">No substitutes. Add items that may be used when this one is short.</p>
      )}
      {sourcing.substituteFor.length > 0 && (
        <div className="sourcing-substitute-for">
          <span className="muted">May replace:</span>
          {sourcing.substituteFor.map((r) =>
            onOpenItem ? (
              <button key={r.id} className="chip" onClick={() => onOpenItem(text(r.item_id))}>
                <strong>{text(r.sku)}</strong> {text(r.name)}
              </button>
            ) : (
              <span key={r.id} className="chip">
                <strong>{text(r.sku)}</strong> {text(r.name)}
              </span>
            ),
          )}
        </div>
      )}
    </div>
  );
}

/* Compatibility */

function Compatibility({
  sourcing,
  editable,
  onOpenItem,
}: {
  sourcing: ItemSourcing;
  editable: boolean;
  onOpenItem?: (id: string) => void;
}) {
  const { openForm, post, command, busy, base } = useSourcingActions(sourcing.item.id);
  const item = sourcing.item;
  function add(kind: 'item' | 'model') {
    openForm({
      title:
        kind === 'item'
          ? `Add a compatible item for ${text(item.sku)}`
          : `Add a compatible model for ${text(item.sku)}`,
      description:
        kind === 'item'
          ? 'The link shows on both items.'
          : 'A machine, device or model this item fits (for example “Hobart HL200 mixer”).',
      fields: [
        kind === 'item'
          ? lookupField('compatibleItemId', 'Compatible item', 'items', undefined, 'items')
          : { name: 'model', label: 'Model', hint: 'Up to 120 characters.' },
        { name: 'notes', label: 'Notes', type: 'textarea', optional: true },
      ],
      submit: 'Add',
      run: post(`${base}/compatibility`, (v) => {
        if (kind === 'item') {
          if (!v.compatibleItemId) throw new Error('Choose the compatible item.');
          if (v.compatibleItemId === item.id) throw new Error('Choose another item.');
          return { compatibleItemId: v.compatibleItemId, model: null, notes: orNull(v.notes) };
        }
        if (!orNull(v.model)) throw new Error('Enter the model.');
        return { compatibleItemId: null, model: orNull(v.model), notes: orNull(v.notes) };
      }),
    });
  }
  return (
    <div className="drawer-section">
      <h3>
        <span>Compatibility</span>
        {editable && (
          <span className="sourcing-actions">
            <button className="button secondary small" onClick={() => add('item')}>
              <Plus size={13} />
              Item
            </button>
            <button className="button secondary small" onClick={() => add('model')}>
              <Plus size={13} />
              Model
            </button>
          </span>
        )}
      </h3>
      {sourcing.compatibility.length ? (
        <Table
          compact
          pageSize={50}
          label="Compatibility"
          rows={sourcing.compatibility}
          columns={[
            {
              label: 'Fits',
              render: (r) =>
                r.compatible_item_id ? (
                  <ItemCell row={r} idKey="compatible_item_id" onOpenItem={onOpenItem} />
                ) : (
                  <div className="cell-stack">
                    <strong>{text(r.model)}</strong>
                    <span>Model</span>
                  </div>
                ),
            },
            { label: 'Notes', render: (r) => text(r.notes) || '—' },
            { label: 'Added', render: (r) => date(r.created_at) },
            ...(editable
              ? [
                  {
                    label: '',
                    render: (r: Row) => (
                      <button
                        className="icon-button"
                        aria-label={`Remove compatibility ${text(r.model || r.sku)}`}
                        disabled={busy}
                        onClick={() => void command(`${base}/compatibility/${r.id}/remove`)}
                      >
                        <Trash2 size={14} />
                      </button>
                    ),
                  },
                ]
              : []),
          ]}
        />
      ) : (
        <p className="muted">No compatible items or models recorded.</p>
      )}
    </div>
  );
}
