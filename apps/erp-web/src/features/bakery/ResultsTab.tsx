import { useState } from 'react';
import { Empty } from '../../components';
import { date, fmt, money, num } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { useResults } from './api';
import type { Plan } from './api';
import { qty } from './plan';

/**
 * The Results tab of `/bake-plan`: each past day's plan against what sold and what was left (leftover at the bake's
 * cost, or today's recipe cost when the bake was not recorded here), the accuracy, and sell-outs (which lift the next
 * forecast of that weekday). V128: what the leftovers screen wasted; a day with waste is not a sell-out.
 */
export function ResultsTab() {
  const [range, setRange] = useState({ from: '', to: '' });
  const results = useResults(range.from, range.to);
  const [open, setOpen] = useState('');
  const r = results.data;
  return (
    <QueryState pending={results.isPending} error={results.error} retry={() => void results.refetch()}>
      {r && (
        <div className="bake-results">
          <div className="bake-toolbar">
            <label className="field">
              <span>From</span>
              <input
                type="date"
                value={r.from}
                max={r.to}
                onChange={(e) => setRange({ ...range, from: e.target.value })}
              />
            </label>
            <label className="field">
              <span>To</span>
              <input type="date" value={r.to} onChange={(e) => setRange({ ...range, to: e.target.value })} />
            </label>
          </div>
          <div className="summary-strip">
            <div>
              <span>Days planned</span>
              <strong>{fmt(r.days)}</strong>
            </div>
            <div>
              <span>Average accuracy</span>
              <strong>{r.accuracy_pct == null ? '—' : `${fmt(r.accuracy_pct, 1)} %`}</strong>
            </div>
            <div>
              <span>Left over (at cost)</span>
              <strong className={num(r.leftover_cost) ? 'acc-attention' : undefined}>
                {money(r.leftover_cost)}
              </strong>
            </div>
            {r.waste_cost != null && (
              <div>
                <span>Wasted (at cost)</span>
                <strong className={num(r.waste_cost) ? 'acc-attention' : undefined}>
                  {money(r.waste_cost)}
                </strong>
              </div>
            )}
          </div>
          {r.plans.length === 0 ? (
            <Empty
              title="No past plans in these days"
              body="Confirm a plan; the day after, it shows here against the sales."
            />
          ) : (
            <div className="bake-table" role="table" aria-label="Plan against sold">
              <div className="bake-row bake-result bake-head" role="row">
                <span role="columnheader">Day</span>
                <span role="columnheader" className="n">
                  Made
                </span>
                <span role="columnheader" className="n">
                  Sold
                </span>
                <span role="columnheader" className="n">
                  Left
                </span>
                <span role="columnheader" className="n">
                  Left over cost
                </span>
                <span role="columnheader" className="n">
                  Accuracy
                </span>
              </div>
              {r.plans.map((p) => (
                <PlanResult
                  key={p.id}
                  plan={p}
                  open={open === p.id}
                  toggle={() => setOpen(open === p.id ? '' : p.id)}
                />
              ))}
            </div>
          )}
        </div>
      )}
    </QueryState>
  );
}

function PlanResult({ plan, open, toggle }: { plan: Plan; open: boolean; toggle: () => void }) {
  return (
    <>
      <button
        type="button"
        className="bake-row bake-result bake-row-button"
        aria-expanded={open}
        onClick={toggle}
      >
        <span>
          <strong>{date(plan.plan_date)}</strong>
          <small>
            {plan.number}
            {num(plan.sold_out_count) > 0 && ` · ${fmt(plan.sold_out_count)} sold out`}
            {num(plan.waste_total) > 0 &&
              ` · ${fmt(plan.waste_total, 1)} wasted${plan.waste_pct == null ? '' : ` (${fmt(plan.waste_pct, 1)} %)`}`}
          </small>
        </span>
        <span className="n">{fmt(plan.made_total)}</span>
        <span className="n">{fmt(plan.sold_total)}</span>
        <span className="n">{fmt(plan.leftover_total)}</span>
        <span className="n">{money(plan.leftover_cost_total)}</span>
        <span className="n">{plan.accuracy_pct == null ? '—' : `${fmt(plan.accuracy_pct, 1)} %`}</span>
      </button>
      {open &&
        plan.lines.map((l) => (
          <div key={l.item_id} className="bake-row bake-result bake-sub" role="row">
            <span role="cell">
              {l.name}
              {l.sold_out && <small className="bake-sold-out">sold out</small>}
              {num(l.waste_quantity) > 0 && (
                <small>
                  {qty(l.waste_quantity, l.uom)} wasted ({money(l.waste_cost)})
                </small>
              )}
            </span>
            <span role="cell" className="n">
              {qty(l.baked_quantity ?? l.planned_quantity, l.uom)}
            </span>
            <span role="cell" className="n">
              {qty(l.sold_quantity, l.uom)}
            </span>
            <span role="cell" className="n">
              {qty(l.leftover_quantity, l.uom)}
            </span>
            <span role="cell" className="n">
              {money(l.leftover_cost)}
            </span>
            <span role="cell" />
          </div>
        ))}
    </>
  );
}
