import { useState } from 'react';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { dateIn, fmt, money, num, text, today } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { tableRows, useBranchStock, useBranches, usePerformance } from './api';
import { useLocale } from '../i18n/LocaleProvider';
import type { ShopText } from '../i18n/shop/keys';

/** The Stock tab of `/branches`: on hand and in transit per product and branch, with the nearest expiry. */
export function StockTab() {
  const { locale, t } = useLocale();
  const branches = useBranches();
  const [branchId, setBranchId] = useState('');
  const stock = useBranchStock(branchId);
  const rows = stock.data?.rows ?? [];
  const valued = rows.some((r) => r.stock_value !== undefined);
  return (
    <div className="branch-tab">
      <div className="bake-toolbar">
        <BranchPicker value={branchId} onChange={setBranchId} branches={branches.data?.branches ?? []} />
      </div>
      <QueryState pending={stock.isPending} error={stock.error} retry={() => void stock.refetch()}>
        {rows.length === 0 ? (
          <Empty
            title={t('No stock at this branch')}
            body={t('Stock arrives by production, purchase or a branch transfer.')}
          />
        ) : (
          <Table
            rows={tableRows(rows, (r) => `${r.branch_id}:${r.item_id}`)}
            pageSize={20}
            columns={[
              { label: t('Branch'), render: (r) => text(r.branch_name) },
              { label: t('Product'), render: (r) => text(r.name) },
              { label: t('SKU'), render: (r) => text(r.sku) },
              { label: t('On hand'), render: (r) => `${fmt(r.on_hand, 3)} ${text(r.uom)}` },
              { label: t('In transit'), render: (r) => (num(r.in_transit) ? fmt(r.in_transit, 3) : '—') },
              {
                label: t('Next expiry'),
                render: (r) => (r.next_expiry ? dateIn(r.next_expiry, locale) : '—'),
              },
              ...(valued ? [{ label: t('Value'), render: (r: Row) => money(r.stock_value) }] : []),
            ]}
          />
        )}
      </QueryState>
    </div>
  );
}

export function BranchPicker({
  value,
  onChange,
  branches,
  label = 'Branch',
}: {
  value: string;
  onChange: (id: string) => void;
  branches: { id: string; name: string }[];
  label?: ShopText;
}) {
  const { t } = useLocale();
  if (branches.length < 2) return null;
  return (
    <label className="field">
      <span>{t(label)}</span>
      <select value={value} onChange={(e) => onChange(e.target.value)}>
        <option value="">{t('All branches')}</option>
        {branches.map((b) => (
          <option key={b.id} value={b.id}>
            {b.name}
          </option>
        ))}
      </select>
    </label>
  );
}

const addDays = (day: string, days: number) => {
  const d = new Date(`${day}T12:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().substring(0, 10);
};

/** The share of net sales a row's margin is, as the server rounds it, or a dash without sales or cost access. */
export const marginText = (pct: unknown) =>
  pct === undefined || pct === null || pct === '' ? '—' : `${fmt(pct, 1)}%`;

/**
 * The Performance tab of `/branches` (owner view): per branch and in total, net sales at the till and wholesale, cost
 * and margin (cost roles only), waste and transfer losses between two days.
 */
export function PerformanceTab() {
  const { t } = useLocale();
  const day = today();
  const [from, setFrom] = useState(addDays(day, -6));
  const [to, setTo] = useState(day);
  const branches = useBranches();
  const [branchId, setBranchId] = useState('');
  const performance = usePerformance(from, to, branchId);
  const rows = performance.data?.branches ?? [];
  const cost = rows.some((r) => r.branch_margin !== undefined);
  return (
    <div className="branch-tab">
      <div className="bake-toolbar">
        <label className="field">
          <span>{t('From')}</span>
          <input
            type="date"
            value={from}
            max={to}
            onChange={(e) => e.target.value && setFrom(e.target.value)}
          />
        </label>
        <label className="field">
          <span>{t('To')}</span>
          <input
            type="date"
            value={to}
            min={from}
            onChange={(e) => e.target.value && setTo(e.target.value)}
          />
        </label>
        <BranchPicker value={branchId} onChange={setBranchId} branches={branches.data?.branches ?? []} />
      </div>
      <QueryState
        pending={performance.isPending}
        error={performance.error}
        retry={() => void performance.refetch()}
      >
        {performance.data && (
          <>
            <div className="summary-strip">
              <div>
                <span>{t('Net sales')}</span>
                <strong>{money(performance.data.totals.net_sales)}</strong>
              </div>
              {cost && (
                <div>
                  <span>{t('Margin')}</span>
                  <strong>{money(performance.data.totals.branch_margin)}</strong>
                </div>
              )}
              <div>
                <span>{t('Waste at cost')}</span>
                <strong>{money(performance.data.totals.waste_value)}</strong>
              </div>
              <div>
                <span>{t('Transfer losses')}</span>
                <strong>{money(performance.data.totals.loss_value)}</strong>
              </div>
            </div>
            <Table
              rows={tableRows(rows, (r) => r.branch_id)}
              columns={[
                { label: t('Branch'), render: (r) => text(r.name) },
                { label: t('Receipts'), render: (r) => fmt(r.receipts) },
                { label: t('Till'), render: (r) => money(r.till_sales) },
                { label: t('Wholesale'), render: (r) => money(r.wholesale_sales) },
                { label: t('Net sales'), render: (r) => money(r.net_sales) },
                ...(cost
                  ? [
                      { label: t('Margin'), render: (r: Row) => money(r.branch_margin) },
                      { label: t('Margin %'), render: (r: Row) => marginText(r.branch_margin_pct) },
                    ]
                  : []),
                { label: t('Waste'), render: (r) => money(r.waste_value) },
                { label: t('Losses'), render: (r) => money(r.loss_value) },
              ]}
            />
          </>
        )}
      </QueryState>
    </div>
  );
}
