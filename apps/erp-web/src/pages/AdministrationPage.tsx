import { lazy, Suspense } from 'react';
import { LoaderCircle } from 'lucide-react';
import { useTabParam } from '../app/urlState';
import { useWorkspace } from '../app/workspace';
import '../features/admin/admin.css';
import { OrganizationTab } from '../features/admin/OrganizationTab';
import { hasModule } from '../features/subscription/modules';
import { NotIncluded } from '../features/subscription/SubscriptionNotices';
import { Tabs } from '../motion/motion';

// Administrator-only sections load on demand, so other roles never download them.
const SiteAccessTab = lazy(() =>
  import('../features/admin/SiteAccessTab').then((m) => ({ default: m.SiteAccessTab })),
);
const UsersTab = lazy(() => import('../features/admin/UsersTab').then((m) => ({ default: m.UsersTab })));
const CompaniesTab = lazy(() =>
  import('../features/admin/CompaniesTab').then((m) => ({ default: m.CompaniesTab })),
);
const PoliciesTab = lazy(() =>
  import('../features/admin/PoliciesTab').then((m) => ({ default: m.PoliciesTab })),
);
const ImportsTab = lazy(() =>
  import('../features/admin/ImportsTab').then((m) => ({ default: m.ImportsTab })),
);
const AuditTab = lazy(() => import('../features/admin/AuditTab').then((m) => ({ default: m.AuditTab })));
const SignInsTab = lazy(() =>
  import('../features/admin/SignInsTab').then((m) => ({ default: m.SignInsTab })),
);
const PeriodsTab = lazy(() =>
  import('../features/admin/PeriodsTab').then((m) => ({ default: m.PeriodsTab })),
);
const TaxesTab = lazy(() => import('../features/tax/TaxesTab').then((m) => ({ default: m.TaxesTab })));
const TelemetryTab = lazy(() =>
  import('../features/telemetry/TelemetryTab').then((m) => ({ default: m.TelemetryTab })),
);
const BackupsTab = lazy(() =>
  import('../features/backups/BackupsTab').then((m) => ({ default: m.BackupsTab })),
);
const LicenceTab = lazy(() =>
  import('../features/licensing/LicenceTab').then((m) => ({ default: m.LicenceTab })),
);

const SubscriptionTab = lazy(() =>
  import('../features/subscription/SubscriptionTab').then((m) => ({ default: m.SubscriptionTab })),
);
const PaymentsSettingsTab = lazy(() =>
  import('../features/payments/PaymentsSettingsTab').then((m) => ({ default: m.PaymentsSettingsTab })),
);
const IndustryPackagesTab = lazy(() =>
  import('../features/industry/IndustryPackagesTab').then((m) => ({ default: m.IndustryPackagesTab })),
);
const ShopTypeTab = lazy(() =>
  import('../features/startpack/ShopTypeTab').then((m) => ({ default: m.ShopTypeTab })),
);
const NotificationsTab = lazy(() =>
  import('../features/notifications/NotificationsTab').then((m) => ({ default: m.NotificationsTab })),
);
const TABS: { value: string; label: string; module?: string }[] = [
  { value: 'organization', label: 'Organization' },
  { value: 'shop-type', label: 'Shop type' },
  { value: 'users', label: 'Users' },
  { value: 'companies', label: 'Companies' },
  { value: 'site-access', label: 'Site access', module: 'WAREHOUSE' },
  { value: 'policies', label: 'Approval policies' },
  { value: 'imports', label: 'Imports' },
  { value: 'industry', label: 'Industry packages' },
  { value: 'audit', label: 'Audit trail' },
  { value: 'sign-ins', label: 'Sign-in activity' },
  { value: 'notifications', label: 'Notifications' },
  { value: 'periods', label: 'Accounting periods', module: 'FINANCE' },
  { value: 'taxes', label: 'Taxes' },
  { value: 'payments', label: 'Payments' },
  { value: 'telemetry', label: 'Telemetry imports', module: 'TELEMETRY' },
  { value: 'subscription', label: 'Subscription' },
  { value: 'licence', label: 'Licence' },
  { value: 'backups', label: 'Backups' },
];

/**
 * Route `/settings`. Everyone sees the organization, connectivity and motion settings (and changes their own password
 * from the profile menu); administrators also get the shop type (V133), users, companies (MB-28a), site access (V37), approval policies, CSV imports,
 * industry starter packages (V83), the audit trail, sign-in activity (EP-1b), notifications (V124), accounting periods, taxes, telemetry imports, subscription, licence and backups. `?tab=licence` opens a
 * section directly (header banner link); the attention center links to `?tab=backups`.
 */
export default function AdministrationPage() {
  const { can, user } = useWorkspace();
  const [tab, setTab] = useTabParam(
    TABS.map((t) => t.value),
    'organization',
  );
  if (!can()) return <OrganizationTab />;
  const visible = TABS.filter((item) => hasModule(user, item.module));
  const module = TABS.find((item) => item.value === tab)?.module;
  return (
    <>
      <div className="panel admin-tabbar">
        <Tabs label="Administration sections" items={visible} value={tab} onChange={setTab} />
      </div>
      {!hasModule(user, module) ? (
        <NotIncluded module={module} />
      ) : (
        <>
          {tab === 'organization' && <OrganizationTab />}
          <Suspense
            fallback={
              <div className="panel adm-state" role="status">
                <LoaderCircle className="spin" size={20} />
                <span>Loading…</span>
              </div>
            }
          >
            {tab === 'shop-type' && <ShopTypeTab />}
            {tab === 'users' && <UsersTab />}
            {tab === 'companies' && <CompaniesTab />}
            {tab === 'site-access' && <SiteAccessTab />}
            {tab === 'policies' && <PoliciesTab />}
            {tab === 'imports' && <ImportsTab />}
            {tab === 'industry' && <IndustryPackagesTab />}
            {tab === 'audit' && <AuditTab />}
            {tab === 'sign-ins' && <SignInsTab />}
            {tab === 'notifications' && <NotificationsTab />}
            {tab === 'periods' && <PeriodsTab />}
            {tab === 'taxes' && <TaxesTab />}
            {tab === 'payments' && <PaymentsSettingsTab />}
            {tab === 'telemetry' && <TelemetryTab />}
            {tab === 'subscription' && <SubscriptionTab />}
            {tab === 'licence' && <LicenceTab />}
            {tab === 'backups' && <BackupsTab />}
          </Suspense>
        </>
      )}
    </>
  );
}
