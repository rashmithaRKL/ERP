import { lazy, Suspense } from 'react';
import { useTabParam } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import { Empty, Panel } from '../components';
import { BACK_OFFICE, posViews, TILL_ROLES } from '../features/pos/api';
import { useCodEnabled } from '../features/pos/cod';
import { PosCodOutstanding } from '../features/pos/PosCodOutstanding';
import { PosDeliveries } from '../features/pos/PosDeliveries';
import { PosReceipts, PosReports, PosSessions } from '../features/pos/PosHistory';
import { PosRegisterToolbar } from '../features/pos/PosRegisterToolbar';
import { PosPriceBook, PosRegisters } from '../features/pos/PosSetup';
import { PosNavigation } from '../features/pos/PosNavigation';
import { PosPickupMonitor } from '../features/pos/PosPickupMonitor';
import { PosBankTransfers } from '../features/pos/BankTransferQueue';
import { PosCakeCalendar } from '../features/pos/PosCakeCalendar';
import TillView from '../features/pos/TillView';
import '../features/pos/pos.css';
import { useLocale } from '../features/i18n/LocaleProvider';

// V127: the payments views load on demand.
const OnlinePayments = lazy(() =>
  import('../features/payments/OnlinePayments').then((m) => ({ default: m.OnlinePayments })),
);
// V131: online cake requests and the order page.
const PosOnlineCakes = lazy(() =>
  import('../features/cakePortal/OnlineCakes').then((m) => ({ default: m.PosOnlineCakes })),
);
const CardSettlementsView = lazy(() =>
  import('../features/payments/CardSettlementsView').then((m) => ({ default: m.CardSettlementsView })),
);

// V123: the offline start opens the till from this chunk, so it carries the till's styles in their usual order.
export { default as OfflineTillApp } from '../features/pos/offlineTill/OfflineTillApp';

/** Point of sale inside the ERP workspace. The existing tab and cashier-panel URLs continue to select the same views. */
export default function PosPage() {
  const { t } = useLocale();
  const { can } = useWorkspace();
  const views = posViews(can, useCodEnabled(can(...BACK_OFFICE, ...TILL_ROLES)));
  const fallback = views[0] ?? 'till';
  const [tab] = useTabParam(views, fallback);
  if (!views.length) {
    return (
      <Empty
        title={t('Point of sale access required')}
        body={t('Your workspace role does not include point of sale.')}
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
      {view === 'cake-calendar' && <PosCakeCalendar />}
      {view === 'online-cakes' && (
        <Suspense fallback={<p role="status">{t('Loading…')}</p>}>
          <PosOnlineCakes />
        </Suspense>
      )}
      {view === 'deliveries' && <PosDeliveries />}
      {view === 'cod-outstanding' && <PosCodOutstanding />}
      {view === 'bank-transfers' && <PosBankTransfers />}
      {(view === 'online-payments' || view === 'card-settlements') && (
        <Suspense fallback={<p role="status">{t('Loading…')}</p>}>
          {view === 'online-payments' ? <OnlinePayments /> : <CardSettlementsView />}
        </Suspense>
      )}
      {view === 'prices' && <PosPriceBook />}
      {view === 'setup' && <PosRegisters />}
      {view === 'reports' && <PosReports />}
    </Panel>
  );
}
