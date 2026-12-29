import { Fragment, lazy, Suspense, useEffect, useState } from 'react';
import type { SyntheticEvent } from 'react';
import { Navigate, NavLink, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { AnimatePresence, LayoutGroup, motion } from 'motion/react';
import { useQueryClient } from '@tanstack/react-query';
import {
  ArrowDownToLine,
  ArrowUpRight,
  CalendarDays,
  ChevronDown,
  ChevronRight,
  CircleCheck,
  CircleHelp,
  MapPin,
  Moon,
  PanelLeftClose,
  PanelLeftOpen,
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
import { FormDialog } from '../components';
import { brandOf, makesProducts, POWERED_BY, workspaceIcon } from '../features/branding/brand';
import { WorkspaceBrand } from '../features/branding/WorkspaceBrand';
import { AssistantChat } from '../features/assistant/AssistantChat';
import { ChangePasswordDialog } from '../features/admin/ChangePasswordDialog';
import { TwoStepDialog } from '../features/admin/TwoStep';
import BomDialog from '../features/boms/BomDialog';
import { LicenceBanner } from '../features/licensing/LicenceBanner';
import { useLocale } from '../features/i18n/LocaleProvider';
import { formatLocaleNumber } from '../features/i18n/locale';
import { PosNavigation } from '../features/pos/PosNavigation';
import { OrderDrawer } from '../features/manufacturing/OrderDrawer';
import { canNavigate, hasModule } from '../features/subscription/modules';
import { NotIncluded, TrialBanner } from '../features/subscription/SubscriptionNotices';
import { writeBlock } from '../features/subscription/subscription';
import { BACKDATING_REQUIRED, LICENCE_CHANGED } from '../lib/api';
import { OfflineOutbox } from '../features/offline/OfflineOutbox';
import type { User } from '../lib/api';
import { csv, text } from '../lib/format';
import { RouteTransition, spring, useMotionPreferences } from '../motion/motion';
import NotFoundPage from '../pages/NotFoundPage';
import { AdaptiveNavigation, MoreIcon, WorkspaceNavigationMenu } from './AdaptiveNavigation';
import { usePlatform } from './platform';
import { quickDestinations } from './adaptiveLayout';
import { AttentionCenter, NotificationButton } from './AttentionCenter';
import { CommandPalette } from './CommandPalette';
import { HelpDialog } from './HelpDialog';
import { preloadWhenIdle } from './lazyPage';
import { PageErrorBoundary, PageSkeleton } from './PageLoader';
import { CompanySwitcher } from './CompanySwitcher';
import { WorkspaceSwitcher } from '../features/account/WorkspaceSwitcher';
import type { ShopText } from '../features/i18n/shop/keys';
import { ProfileDialog } from './ProfileDialog';
import { SignOutButton } from './SignOutButton';
import {
  findRoute,
  navItems,
  navRoutes,
  navSections,
  preloadRoute,
  routeFor,
  routes,
  sampleDataKey,
  workspaceCaptionKey,
} from './routes';
import type { PageRoute } from './routes';
import { useWorkspaceState, WorkspaceProvider } from './workspace';

const BackdatingRequestDialog = lazy(async () => ({
  default: (await import('../features/backdating/BackdatingRequestDialog')).BackdatingRequestDialog,
}));

/** Delegated hover/focus handler: starts loading the page behind a navigation link before it is clicked. */
const preloadLink = (event: SyntheticEvent) => {
  const link = event.target instanceof Element ? event.target.closest('a[href]') : null;
  if (link instanceof HTMLAnchorElement) preloadRoute(link.pathname);
};

const shortLabels: Record<string, ShopText> = {
  '/manufacturing': 'Production',
  '/planning': 'Planning',
  '/sales': 'Sales',
  '/shopfloor': 'Shop floor',
  '/traceability': 'Trace',
  '/machines': 'Machines',
};

/** The tenant-wide workspace, mounted only after the session gate confirms full access. */
export default function WorkspaceShell({
  user,
  dark,
  onToggleTheme,
}: {
  user: User;
  dark: boolean;
  onToggleTheme: () => void;
}) {
  const { known, locale, t } = useLocale();
  const qc = useQueryClient();
  const navigate = useNavigate();
  const location = useLocation();
  const { reduced } = useMotionPreferences();
  const { native } = usePlatform();
  const [commandOpen, setCommandOpen] = useState(false);
  const [commandSearch, setCommandSearch] = useState('');
  const [notifications, setNotifications] = useState(false);
  const [profile, setProfile] = useState(false);
  const [password, setPassword] = useState(false);
  const [twoStep, setTwoStep] = useState(false);
  const [help, setHelp] = useState(false);
  const [assistant, setAssistant] = useState(false);
  const [navigationOpen, setNavigationOpen] = useState(false);
  const [posSidebarOpen, setPosSidebarOpen] = useState(false);
  const [backdatingProblem, setBackdatingProblem] = useState<Record<string, unknown> | null>(null);
  const workspace = useWorkspaceState(user);
  const { data, stateQuery, summary, favorites, notify, refresh } = workspace;
  const path = location.pathname;
  const current = routeFor(findRoute(path), user);
  const cashier = user.role === 'CASHIER';
  const brand = brandOf(user);
  const WorkspaceIcon = workspaceIcon(user);
  const title = t(current?.label ?? 'Overview');
  const heading = current?.heading ? known(current.heading) : title;
  const description = current?.description ? known(current.description) : undefined;
  // V42: pages of modules outside the workspace's plan are hidden from navigation and show a notice instead.
  const included = hasModule(user, current?.module);
  const compactPos = path === '/pos' && included;
  const sidebarLabel = t(posSidebarOpen ? 'shell.closeNavigation' : 'shell.openNavigation');
  const visibleItems = navRoutes(navItems, user);
  const quick = quickDestinations(visibleItems, user.role);
  const favoriteItems = visibleItems.filter((route) => favorites.includes(route.path));
  const ready = !!data;
  useEffect(() => {
    // The first page's chunk downloads alongside the /api/state request.
    preloadRoute(window.location.pathname);
  }, []);
  useEffect(() => {
    // Then the other pages this role and plan can open, one at a time while the browser is idle.
    if (!ready) return;
    return preloadWhenIdle(routes.filter((route) => canNavigate(user, route)).map((route) => route.page));
  }, [ready, user]);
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
    setNavigationOpen(false);
    setPosSidebarOpen(false);
  }, [path]);
  useEffect(() => {
    // V36: a write was refused as read-only, so the licence state changed: reload it for the banner and buttons.
    const reload = () => void qc.invalidateQueries({ queryKey: ['state'] });
    window.addEventListener(LICENCE_CHANGED, reload);
    return () => window.removeEventListener(LICENCE_CHANGED, reload);
  }, [qc]);
  useEffect(() => {
    const open = (event: Event) => {
      const { detail } = event as CustomEvent<Record<string, unknown>>;
      if (detail?.code === 'BACKDATING_APPROVAL_REQUIRED') setBackdatingProblem(detail);
    };
    window.addEventListener(BACKDATING_REQUIRED, open);
    return () => window.removeEventListener(BACKDATING_REQUIRED, open);
  }, []);
  const ws = { ...workspace, user };
  const { active, shortages } = summary;
  // The heading's Export button: the route's rows (derived or fetched), manufacturing orders by default, none for null.
  const exportRows: PageRoute['exportRows'] =
    current?.exportRows === undefined ? (state) => state.orders : current.exportRows;
  const exportSection = current?.exportRows === undefined ? 'orders' : current.exportSection;
  const partialExport = !!(exportSection && data?.truncated?.[exportSection]);
  async function exportPage() {
    if (!data || !exportRows) return;
    try {
      const rows = await exportRows(data);
      if (!rows.length)
        return notify(
          partialExport
            ? t('No matching rows in the current snapshot.')
            : t('There is nothing to export on this page yet.'),
        );
      const filename = title.replaceAll(' ', '-').replace(/[()&]/g, '').toLowerCase();
      csv(partialExport ? `${filename}-partial` : filename, rows);
      notify(
        partialExport
          ? t('Partial CSV downloaded. The workspace snapshot contains a limited set of records.')
          : t('CSV export downloaded.'),
      );
    } catch (e) {
      notify((e as Error).message);
    }
  }
  const action = included && hasModule(user, current?.action?.module) ? current?.action : undefined;
  // V36/V42: business writes are refused while the licence or an ended trial makes the workspace read-only.
  const blocked = user.publicDemo
    ? t('The public demo uses read-only sample data.')
    : writeBlock(data?.licence, user.entitlements);

  return (
    <WorkspaceProvider value={ws}>
      <div
        className={`app-shell adaptive-workspace${compactPos && !posSidebarOpen ? ' pos-sidebar-hidden' : ''}`}
      >
        <a className="skip-link" href="#main-content">
          {t('shell.skipToContent')}
        </a>
        <LayoutGroup id="workspace-navigation">
          <aside
            id="primary-navigation"
            className="sidebar"
            onPointerOver={preloadLink}
            onFocus={preloadLink}
          >
            <NavLink to={cashier ? '/pos' : '/'} className="brand-wrap">
              <WorkspaceBrand user={user} caption />
            </NavLink>
            {!cashier && (
              <button className="workspace-switch" onClick={() => navigate('/settings')}>
                <span className="workspace-logo">
                  <WorkspaceIcon size={19} />
                </span>
                <span>
                  <strong>{text(data?.company.name) || text(user.tenant.name)}</strong>
                  <small>{t(workspaceCaptionKey(user))}</small>
                </span>
                <ChevronDown size={14} />
              </button>
            )}
            <motion.nav layoutScroll aria-label={t('shell.mainNavigation')}>
              {favoriteItems.length > 0 && (
                <div className="nav-group favorites">
                  <div className="nav-group-label">{t('nav.favorites')}</div>
                  {favoriteItems.map((n) => (
                    <NavLink key={n.path} to={n.path} end className="nav-item">
                      <Star size={16} />
                      <span className="nav-label">{t(n.label)}</span>
                    </NavLink>
                  ))}
                </div>
              )}
              {navSections(visibleItems).map(({ group, items }) => (
                <div className="nav-group" key={group}>
                  <div className="nav-group-label">{t(`nav.${group}`)}</div>
                  {items.map((n) => (
                    <Fragment key={n.path}>
                      <NavLink
                        to={n.path}
                        end
                        onClick={n.path === '/pos' ? () => setPosSidebarOpen(false) : undefined}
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
                            <span className="nav-label">{t(n.label)}</span>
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
                      {compactPos && n.path === '/pos' && <PosNavigation />}
                    </Fragment>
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
                  <strong>
                    {t(
                      user.tenant.demo
                        ? 'shell.demoWorkspace'
                        : makesProducts(user)
                          ? 'shell.factoryWorkspace'
                          : 'shell.businessWorkspace',
                    )}
                  </strong>
                  <small>
                    {t(user.tenant.demo ? 'shell.exploreSampleData' : 'shell.operationalWorkspace')}
                  </small>
                </div>
                <ArrowUpRight size={15} />
              </div>
              {!cashier && (
                <NavLink to="/settings" className={`nav-item ${path === '/settings' ? 'selected' : ''}`}>
                  <>
                    {path === '/settings' && (
                      <motion.span
                        className="nav-selection"
                        layoutId="active-navigation"
                        transition={spring}
                      />
                    )}
                    <Settings2 size={17} />
                    <span>{t('shell.administration')}</span>
                  </>
                </NavLink>
              )}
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
              <img className="adaptive-brand" src={brand.mark} alt="" />
              {compactPos ? (
                <button
                  type="button"
                  className="icon-button pos-sidebar-toggle"
                  aria-controls="primary-navigation"
                  aria-expanded={posSidebarOpen}
                  aria-label={sidebarLabel}
                  title={sidebarLabel}
                  onClick={() => setPosSidebarOpen((open) => !open)}
                >
                  {posSidebarOpen ? (
                    <PanelLeftClose size={19} aria-hidden />
                  ) : (
                    <PanelLeftOpen size={19} aria-hidden />
                  )}
                </button>
              ) : (
                <WorkspaceIcon size={16} />
              )}
              <span>{t('shell.workspace')}</span>
              <ChevronRight size={13} />
              <strong>{title}</strong>
            </div>
            <div className="topbar-right">
              <OfflineOutbox />
              {!cashier && (
                <button
                  className="button secondary small assistant-trigger"
                  aria-label={t('Ask ERP')}
                  onClick={() => setAssistant(true)}
                >
                  <Sparkles size={16} aria-hidden />
                  <span>{t('Ask ERP')}</span>
                </button>
              )}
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
              <WorkspaceSwitcher user={user} notify={notify} />
              <CompanySwitcher user={user} notify={notify} />
              <button
                className="icon-button theme-button"
                aria-label={t(dark ? 'shell.useLightTheme' : 'shell.useDarkTheme')}
                onClick={onToggleTheme}
              >
                {dark ? <Sun size={18} /> : <Moon size={18} />}
              </button>
              {!cashier && <NotificationButton onOpen={() => setNotifications(true)} />}
              <button className="avatar" aria-label={t('shell.openProfile')} onClick={() => setProfile(true)}>
                {user.name
                  .split(' ')
                  .map((x) => x[0])
                  .slice(0, 2)
                  .join('')}
              </button>
              <SignOutButton user={user} onError={notify} />
            </div>
          </header>
          <main id="main-content" tabIndex={-1} className={compactPos ? 'pos-workspace-main' : undefined}>
            {user.publicDemo && (
              <div className="demo-ribbon hosted-demo-notice">
                <strong>{t('Public demo')}</strong>
                <span>{t('Read-only sample data')}</span>
              </div>
            )}
            <LicenceBanner licence={data?.licence} role={user.role} />
            <TrialBanner entitlements={user.entitlements} role={user.role} />
            <RouteTransition routeKey={path} native={native} terminal={compactPos}>
              {compactPos ? (
                <h1 className="sr-only">{title}</h1>
              ) : (
                <>
                  <div className="page-heading">
                    <div>
                      <div className="eyebrow">
                        <span className="eyebrow-line" />
                        {(current?.eyebrow && known(current.eyebrow)) ??
                          current?.eyebrow ??
                          text(data?.company.name || user.tenant.name).toUpperCase()}
                      </div>
                      <h1>
                        <span lang={heading ? undefined : 'en-LK'}>{heading ?? current?.heading}</span>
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
                      <p lang={description || !current?.description ? undefined : 'en-LK'}>
                        {description ||
                          current?.description ||
                          (makesProducts(user)
                            ? t('Manage your factory operations in one place.')
                            : t('Manage your business in one place.'))}
                      </p>
                    </div>
                    <div className="page-actions">
                      {included && exportRows && (
                        <button className="button secondary export-button" onClick={() => void exportPage()}>
                          <ArrowDownToLine size={15} />
                          {partialExport ? t('shell.exportSnapshot') : t('shell.export')}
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
                          {t(action.label)}
                        </button>
                      )}
                    </div>
                  </div>
                  {user.tenant.demo && !user.publicDemo && (
                    <div className="demo-ribbon">
                      <span>
                        <Sparkles size={13} />
                        <strong>{t('shell.demoWorkspace')}</strong>
                        <span className="ribbon-detail">{t(sampleDataKey(user))}</span>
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
                        <WorkspaceIcon size={15} />
                        <span>{text(data?.factories?.[0]?.name) || text(user.tenant.name)}</span>
                        <span className="plant-tag">LK</span>
                      </div>
                      <span className="context-separator" />
                      <span className="context-location">
                        <MapPin size={13} />
                        {text(data?.factories?.[0]?.location)}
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
                          // V42: the plan and trial live on the session, so refresh it with the workspace data.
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
                </>
              )}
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
                            cashier && route.path !== '/pos' ? (
                              <Navigate to="/pos" replace />
                            ) : hasModule(user, route.module) ? (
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
            </RouteTransition>
            <footer className="workspace-footer">
              <span>
                <img src={brand.mark} alt="" />
                {brand.product}
                <span className="footer-dot">·</span>
                {brand.workspace
                  ? POWERED_BY
                  : makesProducts(user)
                    ? t('Built for the factory floor.')
                    : t('Built for your business.')}
              </span>
              <span>
                {user.tenant.demo ? `${t('Sample data')} · Asia/Colombo` : 'Asia/Colombo'}
                <span className="footer-dot">·</span>
                <button onClick={() => setHelp(true)}>
                  {t('shell.helpDocumentation')}
                  <ArrowUpRight size={12} />
                </button>
              </span>
            </footer>
          </main>
        </div>
        <AdaptiveNavigation
          label={t('shell.quickNavigation')}
          items={[
            ...quick.map((item) => ({
              to: item.path,
              label: item.path === '/' ? t('shell.home') : t(shortLabels[item.path] ?? item.label),
              icon: item.icon,
              active: path === item.path,
            })),
            {
              label: t('shell.more'),
              icon: MoreIcon,
              active: navigationOpen || !quick.some((item) => item.path === path),
              expanded: navigationOpen,
              onPress: () => setNavigationOpen(true),
            },
          ]}
        />
        <AnimatePresence>
          {navigationOpen && (
            <WorkspaceNavigationMenu
              routes={visibleItems}
              favorites={favorites}
              dark={dark}
              onToggleTheme={onToggleTheme}
              onClose={() => setNavigationOpen(false)}
              onHelp={() => {
                setNavigationOpen(false);
                setHelp(true);
              }}
            />
          )}
        </AnimatePresence>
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
                notify(t('Transaction posted successfully.'));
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
                notify(t('Transaction posted successfully.'));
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
              user={user}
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
                notify(t('Password changed successfully. Your other sessions were signed out.'));
              }}
            />
          )}
          {twoStep && (
            <TwoStepDialog key="two-step" user={user} notify={notify} onClose={() => setTwoStep(false)} />
          )}
          {help && <HelpDialog key="help" onClose={() => setHelp(false)} />}
        </AnimatePresence>
        <AssistantChat
          key={`${user.role}:${user.entitlements?.modules?.join(',') ?? ''}`}
          open={assistant}
          page={path}
          onClose={() => setAssistant(false)}
        />
      </div>
      {backdatingProblem && (
        <Suspense fallback={null}>
          <BackdatingRequestDialog
            key={JSON.stringify([
              backdatingProblem.documentType,
              backdatingProblem.subjectId,
              backdatingProblem.postingDate,
            ])}
            problem={backdatingProblem}
            onClose={() => setBackdatingProblem(null)}
          />
        </Suspense>
      )}
    </WorkspaceProvider>
  );
}
