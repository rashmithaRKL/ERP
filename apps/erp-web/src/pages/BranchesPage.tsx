import { useState } from 'react';
import { useTabParam } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { Tabs } from '../motion/motion';
import { BRANCH_READERS } from '../features/branches/api';
import { BranchesTab } from '../features/branches/BranchesTab';
import { OrdersTab } from '../features/branches/OrdersTab';
import { PerformanceTab, StockTab } from '../features/branches/StockTab';
import { TransfersTab } from '../features/branches/TransfersTab';
import '../features/bakery/bakery.css';
import '../features/waste/waste.css';
import '../features/branches/branches.css';
import { useLocale } from '../features/i18n/LocaleProvider';
import type { ShopText } from '../features/i18n/shop/keys';

const TABS: { value: string; label: ShopText }[] = [
  { value: 'branches', label: 'Branches' },
  { value: 'orders', label: 'Branch orders' },
  { value: 'transfers', label: 'Transfers' },
  { value: 'stock', label: 'Stock' },
  { value: 'performance', label: 'Performance' },
];

/**
 * Route `/branches` (V132; ADMIN, SALES, PLANNER, WAREHOUSE and FINANCE): the company's shops and central bakery with
 * their tills, the daily branch orders that feed the central bake plan, transfers in transit and received (with the
 * dispatch note), stock by branch and the owner's sales, margin and waste by branch.
 */
export default function BranchesPage() {
  const { t } = useLocale();
  const { can } = useWorkspace();
  const [tab, setTab] = useTabParam(
    TABS.map((item) => item.value),
    'branches',
  );
  const [focus, setFocus] = useState<string | null>(null);
  if (!can(...BRANCH_READERS))
    return (
      <Panel>
        <Empty
          title={t('Branches are for the shops, planners, stores and finance')}
          body={t('Ask your administrator for access.')}
        />
      </Panel>
    );
  return (
    <Panel className="inventory-panel bake-panel">
      <Tabs
        label={t('Branch views')}
        items={TABS.map((item) => ({ ...item, label: t(item.label) }))}
        value={tab}
        onChange={setTab}
      />
      {tab === 'branches' && <BranchesTab />}
      {tab === 'orders' && (
        <OrdersTab
          onTransfer={(id) => {
            setFocus(id);
            setTab('transfers');
          }}
        />
      )}
      {tab === 'transfers' && <TransfersTab focus={focus} onFocus={setFocus} />}
      {tab === 'stock' && <StockTab />}
      {tab === 'performance' && <PerformanceTab />}
    </Panel>
  );
}
