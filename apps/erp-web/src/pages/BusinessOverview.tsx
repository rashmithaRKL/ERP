import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { motion } from 'motion/react';
import { useQuery } from '@tanstack/react-query';
import {
  ArrowRight,
  Cake,
  CakeSlice,
  CheckCheck,
  CircleDollarSign,
  Hourglass,
  Landmark,
  PackageSearch,
  ReceiptText,
  Store,
  Truck,
} from 'lucide-react';
import { useStateData, useWorkspace } from '../app/workspace';
import { Panel, Stat, Table } from '../components';
import { useAttention } from '../features/attention/useAttention';
import {
  bakeryLines,
  branchChoices,
  branchLine,
  businessLinks,
  cakesDue,
  expiryCard,
  lowStock,
  salesTotals,
} from '../features/overview/business';
import { ShopServerStat } from '../features/overview/ShopServerStat';
import { showsCard } from '../features/startpack/startPack';
import { ShopTypePrompt } from '../features/startpack/ShopTypePrompt';
import type { Performance } from '../features/branches/api';
import '../features/branches/branches.css';
import { BACK_OFFICE, MANAGERS, POS, READERS, qs } from '../features/pos/api';
import { addDays } from '../features/pos/cakeOrders';
import type { CalendarDay } from '../features/pos/cakeOrders';
import { hasModule } from '../features/subscription/modules';
import { request } from '../lib/api';
import type { Row } from '../lib/api';
import { fmt, num, text, today } from '../lib/format';
import { stagger } from '../motion/motion';
import { useLocale } from '../features/i18n/LocaleProvider';

const money = (value: number) => `Rs. ${fmt(value, 2)}`;

/**
 * Route `/` in a workspace without the Manufacturing module (a shop or bakery): today's till takings and shifts, cake
 * orders due, transfers awaiting verification, low stock and revenue, from the endpoints the workspace already reads.
 * Each figure is shown only to the roles that may read it.
 */
export function BusinessOverview() {
  const navigate = useNavigate();
  const { t } = useLocale();
  const { user, can } = useWorkspace();
  const data = useStateData();
  const day = today();
  const tomorrow = addDays(day, 1);
  const pos = hasModule(user, 'POS');
  // V132: with two or more branches the owner filters the till figures by branch (all by default).
  const branches = branchChoices(data.branches);
  const [branchId, setBranchId] = useState('');
  const report = useQuery({
    queryKey: [POS, 'overview', 'report', day, branchId],
    enabled: pos && can(...BACK_OFFICE),
    queryFn: ({ signal }) =>
      request<{ days: Row[] }>(
        '/pos/reports/summary' + qs({ from: day, to: day, branchId: branchId || undefined }),
        undefined,
        undefined,
        { signal },
      ),
  });
  const byBranch = useQuery({
    queryKey: ['branches', 'performance', day, day, ''],
    enabled: branches.length > 1 && can('SALES', 'FINANCE'),
    queryFn: ({ signal }) =>
      request<Performance>('/branches/performance' + qs({ from: day, to: day }), undefined, undefined, {
        signal,
      }),
  });
  const branchNote = branchLine(data.branches, t);
  const shifts = useQuery({
    queryKey: [POS, 'overview', 'shifts'],
    enabled: pos && can(...READERS),
    queryFn: ({ signal }) =>
      request<{ items: Row[]; counts: Row }>(
        '/pos/sessions' + qs({ status: 'OPEN', limit: 25 }),
        undefined,
        undefined,
        {
          signal,
        },
      ),
  });
  const cakes = useQuery({
    queryKey: [POS, 'overview', 'cakes', day],
    enabled: pos && can(...MANAGERS),
    queryFn: ({ signal }) =>
      request<{ days: CalendarDay[] }>(
        '/pos/pickups/calendar' + qs({ from: day, to: addDays(day, 2) }),
        undefined,
        undefined,
        { signal },
      ),
  });
  const transfers = useQuery({
    queryKey: [POS, 'overview', 'transfers'],
    enabled: pos && can(...BACK_OFFICE),
    queryFn: ({ signal }) =>
      request<{ items: Row[]; next?: string | null }>(
        '/pos/bank-transfers' + qs({ status: 'PENDING', limit: 25 }),
        undefined,
        undefined,
        { signal },
      ),
  });
  const sales = salesTotals(report.data?.days);
  const due = cakesDue(cakes.data?.days, day, tomorrow);
  const low = lowStock(data.items);
  const open = shifts.data?.items ?? [];
  const pending = transfers.data?.items.length ?? 0;
  const links = businessLinks(user);
  const attention = useAttention();
  // V125: tomorrow's bake and the margin alerts, in place of the attention group of the same alerts.
  const bakery = bakeryLines(data.bakery, user, t);
  const expiry = expiryCard(data.waste, user, t);
  const groups = attention.groups.filter(
    (g) => !(g.key === 'margins-below-target' && bakery.some((b) => b.key === 'margins')),
  );
  const shows = (card: string) => showsCard(user, card);
  return (
    <>
      <ShopTypePrompt />
      {branches.length > 1 && (
        <div className="overview-branch-filter">
          <label className="field">
            <span>{t('Branch')}</span>
            <select value={branchId} onChange={(e) => setBranchId(e.target.value)}>
              <option value="">{t('All branches')}</option>
              {branches.map((b) => (
                <option key={b.id} value={b.id}>
                  {b.name}
                </option>
              ))}
            </select>
          </label>
        </div>
      )}
      <motion.div className="stats-grid" variants={stagger} initial="hidden" animate="visible">
        {report.data && shows('SALES_TODAY') && (
          <Stat
            label={t('Sales today')}
            value={money(sales.net)}
            icon={ReceiptText}
            note={
              sales.receipts === 1
                ? t('1 receipt at the till')
                : t('{count} receipts at the till', { count: fmt(sales.receipts) })
            }
            foot="LKR"
            tone={sales.net > 0 ? 'green' : 'neutral'}
          />
        )}
        {shifts.data && shows('OPEN_SHIFTS') && (
          <Stat
            label={t('Open shifts')}
            value={fmt(num(shifts.data.counts?.open ?? open.length))}
            icon={Store}
            note={
              open.length
                ? open.map((s) => `${text(s.register_name)} · ${text(s.cashier)}`).join(', ')
                : t('No till is open')
            }
          />
        )}
        {cakes.data && shows('CAKE_ORDERS') && (
          <Stat
            label={t('Cake orders due')}
            value={t('{count} today', { count: fmt(due.today) })}
            icon={Cake}
            note={t('{tomorrow} tomorrow · {ready} ready', {
              tomorrow: fmt(due.tomorrow),
              ready: fmt(due.ready),
            })}
            tone={due.today + due.tomorrow > 0 ? 'amber' : 'neutral'}
          />
        )}
        {transfers.data && shows('BANK_TRANSFERS') && (
          <Stat
            label={t('Bank transfers to verify')}
            value={transfers.data.next ? `${fmt(pending)}+` : fmt(pending)}
            icon={Landmark}
            note={pending ? t('Waiting for a bank credit') : t('All transfers verified')}
            tone={pending ? 'amber' : 'green'}
          />
        )}
        {expiry && shows('EXPIRING') && (
          <Stat
            label={t('Expiring this week')}
            value={expiry.value}
            icon={Hourglass}
            note={expiry.note}
            foot="LKR"
            tone={expiry.tone}
          />
        )}
        {shows('LOW_STOCK') && (
          <Stat
            label={t('Low stock')}
            value={fmt(low.length)}
            icon={PackageSearch}
            note={low.length ? t('At or below safety stock') : t('Everything above safety stock')}
            tone={low.length ? 'amber' : 'green'}
          />
        )}
        {data.financial && shows('REVENUE') && (
          <Stat
            label={t('Sales revenue')}
            value={`Rs. ${fmt(num(data.financial.revenue) / 1000000, 2)}M`}
            icon={CircleDollarSign}
            note={t('Posted to the ledger')}
            foot="LKR"
            tone="green"
          />
        )}
        {pos && shows('SHOP_SERVER') && <ShopServerStat />}
      </motion.div>
      <div className="dashboard-bottom">
        <Panel
          title={t('Low stock')}
          subtitle={t('Products at or below their safety stock')}
          action={
            links.some((link) => link.path === '/inventory') && (
              <button className="text-button" onClick={() => navigate('/inventory')}>
                {t('Open inventory')}
                <ArrowRight size={13} />
              </button>
            )
          }
          className="orders-panel"
        >
          <Table
            rows={low}
            columns={[
              { label: t('Product'), render: (r) => text(r.name) },
              { label: t('SKU'), render: (r) => text(r.sku) },
              { label: t('Available'), render: (r) => `${fmt(r.available, 3)} ${text(r.uom)}` },
              { label: t('Safety stock'), render: (r) => fmt(r.reorder_level, 3) },
            ]}
            compact
            pageSize={5}
          />
        </Panel>
        {byBranch.data && (
          <Panel
            title={t('Today by branch')}
            subtitle={t('Till and wholesale sales, waste and transfer losses')}
            className="orders-panel"
          >
            <Table
              rows={byBranch.data.branches.map((b) => ({ ...b, id: b.branch_id }) as unknown as Row)}
              columns={[
                { label: t('Branch'), render: (r) => text(r.name) },
                { label: t('Net sales'), render: (r) => money(num(r.net_sales)) },
                ...(byBranch.data.branches.some((b) => b.branch_margin !== undefined)
                  ? [{ label: t('Margin'), render: (r: Row) => money(num(r.branch_margin)) }]
                  : []),
                { label: t('Waste'), render: (r) => money(num(r.waste_value)) },
              ]}
              compact
              pageSize={5}
            />
          </Panel>
        )}
        <Panel title={t('Quick links')} className="attention-panel">
          <div className="attention-list">
            {links.map((link) => (
              <button key={link.path} className="attention-item" onClick={() => navigate(link.path)}>
                <div>
                  <strong>{t(link.label)}</strong>
                  <span>
                    {t('Open')}
                    <ArrowRight size={11} />
                  </span>
                </div>
              </button>
            ))}
            {branchNote && (
              <button className="attention-item" onClick={() => navigate('/branches?tab=orders')}>
                <span className={`attention-symbol ${branchNote.tone}`}>
                  <Truck size={16} />
                </span>
                <div>
                  <strong>{branchNote.title}</strong>
                  <p>{branchNote.body}</p>
                  <span>
                    {t('Open branches')}
                    <ArrowRight size={11} />
                  </span>
                </div>
              </button>
            )}
            {bakery.map((line) => (
              <button key={line.key} className="attention-item" onClick={() => navigate(line.path)}>
                <span className={`attention-symbol ${line.tone}`}>
                  <CakeSlice size={16} />
                </span>
                <div>
                  <strong>{line.title}</strong>
                  <p>{line.body}</p>
                  <span>
                    {line.action}
                    <ArrowRight size={11} />
                  </span>
                </div>
              </button>
            ))}
            {groups.map((group) => (
              <button key={group.key} className="attention-item" onClick={() => navigate(group.path)}>
                <span className={`attention-symbol ${group.tone}`}>
                  <group.icon size={16} />
                </span>
                <div>
                  <strong>{group.title}</strong>
                  <p>{group.body}</p>
                  <span>
                    {group.action}
                    <ArrowRight size={11} />
                  </span>
                </div>
              </button>
            ))}
            {attention.caughtUp && (
              <div className="attention-empty">
                <CheckCheck size={16} />
                <span>{t('You’re all caught up. Nothing needs attention right now.')}</span>
              </div>
            )}
          </div>
        </Panel>
      </div>
    </>
  );
}
