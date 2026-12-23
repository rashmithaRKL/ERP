import { useTabParam } from '../app/urlState';
import { useStateData, useWorkspace } from '../app/workspace';
import { Panel, TruncatedNotice } from '../components';
import { AdjustmentsTab } from '../features/inventory/AdjustmentsTab';
import { usePaged } from '../features/inventory/api';
import { CountsTab } from '../features/inventory/CountsTab';
import { LedgerTab } from '../features/inventory/LedgerTab';
import { LotsTab } from '../features/inventory/LotsTab';
import { TransfersTab } from '../features/inventory/TransfersTab';
import { WarehousesTab } from '../features/inventory/WarehousesTab';
import { SOURCING_READ_ROLES } from '../features/sourcing/api';
import { ReorderTab } from '../features/sourcing/ReorderTab';
import { mayReadSerials } from '../features/serials/api';
import { SerialsTab } from '../features/serials/SerialsTab';
import '../features/inventory/inventory.css';
import { money, num } from '../lib/format';
import { shows } from '../lib/rows';
import { Tabs } from '../motion/motion';
import { hasModule } from '../features/subscription/modules';

const TABS: { value: string; label: string; module?: string }[] = [
  { value: 'lots', label: 'Lots' },
  { value: 'ledger', label: 'Ledger' },
  { value: 'adjustments', label: 'Adjustments' },
  // V113: moving stock between warehouses and managing them is the Warehouses module.
  { value: 'transfers', label: 'Transfers', module: 'WAREHOUSE' },
  { value: 'counts', label: 'Counts' },
  { value: 'warehouses', label: 'Warehouses', module: 'WAREHOUSE' },
];
// V112: serial units and warranty lookup, for every role that reads serials.
const SERIALS_TAB = { value: 'serials', label: 'Serials' };

/** MB-6d: reorder suggestions and stock levels for the roles that read them. */
const REORDER_TAB = { value: 'reorder', label: 'Reorder' };

/** Route `/inventory` (`?tab=ledger|adjustments|transfers|counts|warehouses|reorder|serials`): lots, ledger, adjustments, transfers, cycle counts, warehouses, reorder and serials. */
export default function InventoryPage() {
  const data = useStateData();
  const { user, allowed } = useWorkspace();
  const visible = [
    ...TABS.filter((t) => hasModule(user, t.module)),
    ...(allowed(SOURCING_READ_ROLES) ? [REORDER_TAB] : []),
    ...(mayReadSerials(user.role) ? [SERIALS_TAB] : []),
  ];
  const [tab, setTab] = useTabParam(
    visible.map((t) => t.value),
    'lots',
  );
  const approvals = usePaged('adjustments', '/inventory/adjustments', {
    status: 'APPROVAL_REQUIRED',
    limit: 50,
  });
  const openCounts = usePaged('counts', '/inventory/counts', { status: 'OPEN', limit: 50 });
  const pending = approvals.rows.length;
  const counting = openCounts.rows.length;
  return (
    <>
      <div className={hasModule(user, 'WAREHOUSE') ? 'summary-strip' : 'summary-strip inv-summary-fill'}>
        {hasModule(user, 'WAREHOUSE') && (
          <div>
            <span>Active warehouses</span>
            <strong>{data.warehouses.filter((w) => w.active !== false).length}</strong>
          </div>
        )}
        <div>
          <span>Lots in stock</span>
          <strong>
            {data.lots.filter((l) => num(l.quantity) > 0).length}
            {data.truncated?.lots ? '+' : ''}
          </strong>
        </div>
        <div>
          <span>Awaiting approval</span>
          <strong className={pending ? 'inv-attention' : undefined}>
            {pending}
            {approvals.query.hasNextPage ? '+' : ''}
          </strong>
        </div>
        {shows(data.items, 'stock_value') && (
          <div>
            <span>{data.truncated?.items ? 'Inventory value (partial)' : 'Inventory value'}</span>
            <strong>{money(data.items.reduce((v, i) => v + num(i.stock_value), 0))}</strong>
          </div>
        )}
      </div>
      <TruncatedNotice sections={['lots', 'items']}>
        The inventory summary uses a limited set of records. Search or page through Lots for the full stock
        list.
      </TruncatedNotice>
      <Panel className="inventory-panel">
        <Tabs
          label="Inventory views"
          items={visible.map(({ value, label }) => ({
            value,
            label,
            count:
              value === 'adjustments' && pending
                ? pending
                : value === 'counts' && counting
                  ? counting
                  : undefined,
          }))}
          value={tab}
          onChange={setTab}
        />
        {tab === 'lots' && <LotsTab />}
        {tab === 'ledger' && <LedgerTab />}
        {tab === 'adjustments' && <AdjustmentsTab pending={pending} />}
        {tab === 'transfers' && <TransfersTab />}
        {tab === 'counts' && <CountsTab open={counting} />}
        {tab === 'warehouses' && <WarehousesTab />}
        {tab === 'reorder' && <ReorderTab />}
        {tab === 'serials' && <SerialsTab />}
      </Panel>
    </>
  );
}
