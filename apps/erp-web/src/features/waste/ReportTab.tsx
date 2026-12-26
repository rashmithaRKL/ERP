import { useState } from 'react';
import { Download } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty } from '../../components';
import { fmt, money, num } from '../../lib/format';
import { download } from '../admin/api';
import { QueryState } from '../inventory/shared';
import { branchChoices } from '../overview/business';
import { WasteBranchPicker } from './LeftoversTab';
import { qs, useReport } from './api';
import type { Report } from './api';

const GROUPS = [
  { value: 'day', label: 'Day' },
  { value: 'week', label: 'Week' },
  { value: 'month', label: 'Month' },
];

/** "up 12.5% on the 28 days before", "down 4% …", or '' without an earlier period. */
export function changeText(r: Report['headline']) {
  if (r.change_pct == null) return '';
  const pct = num(r.change_pct);
  if (pct === 0) return `the same as the ${r.days} days before`;
  return `${pct > 0 ? 'up' : 'down'} ${fmt(Math.abs(pct), 1)}% on the ${r.days} days before`;
}

/**
 * The Report tab of `/waste`: the money lost to waste between two dates by day, week or month, the waste share of what
 * was made (wasted ÷ (sold + wasted)), the reasons, the top products and the markdowns given at the till instead; the
 * wasted lines as a CSV.
 */
export function ReportTab() {
  const { notify } = useWorkspace();
  const [range, setRange] = useState({ from: '', to: '', group: 'day' });
  // V132: with two or more branches, the waste of one branch's shop (all by default).
  const branches = branchChoices(useStateData().branches);
  const [warehouse, setWarehouse] = useState('');
  const report = useReport(range.from, range.to, range.group, warehouse);
  const r = report.data;
  const [exporting, setExporting] = useState(false);
  async function exportCsv() {
    if (!r) return;
    setExporting(true);
    try {
      await download('/waste/report/export' + qs({ from: r.from, to: r.to }), `waste-report-to-${r.to}.csv`);
    } catch (err) {
      notify((err as Error).message);
    } finally {
      setExporting(false);
    }
  }
  const peak = Math.max(1, ...(r?.trend ?? []).map((t) => num(t.waste_value)));
  return (
    <div className="waste-tab">
      <QueryState pending={report.isPending} error={report.error} retry={() => void report.refetch()}>
        {r && (
          <>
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
                <input
                  type="date"
                  value={r.to}
                  onChange={(e) => setRange({ ...range, to: e.target.value })}
                />
              </label>
              <WasteBranchPicker branches={branches} value={warehouse} onChange={setWarehouse} all />
              <label className="field">
                <span>By</span>
                <select value={r.group} onChange={(e) => setRange({ ...range, group: e.target.value })}>
                  {GROUPS.map((g) => (
                    <option key={g.value} value={g.value}>
                      {g.label}
                    </option>
                  ))}
                </select>
              </label>
              <span className="bake-spacer" />
              <button
                type="button"
                className="button secondary"
                disabled={exporting}
                onClick={() => void exportCsv()}
              >
                <Download size={14} />
                Export CSV
              </button>
            </div>
            <div className="summary-strip waste-strip">
              <div>
                <span>Money lost to waste</span>
                <strong className={num(r.headline.money_lost) ? 'acc-attention' : undefined}>
                  {money(r.headline.money_lost)}
                </strong>
                <small>{changeText(r.headline)}</small>
              </div>
              <div>
                <span>Waste of what was made</span>
                <strong>{r.headline.waste_pct == null ? '—' : `${fmt(r.headline.waste_pct, 1)} %`}</strong>
                <small>
                  {fmt(r.headline.waste_quantity, 1)} wasted, {fmt(r.headline.sold_quantity, 1)} sold
                </small>
              </div>
              <div>
                <span>Marked down instead</span>
                <strong>{money(r.headline.markdown_amount)}</strong>
                <small>{fmt(r.headline.markdown_quantity, 1)} units sold at a markdown</small>
              </div>
              <div>
                <span>Top reason</span>
                <strong>{r.reasons[0]?.label ?? '—'}</strong>
                <small>{r.reasons[0] ? `${fmt(r.reasons[0].value_pct, 0)}% of the cost` : ''}</small>
              </div>
            </div>
            {r.trend.length === 0 ? (
              <Empty title="No waste in these days" body="Recorded leftovers and imported waste show here." />
            ) : (
              <>
                <section className="bake-section">
                  <h3>Trend</h3>
                  <ul className="waste-trend" aria-label="Waste by period">
                    {r.trend.map((t) => (
                      <li key={t.period}>
                        <span>{t.label}</span>
                        <span className="waste-bar" aria-hidden="true">
                          <i style={{ width: `${(num(t.waste_value) / peak) * 100}%` }} />
                        </span>
                        <span className="n">{money(t.waste_value)}</span>
                        <span className="n">{t.waste_pct == null ? '—' : `${fmt(t.waste_pct, 1)} %`}</span>
                      </li>
                    ))}
                  </ul>
                </section>
                <section className="bake-section">
                  <h3>Why</h3>
                  <ul className="waste-trend">
                    {r.reasons.map((x) => (
                      <li key={x.reason}>
                        <span>{x.label}</span>
                        <span className="waste-bar" aria-hidden="true">
                          <i style={{ width: `${num(x.value_pct)}%` }} />
                        </span>
                        <span className="n">{money(x.value)}</span>
                        <span className="n">{fmt(x.quantity, 1)}</span>
                      </li>
                    ))}
                  </ul>
                </section>
                <section className="bake-section">
                  <h3>
                    Products
                    <small>Most money lost first</small>
                  </h3>
                  <div className="waste-products" role="table" aria-label="Waste by product">
                    <div className="waste-product waste-head" role="row">
                      <span role="columnheader">Product</span>
                      <span role="columnheader" className="n">
                        Wasted
                      </span>
                      <span role="columnheader" className="n">
                        Sold
                      </span>
                      <span role="columnheader" className="n">
                        Waste %
                      </span>
                      <span role="columnheader" className="n">
                        Cost
                      </span>
                      <span role="columnheader" className="n">
                        Marked down
                      </span>
                    </div>
                    {r.products.map((p) => (
                      <div key={p.item_id} className="waste-product" role="row">
                        <span role="cell">
                          <strong>{p.name}</strong>
                          <small>{p.sku}</small>
                        </span>
                        <span role="cell" className="n">
                          {fmt(p.waste_quantity, 1)} {p.uom}
                        </span>
                        <span role="cell" className="n">
                          {fmt(p.sold_quantity, 1)}
                        </span>
                        <span role="cell" className="n">
                          {p.waste_pct == null ? '—' : `${fmt(p.waste_pct, 1)} %`}
                        </span>
                        <span role="cell" className="n">
                          {money(p.waste_value)}
                        </span>
                        <span role="cell" className="n">
                          {fmt(p.markdown_quantity, 1)}
                        </span>
                      </div>
                    ))}
                  </div>
                </section>
              </>
            )}
          </>
        )}
      </QueryState>
    </div>
  );
}
