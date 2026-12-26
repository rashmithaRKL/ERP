import { useTabParam } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { today } from '../lib/format';
import { Tabs } from '../motion/motion';
import { QueryState } from '../features/inventory/shared';
import { WHOLESALE_READERS, useOverview } from '../features/wholesale/api';
import { OrdersTab } from '../features/wholesale/OrdersTab';
import { CustomersTab, PriceListsTab, StandingOrdersTab } from '../features/wholesale/SetupTabs';
import { useState } from 'react';
import '../features/bakery/bakery.css';
import '../features/waste/waste.css';
import '../features/branches/branches.css';

const TABS = [
  { value: 'orders', label: 'Orders' },
  { value: 'customers', label: 'Customers' },
  { value: 'price-lists', label: 'Price lists' },
  { value: 'standing', label: 'Standing orders' },
];

/**
 * Route `/wholesale` (V132; ADMIN, SALES, WAREHOUSE and FINANCE): trade customers with price lists, credit limits and
 * terms, standing daily orders, the day's orders with their delivery notes and invoices.
 */
export default function WholesalePage() {
  const { can } = useWorkspace();
  const [tab, setTab] = useTabParam(
    TABS.map((t) => t.value),
    'orders',
  );
  const [day, setDay] = useState(today());
  const overview = useOverview(day);
  if (!can(...WHOLESALE_READERS))
    return (
      <Panel>
        <Empty
          title="Wholesale is for sales, the stores and finance"
          body="Ask your administrator for access."
        />
      </Panel>
    );
  return (
    <Panel className="inventory-panel bake-panel">
      <Tabs label="Wholesale views" items={TABS} value={tab} onChange={setTab} />
      <QueryState pending={overview.isPending} error={overview.error} retry={() => void overview.refetch()}>
        {overview.data && (
          <>
            {tab === 'orders' && <OrdersTab data={overview.data} day={day} onDay={setDay} />}
            {tab === 'customers' && <CustomersTab data={overview.data} />}
            {tab === 'price-lists' && <PriceListsTab data={overview.data} />}
            {tab === 'standing' && <StandingOrdersTab data={overview.data} />}
          </>
        )}
      </QueryState>
    </Panel>
  );
}
