import { useCallback, useState } from 'react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { AnimatePresence } from 'motion/react';
import { Building2, KeyRound, LogOut, Moon, Package, ScrollText, ShieldCheck, Sun } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import type { AuthConfig } from '../app/DemoAccounts';
import { SIGN_IN_PATH } from '../app/session';
import { useTabParam, useUrlParams } from '../app/urlState';
import { FormDialog } from '../components';
import type { FormSpec } from '../components';
import { ChangePasswordDialog } from '../features/admin/ChangePasswordDialog';
import { useLocale } from '../features/i18n/LocaleProvider';
import { ActivationLink } from '../features/operator/ActivationLink';
import { PlatformActivity } from '../features/operator/ActivityLog';
import { AddClientDialog } from '../features/operator/AddClientDialog';
import { operatorApi, operatorKey } from '../features/operator/api';
import type { AdminActivation, Plan } from '../features/operator/api';
import { ClientPage } from '../features/operator/ClientPage';
import { ClientsPanel } from '../features/operator/ClientsPanel';
import { ConfirmDialog } from '../features/operator/ConfirmDialog';
import type { ConfirmSpec } from '../features/operator/ConfirmDialog';
import { PackagesPanel } from '../features/operator/PackagesPanel';
import { PlanDialog } from '../features/operator/PlanDialog';
import { IdleGuard, LastSignIn } from '../features/operator/SessionGuard';
import { StepUpHost } from '../features/operator/StepUpDialog';
import { request, token } from '../lib/api';
import type { OperatorUser } from '../lib/api';
import { endBrowserSession } from '../lib/browserStorage';

const areas: { value: string; label: string; icon: LucideIcon }[] = [
  { value: 'clients', label: 'Clients', icon: Building2 },
  { value: 'packages', label: 'Packages', icon: Package },
  { value: 'activity', label: 'Activity log', icon: ScrollText },
];

/**
 * The DexLanka super-admin console (V42, MB-0h, MB-0i): clients with their sections and administrator sign-ins,
 * packages and the platform activity log. Operator data stays in memory (react-query, cleared on sign-out); the
 * activation link is shown once and dropped when its dialog closes.
 */
export default function OperatorPage({
  user,
  dark,
  toggleTheme,
  switchDemoPersona,
}: {
  user: OperatorUser;
  dark: boolean;
  toggleTheme: () => void;
  switchDemoPersona: (persona: string) => Promise<void>;
}) {
  const qc = useQueryClient();
  const { t } = useLocale();
  const [area] = useTabParam(
    areas.map((item) => item.value),
    'clients',
  );
  const [params, update] = useUrlParams();
  const clientId = area === 'clients' ? params.get('client') || undefined : undefined;
  const [plan, setPlan] = useState<Plan | null>();
  const [adding, setAdding] = useState(false);
  const [editPassword, setEditPassword] = useState(false);
  const [form, setForm] = useState<FormSpec>();
  const [confirm, setConfirm] = useState<ConfirmSpec<unknown>>();
  const [access, setAccess] = useState<AdminActivation>();
  const [notice, setNotice] = useState('');
  const [accountPending, setAccountPending] = useState(false);
  const [accountError, setAccountError] = useState('');
  const plans = useQuery({ queryKey: [...operatorKey, 'plans'], queryFn: operatorApi.plans });
  const packages = useQuery({
    queryKey: [...operatorKey, 'industry-packages'],
    queryFn: operatorApi.packages,
    enabled: area === 'clients',
  });
  // The persona buttons need the server's persona switch, which a shared demo link keeps closed.
  const authConfig = useQuery({
    queryKey: ['auth-config'],
    queryFn: () => request<AuthConfig>('/auth/config'),
    enabled: !!user.tenant.demo,
    staleTime: Infinity,
  });
  const personas = !!authConfig.data?.demoPersonas;
  const availablePlans = plans.data ?? [];
  const refresh = () => void qc.invalidateQueries({ queryKey: operatorKey });

  const signOut = useCallback(async () => {
    try {
      await request('/auth/logout', {}, undefined, { refreshSessionOnError: false });
    } finally {
      // Nothing from this operator session may outlive it in the browser.
      qc.clear();
      endBrowserSession(user);
      await token().catch(() => undefined);
      // The sign-in page, also in the demo (any other address signs a demo persona in again).
      window.location.replace(SIGN_IN_PATH);
    }
  }, [qc, user]);

  const expire = useCallback(() => void signOut(), [signOut]);

  async function accountCommand(run: () => Promise<void>) {
    setAccountPending(true);
    setAccountError('');
    try {
      await run();
    } catch (e) {
      setAccountError((e as Error).message);
    } finally {
      setAccountPending(false);
    }
  }
  const openClient = (id: string | undefined) => {
    setNotice('');
    update({ client: id ?? null, section: null });
  };

  return (
    <div className="platform-shell op-shell">
      <a className="skip-link" href="#platform-main">
        {t('shell.skipToContent')}
      </a>
      <header className="platform-header">
        <div className="platform-identity">
          <div className="brand">
            <span>Dex</span>Lanka
          </div>
          <span>
            <ShieldCheck size={16} aria-hidden="true" /> Super admin console
          </span>
        </div>
        <div className="platform-actions">
          <div className="op-who">
            <strong>{user.email}</strong>
            <LastSignIn user={user} />
          </div>
          <button
            className="icon-button"
            aria-label={t(dark ? 'shell.useLightTheme' : 'shell.useDarkTheme')}
            onClick={toggleTheme}
          >
            {dark ? <Sun size={18} /> : <Moon size={18} />}
          </button>
          <button className="button secondary small" onClick={() => setEditPassword(true)}>
            <KeyRound size={15} aria-hidden="true" /> Change password
          </button>
          <button
            className="button secondary small"
            disabled={accountPending}
            onClick={() => void accountCommand(signOut)}
          >
            <LogOut size={15} aria-hidden="true" /> Sign out
          </button>
        </div>
      </header>
      <div className="op-layout">
        <nav className="op-nav" aria-label="Console">
          {areas.map(({ value, label, icon: Icon }) => (
            <button
              key={value}
              type="button"
              aria-current={area === value ? 'page' : undefined}
              className={area === value ? 'active' : ''}
              onClick={() => {
                setNotice('');
                update({ tab: value === 'clients' ? null : value, client: null, section: null });
              }}
            >
              <Icon size={17} aria-hidden="true" />
              <span>{label}</span>
            </button>
          ))}
        </nav>
        <main id="platform-main" className="platform-main op-main" tabIndex={-1}>
          <h1 className="sr-only">Super admin console</h1>
          {user.tenant.demo && (
            <div className="demo-ribbon platform-demo-ribbon">
              <strong>Demo console</strong>
              {personas && (
                <div className="platform-actions">
                  <button
                    disabled={accountPending}
                    onClick={() => void accountCommand(() => switchDemoPersona('admin'))}
                  >
                    Main demo workspace
                  </button>
                  <button
                    disabled={accountPending}
                    onClick={() => void accountCommand(() => switchDemoPersona('trial'))}
                  >
                    Trial workspace
                  </button>
                </div>
              )}
            </div>
          )}
          {accountError && (
            <div className="form-error" role="alert">
              {accountError}
            </div>
          )}
          {notice && (
            <p className="platform-notice" role="status">
              {notice}
            </p>
          )}
          {area === 'clients' &&
            (clientId ? (
              <ClientPage
                key={clientId}
                id={clientId}
                plans={availablePlans}
                onBack={() => openClient(undefined)}
                openForm={setForm}
                confirm={setConfirm}
                issued={setAccess}
                notify={setNotice}
              />
            ) : (
              <ClientsPanel
                onOpen={openClient}
                onAdd={() => setAdding(true)}
                canAdd={plans.isSuccess && availablePlans.some((item) => item.active)}
                setupError={plans.error}
                retrySetup={() => void plans.refetch()}
              />
            ))}
          {area === 'packages' && <PackagesPanel plans={plans} onEdit={setPlan} />}
          {area === 'activity' && <PlatformActivity />}
        </main>
      </div>
      <StepUpHost />
      <IdleGuard user={user} onExpired={expire} />
      <AnimatePresence>
        {adding && (
          <AddClientDialog
            key="add-client"
            plans={availablePlans}
            packages={packages.data ?? []}
            onClose={() => setAdding(false)}
            issued={(result) => {
              setNotice('Client created. Give the activation link to its administrator.');
              refresh();
              setAccess(result);
            }}
          />
        )}
        {form && (
          <FormDialog
            key="operator-command"
            spec={form}
            onClose={() => setForm(undefined)}
            onSuccess={() => {
              setNotice('Client updated successfully.');
              refresh();
            }}
          />
        )}
        {confirm && (
          <ConfirmDialog key="operator-confirm" spec={confirm} onClose={() => setConfirm(undefined)} />
        )}
        {access && (
          <ActivationLink key="administrator-access" access={access} onClose={() => setAccess(undefined)} />
        )}
        {plan !== undefined && (
          <PlanDialog
            key="plan"
            plan={plan ?? undefined}
            existingCodes={availablePlans.map((item) => item.code)}
            onClose={() => setPlan(undefined)}
            onSuccess={() => {
              setNotice('Package saved successfully.');
              refresh();
            }}
          />
        )}
        {editPassword && (
          <ChangePasswordDialog
            key="operator-password"
            email={user.email}
            onClose={() => setEditPassword(false)}
            onChanged={() => {
              setEditPassword(false);
              setNotice('Password changed successfully.');
            }}
          />
        )}
      </AnimatePresence>
    </div>
  );
}
