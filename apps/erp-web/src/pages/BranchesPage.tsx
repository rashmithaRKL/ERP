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

const TABS = [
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
  const { can } = useWorkspace();
  const [tab, setTab] = useTabParam(
    TABS.map((t) => t.value),
    'branches',
  );
  const [focus, setFocus] = useState<string | null>(null);
  if (!can(...BRANCH_READERS))
    return (
      <Panel>
        <Empty
          title="Branches are for the shops, planners, stores and finance"
          body="Ask your administrator for access."
        />
      </Panel>
    );
  return (
    <Panel className="inventory-panel bake-panel">
      <Tabs label="Branch views" items={TABS} value={tab} onChange={setTab} />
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
