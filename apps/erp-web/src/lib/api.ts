import type { WorkspaceAppearance } from '../features/branding/branding';
import { cacheTheme } from '../features/branding/themeTokens';
import type { ThemeTokens } from '../features/branding/themeTokens';
import { newRequestKey } from './idempotency';

export type Value = string | number | boolean | null;
export type Row = { id: string; [key: string]: Value };
export type State = {
  company: Row;
  factories: Row[];
  warehouses: Row[];
  partners: Row[];
  machines: Row[];
  items: Row[];
  orders: Row[];
  boms: Row[];
  bomLines: Row[];
  /** One summary row per sales order (lines aggregated); documents come from `GET /sales/orders`. */
  sales: Row[];
  /** Open lines of confirmed sales orders, for planning manufacturing against a customer line. */
  salesLines?: Row[];
  /** One summary row per purchase order (lines aggregated); documents come from `GET /purchases/orders`. */
  purchases: Row[];
  lots: Row[];
  inspections: Row[];
  mrp: Row[];
  trend: { day: string; completed: number; scrap: number }[];
  metrics: Row;
  sync: Row;
  /** ADMIN, PLANNER and (V24) FINANCE only. */
  financial?: Row;
  // Removed in V9 (screens read them server-paged): `users` (GET /admin/users), `receipts` (GET /purchases/receipts),
  // `ledger` (GET /inventory/ledger) and `journal` (GET /reports/journal).
  /** V7: standard-cost roll-up of every BOM revision through all levels (BOM cards). */
  bomCosts?: BomCost[];
  /** V11: maintenance attention counts; screens read `GET /maintenance/**`. */
  maintenance?: MaintenanceSummary;
  /** V12 quality attention counts (open / open critical NCRs, pending concessions and supplier returns, open rework,
   * overdue CAPA actions, the caller's overdue CAPA actions). */
  qualityAlerts?: Record<string, number>;
  /** V13: the published schedule run and its late/unscheduled order counts with up to five late orders. */
  schedule?: ScheduleSummary;
  /** V15: yesterday's measured plant OEE (null when no work center has a measured OEE that day). */
  performance?: PlantOee | null;
  /** V14 recall attention: open (not contained) and contained recalls, customers still to notify on contained
   * recalls, and up to five active recalls (most severe first); screens read `GET /recalls`. */
  recalls?: RecallSummary;
  /** V24 general-ledger attention counts (ADMIN and FINANCE only); the Accounting page reads `GET /accounting/**`. */
  accounting?: AccountingSummary;
  /** V28 blockers for the previous month's period-close checklist, when it has postings. */
  period_close?: { period_end: string; closed: boolean; blocking: number; required_open: number };
  backdating?: {
    awaiting_my_approval: number;
    awaiting: {
      id: string;
      document_type: string;
      subject_label: string | null;
      posting_date: string;
      requested_by_name: string;
    }[];
  };
  /** V79 year-end attention (ADMIN and FINANCE only): fiscal years ended more than 60 days ago with postings and not
   * closed, and closing journals awaiting approval; the Year-end tab reads `GET /accounting/year-end/**`. */
  year_end?: YearEndSummary;
  /** V26 receivables attention counts (ADMIN, FINANCE and SALES only); the Receivables page reads
   * `GET /receivables/**`. */
  receivables?: ReceivablesSummary;
  /** V47 dunning attention (ADMIN and FINANCE only); the Collections tab of Receivables reads `GET /dunning/**`. */
  dunning?: DunningSummary;
  /** V84 point-of-sale attention counts (ADMIN, SALES and FINANCE); the Point of sale page reads `GET /pos/**`. */
  pos?: PosSummary;
  /** V118: bank transfers taken at the till awaiting Finance verification (ADMIN, SALES, FINANCE; POS module). */
  pos_transfers?: PosTransferSummary;
  /** V131: requests from the online cake order page (ADMIN, SALES, FINANCE; POS module). */
  cake_portal?: CakePortalSummary;
  /** V126: the workspace's shop servers that are not revoked (ADMIN, SALES, FINANCE; POS module). */
  shop_servers?: import('../features/pos/shopServers').ShopServer[];
  /** V27 payables attention counts (ADMIN and FINANCE only); the Payables page reads `GET /payables/**`. */
  payables?: PayablesSummary;
  /** V46 write-offs awaiting approval and refundable customer advances (ADMIN and FINANCE only). */
  receivables_settlement?: ReceivablesSettlementSummary;
  /** V48 supplier write-offs awaiting approval and advances open over 60 days (ADMIN and FINANCE only). */
  payables_settlement?: PayablesSettlementSummary;
  /** V80 bank reconciliation attention (ADMIN and FINANCE only); Accounting → Bank reconciliation reads `GET /banking/**`. */
  banking?: BankingSummary;
  /** MB-27f: yesterday's daily reconciliation (ADMIN and FINANCE), or null before anything is posted. */
  reconciliation?: {
    date: string;
    lines: number;
    flagged: number;
    balanced: boolean;
    flagged_sections: string[];
  } | null;
  /** V82 workforce attention (ADMIN, HR and PLANNER): timesheets and leave awaiting approval, this week's crew gaps. */
  workforce?: WorkforceSummary;
  /** V41 statutory-tax reminders (ADMIN and FINANCE). */
  tax_compliance?: {
    regime: string | null;
    applied_version: string | null;
    pending_version: { id: string; title: string; effective_from: string } | null;
    expiring_exemptions: Row[];
    expiring_count: number;
    schedule_period: { from: string; to: string };
    unexported_schedules: { schedule: string; path: string; title: string }[];
    unexported_count: number;
    attention: number;
  };
  /** V35 backup and restore-drill attention flags (ADMIN only); Administration → Backups reads `GET /admin/backups`. */
  backups?: BackupSummary;
  /** V36: the evaluated licence (header banner, read-only buttons, attention center); details: `GET /licence` (ADMIN). */
  licence?: LicenceSummary;
  subscription?: SubscriptionSummary;
  /** V81 costing attention (ADMIN, FINANCE, PLANNER and VIEWER); the Costing page reads `GET /costing/**`. */
  costing?: CostingSummary;
  /** V125 bake plan and recipe margins (ADMIN, PLANNER, SALES and FINANCE); null without recipes. The pages read
   * `GET /bakery/**`. */
  bakery?: BakerySummary | null;
  /** V128 waste and expiry control (ADMIN, SALES, PLANNER and FINANCE); null when there is nothing to show. The page
   * reads `GET /waste/**`. */
  waste?: WasteSummary | null;
  /** V132 branches the user sees (`simple` with one branch: pages hide branch pickers), tomorrow's branch orders and
   * transfers in transit (ADMIN, SALES, PLANNER, WAREHOUSE and FINANCE). The page reads `GET /branches/**`. */
  branches?: BranchesSummary;
  /** V132 wholesale customers and today's and tomorrow's orders by status (ADMIN, SALES, WAREHOUSE and FINANCE). */
  wholesale?: WholesaleSummary;
  /** V83 BOM and routing drafts created by an industry starter package and still waiting for review (ADMIN and
   * PLANNER); Administration → Industry packages reads `GET /admin/industry-packages/**`. */
  industry_packages?: IndustryPackagesSummary;
  /** V133 (ADMIN): `firstRun` for a new, empty workspace (the overview offers *Choose your shop type*), the shop type
   * chosen and the active sample products a start pack added. Settings → Shop type reads `GET /admin/start-pack`. */
  start_pack?: StartPackSummary;
  /**
   * EP-1e: for every capped list section received (partners, items, boms, bomLines, orders, sales, salesLines,
   * purchases, lots, inspections), whether the server cut it at its cap (250 rows; bomLines 1,000). Pickers search
   * `GET /lookups/**` instead; tables over a cut section say they show the first rows only.
   */
  truncated?: Record<string, boolean>;
};
/**
 * `costing` state key (V81): this month's completed orders (by last output), how many have an unfavourable variance
 * above `threshold_pct` % of standard (up to five, largest first), the finished/semi-finished items with an approved BOM
 * but no standard cost in effect today, and drafts awaiting approval.
 */
export type CostingSummary = {
  month: string;
  threshold_pct: Value;
  completed_orders: number;
  without_standard: number;
  unfavourable_orders: number;
  unfavourable: Row[];
  items_without_standard: number;
  drafts: number;
  /** EP-1e: true when the month has more completed orders than the key analyses (500). */
  truncated?: boolean;
};
/** `bakery` state key (V125): tomorrow's bake at the bake warehouse and the open margin alerts (up to five shown). */
export type BakerySummary = {
  tomorrow: {
    date: string;
    calendar: string | null;
    status: 'SUGGESTED' | 'CONFIRMED' | 'BAKED' | 'CANCELLED' | 'NO_WAREHOUSE';
    products: number;
    units: Value;
    ingredients_short: number;
  };
  below_margin: number;
  alerts: Row[];
};
/** `cake_portal` state key (V131): online cake requests by state; the page reads `GET /pos/online-cakes/**`. */
export type CakePortalSummary = {
  enabled: boolean;
  requested: number;
  change_proposed: number;
  awaiting_deposit: number;
  /** Customers who say they transferred the deposit: Finance verifies it against the bank statement. */
  transfers_reported: number;
  oldest_requested: string | null;
};
/** `waste` state key (V128): today's leftovers at the shop, stock expiring this week and the open alerts. */
export type BranchesSummary = {
  simple: boolean;
  list: {
    id: string;
    code: string;
    name: string;
    kind: 'SHOP' | 'CENTRAL' | 'SITE';
    active: boolean;
    is_default: boolean;
    stock_warehouse_id: string | null;
  }[];
  tomorrow: string;
  orders_tomorrow: { status: string; n: Value }[];
  in_transit: Value;
};

export type WholesaleSummary = {
  customers: Value;
  today: string;
  orders: { delivery_date: string; status: string; n: Value; total: Value }[];
};

export type WasteSummary = {
  shop_warehouse_id: string | null;
  /** `due` from the markdown hint time (closing); `overdue` lots whose last day has already passed. */
  leftovers: {
    date: string;
    lots: number;
    overdue: number;
    due: boolean;
    units: Value;
    value: Value;
    recorded: boolean;
  };
  expiring: {
    lots: number;
    value: Value;
    week_lots: number;
    week_value: Value;
    expired_lots: number;
    expired_value: Value;
    top: {
      lot_id: string;
      lot_number: string;
      item_id: string;
      name: string;
      uom: string;
      warehouse_name: string;
      expiry_date: string;
      days_left: number;
      quantity: Value;
      value: Value;
    }[];
  };
  waste_week: { quantity: Value; value: Value };
  markdown_hints: number;
  alerts_open: number;
};
/** `industry_packages` state key (V83): starter-package drafts not yet approved, with up to five examples. */
export type StartPackSummary = {
  firstRun: boolean;
  shop: { type: string; package: string; name: string } | null;
  samples: number;
};

/** V133 `/auth/me` `shop`: the shop start pack's pages and overview cards (null before a shop type is chosen). */
export type ShopProfile = {
  type: string;
  name: string;
  features: string[];
  /** Pages the owner switched off: they leave the navigation (the routes' own role and module rules are unchanged). */
  hiddenPages: string[];
  overviewCards: string[];
};

export type IndustryPackagesSummary = {
  boms: number;
  routings: number;
  applications: number;
  waiting_drafts: number;
  drafts: {
    kind: 'BOM' | 'ROUTING';
    id: string;
    label: string;
    package_name: string;
    package_version: string;
    applied_at: string;
  }[];
};
/**
 * `licence` state key (V36). `readOnly`: business writes are refused (reads and exports always work). `message` is the
 * plain-language sentence for banners; `clockWarning` is sent to administrators only.
 */
export type LicenceSummary = {
  state: 'VALID' | 'GRACE' | 'EXPIRED' | 'EVALUATION' | 'MISSING' | 'INVALID' | 'DEMO';
  readOnly: boolean;
  enforced: boolean;
  endsAt: string | null;
  graceEndsAt: string | null;
  daysLeft: number;
  graceDaysLeft: number;
  evaluationEndsAt: string | null;
  evaluationDaysLeft: number;
  expiringSoon: boolean;
  revoked: boolean;
  message: string;
  clockWarning?: boolean;
};
/**
 * `backups` state key (V35, ADMIN only): the server evaluates the rules (no successful backup within `max_age_hours`,
 * no passed restore drill within `drill_max_age_days`, the latest attempt failed) from the status record the Windows
 * backup scripts write; in the demo workspace it is a labelled sample (`demo`).
 */
export type BackupSummary = {
  configured: boolean;
  demo: boolean;
  last_success_at: string | null;
  last_attempt_at: string | null;
  last_result: string | null;
  last_message: string | null;
  last_drill_at: string | null;
  last_drill_result: string | null;
  last_passed_drill_at: string | null;
  next_backup_at: string | null;
  backup_overdue: boolean;
  drill_overdue: boolean;
  last_failed: boolean;
  max_age_hours: number;
  drill_max_age_days: number;
};
/** `receivables` state key (V26): overdue and open invoices with their open amounts, drafts, deliveries ready to
 * invoice (and their customers), receipts with an unapplied advance and up to five overdue invoices (oldest due first). */
export type ReceivablesSummary = {
  overdue_invoices: number;
  overdue_amount: Value;
  open_invoices: number;
  open_amount: Value;
  drafts: number;
  ready_to_invoice: number;
  ready_customers: number;
  unapplied_receipts: number;
  unapplied_amount: Value;
  overdue: Row[];
};
/** `receivables_settlement` state key (V46): write-offs awaiting approval (all, with their amount, and those the viewer
 * may approve, with up to five of them), draft write-offs, and receipts holding an advance for more than
 * `refundable_after_days` (with up to five of the oldest). */
export type ReceivablesSettlementSummary = {
  write_offs_awaiting_approval: number;
  write_offs_awaiting_amount: Value;
  write_offs_awaiting_my_approval: number;
  write_off_drafts: number;
  refundable_advances: number;
  refundable_amount: Value;
  refundable_after_days: number;
  awaiting: Row[];
  refundable: Row[];
};

/**
 * `workforce` state key (V82): submitted timesheets and pending leave requests (all, and those the viewer may decide,
 * up to five each), and the crew gaps of this ISO week's roster (count and up to five).
 */
export type WorkforceSummary = {
  timesheets_awaiting: number;
  timesheets_awaiting_my_approval: number;
  timesheets: Row[];
  leave_awaiting: number;
  leave_awaiting_my_approval: number;
  leave: Row[];
  week_start: string;
  roster_gaps: number;
  gaps: Record<string, Value>[];
};

/**
 * `dunning` state key (V47): customers due for a new dunning level today (count, amount, up to five, highest level
 * first), active credit holds (and those whose customer has nothing overdue left, up to five), active blocks, open
 * disputes and the last issued run.
 */
/**
 * `pos` state key (V84): open till sessions, those still open from an earlier business date, sessions counted outside
 * the register's threshold and waiting for a manager's review, parked carts, and today's receipts with their total.
 */
export type PosTransferSummary = {
  pending: number;
  pending_amount: Value;
  overdue: number;
  awaiting_my_review: number;
  oldest_business_date: string | null;
};

export type PosSummary = {
  open_sessions: number;
  stale_sessions: number;
  review_sessions: number;
  parked_sales: number;
  receipts_today: number;
  sales_today: Value;
};

export type DunningSummary = {
  as_of: string;
  due_customers: number;
  due_amount: Value;
  due: Record<string, Value>[];
  active_holds: number;
  holds_clearable: number;
  holds: Row[];
  active_blocks: number;
  open_disputes: number;
  last_run: Row | null;
  last_run_date: string | null;
};
/** `payables` state key (V27): supplier payments awaiting approval (all, and those the viewer may approve, with up to
 * five of them), draft payments, and open supplier invoices due in the next seven days and overdue (counts, amounts). */
export type PayablesSummary = {
  awaiting_approval: number;
  awaiting_my_approval: number;
  drafts: number;
  due_soon: number;
  due_soon_amount: Value;
  overdue: number;
  overdue_amount: Value;
  awaiting: Row[];
};
/** `payables_settlement` state key (V48): supplier write-offs awaiting approval (all, and those the viewer may approve,
 * with up to five of them), write-off drafts, and supplier advances still open `old_advance_days` (60) days after their
 * payment (count, amount and the five oldest). */
export type PayablesSettlementSummary = {
  awaiting_approval: number;
  awaiting_my_approval: number;
  drafts: number;
  old_advances: number;
  old_advances_amount: Value;
  old_advance_days: number;
  awaiting: Row[];
  advances: Row[];
};
/**
 * `banking` state key (V80): active bank accounts, those not reconciled for more than `stale_days` (up to five, the
 * oldest first), unmatched statement lines (total and up to five accounts), reconciliations awaiting approval (all, and
 * those the viewer may approve).
 */
export type BankingSummary = {
  accounts: number;
  stale_days: number;
  stale_count: number;
  stale: Row[];
  unmatched_lines: number;
  unmatched: Row[];
  awaiting_approval: number;
  awaiting_my_approval: number;
  awaiting: Row[];
};
/** `accounting` state key (V24): manual journals awaiting approval (all, and those the viewer may approve, with up to
 * five of them), drafts, and active accounts flagged for review. */
export type AccountingSummary = {
  awaiting_approval: number;
  awaiting_my_approval: number;
  drafts: number;
  needs_review: number;
  awaiting: Row[];
};
/** `year_end` state key (V79): overdue fiscal years and closing journals awaiting approval. */
export type YearEndSummary = {
  start_month: number;
  overdue: { key: number; label: string; start: string; end: string; days: number }[];
  awaiting_approval: number;
  awaiting_my_approval: number;
  awaiting: { key: number; label: string; number: string; prepared_at: string; prepared_by_name: string }[];
};
/** `schedule` state key (V13): published run (null when none), late and unscheduled open orders, five latest late orders. */
export type ScheduleSummary = {
  published: Row | null;
  late_orders: number;
  unscheduled_orders: number;
  late: Row[];
  /** V16: changes to orders, operations, maintenance windows and downtime since the published run was created. */
  changes_since_publish?: number;
  /** V16: the newest of those changes (ISO timestamp), or null. */
  last_change_at?: string | null;
};
/** `performance` state key (V15): ratios 0..1; the Performance page reads `GET /performance/**`. */
export type PlantOee = {
  day: string;
  oee: number | null;
  availability: number | null;
  performance: number | null;
  quality: number | null;
  timeCoverage: number | null;
  outputCoverage: number | null;
  utilization: number | null;
  measuredDays: number;
  closedDays: number;
  warningCount: number;
  workCenters: number;
};
/** `recalls` state key (V14). */
export type RecallSummary = { open: number; contained: number; pending_customers: number; active: Row[] };
/** `maintenance` state key (V11): counts plus up to five open breakdowns and overdue preventive plans. */
export type MaintenanceSummary = {
  open_breakdowns: number;
  open_downtime: number;
  overdue_plans: number;
  awaiting_approval: number;
  in_progress: number;
  breakdowns: Row[];
  overdue: Row[];
};
/** One `bomCosts` row: per-unit material cost by level, total, depth and multi-level warnings. */
export type BomCost = {
  id: string;
  bom_id: string;
  unitCost: number;
  singleLevelCost: number;
  levels: { level: number; cost: number }[];
  depth: number;
  missingBoms: string[];
  cycle: boolean;
  truncated: boolean;
  active: boolean;
  source_bom_id: string | null;
  source_revision: string | null;
  semi_finished: number;
};
type Account = {
  id: string;
  name: string;
  email: string;
  /** Set after an administrator password reset (and for new accounts): the app shows the forced change screen. */
  mustChangePassword?: boolean;
  lastLoginAt?: string | null;
  passwordChangedAt?: string | null;
  /** V17 two-step sign-in: the code step of this sign-in is still due (the app shows the code screen). */
  mfaPending?: boolean;
  /** V17: an administrator who must set up two-step sign-in before using the workspace. */
  mfaSetupRequired?: boolean;
  mfaEnabled?: boolean;
  mfaEnabledAt?: string | null;
  mfaRequired?: boolean;
  recoveryCodesLeft?: number;
  /** V129 (MB-2b): the person confirmed their e-mail address (a verification, reset or e-mailed invitation link). */
  emailVerified?: boolean;
};
export type SubscriptionEntitlements = {
  plan: { code: string; name: string };
  modules: string[];
  seatLimit: number | null;
  seatsUsed: number | null;
  trialEndsOn: string | null;
  trialDaysLeft: number | null;
  readOnly: boolean;
  status: 'ACTIVE' | 'SUSPENDED';
};

/** MB-0i security review (M5): the service provider's change to one of this workspace's administrator logins. */
export type ProviderAction = {
  id: string;
  action: string;
  account: string;
  detail: string;
  by: string;
  at: string;
};

export type SubscriptionSummary = SubscriptionEntitlements & {
  attention: { trialEnding: boolean; seatsFull: boolean; providerActions?: number };
  /** The last 7 days' provider changes to administrator logins, newest first (at most 20). */
  providerActions?: ProviderAction[];
};

/** MB-28a: a company (legal entity) of the workspace as `/api/auth/me` describes it. */
export type Company = {
  id: string;
  code: string;
  name: string;
  legal_name?: string | null;
  primary_company?: boolean;
};
/** MB-28a: one of the user's company memberships, with the role held there. */
export type CompanyMembership = Company & { role: string };

export type User = Account & {
  kind?: 'TENANT';
  role: string;
  tenant: Row;
  branding?: WorkspaceAppearance;
  /** V110: the workspace's theme tokens that differ from the defaults (`{}` for today's look). */
  theme?: ThemeTokens;
  publicDemo?: boolean;
  /** MB-28a: the company this session works in, and every active company the user is a member of. */
  company?: Company;
  companies?: CompanyMembership[];
  /** V37: this account uses the warehouse-scoped inventory workspace. */
  warehouseScoped?: boolean;
  entitlements?: SubscriptionEntitlements;
  /** V129 (MB-2a): every active workspace of the person behind this sign-in, the current one marked. */
  workspaces?: { id: string; name: string; role: string; current: boolean }[];
  /** V133: the shop type's pages and overview cards; null or absent before one is chosen. */
  shop?: ShopProfile | null;
};

export type OperatorUser = Account & {
  kind: 'OPERATOR';
  role: 'PLATFORM_OPERATOR';
  tenant: { id: null; name: string; currency: null; demo: boolean };
  /** MB-0i (V114): the address of this sign-in. */
  lastLoginAddress?: string | null;
  /** MB-0i: the completed sign-in before this one, shown so the operator notices one that was not theirs. */
  previousSignIn?: { at: string; address: string | null } | null;
  /** MB-0i: idle (15 minutes) and absolute (8 hours) limits of this operator session. */
  session?: { startedAt: string; expiresAt: string; idleTimeoutMinutes: number; stepUpUntil: string | null };
};

export type Session = User | OperatorUser;

/** V36: window event fired by `request` when the server refused a write because the workspace is read-only. */
export const LICENCE_CHANGED = 'dex:licence-changed';
/**
 * Error thrown by `request`: the server message plus its `code` (e.g. `LICENCE_READ_ONLY`), HTTP status and (EP-1b)
 * the request id the server logged it under.
 */
export type RequestError = Error & {
  code?: string;
  status?: number;
  requestId?: string;
  /** The problem body's extra fields (V99: an `OVERRIDE_REQUIRED` carries `action`, `subject` and `amount`). */
  problem?: Record<string, unknown>;
};
/** Window event fired by `request` when the server signed this session out or requires a password change. */
export const SESSION_CHANGED = 'dex:session-changed';
export const BACKDATING_REQUIRED = 'dex:backdating-required';
let csrf: { token: string; headerName: string } | undefined;
export async function token(signal?: AbortSignal) {
  const res = await fetch('/api/auth/csrf', { credentials: 'same-origin', signal });
  if (!res.ok)
    throw Object.assign(new Error('The server is unavailable. Start the API and try again.'), {
      status: res.status,
    });
  const fresh = await res.json();
  if (typeof fresh?.headerName !== 'string' || typeof fresh?.token !== 'string') {
    throw Object.assign(new Error('The server did not return a session token.'), { status: 502 });
  }
  csrf = fresh;
}
type RequestOptions = {
  signal?: AbortSignal;
  headers?: Record<string, string>;
  serializedBody?: string;
  refreshSessionOnError?: boolean;
  /** False for the few writes that take no `Idempotency-Key` (MB-0i operator step-up and keep-alive). */
  idempotencyKey?: boolean;
};
export async function request<T>(
  url: string,
  body?: unknown,
  key?: string,
  options: RequestOptions = {},
): Promise<T> {
  const write = body !== undefined || options.serializedBody !== undefined;
  // V110: signing out forgets the workspace theme cached for the sign-in page.
  if (url === '/auth/logout') cacheTheme({});
  if (write && !csrf) await token(options.signal);
  const res = await fetch(`/api${url}`, {
    method: write ? 'POST' : 'GET',
    credentials: 'same-origin',
    signal: options.signal,
    headers: !write
      ? options.headers
      : {
          ...options.headers,
          'Content-Type': 'application/json',
          [csrf!.headerName]: csrf!.token,
          ...(options.idempotencyKey === false ? {} : { 'Idempotency-Key': key || newRequestKey() }),
        },
    body: write ? (options.serializedBody ?? JSON.stringify(body)) : undefined,
  });
  if (!res.ok) {
    const err = await res.json().catch(() => ({}));
    // The server ended this session (deactivated account, password changed or reset elsewhere) or wants a new
    // password or the two-step sign-in code first: let the app shell re-check the session instead of showing errors on every request.
    if (
      options.refreshSessionOnError !== false &&
      // MB-0i: a step-up refusal keeps the session; the operator console asks for the password and code instead.
      err.code !== 'STEP_UP_REQUIRED' &&
      ((res.status === 401 && !url.startsWith('/auth/')) ||
        [
          'PASSWORD_CHANGE_REQUIRED',
          'MFA_REQUIRED',
          'MFA_SETUP_REQUIRED',
          'WAREHOUSE_SCOPE_REQUIRED',
          'OPERATOR_FORBIDDEN',
          'OPERATOR_ONLY',
          'SUBSCRIPTION_EXPIRED',
          'MODULE_NOT_ENTITLED',
        ].includes(err.code))
    )
      window.dispatchEvent(new Event(SESSION_CHANGED));
    // V36: a read-only refusal means the licence state changed since /api/state was loaded: refresh the banner.
    if (err.code === 'LICENCE_READ_ONLY') window.dispatchEvent(new Event(LICENCE_CHANGED));
    const requestId =
      (typeof err.requestId === 'string' && err.requestId) || res.headers.get('X-Request-Id') || '';
    const message = err.message || err.detail || `Request failed (${res.status})`;
    // EP-1b: a server fault quotes the start of its request id so the administrator can find it in the log.
    const error: RequestError = new Error(
      res.status >= 500 && requestId ? `${message} (reference ${requestId.slice(0, 8)})` : message,
    );
    error.code = typeof err.code === 'string' ? err.code : undefined;
    error.status = res.status;
    error.problem = err && typeof err === 'object' ? err : undefined;
    if (
      write &&
      res.status === 409 &&
      error.code === 'BACKDATING_APPROVAL_REQUIRED' &&
      typeof window !== 'undefined'
    ) {
      window.dispatchEvent(new CustomEvent(BACKDATING_REQUIRED, { detail: error.problem }));
    }
    error.requestId = requestId || undefined;
    throw error;
  }
  return res.status === 204 ? (undefined as T) : res.json();
}
export async function session(onUnauthorized: () => void, demoSignIn = true): Promise<Session | null> {
  const res = await fetch('/api/auth/me');
  if (res.ok) return res.json();
  if (res.status !== 401) throw new Error('Unable to load your session.');
  onUnauthorized();
  const config = await request<{ demo: boolean; demoPersonas?: boolean }>('/auth/config');
  // `demoSignIn` is false on the sign-in page, which a sign-out opens: the demo then waits for a choice there. Only a
  // demo whose persona switch is open signs in on its own; a link shared with clients always opens the sign-in page.
  if (config.demo && config.demoPersonas && demoSignIn) {
    await token();
    await request('/auth/demo', {});
    await token();
    return request<Session>('/auth/me');
  }
  return null;
}
