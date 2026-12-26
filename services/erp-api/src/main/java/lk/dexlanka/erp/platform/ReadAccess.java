package lk.dexlanka.erp.platform;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * EP-1a: the one table of who may read what. Every {@code GET} endpoint under {@code /api} and every {@code /api/state}
 * section has an explicit role allow-list here, derived from the pages each role can open in the web app
 * ({@code roles} in {@code apps/erp-web/src/app/routes.tsx}; pages without {@code roles} are open to every role) and
 * from the endpoints those pages call. ADMIN reads everything. {@link ReadAccessInterceptor} enforces the endpoint
 * rules for every request and refuses a {@code GET} without a rule (deny by default); {@code StateQuery} omits a section
 * without a rule. Domain services keep their own, sometimes narrower, {@link Actor#allow} checks.
 *
 * <p>Rules are matched in order against the handler's mapping pattern (for example
 * {@code /api/purchases/orders/{id}}); the first matching rule wins, so exceptions come before the general rule of
 * their area. To relax or tighten one role, change its set here; the generated deny-by-default test
 * ({@code ReadAccessDenyByDefaultTest}) fails for a {@code GET} mapping without a rule.
 */
public final class ReadAccess {
    public static final List<String> ROLES = List.of(
            "ADMIN",
            "PLANNER",
            "WAREHOUSE",
            "OPERATOR",
            "QUALITY",
            "SALES",
            "VIEWER",
            "MAINTENANCE",
            "FINANCE",
            "HR",
            "CASHIER");

    /** Every signed-in workspace role, the V84 CASHIER included (sign-in, the workspace shell, item lookups). */
    public static final Set<String> SIGNED_IN = Set.copyOf(ROLES);

    /**
     * Every back-office workspace role (pages without {@code roles} in the web registry). The V84 CASHIER is not one: a
     * cashier opens only the point of sale.
     */
    public static final Set<String> EVERY_ROLE =
            ROLES.stream().filter(r -> !r.equals("CASHIER")).collect(java.util.stream.Collectors.toUnmodifiableSet());

    /** No workspace role (the platform operator console). */
    public static final Set<String> NO_ROLE = Set.of();

    // Pages of the web app with a role list (routes.tsx), ADMIN included.
    public static final Set<String> SALES_PAGE = roles("PLANNER", "SALES", "WAREHOUSE");
    public static final Set<String> PURCHASING_PAGE = roles("PLANNER", "WAREHOUSE");
    public static final Set<String> PLANNING_PAGE = roles("PLANNER", "WAREHOUSE");
    public static final Set<String> BOMS_PAGE = roles("PLANNER");
    public static final Set<String> ROUTINGS_PAGE = roles("PLANNER");
    public static final Set<String> SCHEDULE_PAGE = roles("PLANNER", "OPERATOR", "MAINTENANCE", "VIEWER");
    public static final Set<String> MAINTENANCE_PAGE = roles("PLANNER", "MAINTENANCE", "OPERATOR", "VIEWER");
    public static final Set<String> PERFORMANCE_PAGE = roles("PLANNER", "MAINTENANCE", "QUALITY", "VIEWER");
    public static final Set<String> PRODUCTS_PAGE = roles("PLANNER", "WAREHOUSE");
    public static final Set<String> REPORTS_PAGE = roles("PLANNER", "FINANCE");
    public static final Set<String> ANALYTICS_PAGE = roles("PLANNER");
    public static final Set<String> FORECASTS_PAGE = roles("PLANNER");
    public static final Set<String> ACCOUNTING_PAGE = roles("FINANCE");
    public static final Set<String> RECEIVABLES_PAGE = roles("FINANCE", "SALES");
    public static final Set<String> PAYABLES_PAGE = roles("FINANCE", "PLANNER", "WAREHOUSE");
    /** V81 Standard costs & variances: planners and finance maintain standards, viewers read the variances. */
    public static final Set<String> COSTING_PAGE = roles("FINANCE", "PLANNER", "VIEWER");
    /** V82 Workforce supervisors (every role opens the page for its own time and leave). */
    public static final Set<String> WORKFORCE_SUPERVISORS = roles("HR", "PLANNER");
    /** V84 point of sale: the till (CASHIER, SALES), sessions and receipts (a cashier: own), setup and reports. */
    public static final Set<String> POS_PAGE = roles("SALES", "FINANCE", "CASHIER");
    /** V125 Bake plan: planners and the shop manager (SALES) plan, bake and keep recipes and the calendar. */
    public static final Set<String> BAKE_PLAN_PAGE = roles("PLANNER", "SALES");
    /** V125 Margins: the bake plan roles and finance (recipe costs, margin alerts, what-if). */
    public static final Set<String> MARGINS_PAGE = roles("PLANNER", "SALES", "FINANCE");
    /** V128 Waste and expiry: the shop manager (SALES) records leftovers; planners and finance read waste and expiry. */
    public static final Set<String> WASTE_PAGE = roles("SALES", "PLANNER", "FINANCE");
    /**
     * V132 Branches: the shop manager (SALES) orders from the central bakery and moves stock, planners plan the central
     * bake, the warehouse dispatches and receives, finance reads stock value, margin and waste by branch.
     */
    public static final Set<String> BRANCHES_PAGE = roles("SALES", "PLANNER", "WAREHOUSE", "FINANCE");
    /** V132 Wholesale: the shop sells, the warehouse delivers, finance sets terms, overrides credit and invoices. */
    public static final Set<String> WHOLESALE_PAGE = roles("SALES", "WAREHOUSE", "FINANCE");
    /** Administration tabs other than Organization (every role opens Organization, which reads /api/state only). */
    public static final Set<String> ADMINISTRATION = roles();

    /**
     * EP-1e: the roles that see a customer or supplier picker: the order, invoice and payment pages and QUALITY, who
     * opens recalls (Traceability → Open recall names the supplier).
     */
    public static final Set<String> PARTNER_PICKERS =
            union(SALES_PAGE, PURCHASING_PAGE, RECEIVABLES_PAGE, PAYABLES_PAGE, ACCOUNTING_PAGE, roles("QUALITY"));

    /** Pages by web path, for callers that decide by page (the assistant's guides). */
    public static final Map<String, Set<String>> PAGES = pages();

    /** One rule: the mapping patterns it covers and the roles that may read them. */
    public record Rule(Set<String> roles, List<String> patterns, String reason) {}

    private record Compiled(Rule rule, List<PathPattern> patterns) {}

    /** The endpoint table, in match order. */
    public static final List<Rule> RULES = List.of(
            // Sign-in and the session (also answered for signed-out clients; SecurityConfig decides who may call).
            rule(SIGNED_IN, "sign-in and session", "/api/health", "/api/auth/**"),
            // MB-14a: the liveness/readiness probes (also signed out) and the build shown in the profile dialog.
            rule(SIGNED_IN, "health probes and build version", "/api/health/live", "/api/health/ready", "/api/version"),
            // The platform operator console never serves workspace users (EntitlementInterceptor answers
            // OPERATOR_ONLY).
            rule(NO_ROLE, "operator console", "/api/operator/**"),
            // The workspace shell on every page.
            rule(SIGNED_IN, "workspace shell", "/api/state", "/api/approval-policies"),
            // Ask ERP: the back-office roles (V84: not the till-only CASHIER).
            rule(EVERY_ROLE, "Ask ERP", "/api/assistant/**"),
            // V84 point of sale: the till for the roles that sell; sessions, receipts and returns for every POS role
            // (a CASHIER: their own, enforced in PosQuery); setup lists and reports for the back office.
            rule(
                    roles("SALES", "CASHIER"),
                    "Point of sale → Till",
                    "/api/pos/till",
                    "/api/pos/catalog",
                    "/api/pos/scan",
                    "/api/pos/approvers",
                    "/api/pos/lookup",
                    "/api/pos/pickups",
                    "/api/pos/pickups/*",
                    "/api/pos/customers",
                    "/api/pos/insights/*",
                    "/api/pos/bank-transfer-methods",
                    // V123: the till's offline pack (its own shift, the device's receipt block).
                    "/api/pos/offline/pack",
                    // V127: the LankaQR code of a payment (cashier: own shift).
                    "/api/pos/lankaqr"),
            rule(
                    POS_PAGE,
                    "Point of sale → Sessions, Receipts (cashier: own)",
                    "/api/pos/sessions",
                    "/api/pos/sessions/*",
                    "/api/pos/sessions/*/activity",
                    "/api/pos/sales",
                    "/api/pos/sales/*",
                    // V124: the receipt's SMS/WhatsApp messages and the channels the till may offer
                    "/api/pos/sales/*/receipt-messages",
                    "/api/pos/returns",
                    "/api/pos/returns/*",
                    "/api/pos/export/sales",
                    // V116: the couriers and the cash they hold, for the till's remittance form.
                    "/api/pos/cod-couriers",
                    "/api/pos/cod-collections",
                    // V118: bank transfers awaiting verification (cashier: own tenders, enforced in PosTransferQuery)
                    "/api/pos/bank-transfers",
                    "/api/pos/bank-transfers/*"),
            // V131: online cake orders: settings and requests for the shop manager, Finance verifies transfers.
            rule(roles("SALES", "FINANCE"), "Point of sale → Online cakes (V131)", "/api/pos/online-cakes/**"),
            rule(roles("SALES", "FINANCE"), "Point of sale → setup and reports", "/api/pos/**"),
            // V127 payments: settings (Administration; FINANCE reads them), the payments log for the roles that send
            // payment links and reconcile them, and payouts for FINANCE.
            rule(union(ADMINISTRATION, ACCOUNTING_PAGE), "Administration → Payments (V127)", "/api/payments/settings"),
            rule(ACCOUNTING_PAGE, "Point of sale → Online payments → Payouts (V127)", "/api/payments/payouts"),
            rule(
                    roles("SALES", "FINANCE"),
                    "Point of sale → Online payments (V127)",
                    "/api/payments/intents",
                    "/api/payments/intents/*"),
            // Administration (ADMIN) and the accounting periods FINANCE closes from Accounting.
            rule(union(ADMINISTRATION, ACCOUNTING_PAGE), "Accounting → Periods", "/api/admin/periods"),
            rule(ADMINISTRATION, "Administration → Industry packages (V83)", "/api/admin/industry-packages/**"),
            rule(ADMINISTRATION, "Administration → Shop type (V133)", "/api/admin/start-pack/**"),
            rule(ADMINISTRATION, "Administration", "/api/admin/**", "/api/licence"),
            rule(ACCOUNTING_PAGE, "Accounting → Year-end (V79)", "/api/accounting/year-end/**"),
            rule(ACCOUNTING_PAGE, "Accounting", "/api/accounting/**"),
            rule(ACCOUNTING_PAGE, "Accounting → Bank reconciliation (V80)", "/api/banking/**"),
            // MB-27h: the backdating window and its approval requests, for the roles that post dated documents
            // (FINANCE on Accounting, Receivables and Payables; SALES managers reviewing POS sessions).
            rule(roles("FINANCE", "SALES"), "Backdating approvals (MB-27h)", "/api/backdating/**"),
            // Taxes: profiles and estimates on the order pages, statutory reports for FINANCE.
            rule(PAYABLES_PAGE, "Payables → payment withholding", "/api/tax/withholding/payments/*"),
            rule(
                    union(PAYABLES_PAGE, PRODUCTS_PAGE, PURCHASING_PAGE, RECEIVABLES_PAGE, SALES_PAGE, ACCOUNTING_PAGE),
                    "tax codes on order, invoice and item pages",
                    "/api/tax/codes",
                    "/api/tax/settings"),
            rule(
                    union(PRODUCTS_PAGE, PURCHASING_PAGE, SALES_PAGE),
                    "tax profiles of items and partners",
                    "/api/tax/items/*",
                    "/api/tax/partners/*"),
            rule(SALES_PAGE, "Sales → tax estimate", "/api/tax/estimates/sales-orders/*"),
            rule(PURCHASING_PAGE, "Purchasing → tax estimate", "/api/tax/estimates/purchase-orders/*"),
            rule(ACCOUNTING_PAGE, "Accounting → Taxes", "/api/tax/**"),
            // Receivables, refunds and write-offs (FINANCE), collections.
            rule(
                    ACCOUNTING_PAGE,
                    "Receivables → Refunds, Write-offs; Collections → Due now",
                    "/api/receivables/refunds",
                    "/api/receivables/refunds/**",
                    "/api/receivables/write-offs",
                    "/api/receivables/write-offs/**",
                    "/api/dunning/preview"),
            rule(RECEIVABLES_PAGE, "Receivables", "/api/receivables/**", "/api/dunning/**"),
            rule(PAYABLES_PAGE, "Payables", "/api/payables/**"),
            // Purchasing; Payables opens one purchase order to match a supplier invoice.
            rule(union(PURCHASING_PAGE, PAYABLES_PAGE), "Payables → match invoice", "/api/purchases/orders/*"),
            rule(PURCHASING_PAGE, "Purchasing", "/api/purchases/**"),
            // EP-1c credit control: the customer's credit panel is in the Receivables statement drawer; the policy
            // card is in Administration → Approval policies.
            rule(RECEIVABLES_PAGE, "Receivables → statement credit panel", "/api/sales/credit/customers/*"),
            rule(ADMINISTRATION, "Administration → Approval policies (credit)", "/api/sales/credit-policy"),
            rule(SALES_PAGE, "Sales orders", "/api/sales/**"),
            rule(union(SALES_PAGE, PURCHASING_PAGE), "partner directory", "/api/partners", "/api/partners/*"),
            // V124: a customer's message opt-outs and language (SALES, ADMIN; enforced in NotificationQuery too).
            rule(roles("SALES"), "Partners → customer messages", "/api/partners/*/messaging"),
            // EP-1e picker search. Partners: the customer and supplier pickers of Sales, Purchasing, Receivables
            // (Collections included), Payables and Accounting, and Traceability → Open recall (QUALITY opens recalls).
            // Items: item pickers and filters on pages every role opens (Inventory ledger, Quality, Traceability).
            rule(
                    PARTNER_PICKERS,
                    "partner pickers on order, invoice, payment and recall forms",
                    "/api/lookups/partners"),
            rule(
                    SIGNED_IN,
                    "item pickers and filters (Inventory, Quality, order and BOM editors, the till)",
                    "/api/lookups/items"),
            // Products; order editors convert units, Inventory and Quality filter by category.
            rule(
                    union(PRODUCTS_PAGE, PURCHASING_PAGE, SALES_PAGE),
                    "unit conversion in order editors",
                    "/api/items/*/units",
                    "/api/items/*/convert"),
            // MB-6g: product photos show on Products & materials and on the till's product tiles.
            rule(SIGNED_IN, "product photos (Products & materials, the till)", "/api/items/*/image"),
            rule(EVERY_ROLE, "Inventory → Counts, Quality → Plans", "/api/item-categories"),
            rule(
                    union(PRODUCTS_PAGE, FORECASTS_PAGE),
                    "Products & materials, Demand forecasts",
                    "/api/items",
                    "/api/items/**",
                    "/api/units",
                    "/api/item-templates",
                    "/api/item-templates/**"),
            rule(PLANNING_PAGE, "Material planning", "/api/planning/**"),
            rule(BOMS_PAGE, "Bills of materials", "/api/boms/**"),
            rule(EVERY_ROLE, "the signed-in user's own skills", "/api/skills/mine"),
            rule(
                    ROUTINGS_PAGE,
                    "Routings & shifts",
                    "/api/routings",
                    "/api/routings/**",
                    "/api/calendars",
                    "/api/calendars/**",
                    "/api/skills",
                    "/api/skills/**"),
            // Production: Manufacturing orders, the order drawer and the Shop floor are open to every role.
            rule(EVERY_ROLE, "Manufacturing orders, Shop floor", "/api/manufacturing/**", "/api/operations/**"),
            rule(
                    roles("PLANNER"),
                    "Production schedule (planner tools)",
                    "/api/schedule/runs",
                    "/api/schedule/runs/*/compare",
                    "/api/schedule/pins"),
            rule(
                    EVERY_ROLE,
                    "Shop floor next operations, order drawer projection",
                    "/api/schedule/next",
                    "/api/schedule/orders/*"),
            rule(SCHEDULE_PAGE, "Production schedule", "/api/schedule", "/api/schedule/**"),
            rule(EVERY_ROLE, "Overview and Work centers OEE", "/api/performance/oee"),
            rule(PERFORMANCE_PAGE, "Performance (OEE)", "/api/performance/**"),
            rule(roles("PLANNER", "WAREHOUSE"), "Inventory → Warehouses valuation", "/api/inventory/valuation"),
            rule(EVERY_ROLE, "Inventory", "/api/inventory/**"),
            // V112 (MB-6b) serial numbers and warranty: the back office and the till (IMEI pickers, warranty desk).
            rule(
                    roles("PLANNER", "WAREHOUSE", "QUALITY", "SALES", "VIEWER", "FINANCE", "CASHIER"),
                    "Serial numbers and warranty",
                    "/api/serials/**"),
            rule(
                    EVERY_ROLE,
                    "Quality control, Traceability & recalls",
                    "/api/quality/**",
                    "/api/recalls",
                    "/api/recalls/**",
                    "/api/traceability/**"),
            // Work centers (every role) show machines, their work orders and telemetry; the rest is Maintenance.
            rule(
                    EVERY_ROLE,
                    "Work centers",
                    "/api/maintenance/machines",
                    "/api/maintenance/machines/**",
                    "/api/maintenance/work-orders/*",
                    "/api/telemetry/observations"),
            rule(MAINTENANCE_PAGE, "Maintenance", "/api/maintenance/**"),
            rule(REPORTS_PAGE, "Costs & reports", "/api/reports/**"),
            // V81: the Costing page; the manufacturing order drawer's variance section shows for the same roles.
            rule(COSTING_PAGE, "Standard costs & variances", "/api/costing/**"),
            // V125: the Margins page reads recipes and settings (category targets) too; the rest is the Bake plan page.
            rule(
                    MARGINS_PAGE,
                    "Margins (V125)",
                    "/api/bakery/margins",
                    "/api/bakery/margins/**",
                    "/api/bakery/recipes",
                    "/api/bakery/settings"),
            rule(BAKE_PLAN_PAGE, "Bake plan (V125)", "/api/bakery/**"),
            // V128: leftovers and markdown hints are the shop manager's; the services refuse planners and finance
            // there.
            rule(WASTE_PAGE, "Waste and expiry (V128)", "/api/waste/**"),
            // V132: journal lines by branch, department and cost centre are finance's.
            rule(ACCOUNTING_PAGE, "Branches → Departments and cost centres (V132)", "/api/branches/dimensions"),
            rule(BRANCHES_PAGE, "Branches (V132)", "/api/branches/**"),
            rule(WHOLESALE_PAGE, "Wholesale (V132)", "/api/wholesale/**"),
            // V82 Workforce: every role opens the page for its own time and leave (the services limit other
            // employees' records to supervisors and HR); these tabs are gated by role on the page and in the services.
            rule(
                    WORKFORCE_SUPERVISORS,
                    "Workforce → Timesheets (supervisors)",
                    "/api/workforce/timesheets",
                    "/api/workforce/timesheets/awaiting"),
            rule(roles("HR"), "Workforce → Employees (link a user account)", "/api/workforce/linkable-users"),
            rule(
                    roles("FINANCE"),
                    "Workforce → Labour rates, Labour cost",
                    "/api/workforce/rates",
                    "/api/workforce/labour-cost"),
            rule(
                    roles("HR", "FINANCE"),
                    "Workforce → Payroll preparation",
                    "/api/workforce/payroll",
                    "/api/workforce/payroll/export"),
            rule(EVERY_ROLE, "Workforce (own time and leave, rosters, employee directory)", "/api/workforce/**"),
            rule(ANALYTICS_PAGE, "Operations analytics", "/api/analytics/**"),
            rule(FORECASTS_PAGE, "Demand forecasts", "/api/forecasting/**"));

    /**
     * The {@code /api/state} sections by key. A section without an entry is omitted for every role. Sections a page
     * types as a required array get an empty array instead ({@link #STATE_PLACEHOLDERS}).
     */
    public static final Map<String, Set<String>> STATE = Map.ofEntries(
            Map.entry("company", SIGNED_IN),
            Map.entry("factories", EVERY_ROLE),
            Map.entry("warehouses", EVERY_ROLE),
            Map.entry("partners", EVERY_ROLE), // Traceability → open recall, order and invoice editors
            Map.entry("machines", EVERY_ROLE),
            Map.entry("items", EVERY_ROLE),
            Map.entry("orders", EVERY_ROLE),
            Map.entry("boms", BOMS_PAGE), // and the planner's "create manufacturing order" forms
            Map.entry("bomLines", BOMS_PAGE),
            Map.entry("bomCosts", BOMS_PAGE),
            Map.entry("salesLines", roles("PLANNER")), // "create manufacturing order" for a sales line
            Map.entry("sales", SALES_PAGE),
            Map.entry("purchases", PURCHASING_PAGE),
            Map.entry("mrp", PLANNING_PAGE), // also the Purchasing page's shortages
            Map.entry("lots", EVERY_ROLE),
            Map.entry("inspections", EVERY_ROLE),
            Map.entry("trend", EVERY_ROLE),
            Map.entry("metrics", EVERY_ROLE),
            Map.entry("sync", SIGNED_IN),
            Map.entry("financial", REPORTS_PAGE),
            Map.entry("maintenance", EVERY_ROLE),
            Map.entry("qualityAlerts", EVERY_ROLE),
            Map.entry("schedule", EVERY_ROLE),
            Map.entry("recalls", EVERY_ROLE),
            Map.entry("performance", EVERY_ROLE),
            Map.entry("backups", ADMINISTRATION),
            Map.entry("licence", SIGNED_IN),
            Map.entry("site_access", ADMINISTRATION),
            Map.entry("accounting", ACCOUNTING_PAGE),
            Map.entry("receivables", RECEIVABLES_PAGE),
            Map.entry("payables", ACCOUNTING_PAGE),
            Map.entry("period_close", ACCOUNTING_PAGE),
            Map.entry("tax_compliance", ACCOUNTING_PAGE),
            Map.entry("subscription", ADMINISTRATION),
            Map.entry("receivables_settlement", ACCOUNTING_PAGE),
            Map.entry("dunning", ACCOUNTING_PAGE),
            Map.entry("payables_settlement", ACCOUNTING_PAGE),
            Map.entry("year_end", ACCOUNTING_PAGE),
            Map.entry("banking", ACCOUNTING_PAGE),
            Map.entry("reconciliation", ACCOUNTING_PAGE), // MB-27f: the latest closed day's reconciliation
            Map.entry("costing", COSTING_PAGE),
            Map.entry("workforce", WORKFORCE_SUPERVISORS),
            // Administration → Industry packages applies; planners review the BOM and routing drafts it creates.
            Map.entry("industry_packages", roles("PLANNER")),
            // V133: the first-run "Choose your shop type" step and the active sample products, for the owner.
            Map.entry("start_pack", ADMINISTRATION),
            Map.entry("pos", roles("SALES", "FINANCE")),
            Map.entry("pos_transfers", roles("SALES", "FINANCE")), // V118: transfers awaiting verification
            Map.entry("shop_servers", roles("SALES", "FINANCE")), // V126: shop server status for the owner
            Map.entry("cake_portal", roles("SALES", "FINANCE")), // V131: online cake requests awaiting the shop
            Map.entry("backdating", roles("FINANCE", "SALES")),
            // V111 (MB-6d): reorder attention for the purchasing and inventory roles.
            Map.entry("replenishment", PURCHASING_PAGE),
            Map.entry("serials", roles("WAREHOUSE", "QUALITY", "SALES")),
            // V125: tomorrow's bake and the products below their margin target.
            Map.entry("bakery", MARGINS_PAGE),
            // V128: today's leftovers, stock expiring this week, the week's waste and markdown hints.
            Map.entry("waste", WASTE_PAGE),
            // V132: the branches the user sees, tomorrow's branch orders and transfers in transit.
            Map.entry("branches", BRANCHES_PAGE),
            // V132: wholesale customers and today's and tomorrow's wholesale orders.
            Map.entry("wholesale", WHOLESALE_PAGE));

    /** Hidden sections that the web app types as required arrays: an empty array keeps shared pages working. */
    public static final Set<String> STATE_PLACEHOLDERS = Set.of("sales", "purchases", "mrp", "boms", "bomLines");

    private static final List<Compiled> COMPILED = compile();

    private ReadAccess() {}

    /** The rule for a handler mapping pattern (or request path), if any. */
    public static Optional<Rule> rule(String pattern) {
        var path = PathContainer.parsePath(pattern);
        for (var c : COMPILED) {
            if (c.patterns().stream().anyMatch(p -> p.matches(path))) return Optional.of(c.rule());
        }
        return Optional.empty();
    }

    /** Whether {@code role} may read the endpoint with this mapping pattern (false when no rule covers it). */
    public static boolean allows(String role, String pattern) {
        return rule(pattern).map(r -> r.roles().contains(role)).orElse(false);
    }

    /** Whether {@code role} receives the {@code /api/state} section {@code key} (false when no rule covers it). */
    public static boolean stateAllows(String role, String key) {
        var roles = STATE.get(key);
        return roles != null && roles.contains(role);
    }

    /** Whether {@code role} sees the web page {@code path} in its navigation. */
    public static boolean canOpen(String role, String path) {
        return PAGES.getOrDefault(path, EVERY_ROLE).contains(role);
    }

    private static Map<String, Set<String>> pages() {
        var pages = new LinkedHashMap<String, Set<String>>();
        pages.put("/sales", SALES_PAGE);
        pages.put("/purchasing", PURCHASING_PAGE);
        pages.put("/planning", PLANNING_PAGE);
        pages.put("/boms", BOMS_PAGE);
        pages.put("/routings", ROUTINGS_PAGE);
        pages.put("/schedule", SCHEDULE_PAGE);
        pages.put("/maintenance", MAINTENANCE_PAGE);
        pages.put("/performance", PERFORMANCE_PAGE);
        pages.put("/products", PRODUCTS_PAGE);
        pages.put("/reports", REPORTS_PAGE);
        pages.put("/analytics", ANALYTICS_PAGE);
        pages.put("/forecasts", FORECASTS_PAGE);
        pages.put("/accounting", ACCOUNTING_PAGE);
        pages.put("/receivables", RECEIVABLES_PAGE);
        pages.put("/payables", PAYABLES_PAGE);
        pages.put("/costing", COSTING_PAGE);
        pages.put("/pos", POS_PAGE);
        pages.put("/bake-plan", BAKE_PLAN_PAGE);
        pages.put("/margins", MARGINS_PAGE);
        pages.put("/waste", WASTE_PAGE);
        pages.put("/branches", BRANCHES_PAGE);
        pages.put("/wholesale", WHOLESALE_PAGE);
        return Map.copyOf(pages);
    }

    private static List<Compiled> compile() {
        var parser = new PathPatternParser();
        var out = new ArrayList<Compiled>();
        for (var r : RULES)
            out.add(new Compiled(r, r.patterns().stream().map(parser::parse).toList()));
        return List.copyOf(out);
    }

    private static Rule rule(Set<String> roles, String reason, String... patterns) {
        return new Rule(roles, List.of(patterns), reason);
    }

    /** {@code roles} plus ADMIN, who reads everything. */
    private static Set<String> roles(String... roles) {
        var all = new LinkedHashSet<String>();
        all.add("ADMIN");
        all.addAll(Arrays.asList(roles));
        return Set.copyOf(all);
    }

    @SafeVarargs
    private static Set<String> union(Set<String>... sets) {
        var all = new LinkedHashSet<String>();
        for (var set : sets) all.addAll(set);
        return Set.copyOf(all);
    }
}
