import { useTabParam } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { Tabs } from '../motion/motion';
import { BACK_OFFICE, READERS, TILL_ROLES } from '../features/pos/api';
import { PosHistory, PosReports } from '../features/pos/PosHistory';
import { PosSetup } from '../features/pos/PosSetup';
import TillView from '../features/pos/TillView';
import '../features/pos/pos.css';

const labels = {
  till: 'Till',
  sessions: 'Sessions',
  sales: 'Receipts',
  returns: 'Returns',
  reports: 'Reports',
  setup: 'Registers & payment methods',
};
type View = keyof typeof labels;

export default function PosPage() {
  const { can } = useWorkspace();
  const tabs: View[] = [];
  if (can(...TILL_ROLES)) tabs.push('till');
  if (can(...READERS)) tabs.push('sessions', 'sales', 'returns');
  if (can(...BACK_OFFICE)) tabs.push('reports', 'setup');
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
        items={tabs.map((value) => ({ value, label: labels[value] }))}
        value={tab}
        onChange={setTab}
      />
      {tab === 'till' && (
        <div className="pos-pane-body">
          <TillView />
        </div>
      )}
      {(tab === 'sessions' || tab === 'sales' || tab === 'returns') && <PosHistory key={tab} kind={tab} />}
      {tab === 'reports' && <PosReports />}
      {tab === 'setup' && <PosSetup />}
    </Panel>
  );
}
