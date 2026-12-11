import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { Pencil, Plus } from 'lucide-react';
import { useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { codeLabel, date, fmt, money, num, text } from '../../lib/format';
import { shows } from '../../lib/rows';
import { Tabs } from '../../motion/motion';
import { QueryState, SearchBox } from '../inventory/shared';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { useDebounced } from '../quality/shared';
import { ACTORS, COSTING, OVERHEAD_BASIS, useWorkCenterRates } from './api';
import { RatesDialog } from './RatesDialog';
import { StandardBadge } from './shared';

const VIEWS = [
  { value: 'versions', label: 'Versions' },
  { value: 'coverage', label: 'Item coverage' },
  { value: 'rates', label: 'Work-center rates' },
];
const STATUSES = [
  { value: '', label: 'All' },
  { value: 'DRAFT', label: 'Drafts' },
  { value: 'APPROVED', label: 'Approved' },
  { value: 'SUPERSEDED', label: 'Superseded' },
  { value: 'CANCELLED', label: 'Cancelled' },
];

const unit = (value: unknown) => `Rs. ${fmt(value, 4)}`;

/**
 * Costing → Standard costs: versions (keyset-paged, by status), the items' coverage (the standard in effect today, a
 * pending draft, or none) and the work-center standard rates with their overhead.
 */
export function StandardsTab({
  onOpen,
  onNew,
}: {
  onOpen: (id: string) => void;
  onNew: (itemId?: string) => void;
}) {
  const { can } = useWorkspace();
  const act = can(...ACTORS);
  const [view, setView] = useState('versions');
  return (
    <>
      <Tabs compact label="Standard cost views" items={VIEWS} value={view} onChange={setView} />
      {view === 'versions' && <Versions onOpen={onOpen} onNew={act ? () => onNew() : undefined} />}
      {view === 'coverage' && <Coverage onOpen={onOpen} onNew={act ? onNew : undefined} />}
      {view === 'rates' && <Rates act={act} />}
    </>
  );
}

function Versions({ onOpen, onNew }: { onOpen: (id: string) => void; onNew?: () => void }) {
  const [status, setStatus] = useState('');
  const [search, setSearch] = useState('');
  const q = useDebounced(search);
  const paged = useCursorPage([COSTING, 'standards'], '/costing/standards', { status, q }, 25);
  const counts = (paged.query.data?.counts || {}) as Record<string, unknown>;
  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <label className="field cst-inline">
            <span className="sr-only">Status</span>
            <select value={status} onChange={(e) => setStatus(e.target.value)} aria-label="Status">
              {STATUSES.map((s) => (
                <option key={s.value} value={s.value}>
                  {s.label}
                  {s.value && num(counts[s.value]) ? ` (${fmt(counts[s.value])})` : ''}
                </option>
              ))}
            </select>
          </label>
          <SearchBox value={search} onChange={setSearch} placeholder="Search SKU, item or version…" />
        </div>
        {onNew && (
          <div className="inv-actions">
            <button className="button primary small" onClick={onNew}>
              <Plus size={14} />
              New standard
            </button>
          </div>
        )}
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Standard cost versions"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpen(r.id)}
            columns={[
              {
                label: 'Version',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>
                      {text(r.sku)} · {text(r.item_name)}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Kind',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <span>{r.kind === 'MANUFACTURED' ? 'Manufactured' : 'Purchased'}</span>
                    <span>
                      {r.kind === 'MANUFACTURED'
                        ? `BOM ${text(r.bom_revision)}${r.routing_revision ? ` · routing ${text(r.routing_revision)}` : ''}`
                        : codeLabel(r.price_source)}
                    </span>
                  </div>
                ),
              },
              { label: 'Effective from', render: (r: Row) => date(r.effective_from) },
              {
                label: 'Status',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <StandardBadge status={r.status} />
                    {num(r.warning_count) > 0 && <span>{fmt(r.warning_count)} warnings</span>}
                  </div>
                ),
              },
              // EP-1a: the unit cost reaches the cost and stock-value roles only.
              ...(shows(paged.rows, 'unit_cost')
                ? [{ label: 'Unit cost', render: (r: Row) => <strong>{unit(r.unit_cost)}</strong> }]
                : []),
            ]}
          />
        ) : (
          <Empty
            title={q || status ? 'No version matches these filters' : 'No standard costs yet'}
            body="Compute a standard from an approved BOM and routing, or enter a standard price for a purchased material."
          />
        )}
        <PageFooter paged={paged} label="versions" />
      </PageState>
    </>
  );
}

function Coverage({ onOpen, onNew }: { onOpen: (id: string) => void; onNew?: (itemId: string) => void }) {
  const [missing, setMissing] = useState(true);
  const [search, setSearch] = useState('');
  const q = useDebounced(search);
  const paged = useCursorPage(
    [COSTING, 'items'],
    '/costing/items',
    { coverage: missing ? 'missing' : '', q },
    50,
  );
  return (
    <>
      <div className="inv-toolbar">
        <div className="inv-filters">
          <label className="cst-check">
            <input type="checkbox" checked={missing} onChange={(e) => setMissing(e.target.checked)} />
            Only items without a standard in effect
          </label>
          <SearchBox value={search} onChange={setSearch} placeholder="Search SKU or item…" />
        </div>
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Standard cost coverage"
            pageSize={Math.max(paged.rows.length, 1)}
            columns={[
              {
                label: 'Item',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <strong>{text(r.sku)}</strong>
                    <span>{text(r.name)}</span>
                  </div>
                ),
              },
              {
                label: 'Type',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <span>{codeLabel(r.type)}</span>
                    {r.has_bom ? <span>approved BOM</span> : null}
                  </div>
                ),
              },
              {
                label: 'In effect today',
                render: (r: Row) =>
                  r.standard_id ? (
                    <button type="button" className="rcv-link" onClick={() => onOpen(text(r.standard_id))}>
                      {text(r.standard_number)}
                      {shows(r, 'unit_cost') ? ` · ${unit(r.unit_cost)}` : ''}
                    </button>
                  ) : (
                    <span className="cst-missing">
                      None
                      {shows(r, 'item_standard_cost') ? ` · item master ${money(r.item_standard_cost)}` : ''}
                    </span>
                  ),
              },
              {
                label: 'Draft',
                render: (r: Row) =>
                  r.draft_id ? (
                    <button type="button" className="rcv-link" onClick={() => onOpen(text(r.draft_id))}>
                      {text(r.draft_number)}
                    </button>
                  ) : onNew ? (
                    <button
                      type="button"
                      className="button secondary small"
                      onClick={() => onNew(r.id)}
                      aria-label={`New standard for ${text(r.sku)}`}
                    >
                      <Plus size={13} />
                      Standard
                    </button>
                  ) : (
                    '—'
                  ),
              },
            ]}
          />
        ) : (
          <Empty
            title={missing ? 'Every item has a standard in effect' : 'No item matches'}
            body={missing ? 'Orders of these products can be analysed for variances.' : 'Try another search.'}
          />
        )}
        <PageFooter paged={paged} label="items" />
      </PageState>
    </>
  );
}

/** The rate and overhead columns of the work-center rates (cost roles only). */
const rateColumns = [
  {
    label: 'Rate per hour',
    render: (r: Row) => (
      <div className="cell-stack">
        <strong>{money(r.rate)}</strong>
        <span>{r.standard_rate == null ? 'hourly cost' : `hourly cost ${money(r.hourly_rate)}`}</span>
      </div>
    ),
  },
  {
    label: 'Overhead',
    render: (r: Row) => (
      <div className="cell-stack">
        <span>
          {r.overhead_basis === 'HOUR'
            ? `${money(r.overhead_rate)}/h`
            : r.overhead_basis === 'PERCENT'
              ? `${fmt(r.overhead_rate, 2)} %`
              : OVERHEAD_BASIS.NONE}
        </span>
        {num(r.overhead_per_hour) > 0 && <span>{money(r.overhead_per_hour)} per hour</span>}
      </div>
    ),
  },
];

function Rates({ act }: { act: boolean }) {
  const query = useWorkCenterRates();
  const [editing, setEditing] = useState<Row | null>(null);
  const rows = query.data?.items ?? [];
  return (
    <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
      <p className="cst-note">
        Standards cost setup and run minutes at the standard rate (or the work center&apos;s hourly cost) plus
        overhead. Changing rates affects new and recomputed drafts only.
      </p>
      {rows.length ? (
        <Table
          rows={rows}
          compact
          label="Work-center standard rates"
          pageSize={Math.max(rows.length, 1)}
          columns={[
            {
              label: 'Work center',
              render: (r: Row) => (
                <div className="cell-stack">
                  <strong>{text(r.code)}</strong>
                  <span>{text(r.name)}</span>
                </div>
              ),
            },
            // EP-1a: rates and overhead are cost figures; roles outside the cost group do not receive them.
            ...(shows(rows, 'rate') ? rateColumns : []),
            {
              label: 'Updated',
              render: (r: Row) =>
                r.updated_at ? (
                  <div className="cell-stack">
                    <span>{date(r.updated_at)}</span>
                    <span>{text(r.updated_by_name)}</span>
                  </div>
                ) : (
                  '—'
                ),
            },
            ...(act
              ? [
                  {
                    label: '',
                    render: (r: Row) => (
                      <button
                        type="button"
                        className="icon-button"
                        aria-label={`Edit standard rates of ${text(r.code)}`}
                        onClick={() => setEditing(r)}
                      >
                        <Pencil size={14} />
                      </button>
                    ),
                  },
                ]
              : []),
          ]}
        />
      ) : (
        <Empty title="No work centers" body="Add work centers under Work centers first." />
      )}
      <AnimatePresence>
        {editing && <RatesDialog key={editing.id} machine={editing} onClose={() => setEditing(null)} />}
      </AnimatePresence>
    </QueryState>
  );
}
