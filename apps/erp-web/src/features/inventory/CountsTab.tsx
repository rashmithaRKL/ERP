import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { ClipboardList, EyeOff } from 'lucide-react';
import { useSearchParams } from 'react-router-dom';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, FormDialog, option, Progress, selectField, Table } from '../../components';
import type { FormSpec } from '../../components';
import { request } from '../../lib/api';
import type { Row, User } from '../../lib/api';
import { fmt, labelState, num, text } from '../../lib/format';
import { Tabs } from '../../motion/motion';
import { READ_ONLY_HINT } from '../licensing/licence';
import { OPERATORS, useDebounced, useInventoryCommand, useInventoryMutation, usePaged } from './api';
import { AdjustmentDrawer } from './AdjustmentDrawer';
import { CountSheet } from './CountSheet';
import { dateTime, LoadMore, QueryState, SearchBox, StatusBadge, WarehouseFilter } from './shared';

const STATUSES = ['OPEN', 'all', 'COUNTING', 'REVIEW', 'POSTED', 'CANCELLED'];

/** Cycle counts: start a count, open the count sheet (entry / review / posting). */
export function CountsTab({ open: openCount }: { open: number }) {
  const data = useStateData();
  const [params, setParams] = useSearchParams();
  const { can, openForm, notify } = useWorkspace();
  const actions = useInventoryCommand();
  return (
    <CountsView
      warehouses={data.warehouses}
      items={data.items}
      openCount={openCount}
      canCount={can(...OPERATORS)}
      readOnly={!!data.licence?.readOnly}
      openForm={openForm}
      notify={notify}
      actions={actions}
      linkedSheet={params.get('count') || undefined}
      onCloseLinkedSheet={() =>
        setParams(
          (current) => {
            const next = new URLSearchParams(current);
            next.delete('count');
            return next;
          },
          { replace: true },
        )
      }
    />
  );
}

/** `blocked`: why writes are refused (V36 licence or V42 ended trial); undefined while writes are allowed. */
export function ScopedCountsTab({
  warehouses,
  user,
  blocked,
  notify,
}: {
  warehouses: Row[];
  user: User;
  blocked?: string;
  notify: (message: string) => void;
}) {
  const readOnly = !!blocked;
  const [form, setForm] = useState<FormSpec>();
  const actions = useInventoryMutation(notify);
  return (
    <>
      <CountsView
        warehouses={warehouses}
        canCount={OPERATORS.includes(user.role)}
        readOnly={readOnly}
        hint={blocked}
        openForm={setForm}
        notify={notify}
        actions={actions}
        scoped
      />
      <AnimatePresence>
        {form && (
          <FormDialog
            spec={form}
            blocked={blocked}
            onClose={() => setForm(undefined)}
            onSuccess={() => notify('Cycle count started successfully.')}
          />
        )}
      </AnimatePresence>
    </>
  );
}

function CountsView({
  warehouses,
  items = [],
  openCount,
  canCount,
  readOnly,
  hint = READ_ONLY_HINT,
  openForm,
  notify,
  actions,
  scoped = false,
  linkedSheet,
  onCloseLinkedSheet,
}: {
  warehouses: Row[];
  items?: Row[];
  openCount?: number;
  canCount: boolean;
  readOnly: boolean;
  /** The disabled start button's tooltip (the licence hint unless the caller names another reason). */
  hint?: string;
  openForm: (spec: FormSpec) => void;
  notify: (message: string) => void;
  actions: ReturnType<typeof useInventoryMutation>;
  scoped?: boolean;
  linkedSheet?: string;
  onCloseLinkedSheet?: () => void;
}) {
  const [status, setStatus] = useState('OPEN');
  const [warehouseId, setWarehouseId] = useState('');
  const [search, setSearch] = useState('');
  const [sheet, setSheet] = useState<string>();
  const activeSheet = sheet ?? linkedSheet;
  const [adjustment, setAdjustment] = useState<string>();
  const q = useDebounced(search);
  const { query, rows } = usePaged(scoped ? 'scoped-counts' : 'counts', '/inventory/counts', {
    status: status === 'all' ? undefined : status,
    warehouseId: !scoped || warehouses.some((w) => w.id === warehouseId) ? warehouseId : '',
    q,
    limit: 50,
  });
  const types = [...new Set(items.map((i) => text(i.type)))];
  const activeWarehouses = warehouses.filter((w) => w.active !== false);
  const [loadingCategories, setLoadingCategories] = useState(false);
  function closeSheet() {
    setSheet(undefined);
    if (linkedSheet) onCloseLinkedSheet?.();
  }
  async function startCount() {
    // Item categories (V4) with their full path; a category count includes every sub-category (V9).
    let categories: Row[] = [];
    if (!scoped) {
      setLoadingCategories(true);
      try {
        categories = (await request<{ items: Row[] }>('/item-categories')).items;
      } catch {
        categories = []; // the count can still start without a category filter
      } finally {
        setLoadingCategories(false);
      }
    }
    openForm({
      title: 'Start a cycle count',
      description:
        'System quantities are snapshotted per lot now. Lots already in an open count, and receipts awaiting incoming inspection, cannot be included.',
      submit: 'Start count',
      fields: [
        selectField(
          'warehouseId',
          'Warehouse',
          option(activeWarehouses, 'name'),
          scoped && activeWarehouses.length === 1 ? activeWarehouses[0].id : undefined,
        ),
        ...(!scoped
          ? [
              {
                ...selectField(
                  'itemId',
                  'Only this item',
                  option(
                    items.filter((i) => i.active !== false),
                    'name',
                  ),
                ),
                optional: true,
              },
              {
                ...selectField(
                  'itemType',
                  'Only this item type',
                  types.map((t) => ({ value: t, label: labelState(t) })),
                ),
                optional: true,
              },
              {
                ...selectField(
                  'categoryId',
                  'Only this category',
                  categories
                    .filter((c) => c.active !== false)
                    .map((c) => ({ value: c.id, label: text(c.path) || text(c.name) })),
                ),
                optional: true,
                hint: 'Includes every sub-category. Combine with an item type to narrow it further.',
              },
            ]
          : []),
        selectField(
          'blind',
          'Counting mode',
          [
            { value: 'false', label: 'Show system quantity to counters' },
            { value: 'true', label: 'Blind count (hide system quantity)' },
          ],
          'true',
        ),
        { name: 'notes', label: 'Instructions for counters', type: 'textarea', optional: true },
      ],
      run: async (values, key) => {
        const created = await request<Row>(
          '/inventory/counts',
          {
            warehouseId: values.warehouseId,
            blind: values.blind === 'true',
            notes: values.notes || '',
            ...(!scoped
              ? {
                  itemId: values.itemId || null,
                  itemType: values.itemType || null,
                  categoryId: values.categoryId || null,
                }
              : {}),
          },
          key,
        );
        await actions.invalidate();
        setSheet(created.id);
      },
    });
  }
  return (
    <>
      <Tabs
        compact
        label="Count status"
        items={STATUSES.map((s) => ({
          value: s,
          label: s === 'all' ? 'All' : s === 'OPEN' ? 'Open' : labelState(s),
          count: s === 'OPEN' && openCount ? openCount : undefined,
        }))}
        value={status}
        onChange={setStatus}
      />
      <div className="inv-toolbar">
        <div className="inv-filters">
          <SearchBox value={search} onChange={setSearch} placeholder="Search count, notes or warehouse…" />
          <WarehouseFilter
            warehouses={warehouses}
            scoped={scoped}
            value={warehouseId}
            onChange={setWarehouseId}
          />
        </div>
        {canCount && (
          <div className="inv-actions">
            <button
              className="button primary small"
              disabled={loadingCategories || readOnly || activeWarehouses.length === 0}
              title={readOnly ? hint : undefined}
              onClick={startCount}
            >
              <ClipboardList size={14} />
              Start count
            </button>
          </div>
        )}
      </div>
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {scoped && !rows.length ? (
          <Empty
            title="No cycle counts match these filters"
            body="Choose another status or warehouse to see more counts."
          />
        ) : (
          <Table
            rows={rows}
            compact
            pageSize={Math.max(rows.length, 1)}
            onRow={(r) => setSheet(r.id)}
            columns={[
              {
                label: 'Count',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>
                      {text(r.number)} {r.blind === true && <EyeOff size={12} aria-label="Blind count" />}
                    </strong>
                    <span>{text(r.created_by_name)}</span>
                  </div>
                ),
              },
              {
                label: 'Scope',
                render: (r) => (
                  <div className="cell-stack">
                    <strong>{text(r.warehouse)}</strong>
                    <span>
                      {r.item ? text(r.item) : r.item_type ? labelState(r.item_type) : 'All items'}
                      {r.category ? ` · ${text(r.category)}` : ''}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Counted',
                render: (r) => (
                  <div className="inv-progress">
                    <Progress value={(num(r.counted_count) / Math.max(num(r.line_count), 1)) * 100} />
                    <span>
                      {fmt(r.counted_count)}/{fmt(r.line_count)}
                    </span>
                  </div>
                ),
              },
              { label: 'Status', render: (r) => <StatusBadge value={r.status} /> },
              ...(!scoped
                ? [
                    {
                      label: 'Variance adjustment',
                      render: (r: Row) =>
                        r.adjustment_number ? (
                          <div className="cell-stack">
                            <strong>{text(r.adjustment_number)}</strong>
                            <span>{labelState(r.adjustment_status)}</span>
                          </div>
                        ) : (
                          <span className="muted">—</span>
                        ),
                    },
                  ]
                : []),
              { label: 'Started', render: (r) => dateTime(r.created_at) },
            ]}
          />
        )}
        <LoadMore query={query} count={rows.length} />
      </QueryState>
      <AnimatePresence>
        {activeSheet && (
          <CountSheet
            key={activeSheet}
            id={activeSheet}
            actions={actions}
            canCount={canCount}
            readOnly={readOnly}
            notify={notify}
            scoped={scoped}
            onClose={closeSheet}
            onOpenAdjustment={(id) => {
              closeSheet();
              setAdjustment(id);
            }}
          />
        )}
        {adjustment && (
          <AdjustmentDrawer key={adjustment} id={adjustment} onClose={() => setAdjustment(undefined)} />
        )}
      </AnimatePresence>
    </>
  );
}
