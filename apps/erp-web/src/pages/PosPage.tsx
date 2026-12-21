import { useUrlParams } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { posViews } from '../features/pos/api';
import type { PosView } from '../features/pos/api';
import { PosAdminOverview } from '../features/pos/PosAdminOverview';
import { PosReceipts, PosReports, PosSessions } from '../features/pos/PosHistory';
import { PosRegisterToolbar } from '../features/pos/PosRegisterToolbar';
import { PosPriceBook, PosRegisters } from '../features/pos/PosSetup';
import { PosNavigation } from '../features/pos/PosNavigation';
import { PosPickupMonitor } from '../features/pos/PosPickupMonitor';
import { posView } from '../features/pos/shellNav';
import TillView from '../features/pos/TillView';
import '../features/pos/pos.css';
import '../features/pos/pos-management.css';

const ADMIN_PAGE_HEADINGS: Partial<Record<PosView, { title: string; description?: string }>> = {
  sessions: {
    title: 'Cashier shifts',
    description: 'Open a shift to review its cash count, movements and shift report.',
  },
  'pickup-monitor': {
    title: 'Orders & pickups',
    description: 'Find a cake order or reservation by its reference or customer.',
  },
  receipts: {
    title: 'Receipts & returns',
    description: 'Open the original receipt to see its items and payments, or print a copy.',
  },
  reports: { title: 'Sales reports' },
};

/** Point of sale inside the ERP workspace. The existing tab and cashier-panel URLs continue to select the same views. */
export default function PosPage() {
  const { can } = useWorkspace();
  const views = posViews(can);
  const [params] = useUrlParams();
  if (!views.length) {
    return (
      <Empty
        title="Point of sale access required"
        body="Your workspace role does not include point of sale."
      />
    );
  }

  const view = posView(views, params.get('tab'), params.get('panel'));
  const heading = views.includes('overview') ? ADMIN_PAGE_HEADINGS[view] : undefined;
  return (
    <Panel className="pos-workspace">
      <PosNavigation compact />
      {view === 'overview' && <PosAdminOverview />}
      {heading && (
        <header className="pos-settings-heading pos-admin-page-heading">
          <h2>{heading.title}</h2>
          {heading.description && <p>{heading.description}</p>}
        </header>
      )}
      {view === 'till' && (
        <>
          <PosRegisterToolbar />
          <TillView />
        </>
      )}
      {view === 'receipts' && <PosReceipts />}
      {view === 'sessions' && <PosSessions />}
      {view === 'pickup-monitor' && <PosPickupMonitor />}
      {view === 'prices' && <PosPriceBook />}
      {view === 'setup' && <PosRegisters />}
      {view === 'reports' && <PosReports />}
    </Panel>
  );
}
