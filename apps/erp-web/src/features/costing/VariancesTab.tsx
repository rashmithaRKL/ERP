import { useState } from 'react';
import { Download, X } from 'lucide-react';
import {
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  ReferenceLine,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text, today } from '../../lib/format';
import { shows } from '../../lib/rows';
import { Tabs } from '../../motion/motion';
import { download } from '../admin/api';
import { QueryState } from '../inventory/shared';
import { PageFooter, PageState, useCursorPage } from '../lists/cursorPage';
import { COSTING, qs, useRollup } from './api';
import type { Rollup, RollupGroup } from './api';
import { DriverBars, Variance } from './shared';
import { monthLabel, monthsBack, pctText, typeLabel, VARIANCE_TYPES } from './variance';

const GROUPS = [
  { value: 'month', label: 'By month' },
  { value: 'product', label: 'By product' },
  { value: 'workCenter', label: 'By work center' },
  { value: 'type', label: 'By variance type' },
];
const SCOPES = [
  { value: 'completed', label: 'Completed orders' },
  { value: 'in_progress', label: 'In progress (partial)' },
  { value: 'all', label: 'All orders with output' },
];

/** A roll-up drill-down: the register narrowed to one group. */
type Drill = { label: string; productId?: string; workCenterId?: string; type?: string; month?: string };

/**
 * Costing → Variances: roll-ups by month, product, work center or variance type over a period (favourable negative,
 * unfavourable positive, % of standard, top drivers), and the order variance register under the same filters
 * (keyset-paged, CSV). Choosing a group narrows the register to its orders; a row opens the order's drill-down.
 */
export function VariancesTab({ onOpenOrder }: { onOpenOrder: (id: string) => void }) {
  const data = useStateData();
  const { notify } = useWorkspace();
  const now = today().substring(0, 7);
  const [from, setFrom] = useState(monthsBack(today(), 5));
  const [to, setTo] = useState(now);
  const [scope, setScope] = useState('completed');
  const [productId, setProductId] = useState('');
  const [workCenterId, setWorkCenterId] = useState('');
  const [groupBy, setGroupBy] = useState('month');
  const [drill, setDrill] = useState<Drill | null>(null);
  const [unfavourable, setUnfavourable] = useState(false);
  const [downloading, setDownloading] = useState(false);
  const filters = { from, to, scope, productId, workCenterId };
  const rollup = useRollup(groupBy, filters);
  const register = {
    ...filters,
    from: drill?.month ?? from,
    to: drill?.month ?? to,
    productId: drill?.productId ?? productId,
    workCenterId: drill?.workCenterId ?? workCenterId,
    type: drill?.type ?? '',
    unfavourable: unfavourable ? 'true' : '',
  };
  const paged = useCursorPage([COSTING, 'variances'], '/costing/variances/orders', register, 25);
  // EP-1a: the API sends cost amounts only to the cost roles (every row carries actual_cost for them).
  const amounts = shows(paged.rows, 'actual_cost');
  const products = (data.items ?? [])
    .filter((i) => ['FINISHED_GOOD', 'SEMI_FINISHED'].includes(text(i.type)))
    .sort((a, b) => text(a.sku).localeCompare(text(b.sku)));
  const machines = [...(data.machines ?? [])].sort((a, b) => text(a.code).localeCompare(text(b.code)));

  async function exportCsv() {
    setDownloading(true);
    try {
      await download(`/costing/variances/orders/export${qs(register)}`, `cost-variances-${today()}.csv`);
      notify('Cost variance register downloaded.');
    } catch (e) {
      notify((e as Error).message);
    } finally {
      setDownloading(false);
    }
  }

  function select(group: RollupGroup) {
    const label = groupBy === 'month' ? monthLabel(group.key) : group.label;
    if (groupBy === 'month') setDrill({ label, month: group.key });
    else if (groupBy === 'product') setDrill({ label, productId: group.key });
    else if (groupBy === 'workCenter') setDrill({ label, workCenterId: group.key });
    else setDrill({ label: typeLabel(group.key), type: group.key });
  }

  return (
    <>
      <div className="inv-toolbar cst-toolbar">
        <div className="inv-filters">
          <label className="field cst-inline">
            <span>From</span>
            <input
              type="month"
              value={from}
              max={to}
              onChange={(e) => e.target.value && setFrom(e.target.value)}
            />
          </label>
          <label className="field cst-inline">
            <span>To</span>
            <input
              type="month"
              value={to}
              min={from}
              onChange={(e) => e.target.value && setTo(e.target.value)}
            />
          </label>
          <label className="field cst-inline">
            <span>Orders</span>
            <select value={scope} onChange={(e) => setScope(e.target.value)}>
              {SCOPES.map((s) => (
                <option key={s.value} value={s.value}>
                  {s.label}
                </option>
              ))}
            </select>
          </label>
          <label className="field cst-inline">
            <span>Product</span>
            <select value={productId} onChange={(e) => setProductId(e.target.value)}>
              <option value="">All products</option>
              {products.map((p) => (
                <option key={p.id} value={p.id}>
                  {text(p.sku)} · {text(p.name)}
                </option>
              ))}
            </select>
          </label>
          <label className="field cst-inline">
            <span>Work center</span>
            <select value={workCenterId} onChange={(e) => setWorkCenterId(e.target.value)}>
              <option value="">All work centers</option>
              {machines.map((m) => (
                <option key={m.id} value={m.id}>
                  {text(m.code)}
                </option>
              ))}
            </select>
          </label>
        </div>
      </div>
      <Tabs
        compact
        label="Roll-up"
        items={GROUPS}
        value={groupBy}
        onChange={(value) => {
          setGroupBy(value);
          setDrill(null);
        }}
      />
      <QueryState pending={rollup.isPending} error={rollup.error} retry={() => rollup.refetch()}>
        {rollup.data && <RollupView rollup={rollup.data} onSelect={select} selected={drill} />}
      </QueryState>

      <div className="cst-register-head">
        <h3>
          Order variance register
          {drill && (
            <button
              type="button"
              className="cst-chip"
              onClick={() => setDrill(null)}
              aria-label="Clear the group filter"
            >
              {drill.label}
              <X size={12} />
            </button>
          )}
        </h3>
        <div className="inv-actions">
          <label className="cst-check">
            <input
              type="checkbox"
              checked={unfavourable}
              onChange={(e) => setUnfavourable(e.target.checked)}
            />
            Unfavourable only
          </label>
          <button className="button secondary small" disabled={downloading} onClick={exportCsv}>
            <Download size={14} />
            CSV
          </button>
        </div>
      </div>
      <PageState paged={paged}>
        {paged.rows.length ? (
          <Table
            rows={paged.rows}
            compact
            label="Order variance register"
            pageSize={Math.max(paged.rows.length, 1)}
            onRow={(r) => onOpenOrder(r.id)}
            columns={[
              {
                label: 'Order',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <strong>{text(r.number)}</strong>
                    <span>
                      {text(r.sku)} · {text(r.work_center)}
                    </span>
                  </div>
                ),
              },
              {
                label: 'Output',
                render: (r: Row) => (
                  <div className="cell-stack">
                    <span>
                      {fmt(r.good_qty)} good · {fmt(r.scrap_qty)} scrap
                    </span>
                    <span>
                      {r.partial ? 'partial · ' : ''}
                      {date(r.completed_on)}
                    </span>
                  </div>
                ),
              },
              // EP-1a: roles outside the cost group get no amounts (the API leaves them out); the % stays.
              ...(amounts
                ? [
                    {
                      label: 'Actual / standard',
                      render: (r: Row) =>
                        r.has_standard ? (
                          <div className="cell-stack">
                            <span>{money(r.actual_cost)}</span>
                            <span>{money(r.standard_cost)}</span>
                          </div>
                        ) : (
                          <div className="cell-stack">
                            <span>{money(r.actual_cost)}</span>
                            <span className="cst-missing">no standard</span>
                          </div>
                        ),
                    },
                  ]
                : []),
              {
                label: 'Variance',
                render: (r: Row) =>
                  r.has_standard ? (
                    <div className="cell-stack">
                      {amounts && <Variance value={r.variance} strong />}
                      <span>{pctText(r.variance_pct)}</span>
                    </div>
                  ) : (
                    '—'
                  ),
              },
              ...(amounts
                ? [
                    {
                      label: 'Largest driver',
                      render: (r: Row) => {
                        const byType = r.by_type as unknown as Record<string, number> | undefined;
                        const top = VARIANCE_TYPES.map((t) => [t.key, num(byType?.[t.key])] as const)
                          .filter(([, v]) => Math.abs(v) >= 0.005)
                          .sort((a, b) => Math.abs(b[1]) - Math.abs(a[1]))[0];
                        return top ? (
                          <div className="cell-stack">
                            <span>{typeLabel(top[0])}</span>
                            <Variance value={top[1]} />
                          </div>
                        ) : (
                          '—'
                        );
                      },
                    },
                  ]
                : []),
            ]}
          />
        ) : (
          <Empty
            title="No orders in this selection"
            body="Orders appear once output is recorded. Widen the period, include orders in progress or clear the filters."
          />
        )}
        <PageFooter paged={paged} label="orders" />
      </PageState>
    </>
  );
}

function RollupView({
  rollup,
  onSelect,
  selected,
}: {
  rollup: Rollup;
  onSelect: (group: RollupGroup) => void;
  selected: Drill | null;
}) {
  const t = rollup.totals;
  // EP-1a: roles outside the cost group receive no amounts; they see order counts and percentages.
  const amounts = shows(t, 'standard');
  return (
    <>
      <div className="summary-strip cst-strip">
        <div>
          <span>Orders with a standard</span>
          <strong>{fmt(t.orders)}</strong>
        </div>
        {amounts && (
          <>
            <div>
              <span>Standard cost of good output</span>
              <strong>{money(t.standard)}</strong>
            </div>
            <div>
              <span>Actual cost</span>
              <strong>{money(t.actual)}</strong>
            </div>
          </>
        )}
        <div>
          <span>Variance{amounts ? ` (${pctText(t.variance_pct)})` : ''}</span>
          <strong>{amounts ? <Variance value={t.variance} /> : pctText(t.variance_pct)}</strong>
        </div>
      </div>
      {!amounts && <p className="cst-note">Cost amounts are shown to finance and planning roles.</p>}
      {(rollup.no_standard_orders > 0 || rollup.truncated) && (
        <p className="cst-note">
          {rollup.no_standard_orders > 0 &&
            `${fmt(rollup.no_standard_orders)} ${rollup.no_standard_orders === 1 ? 'order has' : 'orders have'} no standard in effect and ${rollup.no_standard_orders === 1 ? 'is' : 'are'} left out of the totals. `}
          {rollup.truncated && 'Only the latest 5,000 orders are included; choose a shorter period.'}
        </p>
      )}
      {!rollup.items.length || !t.orders ? (
        <Empty
          title="No variances in this period"
          body="Completed orders with an approved standard appear here."
        />
      ) : rollup.group_by === 'type' && !amounts ? (
        <ul className="cst-note">
          {rollup.items.map((g) => (
            <li key={g.key}>
              {typeLabel(g.key)}: {pctText(g.variance_pct)} ({g.favourable ? 'favourable' : 'unfavourable'})
            </li>
          ))}
        </ul>
      ) : rollup.group_by === 'type' ? (
        <DriverBars
          byType={Object.fromEntries(rollup.items.map((g) => [g.key, g.variance]))}
          label="Variance by type"
          onSelect={(type) => {
            const g = rollup.items.find((x) => x.key === type);
            if (g) onSelect(g);
          }}
        />
      ) : (
        <>
          {rollup.group_by === 'month' && amounts && <MonthChart groups={rollup.items} />}
          <Table
            rows={rollup.items.map((g) => ({ ...g, id: g.key }) as unknown as Row)}
            compact
            label="Variance roll-up"
            pageSize={Math.max(rollup.items.length, 1)}
            onRow={(r) => {
              const g = rollup.items.find((x) => x.key === r.id);
              if (g) onSelect(g);
            }}
            columns={[
              {
                label:
                  rollup.group_by === 'month'
                    ? 'Month'
                    : rollup.group_by === 'product'
                      ? 'Product'
                      : 'Work center',
                render: (r: Row) => {
                  const label = rollup.group_by === 'month' ? monthLabel(text(r.key)) : text(r.label);
                  const active =
                    selected &&
                    (selected.month === r.key ||
                      selected.productId === r.key ||
                      selected.workCenterId === r.key);
                  return (
                    <div className="cell-stack">
                      <strong>
                        {label}
                        {active ? ' · selected' : ''}
                      </strong>
                      <span>
                        {fmt(r.orders)} {num(r.orders) === 1 ? 'order' : 'orders'}
                      </span>
                    </div>
                  );
                },
              },
              ...(amounts ? [{ label: 'Standard', render: (r: Row) => money(r.standard) }] : []),
              {
                label: 'Variance',
                render: (r: Row) => (
                  <div className="cell-stack">
                    {amounts && <Variance value={r.variance} strong />}
                    <span>{pctText(r.variance_pct)}</span>
                  </div>
                ),
              },
              {
                label: 'Top drivers',
                render: (r: Row) => {
                  const g = r as unknown as RollupGroup;
                  return (
                    <div className="cell-stack">
                      {(g.top_drivers ?? []).map((d) => (
                        <span key={`${d.type}-${d.label}`}>
                          {typeLabel(d.type)} · {d.label}
                          {amounts && (
                            <>
                              : <Variance value={d.amount} />
                            </>
                          )}
                        </span>
                      ))}
                    </div>
                  );
                },
              },
            ]}
          />
        </>
      )}
    </>
  );
}

/** Net variance per month (unfavourable red above zero, favourable green below), like the performance trend charts. */
function MonthChart({ groups }: { groups: RollupGroup[] }) {
  const points = groups.map((g) => ({
    label: monthLabel(g.key),
    variance: num(g.variance),
    pct: g.variance_pct,
  }));
  const summary = points.map(
    (p) => `${p.label} ${p.variance > 0 ? 'unfavourable' : 'favourable'} Rs. ${fmt(Math.abs(p.variance), 0)}`,
  );
  return (
    <div className="cst-chart" role="img" aria-label={`Net variance by month: ${summary.join(', ')}.`}>
      <ResponsiveContainer width="100%" height="100%">
        <BarChart data={points} margin={{ top: 6, right: 10, left: 0, bottom: 0 }}>
          <CartesianGrid strokeDasharray="3 4" vertical={false} stroke="var(--border)" />
          <XAxis
            dataKey="label"
            tickLine={false}
            axisLine={false}
            tick={{ fontSize: 10, fill: 'var(--muted)' }}
            dy={8}
          />
          <YAxis
            axisLine={false}
            tickLine={false}
            width={56}
            tickFormatter={(v) => fmt(v)}
            tick={{ fontSize: 10, fill: 'var(--muted)' }}
          />
          <ReferenceLine y={0} stroke="var(--border)" />
          <Tooltip
            cursor={{ fill: 'var(--soft)' }}
            content={({ active, payload }) => {
              const p = active ? (payload?.[0]?.payload as (typeof points)[number] | undefined) : undefined;
              return (
                p && (
                  <div className="chart-tooltip">
                    <strong>{p.label}</strong>
                    <span>
                      <Variance value={p.variance} /> · {pctText(p.pct)}
                    </span>
                  </div>
                )
              );
            }}
          />
          <Bar dataKey="variance" isAnimationActive={false} radius={[3, 3, 3, 3]}>
            {points.map((p) => (
              <Cell key={p.label} fill={p.variance > 0 ? 'var(--tone-red)' : 'var(--tone-green)'} />
            ))}
          </Bar>
        </BarChart>
      </ResponsiveContainer>
    </div>
  );
}
