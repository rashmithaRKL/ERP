import { useState } from 'react';
import { useTabParam, useUrlParams } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty } from '../components';
import { posViews } from '../features/pos/api';
import type { PosView } from '../features/pos/api';
import { PosReceipts, PosReports, PosSessions } from '../features/pos/PosHistory';
import { PosShell, PosViewFrame } from '../features/pos/PosShell';
import { PosPriceBook, PosRegisters } from '../features/pos/PosSetup';
import { navChange, posPanel } from '../features/pos/shellNav';
import TillView from '../features/pos/TillView';
import '../features/pos/pos.css';

/**
 * V84 point of sale, V90 terminal layout. A CASHIER sees the till and their own receipts; SALES (and ADMIN) also manage
 * sessions, the price book, registers and reports; FINANCE reads everything but the till. `?tab=` picks the view and
 * `?panel=` picks a cashier section within the terminal.
 */
export default function PosPage() {
  const { can } = useWorkspace();
  const views = posViews(can);
  const fallback: PosView = views[0] ?? 'till';
  const [tab] = useTabParam(views, fallback);
  const [params, update] = useUrlParams();
  // A new register chosen in the top bar re-mounts the till on it.
  const [register, setRegister] = useState(0);
  if (!views.length)
    return (
      <Empty
        title="Point of sale access required"
        body="Your workspace role does not include point of sale."
      />
    );
  const view = tab as PosView;
  return (
    <PosShell
      views={views}
      tab={view}
      panel={view === 'till' ? posPanel(params.get('panel')) : null}
      onNavigate={(item, shiftFilter) =>
        update({
          ...navChange(item, fallback),
          receipt: null,
          shiftFilter,
          shiftRegister: null,
        })
      }
      onRegisterChange={() => setRegister((n) => n + 1)}
    >
      {view === 'till' && <TillView key={register} />}
      {view !== 'till' && (
        <PosViewFrame key={view} view={view}>
          {view === 'sessions' && <PosSessions />}
          {view === 'receipts' && <PosReceipts />}
          {view === 'prices' && <PosPriceBook />}
          {view === 'setup' && <PosRegisters />}
          {view === 'reports' && <PosReports />}
        </PosViewFrame>
      )}
    </PosShell>
  );
}
