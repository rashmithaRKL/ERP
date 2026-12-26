import { useState } from 'react';
import { Empty, Table } from '../../components';
import type { Row } from '../../lib/api';
import { date, fmt, money, num, text, today } from '../../lib/format';
import { QueryState } from '../inventory/shared';
import { tableRows, useBranchStock, useBranches, usePerformance } from './api';

/** The Stock tab of `/branches`: on hand and in transit per product and branch, with the nearest expiry. */
export function StockTab() {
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
            title="No stock at this branch"
            body="Stock arrives by production, purchase or a branch transfer."
          />
        ) : (
          <Table
            rows={tableRows(rows, (r) => `${r.branch_id}:${r.item_id}`)}
            pageSize={20}
            columns={[
              { label: 'Branch', render: (r) => text(r.branch_name) },
              { label: 'Product', render: (r) => text(r.name) },
              { label: 'SKU', render: (r) => text(r.sku) },
              { label: 'On hand', render: (r) => `${fmt(r.on_hand, 3)} ${text(r.uom)}` },
              { label: 'In transit', render: (r) => (num(r.in_transit) ? fmt(r.in_transit, 3) : '—') },
              { label: 'Next expiry', render: (r) => (r.next_expiry ? date(r.next_expiry) : '—') },
              ...(valued ? [{ label: 'Value', render: (r: Row) => money(r.stock_value) }] : []),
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
  label?: string;
}) {
  if (branches.length < 2) return null;
  return (
    <label className="field">
      <span>{label}</span>
      <select value={value} onChange={(e) => onChange(e.target.value)}>
        <option value="">All branches</option>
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
  const t = today();
  const [from, setFrom] = useState(addDays(t, -6));
  const [to, setTo] = useState(t);
  const branches = useBranches();
  const [branchId, setBranchId] = useState('');
  const performance = usePerformance(from, to, branchId);
  const rows = performance.data?.branches ?? [];
  const cost = rows.some((r) => r.branch_margin !== undefined);
  return (
    <div className="branch-tab">
      <div className="bake-toolbar">
        <label className="field">
          <span>From</span>
          <input
            type="date"
            value={from}
            max={to}
            onChange={(e) => e.target.value && setFrom(e.target.value)}
          />
        </label>
        <label className="field">
          <span>To</span>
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
                <span>Net sales</span>
                <strong>{money(performance.data.totals.net_sales)}</strong>
              </div>
              {cost && (
                <div>
                  <span>Margin</span>
                  <strong>{money(performance.data.totals.branch_margin)}</strong>
                </div>
              )}
              <div>
                <span>Waste at cost</span>
                <strong>{money(performance.data.totals.waste_value)}</strong>
              </div>
              <div>
                <span>Transfer losses</span>
                <strong>{money(performance.data.totals.loss_value)}</strong>
              </div>
            </div>
            <Table
              rows={tableRows(rows, (r) => r.branch_id)}
              columns={[
                { label: 'Branch', render: (r) => text(r.name) },
                { label: 'Receipts', render: (r) => fmt(r.receipts) },
                { label: 'Till', render: (r) => money(r.till_sales) },
                { label: 'Wholesale', render: (r) => money(r.wholesale_sales) },
                { label: 'Net sales', render: (r) => money(r.net_sales) },
                ...(cost
                  ? [
                      { label: 'Margin', render: (r: Row) => money(r.branch_margin) },
                      { label: 'Margin %', render: (r: Row) => marginText(r.branch_margin_pct) },
                    ]
                  : []),
                { label: 'Waste', render: (r) => money(r.waste_value) },
                { label: 'Losses', render: (r) => money(r.loss_value) },
              ]}
            />
          </>
        )}
      </QueryState>
    </div>
  );
}
