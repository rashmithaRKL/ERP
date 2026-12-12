import { useTabParam } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { Tabs } from '../motion/motion';
import { POS_VIEWS, posViews } from '../features/pos/api';
import { PosHistory, PosReceipts, PosReports } from '../features/pos/PosHistory';
import { PosPriceBook, PosRegisters } from '../features/pos/PosSetup';
import TillView from '../features/pos/TillView';
import '../features/pos/pos.css';

/**
 * V84 point of sale. A CASHIER sees the till and their own receipts; SALES (and ADMIN) also manage sessions, the
 * price book, registers and reports; FINANCE reads everything but the till.
 */
export default function PosPage() {
  const { can } = useWorkspace();
  const tabs = posViews(can);
  const [tab, setTab] = useTabParam(tabs, tabs[0] ?? 'till');
  if (!tabs.length)
    return (
      <Empty
        title="Point of sale access required"
        body="Your workspace role does not include point of sale."
      />
    );
  return (
    <Panel>
      <Tabs
        label="Point of sale views"
        items={tabs.map((value) => ({ value, label: POS_VIEWS[value] }))}
        value={tab}
        onChange={setTab}
      />
      {tab === 'till' && (
        <div className="pos-pane-body">
          <TillView />
        </div>
      )}
      {tab === 'sessions' && <PosHistory kind="sessions" />}
      {tab === 'receipts' && <PosReceipts />}
      {tab === 'prices' && <PosPriceBook />}
      {tab === 'setup' && <PosRegisters />}
      {tab === 'reports' && <PosReports />}
    </Panel>
  );
}
