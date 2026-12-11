import { LoaderCircle } from 'lucide-react';
import { Link } from 'react-router-dom';
import { Overlay, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text } from '../../lib/format';
import { shows } from '../../lib/rows';
import { QueryState } from '../inventory/shared';
import { useOrderVariance } from './api';
import type { OrderVariance } from './api';
import { DriverBars, Variance } from './shared';
import { pctText, typeLabel } from './variance';
import './costing.css';

const ANALYSIS: Record<string, string> = {
  NO_OUTPUT: 'No output has been recorded yet, so there is nothing to compare.',
  NO_STANDARD:
    'No approved standard cost was in effect for this product when the order started. Approve a standard on the Costing page to analyse orders that start from then on.',
};

/**
 * EP-1a: the API sends cost amounts only to the cost roles (ADMIN, FINANCE, PLANNER); every analysis carries
 * `actual_cost` for them. Other readers (VIEWER) see quantities, minutes and the variance percentage.
 */
const amountsOf = (v: OrderVariance) => shows(v as unknown as Row, 'actual_cost');

/** Actual against standard for the good output, the variance and the standard used. */
function Summary({ v }: { v: OrderVariance }) {
  return (
    <>
      {v.analysis === 'PARTIAL' && (
        <p className="cst-partial" role="note">
          Partial: the order is still in progress, so its issued material and booked conversion are compared
          with the {fmt(v.good_qty)} good units recorded so far.
        </p>
      )}
      {amountsOf(v) ? (
        <div className="reconciliation cst-summary">
          <div>
            <span>Actual cost</span>
            <strong>{money(v.actual_cost)}</strong>
          </div>
          <div>
            <span>Standard cost of {fmt(v.good_qty)} good</span>
            <strong>{money(v.standard_cost)}</strong>
          </div>
          <div>
            <span>Variance ({pctText(v.variance_pct)} of standard)</span>
            <strong>
              <Variance value={v.variance} />
            </strong>
          </div>
          <div>
            <span>Standard</span>
            <strong>
              {text(v.standard_number)} · {money(v.standard_unit_cost)}
            </strong>
            <small>from {date(v.standard_effective_from)}</small>
          </div>
        </div>
      ) : (
        <>
          <div className="reconciliation cst-summary">
            <div>
              <span>Variance of standard</span>
              <strong>{pctText(v.variance_pct)}</strong>
            </div>
            <div>
              <span>Standard</span>
              <strong>{text(v.standard_number)}</strong>
              <small>from {date(v.standard_effective_from)}</small>
            </div>
          </div>
          <p className="cst-note">Cost amounts are shown to finance and planning roles.</p>
        </>
      )}
    </>
  );
}

/** Variances section of the manufacturing order drawer (V81): totals, drivers and a link to the full analysis. */
export function OrderVarianceSection({ order }: { order: Row }) {
  const status = text(order.status);
  const relevant = !['DRAFT', 'APPROVED', 'MATERIALS_RESERVED', 'CANCELLED'].includes(status);
  const query = useOrderVariance(order.id, relevant);
  if (!relevant) return null;
  const v = query.data;
  return (
    <>
      <h3>
        Variances <small className="muted">against the standard cost</small>
      </h3>
      {query.isPending ? (
        <LoaderCircle className="spin" />
      ) : query.isError || !v ? (
        <div className="form-error" role="alert">
          {(query.error as Error)?.message || 'The variances could not be loaded.'}
        </div>
      ) : v.analysis === 'NO_OUTPUT' || v.analysis === 'NO_STANDARD' ? (
        <p className="cst-note">{ANALYSIS[v.analysis]}</p>
      ) : (
        <>
          <Summary v={v} />
          {amountsOf(v) && <DriverBars byType={v.by_type} label="Variance drivers of this order" />}
          <p className="cst-note">
            <Link to={`/costing?tab=variances&order=${encodeURIComponent(order.id)}`}>
              Open the material and operation lines on the Costing page
            </Link>
          </p>
        </>
      )}
    </>
  );
}

/** The material line amounts (cost roles only). */
const MATERIAL_AMOUNTS = [
  {
    label: 'Price',
    render: (m: Row) => (
      <span className="cell-stack">
        <span>{m.actual_price == null ? '—' : money(m.actual_price)}</span>
        <small>standard {m.standard_price == null ? '—' : money(m.standard_price)}</small>
      </span>
    ),
  },
  { label: 'Price var.', render: (m: Row) => <Variance value={m.price_variance} /> },
  {
    label: 'Usage / substitution',
    render: (m: Row) => (
      <Variance value={num(m.usage_variance) ? m.usage_variance : m.substitution_variance} />
    ),
  },
  { label: 'Yield', render: (m: Row) => <Variance value={m.yield_variance} /> },
  { label: 'Total', render: (m: Row) => <Variance value={m.variance} strong /> },
];

/** The operation line amounts (cost roles only). */
const OPERATION_AMOUNTS = [
  { label: 'Rate', render: (o: Row) => <Variance value={o.rate_variance} /> },
  {
    label: 'Efficiency',
    render: (o: Row) => <Variance value={num(o.setup_efficiency) + num(o.run_efficiency)} />,
  },
  {
    label: 'Overhead',
    render: (o: Row) => <Variance value={num(o.overhead_efficiency) + num(o.overhead_spending)} />,
  },
  {
    label: 'Lot / yield',
    render: (o: Row) => <Variance value={num(o.lot_size_variance) + num(o.yield_variance)} />,
  },
  { label: 'Total', render: (o: Row) => <Variance value={o.variance} strong /> },
];

/** Drill-down of one order (Costing → Variances): drivers, material lines and operation lines. */
export function OrderVarianceDrawer({
  id,
  onClose,
  onOpenStandard,
}: {
  id: string;
  onClose: () => void;
  onOpenStandard: (id: string) => void;
}) {
  const query = useOrderVariance(id);
  const v = query.data;
  const amounts = v ? amountsOf(v) : false;
  return (
    <Overlay
      title={v ? `${text(v.number)} variances` : 'Order variances'}
      subtitle="Actual cost against the standard cost of the good output; positive amounts are unfavourable (U)."
      onClose={onClose}
      drawer
      wide
    >
      <QueryState pending={query.isPending} error={query.error} retry={() => query.refetch()}>
        {v && (
          <div className="drawer-body cst-drawer">
            <div className="detail-product">
              <div>
                <h2>
                  {text(v.sku)} · {text(v.product)}
                </h2>
                <p>
                  {text(v.work_center)} · started {date(v.start_date)}
                  {v.completed_on ? ` · last output ${date(v.completed_on)}` : ''} · {fmt(v.good_qty)} good,{' '}
                  {fmt(v.scrap_qty)} scrap
                </p>
              </div>
              <span className={`badge ${v.partial ? 'amber' : 'teal'}`}>
                <i />
                {v.partial ? 'partial' : 'completed'}
              </span>
            </div>
            {v.analysis === 'NO_OUTPUT' || v.analysis === 'NO_STANDARD' ? (
              <p className="cst-note">{ANALYSIS[v.analysis]}</p>
            ) : (
              <>
                <Summary v={v} />
                <p className="cst-note">
                  <button
                    type="button"
                    className="rcv-link"
                    onClick={() => onOpenStandard(text(v.standard_id))}
                  >
                    Open standard {text(v.standard_number)}
                  </button>
                  {v.timed
                    ? ' · Efficiency uses the logged setup and run minutes.'
                    : ' · No time was logged, so efficiency is zero and the conversion difference is a rate variance.'}
                </p>
                {amounts && (
                  <>
                    <h3>Drivers</h3>
                    <DriverBars byType={v.by_type} label="Variance drivers" />
                  </>
                )}
                <h3>Materials</h3>
                <Table
                  label="Material variances"
                  compact
                  pageSize={Math.max(v.materials?.length ?? 0, 1)}
                  rows={v.materials ?? []}
                  columns={[
                    {
                      label: 'Material',
                      render: (m: Row) => (
                        <span className="cell-stack">
                          <strong>{text(m.sku)}</strong>
                          <small>
                            {text(m.name)}
                            {m.in_standard ? '' : ' · not in the standard'}
                          </small>
                        </span>
                      ),
                    },
                    {
                      label: 'Quantity',
                      render: (m: Row) => (
                        <span className="cell-stack">
                          <span>
                            {fmt(m.actual_quantity, 3)} {text(m.uom)}
                          </span>
                          <small>standard {fmt(m.standard_quantity, 3)}</small>
                        </span>
                      ),
                    },
                    ...(amounts ? MATERIAL_AMOUNTS : []),
                  ]}
                />
                <h3>Operations</h3>
                <Table
                  label="Operation variances"
                  compact
                  pageSize={Math.max(v.operations?.length ?? 0, 1)}
                  rows={v.operations ?? []}
                  columns={[
                    {
                      label: 'Operation',
                      render: (o: Row) => (
                        <span className="cell-stack">
                          <strong>
                            {o.seq ? `${text(o.seq)} ` : ''}
                            {text(o.name)}
                          </strong>
                          <small>
                            {text(o.work_center)}
                            {amounts ? ` · ${money(o.rate)}/h` : ''}
                            {o.in_standard ? '' : ' · not in the standard'}
                          </small>
                        </span>
                      ),
                    },
                    {
                      label: 'Setup min',
                      render: (o: Row) => (
                        <span className="cell-stack">
                          <span>{fmt(o.actual_setup_minutes, 1)}</span>
                          <small>std {fmt(o.standard_setup_minutes, 1)}</small>
                        </span>
                      ),
                    },
                    {
                      label: 'Run min',
                      render: (o: Row) => (
                        <span className="cell-stack">
                          <span>{fmt(o.actual_run_minutes, 1)}</span>
                          <small>std {fmt(o.standard_run_minutes, 1)}</small>
                        </span>
                      ),
                    },
                    ...(amounts ? OPERATION_AMOUNTS : []),
                  ]}
                />
                {amounts && (
                  <>
                    <h3>Every driver line</h3>
                    <Table
                      label="Variance lines"
                      compact
                      pageSize={Math.max(v.lines?.length ?? 0, 1)}
                      rows={(v.lines ?? []).map((l, i) => ({ ...l, id: `${text(l.type)}-${i}` }))}
                      columns={[
                        { label: 'Type', render: (l: Row) => typeLabel(l.type) },
                        { label: 'Line', render: (l: Row) => text(l.label) },
                        { label: 'Amount', render: (l: Row) => <Variance value={l.amount} /> },
                      ]}
                    />
                  </>
                )}
              </>
            )}
          </div>
        )}
      </QueryState>
    </Overlay>
  );
}
