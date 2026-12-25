import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { MARGIN_READERS } from '../features/bakery/api';
import { MarginsView } from '../features/bakery/MarginsView';
import '../features/bakery/bakery.css';

/**
 * Route `/margins` (V125; ADMIN, PLANNER, SALES and FINANCE): recipe cost per unit against the till price, the margin
 * and its history, margin alerts raised when an ingredient price moves, supplier prices and the what-if.
 */
export default function MarginsPage() {
  const { can } = useWorkspace();
  if (!can(...MARGIN_READERS))
    return (
      <Panel>
        <Empty
          title="Recipe margins are for planners, shop managers and finance"
          body="Ask your administrator for access."
        />
      </Panel>
    );
  return (
    <Panel className="inventory-panel bake-panel">
      <MarginsView />
    </Panel>
  );
}
