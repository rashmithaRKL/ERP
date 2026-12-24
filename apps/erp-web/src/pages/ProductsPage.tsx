import { useEffect, useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ChevronLeft, ChevronRight, LoaderCircle, Pencil, Plus, ScanBarcode, Search } from 'lucide-react';
import { useUrlParams } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Badge, Empty, Panel, Table } from '../components';
import type { RequestError, Row } from '../lib/api';
import { fmt, labelState, money, num, text } from '../lib/format';
import { Tabs } from '../motion/motion';
import { FamilyDrawer } from '../features/products/FamilyDrawer';
import { ItemDrawer } from '../features/products/ItemDrawer';
import { ItemTypeBadge } from '../features/products/ItemTypeBadge';
import { ProductBulkBar } from '../features/products/ProductBulkActions';
import { ProductLabelDialog } from '../features/products/ProductLabelDialog';
import type { LabelItem } from '../features/products/ProductLabelDialog';
import { selectRows } from '../features/products/labelPrinting';
import { cleanCode } from '../features/pos/scanner';
import { useScanField } from '../features/pos/useScanField';
import { lookupSerial, mayReadSerials } from '../features/serials/api';
import { hasModule } from '../features/subscription/modules';
import { UnitLabelDialog, unitLabelProduct } from '../features/serials/UnitLabelDialog';
import { ProductMark } from '../features/products/ProductMark';
import { createCategory, createFamily, createUnit, editCategory, editUnit } from '../features/products/forms';
import {
  isStockedType,
  itemTypePlural,
  itemTypes,
  storageLabels,
  readItemBarcode,
  useCategories,
  useFamilies,
  useItemMasterSync,
  useItemPage,
  useUnits,
} from '../features/products/itemMaster';
import type { ItemFilters } from '../features/products/itemMaster';

const PAGE_SIZE = 25;

/** Route `/products`: the item master (server-paged items, variant families, categories and units). */
export default function ProductsPage() {
  const workspace = useWorkspace();
  const { can, notify } = workspace;
  useItemMasterSync();
  const [search, setSearch] = useState('');
  const [filters, setFilters] = useState<ItemFilters>({
    q: '',
    type: '',
    category: '',
    active: '',
    brand: '',
    barcode: '',
  });
  const [selected, setSelected] = useState<Map<string, Row>>(() => new Map());
  const [labels, setLabels] = useState<LabelItem[] | null>(null);
  const [unitLabels, setUnitLabels] = useState<Row[] | null>(null);
  const [cursors, setCursors] = useState<string[]>(['']);
  const [itemId, setItemId] = useState<string>();
  const [focusUnit, setFocusUnit] = useState<string>();
  const [familyId, setFamilyId] = useState<string>();
  const page = useItemPage(filters, cursors[cursors.length - 1], PAGE_SIZE);
  const categories = useCategories();
  const families = useFamilies();
  const units = useUnits();
  const editable = can('PLANNER');
  const [params, updateParams] = useUrlParams();
  const linkedItem = params.get('item');

  // `/products?item=<id>` opens that item's drawer (the "already used by" link of the Add product dialog).
  useEffect(() => {
    if (!linkedItem) return;
    setItemId(linkedItem);
    updateParams({ item: null });
  }, [linkedItem, updateParams]);

  // Debounced server-side search; any filter change restarts paging.
  useEffect(() => {
    const q = search.trim();
    const timeout = setTimeout(() => {
      setFilters((prev) => (prev.q === q ? prev : { ...prev, q }));
      setCursors((prev) => (prev.length === 1 ? prev : ['']));
    }, 250);
    return () => clearTimeout(timeout);
  }, [search]);
  function setFilter(patch: Partial<ItemFilters>) {
    setFilters((prev) => ({ ...prev, ...patch }));
    setCursors(['']);
  }

  /** Enter in the search box (or a scanner's Tab or pause) looks the text up as a barcode and opens its item. */
  async function scan(value = search) {
    const code = cleanCode(value);
    if (!code || /\s/.test(code)) return;
    try {
      const hit = await readItemBarcode(code);
      setFocusUnit(undefined);
      setItemId(hit.item.id);
      const conversion = hit.unit !== hit.baseUnit && hit.baseQuantity != null;
      notify(
        `Barcode ${hit.barcode}: ${fmt(hit.quantity ?? 1, 6)} ${hit.unit}${conversion ? ` = ${fmt(hit.baseQuantity, 6)} ${hit.baseUnit}` : ''} of ${text(hit.item.sku)}`,
      );
    } catch (error) {
      const problem = error as RequestError;
      if (problem.status === 409) notify(problem.message);
      // V122: no product has this barcode: it may be a unit's own code.
      else if (
        problem.status === 404 &&
        hasModule(workspace.user, 'INVENTORY') &&
        mayReadSerials(workspace.user.role)
      )
        await openUnit(code);
    }
  }

  /** Opens the product of a scanned unit code on its Unit barcodes, with the code highlighted. */
  async function openUnit(code: string) {
    try {
      const found = await lookupSerial(code);
      if (found.items.length !== 1) {
        if (found.items.length > 1)
          notify(`Code ${code} is on ${found.items.length} products: search by product name instead.`);
        return;
      }
      const unit = found.items[0];
      setFocusUnit(text(unit.serial));
      setItemId(text(unit.item_id));
      notify(`Unit code ${text(unit.serial)}: ${text(unit.item_name)} (${labelState(unit.status)})`);
    } catch {
      // No serial access or module: a plain "not found" as before.
    }
  }

  const scanKeys = useScanField((value) => void scan(value));

  const facets = page.data?.facets || {};
  const rows = page.data?.items || [];
  const total = page.data?.total || 0;
  const start = (cursors.length - 1) * PAGE_SIZE;
  const filtered = !!(
    filters.q ||
    filters.type ||
    filters.category ||
    filters.active ||
    filters.brand ||
    filters.barcode
  );
  const selectedRows = [...selected.values()];
  const pageSelected = rows.length > 0 && rows.every((r) => selected.has(text(r.id)));
  const categoryRows = categories.data?.items || [];
  const brands = page.data?.brands || [];
  // V104: the manufacturing types always have a tab; a retail type gets one once the workspace has such items.
  const typeTabs = itemTypes.filter(
    (t) => itemTypes.indexOf(t) < 5 || num(facets[t]) > 0 || filters.type === t,
  );

  return (
    <>
      <div className="summary-strip">
        <div>
          <span>Active items</span>
          <strong>{page.data ? fmt(facets.active) : '—'}</strong>
        </div>
        <div>
          <span>Semi-finished</span>
          <strong>{page.data ? fmt(facets.SEMI_FINISHED) : '—'}</strong>
        </div>
        <div>
          <span>Variant families</span>
          <strong>{families.data ? families.data.items.length : '—'}</strong>
        </div>
        <div>
          <span>Categories</span>
          <strong>{categories.data ? categoryRows.length : '—'}</strong>
        </div>
      </div>

      <Panel>
        <Tabs
          label="Item type"
          items={[
            {
              value: '',
              label: 'All items',
              count: page.data ? num(facets.active) + num(facets.inactive) : undefined,
            },
            ...typeTabs.map((t) => ({
              value: t,
              label: itemTypePlural[t],
              count: page.data ? num(facets[t]) : undefined,
            })),
          ]}
          value={filters.type}
          onChange={(type) => setFilter({ type })}
        />
        <div className="item-toolbar">
          <div className="search-input">
            <Search size={16} />
            <input
              aria-label="Search SKU, name, description or barcode"
              placeholder="Search SKU, name or scan a barcode…"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              onKeyDown={(e) => {
                scanKeys(e);
                if (e.key === 'Enter') void scan(e.currentTarget.value);
              }}
            />
            <ScanBarcode size={16} aria-hidden="true" />
          </div>
          <select
            className="filter-select"
            aria-label="Category or subcategory"
            value={filters.category}
            onChange={(e) => setFilter({ category: e.target.value })}
          >
            <option value="">All categories</option>
            <option value="none">Uncategorized</option>
            {categoryRows.map((c) => (
              <option key={c.id} value={c.id}>
                {`${'   '.repeat(num(c.depth))}${text(c.name)}`}
              </option>
            ))}
          </select>
          {(brands.length > 0 || filters.brand) && (
            <select
              className="filter-select"
              aria-label="Brand"
              value={filters.brand}
              onChange={(e) => setFilter({ brand: e.target.value })}
            >
              <option value="">All brands</option>
              <option value="none">No brand</option>
              {brands.map((b) => (
                <option key={b.brand} value={b.brand}>
                  {`${b.brand} (${fmt(b.items)})`}
                </option>
              ))}
            </select>
          )}
          <select
            className="filter-select"
            aria-label="Barcode"
            value={filters.barcode ?? ''}
            onChange={(e) => setFilter({ barcode: e.target.value })}
          >
            <option value="">All barcodes</option>
            <option value="none">Products without barcode</option>
            <option value="any">With a barcode</option>
          </select>
          <select
            className="filter-select"
            aria-label="Status"
            value={filters.active}
            onChange={(e) => setFilter({ active: e.target.value })}
          >
            <option value="">All statuses</option>
            <option value="true">Active</option>
            <option value="false">Inactive</option>
          </select>
          <span className="grow" />
          {rows.length > 0 && (
            <label className="product-select-page">
              <input
                type="checkbox"
                checked={pageSelected}
                onChange={(e) => setSelected((current) => selectRows(current, rows, e.target.checked))}
              />
              Select page
            </label>
          )}
          <span className="muted">{page.data ? `${fmt(total)} records` : ''}</span>
          {page.isFetching && !page.isPending && <LoaderCircle className="spin" size={14} />}
        </div>
        <ProductBulkBar
          onPrintUnits={can('WAREHOUSE', 'PLANNER') ? setUnitLabels : undefined}
          selected={selectedRows}
          filters={filters}
          total={total}
          editable={editable}
          onClear={() => setSelected(new Map())}
          onPrint={setLabels}
          onGenerated={(codes) =>
            setSelected((current) => {
              const next = new Map(current);
              for (const [id, code] of codes) {
                const row = next.get(id);
                if (row) next.set(id, { ...row, label_barcode: code, barcodes: 1 });
              }
              return next;
            })
          }
        />
        {page.isPending ? (
          <div className="item-list-state">
            <LoaderCircle className="spin" />
          </div>
        ) : page.isError ? (
          <div className="item-list-state error" role="alert">
            {(page.error as Error).message}
          </div>
        ) : rows.length === 0 ? (
          <Empty
            title={filtered ? 'No matching items' : 'No items yet'}
            body={
              filtered
                ? 'Try a different search, type, category, brand or status.'
                : 'Create your first product or material to start planning.'
            }
          />
        ) : (
          <div className={page.isPlaceholderData ? 'is-refreshing' : undefined}>
            <Table
              compact
              pageSize={500}
              rows={rows}
              onRow={(r) => setItemId(r.id)}
              columns={[
                {
                  label: 'Select',
                  className: 'product-select-cell',
                  render: (r) => (
                    <input
                      type="checkbox"
                      aria-label={`Select ${text(r.name)}`}
                      checked={selected.has(text(r.id))}
                      onClick={(e) => e.stopPropagation()}
                      onChange={(e) => setSelected((current) => selectRows(current, [r], e.target.checked))}
                    />
                  ),
                },
                {
                  label: 'Item',
                  render: (r) => (
                    <div className="product-cell">
                      <ProductMark kind={r.name} type={r.type} small />
                      <div className="cell-stack">
                        <strong>{text(r.name)}</strong>
                        <span>
                          {text(r.sku)}
                          {r.template_code ? ` · ${text(r.template_code)} variant` : ''}
                        </span>
                      </div>
                    </div>
                  ),
                },
                { label: 'Type', render: (r) => <ItemTypeBadge type={r.type} /> },
                {
                  label: 'Category',
                  render: (r) =>
                    r.subcategory ? (
                      <div className="cell-stack">
                        <strong>{text(r.subcategory)}</strong>
                        <span>{text(r.top_category)}</span>
                      </div>
                    ) : (
                      text(r.category) || '—'
                    ),
                },
                {
                  label: 'Brand',
                  render: (r) =>
                    r.brand ? (
                      <div className="cell-stack">
                        <strong>{text(r.brand)}</strong>
                        {r.storage_condition && r.storage_condition !== 'AMBIENT' && (
                          <span>{storageLabels[text(r.storage_condition)]}</span>
                        )}
                      </div>
                    ) : r.storage_condition && r.storage_condition !== 'AMBIENT' ? (
                      storageLabels[text(r.storage_condition)]
                    ) : (
                      '—'
                    ),
                },
                { label: 'Base unit', render: (r) => text(r.uom) },
                {
                  label: 'Available',
                  render: (r) =>
                    isStockedType(r.type)
                      ? `${fmt(r.available, 3)} ${text(r.uom)}`
                      : r.type === 'KIT'
                        ? `${fmt(r.kit_components)} components`
                        : 'No stock kept',
                },
                { label: 'Safety stock', render: (r) => fmt(r.reorder_level, 3) },
                { label: 'Standard cost', render: (r) => money(r.standard_cost) },
                { label: 'State', render: (r) => <Badge value={r.active ? 'ACTIVE' : 'INACTIVE'} /> },
              ]}
            />
          </div>
        )}
        <div className="table-footer">
          <span>
            {rows.length ? `Showing ${start + 1}–${start + rows.length} of ${fmt(total)}` : 'Showing 0 of 0'}
          </span>
          <div>
            <button
              className="icon-button"
              aria-label="Previous page"
              disabled={cursors.length === 1}
              onClick={() => setCursors(cursors.slice(0, -1))}
            >
              <ChevronLeft size={16} />
            </button>
            <span>
              {cursors.length} / {Math.max(1, Math.ceil(total / PAGE_SIZE))}
            </span>
            <button
              className="icon-button"
              aria-label="Next page"
              disabled={!page.data?.next || page.isPlaceholderData}
              onClick={() => page.data?.next && setCursors([...cursors, page.data.next])}
            >
              <ChevronRight size={16} />
            </button>
          </div>
        </div>
      </Panel>

      <div className="master-grid">
        <Panel
          title="Variant families"
          subtitle="Templates with attributes; every variant is a real item with its own SKU and stock"
          action={
            editable && (
              <button className="button secondary small" onClick={() => void createFamily(workspace)}>
                <Plus size={13} />
                New family
              </button>
            )
          }
        >
          {families.isPending ? (
            <div className="item-list-state">
              <LoaderCircle className="spin" />
            </div>
          ) : families.isError ? (
            <div className="item-list-state error">{(families.error as Error).message}</div>
          ) : (
            <Table
              compact
              pageSize={500}
              rows={families.data.items}
              onRow={(r) => setFamilyId(r.id)}
              columns={[
                {
                  label: 'Family',
                  render: (r) => (
                    <div className="cell-stack">
                      <strong>{text(r.name)}</strong>
                      <span>
                        {text(r.code)} · {text(r.uom)}
                      </span>
                    </div>
                  ),
                },
                { label: 'Type', render: (r) => <ItemTypeBadge type={r.type} /> },
                {
                  label: 'Attributes',
                  render: (r) => (
                    <span className="family-attributes">
                      {(families.data.items.find((f) => f.id === r.id)?.attributes || []).map((a) => (
                        <span className="chip" key={a.name}>
                          <strong>{a.name}</strong> {a.values.length}
                        </span>
                      ))}
                    </span>
                  ),
                },
                { label: 'Variants', key: 'variants' },
              ]}
            />
          )}
        </Panel>

        <Panel
          title="Categories"
          subtitle="Group items for search, filters and reporting"
          action={
            editable && (
              <button
                className="button secondary small"
                onClick={() => createCategory(workspace, categoryRows)}
              >
                <Plus size={13} />
                New category
              </button>
            )
          }
        >
          {categories.isPending ? (
            <div className="item-list-state">
              <LoaderCircle className="spin" />
            </div>
          ) : categories.isError ? (
            <div className="item-list-state error">{(categories.error as Error).message}</div>
          ) : (
            <Table
              compact
              pageSize={500}
              rows={categoryRows}
              onRow={(r) => {
                setFilter({ category: r.id });
                window.scrollTo({ top: 0, behavior: 'smooth' });
              }}
              columns={[
                {
                  label: 'Category',
                  render: (r) => (
                    <span className="tree-name" style={{ paddingLeft: num(r.depth) * 16 }}>
                      {num(r.depth) > 0 && <i />}
                      {text(r.name)}
                    </span>
                  ),
                },
                { label: 'Items', render: (r) => fmt(r.total_items) },
                { label: 'State', render: (r) => <Badge value={r.active ? 'ACTIVE' : 'INACTIVE'} /> },
                ...(editable
                  ? [
                      {
                        label: '',
                        render: (r: Row) => (
                          <span className="row-actions">
                            <button
                              className="icon-button"
                              aria-label={`Add a category under ${text(r.name)}`}
                              onClick={(e) => {
                                e.stopPropagation();
                                createCategory(workspace, categoryRows, r);
                              }}
                            >
                              <Plus size={14} />
                            </button>
                            <button
                              className="icon-button"
                              aria-label={`Edit ${text(r.name)}`}
                              onClick={(e) => {
                                e.stopPropagation();
                                editCategory(workspace, categoryRows, r);
                              }}
                            >
                              <Pencil size={14} />
                            </button>
                          </span>
                        ),
                      },
                    ]
                  : []),
              ]}
            />
          )}
        </Panel>
      </div>

      <Panel
        className="spaced-panel"
        title="Units of measure"
        subtitle="Stock is kept in each item's base unit; alternate units convert through item-specific factors"
        action={
          editable && (
            <button className="button secondary small" onClick={() => createUnit(workspace)}>
              <Plus size={13} />
              New unit
            </button>
          )
        }
      >
        {units.isPending ? (
          <div className="item-list-state">
            <LoaderCircle className="spin" />
          </div>
        ) : units.isError ? (
          <div className="item-list-state error">{(units.error as Error).message}</div>
        ) : (
          <Table
            rows={units.data.items.map((u) => ({ ...u, id: text(u.code) }))}
            pageSize={8}
            columns={[
              {
                label: 'Unit',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.code)}</strong>
                    <span>{text(r.name)}</span>
                  </div>
                ),
              },
              {
                label: 'Kind',
                render: (r) => <span className="capitalize">{text(r.kind).toLowerCase()}</span>,
              },
              { label: 'Decimals', key: 'decimals' },
              { label: 'Fixed size', render: (r) => (r.ratio == null ? 'Per item' : fmt(r.ratio, 12)) },
              { label: 'Base unit of', render: (r) => `${fmt(r.base_items)} items` },
              { label: 'Conversions', key: 'conversions' },
              { label: 'State', render: (r) => <Badge value={r.active ? 'ACTIVE' : 'INACTIVE'} /> },
              ...(editable
                ? [
                    {
                      label: '',
                      render: (r: Row) => (
                        <button
                          className="icon-button"
                          aria-label={`Edit ${text(r.code)}`}
                          onClick={() => editUnit(workspace, r)}
                        >
                          <Pencil size={14} />
                        </button>
                      ),
                    },
                  ]
                : []),
            ]}
          />
        )}
      </Panel>

      <AnimatePresence>
        {itemId && (
          <ItemDrawer
            key={`item-${itemId}-${focusUnit ?? ''}`}
            itemId={itemId}
            focusUnit={focusUnit}
            onClose={() => {
              setItemId(undefined);
              setFocusUnit(undefined);
            }}
            onOpenItem={(id) => {
              setFocusUnit(undefined);
              setItemId(id);
            }}
            onOpenFamily={(id) => {
              setItemId(undefined);
              setFamilyId(id);
            }}
          />
        )}
        {familyId && (
          <FamilyDrawer
            key={`family-${familyId}`}
            familyId={familyId}
            onClose={() => setFamilyId(undefined)}
            onOpenItem={(id) => {
              setFamilyId(undefined);
              setItemId(id);
            }}
          />
        )}
        {labels && <ProductLabelDialog key="labels" items={labels} onClose={() => setLabels(null)} />}
        {unitLabels && (
          <UnitLabelDialog
            key="unit-labels"
            products={unitLabels.map(unitLabelProduct)}
            onClose={() => setUnitLabels(null)}
          />
        )}
      </AnimatePresence>
    </>
  );
}
