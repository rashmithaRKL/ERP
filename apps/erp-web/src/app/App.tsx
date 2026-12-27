import { lazy, Suspense, useEffect, useState } from 'react';
import { Link, Navigate, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { LoaderCircle, TriangleAlert } from 'lucide-react';
import { Empty } from '../components';
import { ACCOUNT_LINK_PATHS } from '../features/account/account';
import { ACTIVATE_PATH } from '../features/activation/activation';
import { isCakePortalPath } from '../features/cakePortal/paths';
import { ForcePasswordChange } from '../features/admin/ForcePasswordChange';
import { MfaChallenge, MfaSetupRequired } from '../features/admin/TwoStep';
import { brandOf, platformBrand, useDocumentBrand } from '../features/branding/brand';
import { accentForeground } from '../features/branding/branding';
import { useWorkspaceTheme } from '../features/branding/useWorkspaceTheme';
import { OfflineQueueProvider } from '../features/offline/OfflineQueueProvider';
import { hasOfflineTill } from '../features/pos/offlineTill/store';
import { invalidateRoutingData } from '../features/routings/api';
import { request, session, SESSION_CHANGED, token } from '../lib/api';
import type { Session } from '../lib/api';
import { reconcileStorageOwner, readDevice, storageOwner, writeDevice } from '../lib/browserStorage';
import { Login } from './Login';
import { PageErrorBoundary, PageSkeleton } from './PageLoader';
import { OPERATOR_PATH, SIGN_IN_PATH, sessionScope, sessionSurface } from './session';
import { useLocale } from '../features/i18n/LocaleProvider';

const WorkspaceShell = lazy(() => import('./WorkspaceShell'));
const ScopedWorkspace = lazy(() => import('./ScopedWorkspace'));
const OperatorPage = lazy(() => import('../pages/OperatorPage'));
const ActivationPage = lazy(() => import('../pages/ActivationPage'));
const AccountLinkPage = lazy(() => import('../pages/AccountLinkPage'));
// V127: a customer's payment link (`/pay#<token>`), with or without a session.
const PayPage = lazy(() => import('../pages/PayPage'));
const PAY_PATH = '/pay';
// V131: a shop's online cake order page and the customer's status page, never with a session.
const CakePortalPage = lazy(() => import('../pages/CakePortalPage'));
const OfflineTillApp = lazy(() =>
  import('../pages/PosPage').then((page) => ({ default: page.OfflineTillApp })),
);

/** Shown before the session is known, so it carries no brand: neither the vendor's nor the last workspace's. */
function OpeningWorkspace() {
  const { t } = useLocale();
  return (
    <div className="boot" role="status">
      <LoaderCircle className="spin" />
      <p>{t('Opening your workspace…')}</p>
    </div>
  );
}

/**
 * Resolve the session and the account requirements (two-step code, forced password change, two-step set-up) for
 * both principals before mounting a surface: the operator console (V42), the warehouse-scoped inventory (V37) or the
 * company-wide workspace. A change of principal, workspace, role or warehouse scope discards every cached record.
 */
export default function App() {
  const { t } = useLocale();
  const qc = useQueryClient();
  const navigate = useNavigate();
  // V97: the public activation link works with or without a session, and opening it must not start one. V129: so do
  // the password reset, e-mail confirmation and invitation links.
  const pathname = useLocation().pathname;
  const linkPage = ACCOUNT_LINK_PATHS.includes(pathname);
  const activating = pathname === ACTIVATE_PATH || linkPage;
  const paying = pathname === PAY_PATH;
  const ordering = isCakePortalPath(pathname);
  const [dark, setDark] = useState(() => readDevice('theme') === 'dark');
  const [switching, setSwitching] = useState(false);
  const [rechecking, setRechecking] = useState(false);
  const [sessionEpoch, setSessionEpoch] = useState(0);
  // V123: the server cannot be reached at start: a cashier with an offline unlock code on this device can still sell.
  const [offlineTill, setOfflineTill] = useState(false);
  const [offlineReady, setOfflineReady] = useState(false);
  const userQuery = useQuery({
    queryKey: ['user'],
    queryFn: async () => {
      const clearWorkspaceQueries = () =>
        qc.removeQueries({ predicate: (query) => query.queryKey[0] !== 'user' });
      const next = await session(() => {
        reconcileStorageOwner(null);
        if (qc.getQueryData<Session | null>(['user'])) {
          qc.setQueryData(['user'], null);
          clearWorkspaceQueries();
          // Automatic demo sign-in can return the same account. Remount its surface after the old session ended.
          setSessionEpoch((current) => current + 1);
        }
      }, window.location.pathname !== SIGN_IN_PATH);
      // MB-1f: only the signed-in account may keep scoped browser data (a forced sign-out, another account or workspace).
      reconcileStorageOwner(storageOwner(next));
      if (sessionScope(qc.getQueryData<Session | null>(['user'])) !== sessionScope(next)) {
        clearWorkspaceQueries();
      }
      return next;
    },
    retry: false,
    refetchOnWindowFocus: true,
    enabled: !activating && !paying && !ordering,
  });
  const user = userQuery.data;
  const accent = user && user.kind !== 'OPERATOR' ? user.branding?.accentColor : null;
  useEffect(() => {
    if (!accent || !/^#[0-9a-f]{6}$/i.test(accent)) return;
    const root = document.documentElement;
    root.dataset.workspaceAccent = '';
    root.style.setProperty('--workspace-accent', accent);
    root.style.setProperty('--workspace-on-accent', accentForeground(accent));
    return () => {
      delete root.dataset.workspaceAccent;
      root.style.removeProperty('--workspace-accent');
      root.style.removeProperty('--workspace-on-accent');
    };
  }, [accent]);
  useWorkspaceTheme(user, dark);
  useDocumentBrand(activating ? platformBrand : userQuery.isPending ? null : brandOf(user));
  const recheck = () => qc.invalidateQueries({ queryKey: ['user'] });
  const unreachable = userQuery.isError && !user;
  useEffect(() => {
    if (!unreachable) return;
    let current = true;
    void hasOfflineTill().then((found) => current && setOfflineReady(found));
    return () => {
      current = false;
    };
  }, [unreachable]);

  useEffect(() => {
    document.documentElement.dataset.theme = dark ? 'dark' : 'light';
    writeDevice('theme', dark ? 'dark' : 'light');
  }, [dark]);
  useEffect(() => {
    // A revoked session, an account requirement, a changed warehouse scope or subscription: re-read /auth/me.
    function refreshSession() {
      setRechecking(true);
      void qc
        .invalidateQueries({ queryKey: ['user'] }, { cancelRefetch: false, throwOnError: true })
        .catch(() => qc.setQueryData(['user'], null))
        .finally(() => {
          void qc.invalidateQueries({ queryKey: ['state'], refetchType: 'none' });
          setRechecking(false);
        });
    }
    window.addEventListener(SESSION_CHANGED, refreshSession);
    return () => window.removeEventListener(SESSION_CHANGED, refreshSession);
  }, [qc]);

  /** The operator console's persona switch (V42); the workspaces' profile menus reload the page instead. */
  async function switchDemoPersona(role: string) {
    await request(`/auth/demo?role=${encodeURIComponent(role)}`, {});
    setSwitching(true);
    try {
      navigate(role === 'platform' ? OPERATOR_PATH : role === 'scoped' ? '/inventory' : '/', {
        replace: true,
      });
      await token();
    } finally {
      await recheck();
      setSwitching(false);
    }
  }

  if (ordering)
    return (
      <PageErrorBoundary>
        <Suspense fallback={<OpeningWorkspace />}>
          <CakePortalPage />
        </Suspense>
      </PageErrorBoundary>
    );
  if (paying)
    return (
      <PageErrorBoundary>
        <Suspense fallback={<OpeningWorkspace />}>
          <PayPage />
        </Suspense>
      </PageErrorBoundary>
    );
  if (activating)
    return (
      <PageErrorBoundary>
        <Suspense fallback={<OpeningWorkspace />}>
          {linkPage ? <AccountLinkPage /> : <ActivationPage />}
        </Suspense>
      </PageErrorBoundary>
    );
  if (userQuery.isPending || switching || rechecking) return <OpeningWorkspace />;
  if (unreachable && offlineTill)
    return (
      <PageErrorBoundary>
        <Suspense fallback={<OpeningWorkspace />}>
          <OfflineTillApp
            onExit={() => {
              setOfflineTill(false);
              void userQuery.refetch();
            }}
          />
        </Suspense>
      </PageErrorBoundary>
    );
  if (unreachable)
    return (
      <div className="boot">
        <TriangleAlert size={32} />
        <h2>{t('The workspace could not connect')}</h2>
        <p>{userQuery.error.message}</p>
        <p>{t('Check the connection to the server, then try again.')}</p>
        <button className="button primary" onClick={() => userQuery.refetch()}>
          {t('Try again')}
        </button>
        {offlineReady && (
          <button className="button secondary" onClick={() => setOfflineTill(true)}>
            {t('Open the offline till')}
          </button>
        )}
      </div>
    );
  if (!user) return <Login onSuccess={recheck} />;
  const surface = sessionSurface(user);
  const surfaceKey = `${sessionEpoch}:${sessionScope(user)}`;
  if (surface === 'challenge') return <MfaChallenge key={surfaceKey} user={user} onDone={recheck} />;
  if (surface === 'password') return <ForcePasswordChange key={surfaceKey} user={user} onDone={recheck} />;
  if (surface === 'setup') return <MfaSetupRequired key={surfaceKey} user={user} onDone={recheck} />;

  const toggleTheme = () => setDark((current) => !current);
  if (user.kind === 'OPERATOR')
    return (
      <PageErrorBoundary key={surfaceKey}>
        <Suspense fallback={<PageSkeleton />}>
          <Routes>
            <Route
              path={OPERATOR_PATH}
              element={
                <OperatorPage
                  user={user}
                  dark={dark}
                  toggleTheme={toggleTheme}
                  switchDemoPersona={switchDemoPersona}
                />
              }
            />
            <Route path="*" element={<Navigate to={OPERATOR_PATH} replace />} />
          </Routes>
        </Suspense>
      </PageErrorBoundary>
    );
  const Shell = surface === 'scoped' ? ScopedWorkspace : WorkspaceShell;
  return (
    <Routes>
      {user.role === 'CASHIER' && <Route path="/" element={<Navigate to="/pos" replace />} />}
      <Route path={SIGN_IN_PATH} element={<Navigate to="/" replace />} />
      <Route
        path={OPERATOR_PATH}
        element={
          <main className="boot">
            <Empty
              title="Platform operator access required"
              body="This page is available to platform operators."
            />
            <Link className="button primary" to="/">
              Back to workspace
            </Link>
          </main>
        }
      />
      <Route
        path="*"
        element={
          <PageErrorBoundary key={surfaceKey}>
            <Suspense fallback={<OpeningWorkspace />}>
              <OfflineQueueProvider
                owner={{ tenantId: user.tenant.id, userId: user.id }}
                onDelivered={async (job) => {
                  await Promise.all([
                    qc.invalidateQueries({ queryKey: ['state'] }),
                    job.path.startsWith('/inventory/')
                      ? qc.invalidateQueries({ queryKey: ['inventory'] })
                      : invalidateRoutingData(qc),
                  ]);
                }}
              >
                <Shell user={user} dark={dark} onToggleTheme={toggleTheme} />
              </OfflineQueueProvider>
            </Suspense>
          </PageErrorBoundary>
        }
      />
    </Routes>
  );
}
