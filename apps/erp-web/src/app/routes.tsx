import {
  Activity,
  BookOpenCheck,
  Boxes,
  CakeSlice,
  Calculator,
  CalendarRange,
  Cpu,
  Factory,
  FileChartColumn,
  Gauge,
  GitBranch,
  HandCoins,
  Layers,
  LayoutDashboard,
  Network,
  Package,
  Percent,
  Receipt,
  Settings2,
  ShieldCheck,
  ShoppingBag,
  ShoppingCart,
  Store,
  Trash2,
  Truck,
  TrendingUp,
  UsersRound,
  Workflow,
  Wrench,
} from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { matchPath } from 'react-router-dom';
import { request } from '../lib/api';
import type { Row, State } from '../lib/api';
import { isActive } from '../lib/rows';
import type { Workspace } from './workspace';
import { createOrder } from '../features/manufacturing/forms';
import { createWorkCenter } from '../features/machines/forms';
import { createItem } from '../features/products/forms';
import { createPurchase } from '../features/purchasing/forms';
import { createSalesOrder } from '../features/sales/forms';
import { requestNewRouting } from '../features/routings/events';
import type { User } from '../lib/api';
import { canNavigate, hasModule, pageModule } from '../features/subscription/modules';
import { lazyPage } from './lazyPage';
import type { LazyPage } from './lazyPage';
import type { ShopText } from '../features/i18n/shop/keys';

// Each page is its own chunk, downloaded on first visit or earlier (hover/focus in navigation, idle time).
const AccountingPage = lazyPage(() => import('../pages/AccountingPage'));
const AdministrationPage = lazyPage(() => import('../pages/AdministrationPage'));
const AnalyticsPage = lazyPage(() => import('../pages/AnalyticsPage'));
const BomsPage = lazyPage(() => import('../pages/BomsPage'));
const ForecastsPage = lazyPage(() => import('../pages/ForecastsPage'));
const InventoryPage = lazyPage(() => import('../pages/InventoryPage'));
const MaintenancePage = lazyPage(() => import('../pages/MaintenancePage'));
const ManufacturingPage = lazyPage(() => import('../pages/ManufacturingPage'));
const OverviewPage = lazyPage(() => import('../pages/OverviewPage'));
const PayablesPage = lazyPage(() => import('../pages/PayablesPage'));
const PerformancePage = lazyPage(() => import('../pages/PerformancePage'));
const PlanningPage = lazyPage(() => import('../pages/PlanningPage'));
const PosPage = lazyPage(() => import('../pages/PosPage'));
const ProductsPage = lazyPage(() => import('../pages/ProductsPage'));
const PurchasingPage = lazyPage(() => import('../pages/PurchasingPage'));
const QualityPage = lazyPage(() => import('../pages/QualityPage'));
const ReceivablesPage = lazyPage(() => import('../pages/ReceivablesPage'));
const ReportsPage = lazyPage(() => import('../pages/ReportsPage'));
const CostingPage = lazyPage(() => import('../pages/CostingPage'));
const BakePlanPage = lazyPage(() => import('../pages/BakePlanPage'));
const MarginsPage = lazyPage(() => import('../pages/MarginsPage'));
const WastePage = lazyPage(() => import('../pages/WastePage'));
const BranchesPage = lazyPage(() => import('../pages/BranchesPage'));
const WholesalePage = lazyPage(() => import('../pages/WholesalePage'));
const RoutingsPage = lazyPage(() => import('../pages/RoutingsPage'));
const SalesPage = lazyPage(() => import('../pages/SalesPage'));
const SchedulePage = lazyPage(() => import('../pages/SchedulePage'));
const ShopFloorPage = lazyPage(() => import('../pages/ShopFloorPage'));
const TraceabilityPage = lazyPage(() => import('../pages/TraceabilityPage'));
const WorkCentersPage = lazyPage(() => import('../pages/WorkCentersPage'));
const WorkforcePage = lazyPage(() => import('../pages/WorkforcePage'));

/** Sidebar sections, in display order. */
export const navGroups = ['WORKSPACE', 'MANUFACTURING', 'BUSINESS'] as const;
export type NavGroup = (typeof navGroups)[number];

/** The sidebar sections that hold at least one of `items`, in order (V84: a cashier sees only Business). */
export function navSections<T extends { group: NavGroup | null }>(items: T[]) {
  return navGroups
    .map((group) => ({ group, items: items.filter((item) => item.group === group) }))
    .filter((section) => section.items.length > 0);
}

/**
 * The pages a user's navigation offers. Without the Manufacturing module there is no Manufacturing section: what is
 * left of it (quality control, traceability) joins the Workspace section next to Inventory.
 */
export function navRoutes<T extends { group: NavGroup | null; roles?: string[]; module?: string }>(
  items: T[],
  user: User,
) {
  const visible = items.filter((item) => canNavigate(user, item));
  if (hasModule(user, 'MANUFACTURING')) return visible;
  return visible.map((item) =>
    item.group === 'MANUFACTURING' ? { ...item, group: 'WORKSPACE' as const } : item,
  );
}

/** The registry entry as `user` sees it: a workspace without Manufacturing gets the route's business wording. */
export function routeFor<T extends PageRoute>(route: T | undefined, user: User): T | undefined {
  if (!route?.business || hasModule(user, 'MANUFACTURING')) return route;
  return { ...route, ...route.business };
}

/** Caption under the company name in the sidebar. */
export function workspaceCaptionKey(user: User) {
  return hasModule(user, 'MANUFACTURING') ? 'shell.manufacturingWorkspace' : 'shell.workspace';
}

/** The demo ribbon's note: sample manufacturing data, or sample business data in a shop or bakery workspace. */
export function sampleDataKey(user: User) {
  return hasModule(user, 'MANUFACTURING') ? 'shell.viewingSampleData' : 'shell.viewingSampleBusinessData';
}

/** Primary button in the page heading. Shown when `workspace.can(...roles)` (ADMIN always included). */
export type PageAction = {
  label: ShopText;
  roles: string[];
  module?: string;
  run: (workspace: Workspace) => void;
};

export type PageRoute = {
  path: string;
  module?: string;
  /** Navigation, breadcrumb, command palette and page title text (V135: translated through the shop catalogs). */
  label: ShopText;
  icon: LucideIcon;
  /** Roles that see the page in the sidebar, favorites and command palette (omit for everyone). Not a route guard. */
  roles?: string[];
  /** Sidebar section. `null` keeps the page out of the main navigation (Administration lives in the sidebar footer). */
  group: NavGroup | null;
  /** Code-split page (`lazyPage(() => import('../pages/MyPage'))`), rendered once `/api/state` has loaded. */
  page: LazyPage;
  /** Page heading subtitle. */
  description?: string;
  /** Overrides the `<h1>` (defaults to `label`). */
  heading?: string;
  /** Overrides the eyebrow above the `<h1>` (defaults to the company name). */
  eyebrow?: string;
  /**
   * Rows downloaded by the heading's Export button: derived from `/api/state`, or fetched from the page's own endpoint
   * (async). Defaults to manufacturing orders; `null` hides the button on pages where no single export fits.
   */
  exportRows?: ((data: State) => Row[] | Promise<Row[]>) | null;
  /** Workspace list that supplies the export, when `/api/state` can limit it. */
  exportSection?: keyof State;
  action?: PageAction;
  /** The heading wording and export in a workspace without the Manufacturing module (a shop or bakery). */
  business?: Pick<PageRoute, 'heading' | 'eyebrow' | 'description' | 'exportRows'>;
};

const newOrder: PageAction = {
  module: 'MANUFACTURING',
  label: 'New manufacturing order',
  roles: ['PLANNER'],
  run: (workspace) => createOrder(workspace),
};
/** First page (up to 200 rows) of a keyset-paged list endpoint, for the heading's Export button. */
const pagedRows = (path: string) => async () => (await request<{ items: Row[] }>(path)).items;

const newPurchase: PageAction = {
  module: 'SALES_PROCUREMENT',
  label: 'New purchase order',
  roles: ['PLANNER', 'WAREHOUSE'],
  run: (workspace) => createPurchase(workspace),
};

/**
 * The single page registry. The sidebar, favorites, command palette, page heading and `<Routes>` are all
 * derived from it, so adding a page means adding one file in `pages/` and one entry here.
 */
const tenantRoutes: PageRoute[] = [
  {
    path: '/',
    label: 'Overview',
    icon: LayoutDashboard,
    group: 'WORKSPACE',
    page: OverviewPage,
    heading: 'Factory overview',
    eyebrow: 'YOUR FACTORY, IN FOCUS',
    description: 'Everything you need to keep production moving.',
    action: newOrder,
    business: {
      heading: 'Business overview',
      eyebrow: 'YOUR BUSINESS, IN FOCUS',
      description: 'Today’s sales, orders and stock at a glance.',
      exportRows: null,
    },
  },
  {
    path: '/sales',
    label: 'Sales orders',
    icon: ShoppingBag,
    roles: ['ADMIN', 'PLANNER', 'SALES', 'WAREHOUSE'],
    group: 'WORKSPACE',
    page: SalesPage,
    description: 'Connect customer demand to production and delivery.',
    exportRows: (data) => data.sales,
    exportSection: 'sales',
    action: {
      label: 'New sales order',
      roles: ['PLANNER', 'SALES'],
      run: (workspace) => {
        createSalesOrder(workspace);
      },
    },
  },
  {
    path: '/inventory',
    label: 'Inventory',
    icon: Boxes,
    group: 'WORKSPACE',
    page: InventoryPage,
    description: 'Every material, every lot, every movement accounted for.',
    exportRows: (data) => data.lots,
    exportSection: 'lots',
  },
  {
    path: '/purchasing',
    label: 'Purchasing',
    icon: ShoppingCart,
    roles: ['ADMIN', 'PLANNER', 'WAREHOUSE'],
    group: 'WORKSPACE',
    page: PurchasingPage,
    description: 'Keep materials moving, from supplier to factory floor.',
    exportRows: (data) => data.purchases,
    exportSection: 'purchases',
    action: newPurchase,
  },
  {
    path: '/manufacturing',
    label: 'Manufacturing orders',
    icon: Factory,
    group: 'MANUFACTURING',
    page: ManufacturingPage,
    description: 'Plan, track and reconcile every production run.',
    action: newOrder,
  },
  {
    path: '/planning',
    label: 'Material planning',
    icon: Layers,
    roles: ['ADMIN', 'PLANNER', 'WAREHOUSE'],
    group: 'MANUFACTURING',
    page: PlanningPage,
    description: 'See what you need. Know what to order.',
    exportRows: (data) => data.mrp,
    exportSection: 'mrp',
    action: newPurchase,
  },
  {
    path: '/boms',
    label: 'Bills of materials',
    icon: GitBranch,
    roles: ['ADMIN', 'PLANNER'],
    group: 'MANUFACTURING',
    page: BomsPage,
    description: 'Approved formulas and the materials behind every product.',
    exportRows: (data) => data.boms,
    exportSection: 'boms',
    action: { label: 'New BOM revision', roles: ['PLANNER'], run: (workspace) => workspace.openBomEditor() },
  },
  {
    path: '/routings',
    label: 'Routings & shifts',
    icon: Workflow,
    roles: ['ADMIN', 'PLANNER'],
    group: 'MANUFACTURING',
    page: RoutingsPage,
    description: 'How every product is made, and when each work center can make it.',
    exportRows: pagedRows('/routings?limit=200'),
    action: {
      label: 'New routing',
      roles: ['PLANNER'],
      run: () => {
        requestNewRouting();
      },
    },
  },
  {
    path: '/schedule',
    label: 'Production schedule',
    icon: CalendarRange,
    // Maintenance reads the published schedule to plan windows around production (V16).
    roles: ['ADMIN', 'PLANNER', 'OPERATOR', 'MAINTENANCE', 'VIEWER'],
    group: 'MANUFACTURING',
    page: SchedulePage,
    description: 'Every operation on finite capacity: who runs what, when, and what will be late.',
    // The published run's orders (projected start/end, lateness). "Run scheduler" lives in the page's run toolbar and
    // empty state, so the heading has no second copy of it.
    exportRows: async () => {
      const overview = await request<{ published: Row | null }>('/schedule');
      if (!overview.published) return [];
      return (await request<{ orders: Row[] }>(`/schedule/runs/${overview.published.id}`)).orders;
    },
  },
  {
    path: '/shopfloor',
    label: 'Shop floor',
    icon: Cpu,
    group: 'MANUFACTURING',
    page: ShopFloorPage,
    description: 'Keep your next operation front and center.',
    exportRows: (data) => data.orders.filter(isActive),
    exportSection: 'orders',
    action: newOrder,
  },
  {
    path: '/quality',
    label: 'Quality control',
    icon: ShieldCheck,
    group: 'MANUFACTURING',
    page: QualityPage,
    description: 'The right quality decision, before stock moves forward.',
    exportRows: (data) => data.inspections,
    exportSection: 'inspections',
  },
  {
    path: '/traceability',
    label: 'Traceability & recalls',
    icon: Network,
    group: 'MANUFACTURING',
    page: TraceabilityPage,
    description: 'Where every lot came from, where it went, and how to get it back.',
    exportRows: pagedRows('/recalls?limit=200'),
  },
  {
    path: '/machines',
    label: 'Work centers',
    icon: Activity,
    group: 'MANUFACTURING',
    page: WorkCentersPage,
    description: 'A shared view of your machines and work centers.',
    exportRows: (data) => data.machines,
    action: { label: 'New work center', roles: ['PLANNER'], run: (workspace) => createWorkCenter(workspace) },
  },
  {
    path: '/maintenance',
    label: 'Maintenance',
    icon: Wrench,
    // VIEWER reads it like the other operational pages (V16); writes stay with the roles the server allows.
    roles: ['ADMIN', 'PLANNER', 'MAINTENANCE', 'OPERATOR', 'VIEWER'],
    group: 'MANUFACTURING',
    page: MaintenancePage,
    description: 'Keep every machine ready for the next run.',
    // Work orders. Each tab's toolbar owns its primary action (request maintenance, new plan, report downtime).
    exportRows: pagedRows('/maintenance/work-orders?limit=200'),
  },
  {
    path: '/performance',
    label: 'Performance (OEE)',
    icon: Gauge,
    roles: ['ADMIN', 'PLANNER', 'MAINTENANCE', 'QUALITY', 'VIEWER'],
    group: 'MANUFACTURING',
    page: PerformancePage,
    heading: 'Performance (OEE)',
    description: 'Availability, performance and quality of every work center, measured from real records.',
    exportRows: null,
    action: {
      label: 'Close a day',
      roles: ['PLANNER'],
      // Loaded on demand so the performance feature stays out of the entry chunk.
      run: (workspace) => {
        void import('../features/performance/api').then((m) => m.closeDay(workspace));
      },
    },
  },
  {
    path: '/products',
    label: 'Products & materials',
    icon: Package,
    roles: ['ADMIN', 'PLANNER', 'WAREHOUSE'],
    group: 'BUSINESS',
    page: ProductsPage,
    description: 'The building blocks of your manufacturing operation.',
    exportRows: (data) => data.items,
    exportSection: 'items',
    action: { label: 'New item', roles: ['PLANNER'], run: (workspace) => createItem(workspace) },
  },
  {
    path: '/reports',
    label: 'Costs & reports',
    icon: FileChartColumn,
    // FINANCE (V24) reads the cost register and the posted journal too.
    roles: ['ADMIN', 'PLANNER', 'FINANCE'],
    group: 'BUSINESS',
    page: ReportsPage,
    description: 'Understand where every rupee goes.',
  },
  {
    path: '/costing',
    label: 'Standard costs & variances',
    icon: Calculator,
    // V81: planners and finance maintain standards; viewers read the variances.
    roles: ['ADMIN', 'FINANCE', 'PLANNER', 'VIEWER'],
    group: 'BUSINESS',
    page: CostingPage,
    description: 'Standard cost versions and what drives each order away from them.',
    exportRows: null,
  },
  {
    path: '/analytics',
    label: 'Operations analytics',
    icon: Activity,
    roles: ['ADMIN', 'PLANNER'],
    group: 'BUSINESS',
    page: AnalyticsPage,
    description: 'Compare daily order, production, delivery and inspection activity.',
    exportRows: null,
  },
  {
    path: '/forecasts',
    label: 'Demand forecasts',
    icon: TrendingUp,
    roles: ['ADMIN', 'PLANNER'],
    group: 'BUSINESS',
    page: ForecastsPage,
    description: 'Review shipment history, forecast quantities and backtest results.',
    exportRows: null,
  },
  {
    path: '/accounting',
    label: 'Accounting',
    icon: BookOpenCheck,
    roles: ['ADMIN', 'FINANCE'],
    group: 'BUSINESS',
    page: AccountingPage,
    description: 'Chart of accounts, manual journals and the trial balance, from every posting.',
    // The trial balance as of today (one row per account with activity).
    exportRows: async () =>
      (await request<{ items: Row[] }>('/accounting/trial-balance')).items.map((r) => ({
        id: r.id,
        code: r.code,
        account: r.name,
        type: r.type,
        debit: r.debit,
        credit: r.credit,
        balance_debit: r.closing_debit,
        balance_credit: r.closing_credit,
      })),
  },
  {
    path: '/receivables',
    label: 'Receivables',
    icon: HandCoins,
    // V26: FINANCE and ADMIN post; SALES prepares draft invoices and reads balances and statements.
    roles: ['ADMIN', 'FINANCE', 'SALES'],
    group: 'BUSINESS',
    page: ReceivablesPage,
    description: 'Customer invoices from deliveries, credit notes, receipts, balances and statements.',
    // Customer balances and ageing as of today (customers with something open).
    exportRows: async () =>
      (await request<{ items: Row[] }>('/receivables/customers')).items.map((r) => ({
        id: String(r.customer_id),
        customer: r.customer,
        current: r.not_due,
        days_1_30: r.days_1_30,
        days_31_60: r.days_31_60,
        days_61_90: r.days_61_90,
        days_over_90: r.days_over_90,
        unapplied: r.unapplied,
        balance: r.balance,
        not_invoiced: r.uninvoiced,
      })),
  },
  {
    path: '/pos',
    label: 'Point of sale',
    icon: Receipt,
    roles: ['ADMIN', 'SALES', 'FINANCE', 'CASHIER'],
    group: 'BUSINESS',
    page: PosPage,
    description:
      'Counter sales on registers: till sessions, receipts, returns, price book and daily reports.',
    exportRows: null,
  },
  {
    path: '/bake-plan',
    label: 'Bake plan',
    icon: CakeSlice,
    // V125: planners and shop managers plan the day's bake and record it.
    roles: ['ADMIN', 'PLANNER', 'SALES'],
    group: 'BUSINESS',
    page: BakePlanPage,
    description:
      "Tomorrow's bake from the sales of the same weekday, cake orders and stock: ingredients, the baker's sheet and plan against sold.",
    exportRows: null,
  },
  {
    path: '/margins',
    label: 'Recipe margins',
    icon: Percent,
    // V125: recipe cost per unit against the till price, margin alerts and the what-if.
    roles: ['ADMIN', 'PLANNER', 'SALES', 'FINANCE'],
    group: 'BUSINESS',
    page: MarginsPage,
    description:
      'What each baked product costs to make, its margin at the till price, alerts and price what-ifs.',
    exportRows: null,
  },
  {
    path: '/waste',
    label: 'Waste & expiry',
    icon: Trash2,
    // V128: the shop records leftovers; planners and finance read the waste report, markdowns and expiring stock.
    roles: ['ADMIN', 'SALES', 'PLANNER', 'FINANCE'],
    group: 'BUSINESS',
    page: WastePage,
    description:
      "The day's leftovers wasted, marked down or kept, markdown rules at the till, stock near its expiry and the money lost to waste.",
    exportRows: null,
  },
  {
    path: '/branches',
    label: 'Branches',
    icon: Store,
    // V132: shops and the central bakery, branch orders, transfers in transit, stock and sales by branch.
    roles: ['ADMIN', 'SALES', 'PLANNER', 'WAREHOUSE', 'FINANCE'],
    group: 'BUSINESS',
    page: BranchesPage,
    description:
      "Every shop and the central bakery: tomorrow's branch orders, transfers in transit and received, stock and sales, margin and waste by branch.",
    exportRows: null,
  },
  {
    path: '/wholesale',
    label: 'Wholesale',
    icon: Truck,
    // V132: trade customers with price lists and credit limits, standing orders, delivery notes and invoices.
    roles: ['ADMIN', 'SALES', 'WAREHOUSE', 'FINANCE'],
    group: 'BUSINESS',
    page: WholesalePage,
    description:
      'Cafés and supermarkets on price lists and credit terms: standing daily orders, deliveries with their notes, invoices and statements.',
    exportRows: null,
  },
  {
    path: '/payables',
    label: 'Payables',
    icon: HandCoins,
    // V27: FINANCE posts; planners and warehouse users read supplier invoices, payments and balances.
    roles: ['ADMIN', 'FINANCE', 'PLANNER', 'WAREHOUSE'],
    group: 'BUSINESS',
    page: PayablesPage,
    description: 'Supplier invoices, payments and what you owe, by due date.',
    // Supplier balances and ageing as of today (one row per supplier with anything open).
    exportRows: async () =>
      (await request<{ items: Row[] }>('/payables/ageing')).items.map((r) => ({
        id: String(r.supplier_id),
        supplier: r.supplier,
        not_yet_due: r.current,
        days_1_30: r.days_1_30,
        days_31_60: r.days_31_60,
        days_61_90: r.days_61_90,
        days_over_90: r.days_over_90,
        debit_notes_open: r.debit_notes,
        advances_open: r.advances,
        balance: r.balance,
        received_not_invoiced: r.grni,
      })),
  },
  {
    path: '/workforce',
    label: 'Workforce',
    icon: UsersRound,
    // V82: everyone sees their own time and leave; tabs are gated by role (HR, planners, finance).
    group: 'BUSINESS',
    page: WorkforcePage,
    description:
      'Employees, weekly rosters, attendance and timesheets, leave, labour cost and payroll preparation.',
    exportRows: null,
  },
  {
    path: '/settings',
    label: 'Administration',
    icon: Settings2,
    group: null,
    page: AdministrationPage,
    description: 'Your organization, deployment and operational history.',
    exportRows: null,
  },
];

export const routes = tenantRoutes.map((route) => ({ ...route, module: pageModule(route.path) }));

/** Pages listed in the sidebar sections, favorites and command palette. */
export const navItems = routes.filter((route) => route.group !== null);

/** The registry entry rendered for `pathname`, using the same matching as `<Routes>`. */
export const findRoute = (pathname: string) =>
  routes.find((route) => matchPath({ path: route.path, caseSensitive: true, end: true }, pathname));

/**
 * Starts downloading the page chunk for `pathname` (navigation hover/focus, command palette, first load). Failures are
 * ignored here; rendering the page retries and reports them.
 */
export function preloadRoute(pathname: string) {
  findRoute(pathname)
    ?.page.preload()
    .catch(() => undefined);
}
