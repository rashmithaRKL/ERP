import { useState } from 'react';
import { AnimatePresence } from 'motion/react';
import { useTabParam, useUrlParams } from '../app/urlState';
import { useStateData, useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import '../features/inventory/inventory.css';
import '../features/quality/quality.css';
import '../features/receivables/receivables.css';
import '../features/costing/costing.css';
import { READERS } from '../features/costing/api';
import { OrderVarianceDrawer } from '../features/costing/OrderVariance';
import { StandardDialog } from '../features/costing/StandardDialog';
import { StandardDrawer } from '../features/costing/StandardDrawer';
import { StandardsTab } from '../features/costing/StandardsTab';
import { VariancesTab } from '../features/costing/VariancesTab';
import { fmt, num } from '../lib/format';
import { Tabs } from '../motion/motion';

const TABS = [
  { value: 'standards', label: 'Standard costs' },
  { value: 'variances', label: 'Variances' },
];

/**
 * Route `/costing` (V81; ADMIN, FINANCE and PLANNER act, VIEWER reads): standard cost versions computed from approved
 * BOMs and routings, work-center standard rates and overhead (`?tab=standards`, `?standard=` opens a version), and
 * the variance analysis of manufacturing orders against them (`?tab=variances`, `?order=` opens an order's
 * drill-down). Variances are a read model: nothing is posted.
 */
export default function CostingPage() {
  const { can } = useWorkspace();
  const data = useStateData();
  const [tab, setTab] = useTabParam(
    TABS.map((t) => t.value),
    'standards',
  );
  const [params, update] = useUrlParams();
  const [creating, setCreating] = useState<{ itemId?: string } | null>(null);
  const standard = params.get('standard');
  const order = params.get('order');
  const openStandard = (id: string) => update({ order: null, standard: id });
  const openOrder = (id: string) => update({ standard: null, order: id });

  if (!can(...READERS))
    return (
      <Empty
        title="Costing requires a finance, planning or viewer role"
        body="Ask your administrator for access to standard costs and variances."
      />
    );
  const c = data.costing;
  return (
    <>
      <div className="summary-strip">
        <div>
          <span>Completed this month</span>
          <strong>{fmt(c?.completed_orders)}</strong>
        </div>
        <div>
          <span>Unfavourable over {fmt(c?.threshold_pct, 0)} %</span>
          <strong className={num(c?.unfavourable_orders) ? 'acc-attention' : undefined}>
            {fmt(c?.unfavourable_orders)}
          </strong>
        </div>
        <div>
          <span>Items without a standard</span>
          <strong>{fmt(c?.items_without_standard)}</strong>
        </div>
        <div>
          <span>Drafts awaiting approval</span>
          <strong>{fmt(c?.drafts)}</strong>
        </div>
      </div>
      <Panel className="inventory-panel cst-panel">
        <Tabs
          label="Costing views"
          items={TABS.map((t) => ({
            ...t,
            count: t.value === 'standards' && num(c?.drafts) ? num(c?.drafts) : undefined,
          }))}
          value={tab}
          onChange={setTab}
        />
        {tab === 'standards' && (
          <StandardsTab onOpen={openStandard} onNew={(itemId) => setCreating({ itemId })} />
        )}
        {tab === 'variances' && <VariancesTab onOpenOrder={openOrder} />}
      </Panel>
      <AnimatePresence>
        {standard && (
          <StandardDrawer
            key={`standard-${standard}`}
            id={standard}
            onClose={() => update({ standard: null })}
            onOpen={openStandard}
          />
        )}
        {order && (
          <OrderVarianceDrawer
            key={`order-${order}`}
            id={order}
            onClose={() => update({ order: null })}
            onOpenStandard={openStandard}
          />
        )}
        {creating && (
          <StandardDialog
            key="new-standard"
            itemId={creating.itemId}
            onClose={() => setCreating(null)}
            onSaved={openStandard}
          />
        )}
      </AnimatePresence>
    </>
  );
}
