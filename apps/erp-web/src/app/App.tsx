import { Suspense, useEffect, useState } from 'react';
import type { SyntheticEvent } from 'react';
import { Link, Navigate, NavLink, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { AnimatePresence, LayoutGroup, motion } from 'motion/react';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import {
  ArrowDownToLine,
  ArrowUpRight,
  CalendarDays,
  ChevronDown,
  ChevronRight,
  CircleCheck,
  CircleHelp,
  Factory,
  LoaderCircle,
  MapPin,
  Menu,
  Moon,
  Plus,
  RefreshCw,
  Search,
  Settings2,
  ShieldCheck,
  Sparkles,
  Star,
  Sun,
  TriangleAlert,
  X,
} from 'lucide-react';
import { Empty, FormDialog } from '../components';
import { ChangePasswordDialog } from '../features/admin/ChangePasswordDialog';
import { ForcePasswordChange } from '../features/admin/ForcePasswordChange';
import { MfaChallenge, MfaSetupRequired, TwoStepDialog } from '../features/admin/TwoStep';
import BomDialog from '../features/boms/BomDialog';
import { LicenceBanner } from '../features/licensing/LicenceBanner';
import { useLocale } from '../features/i18n/LocaleProvider';
import { formatLocaleNumber } from '../features/i18n/locale';
import { OrderDrawer } from '../features/manufacturing/OrderDrawer';
import { canNavigate, hasModule } from '../features/subscription/modules';
import { NotIncluded, TrialBanner } from '../features/subscription/SubscriptionNotices';
import { writeBlock } from '../features/subscription/subscription';
import { LICENCE_CHANGED, request, session, SESSION_CHANGED, token } from '../lib/api';
import type { Session, User } from '../lib/api';
import { csv, text } from '../lib/format';
import { PageTransition, spring, useMotionPreferences } from '../motion/motion';
import NotFoundPage from '../pages/NotFoundPage';
import { AttentionCenter, NotificationButton } from './AttentionCenter';
import { CommandPalette } from './CommandPalette';
import { HelpDialog } from './HelpDialog';
import { preloadWhenIdle } from './lazyPage';
import { Login } from './Login';
import { PageErrorBoundary, PageSkeleton } from './PageLoader';
import { ProfileDialog } from './ProfileDialog';
import { findRoute, navGroups, navItems, OperatorPage, OPERATOR_PATH, preloadRoute, routes } from './routes';
import type { PageRoute } from './routes';
import { sessionScope, sessionSurface } from './session';
import { useWorkspaceState, WorkspaceProvider } from './workspace';

/** Delegated hover/focus handler: starts loading the page behind a navigation link before it is clicked. */
const preloadLink = (event: SyntheticEvent) => {
  const link = event.target instanceof Element ? event.target.closest('a[href]') : null;
  if (link instanceof HTMLAnchorElement) preloadRoute(link.pathname);
};

/** Account gates are shared by both principals. Only a ready tenant session mounts WorkspaceShell. */
export default function App() {
  const qc = useQueryClient();
  const navigate = useNavigate();
  const [dark, setDark] = useState(() => localStorage.getItem('dex-theme') === 'dark');
  const [switching, setSwitching] = useState(false);
  const userQuery = useQuery({
    queryKey: ['user'],
    queryFn: async () => {
      const next = await session();
      if (sessionScope(qc.getQueryData<Session | null>(['user'])) !== sessionScope(next)) {
        qc.removeQueries({ predicate: (query) => query.queryKey[0] !== 'user' });
      }
      return next;
    },
    retry: false,
    refetchOnWindowFocus: true,
  });
  const user = userQuery.data;
  const recheck = () => qc.invalidateQueries({ queryKey: ['user'] });

  useEffect(() => {
    preloadRoute(window.location.pathname);
  }, []);
  useEffect(() => {
    document.documentElement.dataset.theme = dark ? 'dark' : 'light';
    localStorage.setItem('dex-theme', dark ? 'dark' : 'light');
  }, [dark]);
  useEffect(() => {
    function refreshSession() {
      void qc.invalidateQueries({ queryKey: ['user'] });
      void qc.invalidateQueries({ queryKey: ['state'], refetchType: 'none' });
    }
    window.addEventListener(SESSION_CHANGED, refreshSession);
    return () => window.removeEventListener(SESSION_CHANGED, refreshSession);
  }, [qc]);

  async function switchDemoPersona(role: string) {
    await request(`/auth/demo?role=${encodeURIComponent(role)}`, {});
    setSwitching(true);
    try {
      navigate(role === 'platform' ? OPERATOR_PATH : '/', { replace: true });
      await token();
    } finally {
      await recheck();
      setSwitching(false);
    }
  }
  if (userQuery.isPending || switching)
    return (
      <div className="boot">
        <div className="brand">
          <span>Dex</span>Lanka
        </div>
        <LoaderCircle className="spin" />
        <p>Opening your session…</p>
      </div>
    );
  if (userQuery.isError)
    return (
      <div className="boot">
        <TriangleAlert size={32} />
        <h2>The workspace could not connect</h2>
        <p>{userQuery.error.message}</p>
        <p>
          Start the backend with <code>npm run api</code>, then retry.
        </p>
        <button className="button primary" onClick={() => userQuery.refetch()}>
          Try again
        </button>
      </div>
    );
  if (!user) return <Login onSuccess={recheck} />;
  const surface = sessionSurface(user);
  if (surface === 'challenge') return <MfaChallenge key={sessionScope(user)} user={user} onDone={recheck} />;
  if (surface === 'password')
    return <ForcePasswordChange key={sessionScope(user)} user={user} onDone={recheck} />;
  if (surface === 'setup') return <MfaSetupRequired key={sessionScope(user)} user={user} onDone={recheck} />;

  const toggleTheme = () => setDark((current) => !current);
  if (user.kind === 'OPERATOR')
    return (
      <PageErrorBoundary key={sessionScope(user)}>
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
  return (
    <Routes>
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
          <WorkspaceShell
            key={sessionScope(user)}
            user={user}
            dark={dark}
            toggleTheme={toggleTheme}
            switchDemoPersona={switchDemoPersona}
          />
        }
      />
    </Routes>
  );
}

function WorkspaceShell({
  user,
  dark,
  toggleTheme,
  switchDemoPersona,
}: {
  user: User;
  dark: boolean;
  toggleTheme: () => void;
  switchDemoPersona: (role: string) => Promise<void>;
}) {
  const { locale, t } = useLocale();
  const qc = useQueryClient();
  const navigate = useNavigate();
  const location = useLocation();
  const { reduced } = useMotionPreferences();
  const [narrow, setNarrow] = useState(() => window.matchMedia('(max-width:800px)').matches);
  const [commandOpen, setCommandOpen] = useState(false);
  const [commandSearch, setCommandSearch] = useState('');
  const [notifications, setNotifications] = useState(false);
  const [profile, setProfile] = useState(false);
  const [password, setPassword] = useState(false);
  const [twoStep, setTwoStep] = useState(false);
  const [help, setHelp] = useState(false);
  const [mobile, setMobile] = useState(false);
  const workspace = useWorkspaceState(user);
  const { data, stateQuery, summary, favorites, notify, refresh } = workspace;
  const path = location.pathname;
  const current = findRoute(path);
  const title = current?.label ?? 'Overview';
  const included = hasModule(user, current?.module);
  const visibleItems = navItems.filter((route) => canNavigate(user, route));
  const favoriteItems = visibleItems.filter((route) => favorites.includes(route.path));
  const ready = !!data;
  useEffect(() => {
    if (!ready) return;
    return preloadWhenIdle(routes.filter((route) => canNavigate(user, route)).map((route) => route.page));
  }, [ready, user]);
  useEffect(() => {
    const media = window.matchMedia('(max-width:800px)');
    const update = () => {
      setNarrow(media.matches);
      if (!media.matches) setMobile(false);
    };
    media.addEventListener('change', update);
    return () => media.removeEventListener('change', update);
  }, []);
  useEffect(() => {
    const handler = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        setCommandOpen((x) => !x);
      }
    };
    window.addEventListener('keydown', handler);
    return () => window.removeEventListener('keydown', handler);
  }, []);
  useEffect(() => {
    setMobile(false);
  }, [path]);
  useEffect(() => {
    const reload = () => void qc.invalidateQueries({ queryKey: ['state'] });
    window.addEventListener(LICENCE_CHANGED, reload);
    return () => window.removeEventListener(LICENCE_CHANGED, reload);
  }, [qc]);

  async function changeRole(role: string) {
    try {
      await switchDemoPersona(role);
      setProfile(false);
    } catch (e) {
      notify((e as Error).message);
    }
  }

  const ws = { ...workspace, user };
  const { active, shortages } = summary;
  // The heading's Export button: the route's rows (derived or fetched), manufacturing orders by default, none for null.
  const exportRows: PageRoute['exportRows'] =
    current?.exportRows === undefined ? (state) => state.orders : current.exportRows;
  async function exportPage() {
    if (!data || !exportRows) return;
    try {
      const rows = await exportRows(data);
      if (!rows.length) return notify('There is nothing to export on this page yet.');
      csv(title.replaceAll(' ', '-').replace(/[()&]/g, '').toLowerCase(), rows);
      notify('CSV export downloaded.');
    } catch (e) {
      notify((e as Error).message);
    }
  }
  const action = included && hasModule(user, current?.action?.module) ? current?.action : undefined;
  const blocked = writeBlock(data?.licence, user.entitlements);

  return (
    <WorkspaceProvider value={ws}>
      <div className="app-shell">
        <a className="skip-link" href="#main-content">
          {t('shell.skipToContent')}
        </a>
        <AnimatePresence>
          {mobile && (
            <motion.button
              key="navigation-scrim"
              className="mobile-scrim"
              aria-label={t('shell.closeNavigation')}
              initial={{ opacity: 0 }}
              animate={{ opacity: 1 }}
              exit={{ opacity: 0 }}
              transition={{ duration: reduced ? 0 : 0.18 }}
              onClick={() => setMobile(false)}
            />
          )}
        </AnimatePresence>
        <LayoutGroup id="workspace-navigation">
          <aside
            id="primary-navigation"
            inert={narrow && !mobile}
            className={`sidebar ${mobile ? 'mobile-open' : ''}`}
            onPointerOver={preloadLink}
            onFocus={preloadLink}
          >
            <NavLink to="/" className="brand-wrap">
              <img src="/favicon.svg" alt="" />
              <div>
                <div className="brand">
                  <span>Dex</span>Lanka<span className="pro-label">PRO</span>
                </div>
                <div className="brand-caption">MANUFACTURING, CONNECTED.</div>
              </div>
            </NavLink>
            <button className="workspace-switch" onClick={() => navigate('/settings')}>
              <span className="workspace-logo">
                <Factory size={19} />
              </span>
              <span>
                <strong>{text(data?.company.name) || text(user.tenant.name)}</strong>
                <small>{t('shell.manufacturingWorkspace')}</small>
              </span>
              <ChevronDown size={14} />
            </button>
            <motion.nav layoutScroll aria-label={t('shell.mainNavigation')}>
              {favoriteItems.length > 0 && (
                <div className="nav-group favorites">
                  <div className="nav-group-label">{t('nav.favorites')}</div>
                  {favoriteItems.map((n) => (
                    <NavLink key={n.path} to={n.path} end className="nav-item">
                      <Star size={16} />
                      <span className="nav-label" lang="en-LK">
                        {n.label}
                      </span>
                    </NavLink>
                  ))}
                </div>
              )}
              {navGroups.map((group) => (
                <div className="nav-group" key={group}>
                  <div className="nav-group-label">{t(`nav.${group}`)}</div>
                  {visibleItems
                    .filter((n) => n.group === group)
                    .map((n) => (
                      <NavLink
                        key={n.path}
                        to={n.path}
                        end
                        className={({ isActive }) => `nav-item ${isActive ? 'selected' : ''}`}
                      >
                        {({ isActive }) => (
                          <>
                            {isActive && (
                              <motion.span
                                className="nav-selection"
                                layoutId="active-navigation"
                                transition={spring}
                              />
                            )}
                            <n.icon size={17} strokeWidth={1.65} />
                            <span className="nav-label" lang="en-LK">
                              {n.label}
                            </span>
                            {n.path === '/manufacturing' && !!active.length && (
                              <span className="nav-count">{formatLocaleNumber(locale, active.length)}</span>
                            )}
                            {n.path === '/planning' && !!shortages.length && (
                              <span
                                className="nav-alert"
                                role="img"
                                aria-label={t('shell.materialShortages')}
                              />
                            )}
                          </>
                        )}
                      </NavLink>
                    ))}
                </div>
              ))}
            </motion.nav>
            <div className="sidebar-bottom">
              <div className="environment-card">
                <span className="environment-icon">
                  <ShieldCheck size={17} />
                </span>
                <div>
                  <strong>{t(user.tenant.demo ? 'shell.demoWorkspace' : 'shell.factoryWorkspace')}</strong>
                  <small>
                    {t(user.tenant.demo ? 'shell.exploreSampleData' : 'shell.operationalWorkspace')}
                  </small>
                </div>
                <ArrowUpRight size={15} />
              </div>
              <NavLink to="/settings" className={`nav-item ${path === '/settings' ? 'selected' : ''}`}>
                <>
                  {path === '/settings' && (
                    <motion.span className="nav-selection" layoutId="active-navigation" transition={spring} />
                  )}
                  <Settings2 size={17} />
                  <span>{t('shell.administration')}</span>
                </>
              </NavLink>
              <button className="nav-item" onClick={() => setHelp(true)}>
                <CircleHelp size={17} />
                {t('shell.helpResources')}
                <ArrowUpRight size={13} />
              </button>
              <div className="sidebar-foot">
                <span className="server-dot" />
                {t(stateQuery.isError ? 'shell.connectionAttention' : 'shell.localDeployment')}
                <span>v0.1.0</span>
              </div>
            </div>
          </aside>
        </LayoutGroup>
        <div className="main-shell">
          <header className="topbar">
            <div className="breadcrumbs">
              <button
                className="icon-button mobile-menu"
                aria-label={t('shell.openNavigation')}
                aria-controls="primary-navigation"
                aria-expanded={mobile}
                onClick={() => setMobile(true)}
              >
                <Menu size={20} />
              </button>
              <Factory size={16} />
              <span>{t('shell.workspace')}</span>
              <ChevronRight size={13} />
              <strong lang="en-LK">{title}</strong>
            </div>
            <div className="topbar-right">
              <button
                className="global-search"
                aria-label={t('shell.searchWorkspace')}
                onClick={() => {
                  setCommandSearch('');
                  setCommandOpen(true);
                }}
              >
                <Search size={15} />
                <span>{t('shell.searchAnything')}</span>
                <kbd>⌘ K</kbd>
              </button>
              <span className="header-divider" />
              <button
                className="icon-button theme-button"
                aria-label={t(dark ? 'shell.useLightTheme' : 'shell.useDarkTheme')}
                onClick={toggleTheme}
              >
                {dark ? <Sun size={18} /> : <Moon size={18} />}
              </button>
              <NotificationButton onOpen={() => setNotifications(true)} />
              <button className="avatar" aria-label={t('shell.openProfile')} onClick={() => setProfile(true)}>
                {user.name
                  .split(' ')
                  .map((x) => x[0])
                  .slice(0, 2)
                  .join('')}
              </button>
            </div>
          </header>
          <main id="main-content" tabIndex={-1}>
            <LicenceBanner />
            <TrialBanner />
            <AnimatePresence mode="wait" initial={false}>
              <PageTransition key={path}>
                <div className="page-heading">
                  <div>
                    <div className="eyebrow">
                      <span className="eyebrow-line" />
                      {current?.eyebrow ?? text(data?.company.name || user.tenant.name).toUpperCase()}
                    </div>
                    <h1>
                      <span lang="en-LK">{current?.heading ?? title}</span>
                      {included && (
                        <button
                          className={`favorite-button ${favorites.includes(path) ? 'is-favorite' : ''}`}
                          aria-label={t('shell.toggleFavorite')}
                          onClick={() => ws.toggleFavorite(path)}
                        >
                          <Star size={17} />
                        </button>
                      )}
                    </h1>
                    <p lang="en-LK">
                      {current?.description || 'Manage your factory operations in one place.'}
                    </p>
                  </div>
                  <div className="page-actions">
                    {included && exportRows && (
                      <button className="button secondary export-button" onClick={() => void exportPage()}>
                        <ArrowDownToLine size={15} />
                        {t('shell.export')}
                      </button>
                    )}
                    {action && ws.can(...action.roles) && (
                      <button
                        className="button primary"
                        disabled={!!blocked}
                        title={blocked}
                        onClick={() => action.run(ws)}
                      >
                        <Plus size={16} />
                        {action.label}
                      </button>
                    )}
                  </div>
                </div>
                {user.tenant.demo && (
                  <div className="demo-ribbon">
                    <span>
                      <Sparkles size={13} />
                      <strong>{t('shell.demoWorkspace')}</strong>
                      <span className="ribbon-detail">{t('shell.viewingSampleData')}</span>
                    </span>
                    <button onClick={() => setHelp(true)}>
                      {t('shell.aboutWorkspace')}
                      <ArrowUpRight size={12} />
                    </button>
                  </div>
                )}
                <div className="context-bar">
                  <div className="context-left">
                    <div className="plant-selector">
                      <Factory size={15} />
                      <span>{text(data?.factories[0]?.name) || 'Factory'}</span>
                      <span className="plant-tag">LK</span>
                    </div>
                    <span className="context-separator" />
                    <span className="context-location">
                      <MapPin size={13} />
                      {text(data?.factories[0]?.location)}
                    </span>
                  </div>
                  <div className="context-right">
                    <span className="connection-state">
                      <i className={stateQuery.isError ? 'red-dot' : ''} />
                      {t(stateQuery.isError ? 'shell.connectionInterrupted' : 'shell.localServerConnected')}
                    </span>
                    <button
                      className="icon-button"
                      title={t('shell.refreshData')}
                      aria-label={t('shell.refreshData')}
                      onClick={() => {
                        void qc.invalidateQueries({ queryKey: ['user'] });
                        void stateQuery.refetch();
                      }}
                    >
                      <RefreshCw size={14} className={stateQuery.isFetching ? 'spin' : ''} />
                    </button>
                    <div className="period-selector">
                      <CalendarDays size={14} />
                      <select
                        aria-label={t('shell.reportingPeriod')}
                        value={ws.days}
                        onChange={(e) => ws.setDays(Number(e.target.value))}
                      >
                        {[7, 14, 30, 90].map((days) => (
                          <option key={days} value={days}>
                            {t('shell.lastDays').replace('{days}', formatLocaleNumber(locale, days))}
                          </option>
                        ))}
                      </select>
                      <ChevronDown size={12} />
                    </div>
                  </div>
                </div>
                {included && stateQuery.isPending && <PageSkeleton />}
                {included && stateQuery.isError && (
                  <div className="error-panel">
                    <TriangleAlert />
                    <div>
                      <strong>{t('shell.couldNotLoadWorkspace')}</strong>
                      <p>{(stateQuery.error as Error).message}</p>
                    </div>
                    <button className="button secondary" onClick={() => stateQuery.refetch()}>
                      {t('shell.retry')}
                    </button>
                  </div>
                )}
                {!included && <NotIncluded module={current?.module} />}
                {included && data && (
                  // Pages are code-split: the boundary shows the skeleton while a page chunk downloads and a
                  // recoverable error if it cannot. `location` is passed explicitly so the outgoing page keeps
                  // rendering its own route while AnimatePresence plays the exit transition.
                  <PageErrorBoundary>
                    <Suspense fallback={<PageSkeleton />}>
                      <Routes location={location}>
                        {routes.map((route) => (
                          <Route
                            key={route.path}
                            path={route.path}
                            caseSensitive
                            element={
                              hasModule(user, route.module) ? (
                                <route.page />
                              ) : (
                                <NotIncluded module={route.module} />
                              )
                            }
                          />
                        ))}
                        <Route path="*" element={<NotFoundPage />} />
                      </Routes>
                    </Suspense>
                  </PageErrorBoundary>
                )}
              </PageTransition>
            </AnimatePresence>
            <footer className="workspace-footer">
              <span>
                <img src="/favicon.svg" alt="" />
                DexLanka Manufacturing Pro<span className="footer-dot">·</span>Built for the factory floor.
              </span>
              <span>
                {user.tenant.demo ? 'Sample data · Asia/Colombo' : 'Asia/Colombo'}
                <span className="footer-dot">·</span>
                <button onClick={() => setHelp(true)}>
                  {t('shell.helpDocumentation')}
                  <ArrowUpRight size={12} />
                </button>
              </span>
            </footer>
          </main>
        </div>
        <AnimatePresence>
          {ws.toast && (
            <motion.div
              key={ws.toast}
              initial={{ opacity: 0, y: reduced ? 0 : 16, scale: reduced ? 1 : 0.98 }}
              animate={{ opacity: 1, y: 0, scale: 1 }}
              exit={{ opacity: 0, y: reduced ? 0 : 8, transition: { duration: 0.14 } }}
              transition={reduced ? { duration: 0.08 } : spring}
              className={`toast ${/success|downloaded/.test(ws.toast) ? 'success' : ''}`}
              role="status"
            >
              <span>
                {/success|downloaded/.test(ws.toast) ? (
                  <CircleCheck size={19} />
                ) : (
                  <TriangleAlert size={19} />
                )}
                {ws.toast}
              </span>
              <button
                className="icon-button"
                aria-label={t('shell.dismissNotification')}
                onClick={() => ws.setToast('')}
              >
                <X size={16} />
              </button>
            </motion.div>
          )}
        </AnimatePresence>
        <AnimatePresence>
          {ws.bomEditor && data && !blocked && (
            <BomDialog
              key="bom-editor"
              data={data}
              onClose={() => ws.closeBomEditor()}
              onSuccess={() => {
                refresh();
                notify('Transaction posted successfully.');
              }}
            />
          )}
          {ws.form && (
            <FormDialog
              key="transaction-form"
              spec={ws.form}
              blocked={blocked}
              onClose={() => ws.closeForm()}
              onSuccess={() => {
                refresh();
                notify('Transaction posted successfully.');
              }}
            />
          )}
          {ws.orderId && (
            <OrderDrawer
              key={`order-${ws.orderId}`}
              orderId={ws.orderId}
              error={ws.actionError}
              onClose={() => ws.closeOrder()}
            />
          )}
          {commandOpen && (
            <CommandPalette
              key="command"
              search={commandSearch}
              onSearch={setCommandSearch}
              onClose={() => setCommandOpen(false)}
            />
          )}
          {notifications && <AttentionCenter key="notifications" onClose={() => setNotifications(false)} />}
          {profile && (
            <ProfileDialog
              key="profile"
              onChangeRole={changeRole}
              onChangePassword={() => {
                setProfile(false);
                setPassword(true);
              }}
              onTwoStep={() => {
                setProfile(false);
                setTwoStep(true);
              }}
              onClose={() => setProfile(false)}
            />
          )}
          {password && (
            <ChangePasswordDialog
              key="password"
              email={user.email}
              onClose={() => setPassword(false)}
              onChanged={() => {
                setPassword(false);
                notify('Password changed successfully. Your other sessions were signed out.');
              }}
            />
          )}
          {twoStep && <TwoStepDialog key="two-step" onClose={() => setTwoStep(false)} />}
          {help && <HelpDialog key="help" onClose={() => setHelp(false)} />}
        </AnimatePresence>
      </div>
    </WorkspaceProvider>
  );
}
