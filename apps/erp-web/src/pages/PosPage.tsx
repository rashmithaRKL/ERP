import { useQuery } from '@tanstack/react-query';
import { useTabParam, useUrlParams } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { request } from '../lib/api';
import { num } from '../lib/format';
import { Tabs } from '../motion/motion';
import { POS, posViews, SESSION_POLL_MS } from '../features/pos/api';
import type { SessionCounts } from '../features/pos/api';
import { PosReceipts, PosReports, PosSessions } from '../features/pos/PosHistory';
import { PosRegisterToolbar } from '../features/pos/PosRegisterToolbar';
import { PosPriceBook, PosRegisters } from '../features/pos/PosSetup';
import { activeNavKey, navChange, posNavItems, posPanel } from '../features/pos/shellNav';
import TillView from '../features/pos/TillView';
import '../features/pos/pos.css';

/** Point of sale inside the ERP workspace. The existing tab and cashier-panel URLs continue to select the same views. */
export default function PosPage() {
  const { can, data } = useWorkspace();
  const views = posViews(can);
  const fallback = views[0] ?? 'till';
  const [tab] = useTabParam(views, fallback);
  const [params, update] = useUrlParams();
  const alerts = useQuery({
    queryKey: [POS, 'session-alerts'],
    queryFn: ({ signal }) =>
      request<{ counts: SessionCounts }>('/pos/sessions?limit=1', undefined, undefined, { signal }),
    enabled: views.includes('sessions'),
    refetchInterval: SESSION_POLL_MS,
  });
  if (!views.length) {
    return (
      <Empty
        title="Point of sale access required"
        body="Your workspace role does not include point of sale."
      />
    );
  }

  const view = views.find((item) => item === tab) ?? fallback;
  const items = posNavItems(views);
  const active = activeNavKey(view, view === 'till' ? posPanel(params.get('panel')) : null);
  const reviews = alerts.data?.counts.review ?? num(data?.pos?.review_sessions);
  const stale = alerts.data?.counts.stale ?? num(data?.pos?.stale_sessions);

  return (
    <Panel className="pos-workspace">
      <Tabs
        label="Point of sale sections"
        items={items.map((item) => ({
          value: item.key,
          label: item.label,
          count: item.key === 'sessions' ? reviews + stale || undefined : undefined,
        }))}
        value={active}
        onChange={(key) => {
          if (key === active) return;
          const item = items.find((entry) => entry.key === key);
          if (!item) return;
          update({
            ...navChange(item, fallback),
            receipt: null,
            shiftFilter: key === 'sessions' ? (reviews ? 'review' : stale ? 'stale' : null) : null,
            shiftRegister: null,
          });
        }}
      />
      {view === 'till' && (
        <>
          <PosRegisterToolbar />
          <TillView />
        </>
      )}
      {view === 'receipts' && <PosReceipts />}
      {view === 'sessions' && <PosSessions />}
      {view === 'prices' && <PosPriceBook />}
      {view === 'setup' && <PosRegisters />}
      {view === 'reports' && <PosReports />}
    </Panel>
  );
}
