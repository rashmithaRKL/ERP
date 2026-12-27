import { useState } from 'react';
import { Download } from 'lucide-react';
import { useStateData, useWorkspace } from '../../app/workspace';
import { Empty } from '../../components';
import { dateIn, dateTag, fmt, money, num } from '../../lib/format';
import { download } from '../admin/api';
import { QueryState } from '../inventory/shared';
import { branchChoices } from '../overview/business';
import { WasteBranchPicker } from './LeftoversTab';
import { qs, REASONS, useReport } from './api';
import type { Report } from './api';
import { useLocale } from '../i18n/LocaleProvider';
import type { Translate } from '../i18n/LocaleProvider';
import { englishText } from '../i18n/catalog';
import type { ShopText } from '../i18n/shop/keys';
import type { Locale } from '../i18n/locale';

const GROUPS: { value: string; label: ShopText }[] = [
  { value: 'day', label: 'Day' },
  { value: 'week', label: 'Week' },
  { value: 'month', label: 'Month' },
];

/** "up 12.5% on the 28 days before", "down 4% …", or '' without an earlier period. */
export function changeText(r: Report['headline'], t: Translate = englishText) {
  if (r.change_pct == null) return '';
  const pct = num(r.change_pct);
  if (pct === 0) return t('the same as the {days} days before', { days: r.days });
  const values = { percent: fmt(Math.abs(pct), 1), days: r.days };
  return pct > 0
    ? t('up {percent}% on the {days} days before', values)
    : t('down {percent}% on the {days} days before', values);
}

/** V135: a trend period in the screen's language; English keeps the server's label ("24 Dec", "Week of 22 Dec"). */
export function periodLabel(
  point: { period: string; label: string },
  group: string,
  t: Translate = englishText,
  locale: Locale = 'en-LK',
) {
  if (locale === 'en-LK' || !/^\d{4}-\d{2}-\d{2}$/.test(point.period)) return point.label;
  if (group === 'month')
    return new Date(`${point.period}T12:00:00Z`).toLocaleDateString(dateTag(locale), {
      month: 'short',
      year: 'numeric',
      timeZone: 'UTC',
    });
  const day = dateIn(point.period, locale);
  return group === 'week' ? t('Week of {date}', { date: day }) : day;
}

/**
 * The Report tab of `/waste`: the money lost to waste between two dates by day, week or month, the waste share of what
 * was made (wasted ÷ (sold + wasted)), the reasons, the top products and the markdowns given at the till instead; the
 * wasted lines as a CSV.
 */
export function ReportTab() {
  const { locale, t } = useLocale();
  const reasonLabel = (x: { reason: string; label: string }) =>
    REASONS[x.reason] ? t(REASONS[x.reason]) : x.label;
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
  const peak = Math.max(1, ...(r?.trend ?? []).map((point) => num(point.waste_value)));
  return (
    <div className="waste-tab">
      <QueryState pending={report.isPending} error={report.error} retry={() => void report.refetch()}>
        {r && (
          <>
            <div className="bake-toolbar">
              <label className="field">
                <span>{t('From')}</span>
                <input
                  type="date"
                  value={r.from}
                  max={r.to}
                  onChange={(e) => setRange({ ...range, from: e.target.value })}
                />
              </label>
              <label className="field">
                <span>{t('To')}</span>
                <input
                  type="date"
                  value={r.to}
                  onChange={(e) => setRange({ ...range, to: e.target.value })}
                />
              </label>
              <WasteBranchPicker branches={branches} value={warehouse} onChange={setWarehouse} all />
              <label className="field">
                <span>{t('By')}</span>
                <select value={r.group} onChange={(e) => setRange({ ...range, group: e.target.value })}>
                  {GROUPS.map((g) => (
                    <option key={g.value} value={g.value}>
                      {t(g.label)}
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
                {t('Export CSV')}
              </button>
            </div>
            <div className="summary-strip waste-strip">
              <div>
                <span>{t('Money lost to waste')}</span>
                <strong className={num(r.headline.money_lost) ? 'acc-attention' : undefined}>
                  {money(r.headline.money_lost)}
                </strong>
                <small>{changeText(r.headline, t)}</small>
              </div>
              <div>
                <span>{t('Waste of what was made')}</span>
                <strong>{r.headline.waste_pct == null ? '—' : `${fmt(r.headline.waste_pct, 1)} %`}</strong>
                <small>
                  {t('{wasted} wasted, {sold} sold', {
                    wasted: fmt(r.headline.waste_quantity, 1),
                    sold: fmt(r.headline.sold_quantity, 1),
                  })}
                </small>
              </div>
              <div>
                <span>{t('Marked down instead')}</span>
                <strong>{money(r.headline.markdown_amount)}</strong>
                <small>
                  {t('{quantity} units sold at a markdown', {
                    quantity: fmt(r.headline.markdown_quantity, 1),
                  })}
                </small>
              </div>
              <div>
                <span>{t('Top reason')}</span>
                <strong>{r.reasons[0] ? reasonLabel(r.reasons[0]) : '—'}</strong>
                <small>
                  {r.reasons[0]
                    ? t('{percent}% of the cost', { percent: fmt(r.reasons[0].value_pct, 0) })
                    : ''}
                </small>
              </div>
            </div>
            {r.trend.length === 0 ? (
              <Empty
                title={t('No waste in these days')}
                body={t('Recorded leftovers and imported waste show here.')}
              />
            ) : (
              <>
                <section className="bake-section">
                  <h3>{t('Trend')}</h3>
                  <ul className="waste-trend" aria-label={t('Waste by period')}>
                    {r.trend.map((point) => (
                      <li key={point.period}>
                        <span>{periodLabel(point, r.group, t, locale)}</span>
                        <span className="waste-bar" aria-hidden="true">
                          <i style={{ width: `${(num(point.waste_value) / peak) * 100}%` }} />
                        </span>
                        <span className="n">{money(point.waste_value)}</span>
                        <span className="n">
                          {point.waste_pct == null ? '—' : `${fmt(point.waste_pct, 1)} %`}
                        </span>
                      </li>
                    ))}
                  </ul>
                </section>
                <section className="bake-section">
                  <h3>{t('Why')}</h3>
                  <ul className="waste-trend">
                    {r.reasons.map((x) => (
                      <li key={x.reason}>
                        <span>{reasonLabel(x)}</span>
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
                    {t('Products')}
                    <small>{t('Most money lost first')}</small>
                  </h3>
                  <div className="waste-products" role="table" aria-label={t('Waste by product')}>
                    <div className="waste-product waste-head" role="row">
                      <span role="columnheader">{t('Product')}</span>
                      <span role="columnheader" className="n">
                        {t('Wasted')}
                      </span>
                      <span role="columnheader" className="n">
                        {t('Sold')}
                      </span>
                      <span role="columnheader" className="n">
                        {t('Waste %')}
                      </span>
                      <span role="columnheader" className="n">
                        {t('Cost')}
                      </span>
                      <span role="columnheader" className="n">
                        {t('Marked down')}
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
