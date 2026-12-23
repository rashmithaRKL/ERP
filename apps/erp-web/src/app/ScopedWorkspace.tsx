import { WorkspaceBrand } from '../features/branding/WorkspaceBrand';
import { useEffect, useState } from 'react';
import { Navigate, useLocation } from 'react-router-dom';
import { AnimatePresence } from 'motion/react';
import { Boxes, CircleCheck, ClipboardList, List, Moon, Sun, Warehouse, X } from 'lucide-react';
import { Empty, Panel, Table } from '../components';
import { ChangePasswordDialog } from '../features/admin/ChangePasswordDialog';
import { TwoStepDialog } from '../features/admin/TwoStep';
import { useLocale } from '../features/i18n/LocaleProvider';
import { useWarehouses, WAREHOUSE_KIND_LABELS } from '../features/inventory/api';
import { ScopedCountsTab } from '../features/inventory/CountsTab';
import { LedgerView } from '../features/inventory/LedgerTab';
import { LotsView } from '../features/inventory/LotsTab';
import { QueryState, StatusBadge } from '../features/inventory/shared';
import { LicenceBanner } from '../features/licensing/LicenceBanner';
import { TrialBanner } from '../features/subscription/SubscriptionNotices';
import { writeBlock } from '../features/subscription/subscription';
import { LICENCE_CHANGED } from '../lib/api';
import { OfflineOutbox } from '../features/offline/OfflineOutbox';
import type { Row, User } from '../lib/api';
import { fmt, labelState, text } from '../lib/format';
import { Tabs } from '../motion/motion';
import { AdaptiveNavigation } from './AdaptiveNavigation';
import { ProfileDialog } from './ProfileDialog';
import { SignOutButton } from './SignOutButton';
import { useTabParam } from './urlState';
import './scopedWorkspace.css';

const SECTIONS = [
  { value: 'warehouses', label: 'Warehouses', shortLabel: 'Warehouses', icon: Warehouse },
  { value: 'lots', label: 'Lots', shortLabel: 'Lots', icon: Boxes },
  { value: 'ledger', label: 'Stock ledger', shortLabel: 'Ledger', icon: List },
  { value: 'counts', label: 'Cycle counts', shortLabel: 'Counts', icon: ClipboardList },
];
const TAB_VALUES = SECTIONS.map((s) => s.value);

export default function ScopedWorkspace({
  user,
  dark,
  onToggleTheme,
}: {
  user: User;
  dark: boolean;
  onToggleTheme: () => void;
}) {
  const { t } = useLocale();
  const { pathname } = useLocation();
  const [tab, setTab] = useTabParam(TAB_VALUES, 'warehouses');
  const [accountPanel, setAccountPanel] = useState<'profile' | 'password' | 'two-step'>();
  const [toast, notify] = useState('');
  const list = useWarehouses(true);
  const warehouses = list.data?.items ?? [];
  const licence = list.data?.licence;
  // V36 licence read-only or (V42) an ended trial: the scoped workspace refuses writes like the company-wide one.
  const blocked = writeBlock(licence, user.entitlements);
  const reload = list.refetch;

  useEffect(() => {
    const onLicenceChange = () => void reload();
    window.addEventListener(LICENCE_CHANGED, onLicenceChange);
    return () => window.removeEventListener(LICENCE_CHANGED, onLicenceChange);
  }, [reload]);
  useEffect(() => {
    if (!toast) return;
    const timer = setTimeout(() => notify(''), 6500);
    return () => clearTimeout(timer);
  }, [toast]);

  if (pathname !== '/inventory') return <Navigate to="/inventory" replace />;
  return (
    <div className={`scoped-workspace ${warehouses.length > 0 ? 'adaptive-scoped-workspace' : ''}`}>
      <a className="skip-link" href="#scoped-inventory">
        {t('shell.skipToContent')}
      </a>
      <header className="topbar scoped-topbar">
        <div className="brand-wrap">
          <WorkspaceBrand user={user} />
        </div>
        <div className="topbar-right">
          <OfflineOutbox />
          <button
            className="icon-button"
            aria-label={t(dark ? 'shell.useLightTheme' : 'shell.useDarkTheme')}
            onClick={onToggleTheme}
          >
            {dark ? <Sun size={18} /> : <Moon size={18} />}
          </button>
          <button
            className="avatar"
            aria-label={t('shell.openProfile')}
            onClick={() => setAccountPanel('profile')}
          >
            {user.name
              .split(' ')
              .map((word) => word[0])
              .slice(0, 2)
              .join('')}
          </button>
          <SignOutButton user={user} onError={notify} />
        </div>
      </header>
      <main id="scoped-inventory" tabIndex={-1}>
        <LicenceBanner licence={licence} role={user.role} />
        <TrialBanner entitlements={user.entitlements} role={user.role} />
        <div className="page-heading">
          <div>
            <div className="eyebrow">
              <span className="eyebrow-line" />
              {text(user.tenant.name)}
            </div>
            <h1>Inventory</h1>
            <p>Work with stock in your assigned warehouses.</p>
          </div>
        </div>
        {user.tenant.demo && (
          <div className="demo-ribbon">
            <span>
              <strong>{t('shell.demoWorkspace')}</strong> {t('shell.viewingSampleData')}
            </span>
          </div>
        )}
        <Panel className="inventory-panel scoped-inventory-panel">
          <QueryState pending={list.isPending} error={list.error} retry={reload}>
            {warehouses.length === 0 ? (
              <Empty
                title="No warehouses assigned"
                body="Ask your administrator for access to a site or warehouse."
              />
            ) : (
              <>
                <div className="scoped-section-tabs">
                  <Tabs label="Inventory sections" items={SECTIONS} value={tab} onChange={setTab} />
                </div>
                {tab === 'warehouses' && <AssignedWarehouses rows={warehouses} />}
                {tab === 'lots' && <LotsView warehouses={warehouses} scoped />}
                {tab === 'ledger' && <LedgerView warehouses={warehouses} scoped />}
                {tab === 'counts' && (
                  <ScopedCountsTab warehouses={warehouses} user={user} blocked={blocked} notify={notify} />
                )}
              </>
            )}
          </QueryState>
        </Panel>
      </main>
      {warehouses.length > 0 && (
        <AdaptiveNavigation
          label="Inventory sections"
          items={SECTIONS.map(({ value, shortLabel, icon }) => ({
            label: shortLabel,
            icon,
            active: value === tab,
            onPress: () => setTab(value),
          }))}
        />
      )}
      {toast && (
        <div className="toast success" role="status">
          <span>
            <CircleCheck size={19} />
            {toast}
          </span>
          <button
            className="icon-button"
            aria-label={t('shell.dismissNotification')}
            onClick={() => notify('')}
          >
            <X size={16} />
          </button>
        </div>
      )}
      <AnimatePresence>
        {accountPanel === 'profile' && (
          <ProfileDialog
            key="profile"
            user={user}
            onChangePassword={() => setAccountPanel('password')}
            onTwoStep={() => setAccountPanel('two-step')}
            onClose={() => setAccountPanel(undefined)}
          />
        )}
        {accountPanel === 'password' && (
          <ChangePasswordDialog
            key="password"
            email={user.email}
            onClose={() => setAccountPanel(undefined)}
            onChanged={() => {
              setAccountPanel(undefined);
              notify('Password changed successfully. Your other sessions were signed out.');
            }}
          />
        )}
        {accountPanel === 'two-step' && (
          <TwoStepDialog
            key="two-step"
            user={user}
            notify={notify}
            onClose={() => setAccountPanel(undefined)}
          />
        )}
      </AnimatePresence>
    </div>
  );
}

function AssignedWarehouses({ rows }: { rows: Row[] }) {
  return (
    <Table
      label="Assigned warehouses"
      rows={rows}
      compact
      columns={[
        {
          label: 'Warehouse',
          render: (warehouse) => (
            <div className="cell-stack">
              <strong>{text(warehouse.name)}</strong>
              <span>{text(warehouse.code)}</span>
            </div>
          ),
        },
        { label: 'Site', key: 'factory' },
        {
          label: 'Kind',
          render: (warehouse) => WAREHOUSE_KIND_LABELS[text(warehouse.kind)] || labelState(warehouse.kind),
        },
        { label: 'Lots with stock', render: (warehouse) => fmt(warehouse.lots) },
        { label: 'Open counts', render: (warehouse) => fmt(warehouse.open_counts) },
        {
          label: 'Status',
          render: (warehouse) => <StatusBadge value={warehouse.active === false ? 'INACTIVE' : 'ACTIVE'} />,
        },
      ]}
    />
  );
}
