import { useTabParam } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { posViews } from '../features/pos/api';
import { hasModule } from '../features/subscription/modules';
import { PosReceipts, PosReports, PosSessions } from '../features/pos/PosHistory';
import { PosRegisterToolbar } from '../features/pos/PosRegisterToolbar';
import { PosPriceBook, PosRegisters } from '../features/pos/PosSetup';
import { PosNavigation } from '../features/pos/PosNavigation';
import { PosPickupMonitor } from '../features/pos/PosPickupMonitor';
import { PosBankTransfers } from '../features/pos/BankTransferQueue';
import TillView from '../features/pos/TillView';
import '../features/pos/pos.css';

/** Point of sale inside the ERP workspace. The existing tab and cashier-panel URLs continue to select the same views. */
export default function PosPage() {
  const { can, user } = useWorkspace();
  const views = posViews(can, hasModule(user, 'FINANCE'));
  const fallback = views[0] ?? 'till';
  const [tab] = useTabParam(views, fallback);
  if (!views.length) {
    return (
      <Empty
        title="Point of sale access required"
        body="Your workspace role does not include point of sale."
      />
    );
  }

  const view = views.find((item) => item === tab) ?? fallback;
  return (
    <Panel className="pos-workspace">
      <PosNavigation compact />
      {view === 'till' && (
        <>
          <PosRegisterToolbar />
          <TillView />
        </>
      )}
      {view === 'receipts' && <PosReceipts />}
      {view === 'sessions' && <PosSessions />}
      {view === 'pickup-monitor' && <PosPickupMonitor />}
      {view === 'bank-transfers' && <PosBankTransfers />}
      {view === 'prices' && <PosPriceBook />}
      {view === 'setup' && <PosRegisters />}
      {view === 'reports' && <PosReports />}
    </Panel>
  );
}
