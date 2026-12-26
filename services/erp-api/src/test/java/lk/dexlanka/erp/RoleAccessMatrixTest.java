package lk.dexlanka.erp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;

/**
 * V16 role access matrix (V24 adds the FINANCE role and the Accounting page; V26 the Receivables page for ADMIN,
 * FINANCE and SALES; V27 the Payables page for ADMIN, FINANCE, PLANNER and WAREHOUSE, V48 its settlement tabs; V37 the site access directory and
 * V41 the statutory tax sections; V42 keeps the operator console closed to every workspace role; V47 adds the dunning reads of Receivables → Collections; V80 the bank reconciliation reads of Accounting; V82 the HR role and the Workforce page for every role, its
 * tabs gated by role). For each workspace role, every page listed in that role's navigation (mirroring {@code
 * roles} in {@code apps/erp-web/src/app/routes.tsx}; keep both in sync) is opened the way the web app opens it: the read
 * endpoints the page calls on load (and its tabs) must answer for that role, never 403. Endpoints a page only calls for
 * some roles (valuation, skill matrix, schedule run list, administration) are listed with those roles, as the page
 * gates them. The table is documented in {@code docs/FEATURES.md} (Role access matrix).
 */
class RoleAccessMatrixTest extends RoutingTestBase {
    static final List<String> ROLES = List.of(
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

    /** V84: the CASHIER sees only the point of sale; pages without a role list are for the other roles. */
    static boolean sees(Page page, String role) {
        return page.roles() == null ? !role.equals("CASHIER") : page.roles().contains(role);
    }

    /** A read the page makes; {@code roles} = only for these roles (null = every role that sees the page). */
    record Read(String path, Set<String> roles) {
        static Read all(String path) {
            return new Read(path, null);
        }

        static Read only(String path, String... roles) {
            return new Read(path, Set.of(roles));
        }
    }

    /** A navigation page: who sees it (null = everyone) and what it reads. */
    record Page(String path, Set<String> roles, Function<Fixture, List<Read>> reads) {}

    record Fixture(String machine, String run, String bom, String product, String from, String to) {
        /** Monday of the current ISO week (rosters and timesheets are weekly). */
        String monday() {
            var d = LocalDate.parse(from).plusDays(6);
            return d.minusDays(d.getDayOfWeek().getValue() - 1).toString();
        }
    }

    static final List<Page> PAGES = List.of(
            new Page("/", null, f -> List.of(Read.all("/api/state?days=14"), Read.all("/api/approval-policies"))),
            new Page(
                    "/sales",
                    Set.of("ADMIN", "PLANNER", "SALES", "WAREHOUSE"),
                    f -> List.of(Read.all("/api/sales/orders?status=open&limit=25"), Read.all("/api/partners"))),
            new Page(
                    "/inventory",
                    null,
                    f -> List.of(
                            Read.all("/api/inventory/lots"),
                            Read.all("/api/inventory/ledger"),
                            Read.all("/api/inventory/adjustments?status=APPROVAL_REQUIRED&limit=50"),
                            Read.all("/api/inventory/transfers"),
                            Read.all("/api/inventory/counts?status=OPEN&limit=50"),
                            Read.all("/api/inventory/warehouses"),
                            Read.all("/api/inventory/settings"),
                            Read.only("/api/inventory/valuation", "ADMIN", "PLANNER", "WAREHOUSE"))),
            new Page(
                    "/purchasing",
                    Set.of("ADMIN", "PLANNER", "WAREHOUSE"),
                    f -> List.of(
                            Read.all("/api/purchases/orders?status=open&limit=25"),
                            Read.all("/api/purchases/receipts"),
                            Read.all("/api/purchases/invoices"),
                            Read.all("/api/purchases/returns"))),
            new Page("/manufacturing", null, f -> List.of(Read.all("/api/manufacturing/orders?status=active"))),
            new Page("/planning", Set.of("ADMIN", "PLANNER", "WAREHOUSE"), f -> List.of(Read.all("/api/planning/mrp"))),
            new Page(
                    "/boms",
                    Set.of("ADMIN", "PLANNER"),
                    f -> List.of(
                            Read.all("/api/boms/" + f.bom() + "/explosion?quantity=1"),
                            Read.all("/api/boms/" + f.bom() + "/cost"))),
            new Page(
                    "/routings",
                    Set.of("ADMIN", "PLANNER"),
                    f -> List.of(
                            Read.all("/api/routings"),
                            Read.all("/api/calendars"),
                            Read.all("/api/calendars/available-minutes?from=" + f.from() + "&to=" + f.to()),
                            Read.all("/api/skills"),
                            Read.all("/api/skills/users"))),
            new Page(
                    "/schedule",
                    Set.of("ADMIN", "PLANNER", "OPERATOR", "MAINTENANCE", "VIEWER"),
                    f -> List.of(
                            Read.all("/api/schedule"),
                            Read.only("/api/schedule/runs?limit=20", "ADMIN", "PLANNER"),
                            Read.all("/api/schedule/runs/" + f.run()),
                            Read.all("/api/schedule/runs/" + f.run() + "/gantt?from=" + f.from() + "&to=" + f.to()),
                            Read.all(
                                    "/api/schedule/runs/" + f.run() + "/capacity?from=" + f.from() + "&to=" + f.to()))),
            new Page(
                    "/shopfloor",
                    null,
                    f -> List.of(
                            Read.all("/api/operations/work-centers"),
                            Read.all("/api/operations/queue?machineId=" + f.machine()),
                            Read.all("/api/schedule/next?machineId=" + f.machine() + "&limit=6"),
                            Read.all("/api/manufacturing/orders?status=floor&routing=none"))),
            new Page(
                    "/quality",
                    null,
                    f -> List.of(
                            Read.all("/api/quality/inspections"),
                            Read.all("/api/quality/summary"),
                            Read.all("/api/quality/people"),
                            Read.all("/api/quality/ncrs"),
                            Read.all("/api/quality/rework"),
                            Read.all("/api/quality/capas"),
                            Read.all("/api/quality/plans"),
                            Read.all("/api/quality/defect-codes"))),
            new Page(
                    "/traceability",
                    null,
                    f -> List.of(Read.all("/api/recalls"), Read.all("/api/traceability/search?q=BOT"))),
            new Page(
                    "/machines",
                    null,
                    f -> List.of(
                            Read.all("/api/maintenance/machines"),
                            Read.all("/api/maintenance/machines/" + f.machine()),
                            Read.all("/api/performance/oee?from=" + f.from() + "&to=" + f.to() + "&machine="
                                    + f.machine() + "&bucket=day"),
                            // V34: the drawer's telemetry history is one work center's observations, for every role.
                            Read.all("/api/telemetry/observations?machineId=" + f.machine() + "&limit=10"))),
            new Page(
                    "/maintenance",
                    Set.of("ADMIN", "PLANNER", "MAINTENANCE", "OPERATOR", "VIEWER"),
                    f -> List.of(
                            Read.all("/api/maintenance/work-orders?status=OPEN"),
                            Read.all("/api/maintenance/plans"),
                            Read.all("/api/maintenance/downtime"),
                            Read.all("/api/maintenance/metrics"),
                            Read.all("/api/maintenance/machines"),
                            Read.all("/api/maintenance/technicians"),
                            Read.all("/api/maintenance/spare-parts"),
                            Read.all("/api/maintenance/settings"))),
            new Page(
                    "/performance",
                    Set.of("ADMIN", "PLANNER", "MAINTENANCE", "QUALITY", "VIEWER"),
                    f -> List.of(
                            Read.all("/api/performance/oee?from=" + f.from() + "&to=" + f.to() + "&bucket=day"),
                            Read.all("/api/performance/losses?from=" + f.from() + "&to=" + f.to()))),
            new Page(
                    "/products",
                    Set.of("ADMIN", "PLANNER", "WAREHOUSE"),
                    f -> List.of(
                            Read.all("/api/items"),
                            Read.all("/api/units"),
                            Read.all("/api/item-categories"),
                            Read.all("/api/item-templates"),
                            // V122: Products search falls back to a unit's own code.
                            Read.all("/api/serials/lookup?serial=2900000000001"))),
            new Page(
                    "/reports",
                    Set.of("ADMIN", "PLANNER", "FINANCE"),
                    f -> List.of(Read.all("/api/reports/costs"), Read.all("/api/reports/journal"))),
            new Page(
                    "/costing",
                    Set.of("ADMIN", "PLANNER", "FINANCE", "VIEWER"),
                    f -> List.of(
                            Read.all("/api/costing/standards?limit=25"),
                            Read.all("/api/costing/items?coverage=missing&limit=50"),
                            Read.all("/api/costing/work-centers"),
                            Read.all("/api/costing/variances/rollup?groupBy=month"),
                            Read.all("/api/costing/variances/rollup?groupBy=type"),
                            Read.all("/api/costing/variances/orders?limit=25"))),
            new Page("/analytics", Set.of("ADMIN", "PLANNER"), f -> List.of(Read.all("/api/analytics/operations"))),
            new Page(
                    "/forecasts",
                    Set.of("ADMIN", "PLANNER"),
                    f -> List.of(
                            Read.all("/api/items?type=FINISHED_GOOD"),
                            Read.all("/api/forecasting/items/" + f.product()))),
            new Page(
                    "/accounting",
                    Set.of("ADMIN", "FINANCE"),
                    f -> List.of(
                            Read.all("/api/accounting/accounts"),
                            Read.all("/api/accounting/journals?status=SUBMITTED&limit=25"),
                            Read.all("/api/accounting/policy"),
                            Read.all("/api/accounting/trial-balance"),
                            Read.all("/api/approval-policies"),
                            Read.all("/api/admin/periods"),
                            // V41: Accounting → Taxes → Regime versions, Withholding and Statutory schedules.
                            Read.all("/api/tax/regimes"),
                            Read.all("/api/tax/withholding/partners"),
                            Read.all("/api/tax/withholding/certificates"),
                            Read.all("/api/tax/schedules/wht?from=" + f.from() + "&to=" + f.to()),
                            // V79: Accounting → Year-end (fiscal years, close checklist, closing-journal preview,
                            // annual statements, cash-flow categories).
                            Read.all("/api/accounting/year-end/years"),
                            Read.all("/api/accounting/year-end/years/2025"),
                            Read.all("/api/accounting/year-end/years/2025/preview"),
                            Read.all("/api/accounting/year-end/years/2025/statements"),
                            Read.all("/api/accounting/year-end/cash-flow-categories"),
                            // V80: Accounting → Bank reconciliation.
                            Read.all("/api/banking/accounts"),
                            Read.all("/api/banking/eligible-accounts"),
                            // MB-27f: Accounting → Reconciliation (the day's report and the recent days).
                            Read.all("/api/accounting/reconciliation/daily"),
                            Read.all("/api/accounting/reconciliation/days"))),
            new Page(
                    "/receivables",
                    Set.of("ADMIN", "FINANCE", "SALES"),
                    f -> List.of(
                            Read.all("/api/receivables/invoices?status=all&limit=25"),
                            Read.all("/api/receivables/uninvoiced"),
                            Read.all("/api/receivables/credit-notes?kind=all&limit=25"),
                            Read.all("/api/receivables/receipts?status=all&limit=25"),
                            Read.all("/api/receivables/customers?limit=100"),
                            Read.only("/api/accounting/accounts", "ADMIN", "FINANCE"),
                            // V46: Refunds and Write-offs tabs, FINANCE and ADMIN only.
                            Read.only("/api/receivables/refunds?status=all&limit=25", "ADMIN", "FINANCE"),
                            Read.only("/api/receivables/write-offs?status=all&limit=25", "ADMIN", "FINANCE"),
                            Read.only("/api/receivables/write-offs/policy", "ADMIN", "FINANCE"),
                            // V47: Receivables → Collections (dunning); the run preview is for FINANCE and ADMIN.
                            Read.all("/api/dunning/levels"),
                            Read.all("/api/dunning/runs?limit=25"),
                            Read.all("/api/dunning/holds"),
                            Read.all("/api/dunning/blocks"),
                            Read.all("/api/dunning/disputes"),
                            Read.only("/api/dunning/preview", "ADMIN", "FINANCE"))),
            // V84: Point of sale. The till for the roles that sell; sessions, receipts and returns for every POS role
            // (a cashier: their own); setup and reports for the back office. The cashier's shell loads /api/state.
            new Page(
                    "/pos",
                    Set.of("ADMIN", "SALES", "FINANCE", "CASHIER"),
                    f -> List.of(
                            Read.all("/api/state?days=14"),
                            Read.only("/api/pos/till", "ADMIN", "SALES", "CASHIER"),
                            Read.all("/api/pos/sessions?status=all&limit=25"),
                            Read.all("/api/pos/sales?status=all&limit=25"),
                            Read.all("/api/pos/returns?limit=25"),
                            Read.all("/api/lookups/items?q=bo"),
                            Read.only("/api/pos/registers", "ADMIN", "SALES", "FINANCE"),
                            Read.only("/api/pos/payment-methods", "ADMIN", "SALES", "FINANCE"),
                            Read.only("/api/pos/prices?limit=50", "ADMIN", "SALES", "FINANCE"),
                            Read.only("/api/pos/quick-keys", "ADMIN", "SALES", "FINANCE"),
                            Read.only(
                                    "/api/pos/reports/summary?from=" + f.from() + "&to=" + f.to(),
                                    "ADMIN",
                                    "SALES",
                                    "FINANCE"),
                            Read.only("/api/tax/codes", "ADMIN", "SALES", "FINANCE"),
                            // V131: Online cakes (the order page's settings, cakes and requests).
                            Read.only("/api/pos/online-cakes/settings", "ADMIN", "SALES", "FINANCE"),
                            Read.only("/api/pos/online-cakes/products", "ADMIN", "SALES", "FINANCE"),
                            Read.only("/api/pos/online-cakes/requests", "ADMIN", "SALES", "FINANCE"))),
            // V125: the bakery's daily bake plan (planners and the shop manager) and recipe margins (also finance).
            new Page(
                    "/bake-plan",
                    Set.of("ADMIN", "PLANNER", "SALES"),
                    f -> List.of(
                            Read.all("/api/bakery/plan"),
                            Read.all("/api/bakery/plan?date=" + f.to()),
                            Read.all("/api/bakery/results"),
                            Read.all("/api/bakery/recipes"),
                            Read.all("/api/bakery/calendar"),
                            Read.all("/api/bakery/settings"))),
            new Page(
                    "/margins",
                    Set.of("ADMIN", "PLANNER", "SALES", "FINANCE"),
                    f -> List.of(
                            Read.all("/api/bakery/margins"),
                            Read.all("/api/bakery/margins?method=AVERAGE"),
                            Read.all("/api/bakery/recipes"),
                            Read.all("/api/bakery/settings"))),
            // V128: the shop records the leftovers and sees the markdown hints; planners and finance read the rest.
            new Page(
                    "/waste",
                    Set.of("ADMIN", "SALES", "PLANNER", "FINANCE"),
                    f -> List.of(
                            Read.only("/api/waste/leftovers", "ADMIN", "SALES"),
                            Read.only("/api/waste/suggestions", "ADMIN", "SALES"),
                            Read.all("/api/waste/markdowns"),
                            Read.all("/api/waste/expiry"),
                            Read.all("/api/waste/report"),
                            Read.all("/api/waste/report?group=week"),
                            Read.all("/api/waste/records"),
                            Read.all("/api/waste/settings"))),
            // V132: branches, branch orders and transfers, stock and performance by branch; finance reads dimensions.
            new Page(
                    "/branches",
                    Set.of("ADMIN", "SALES", "PLANNER", "WAREHOUSE", "FINANCE"),
                    f -> List.of(
                            Read.all("/api/branches"),
                            Read.all("/api/branches/stock"),
                            Read.all("/api/branches/orders"),
                            Read.all("/api/branches/demand?date=" + f.to()),
                            Read.all("/api/branches/transfers"),
                            Read.all("/api/branches/performance?from=" + f.from() + "&to=" + f.to()),
                            Read.only("/api/branches/dimensions", "ADMIN", "FINANCE"))),
            // V132: wholesale customers, price lists, standing orders and orders; the statement is the shop's and
            // finance's.
            new Page(
                    "/wholesale",
                    Set.of("ADMIN", "SALES", "WAREHOUSE", "FINANCE"),
                    f -> List.of(
                            Read.all("/api/wholesale"),
                            Read.all("/api/wholesale/price-lists"),
                            Read.all("/api/wholesale/customers"),
                            Read.all("/api/wholesale/standing-orders"),
                            Read.all("/api/wholesale/orders?date=" + f.to()))),
            new Page(
                    "/payables",
                    Set.of("ADMIN", "FINANCE", "PLANNER", "WAREHOUSE"),
                    f -> List.of(
                            Read.all("/api/payables/invoices?status=all&limit=25"),
                            Read.all("/api/payables/payments?status=all&limit=25"),
                            Read.all("/api/payables/payment-runs?limit=25"),
                            Read.all("/api/payables/ageing"),
                            Read.all("/api/payables/policy"),
                            Read.all("/api/payables/accounts"),
                            Read.all("/api/payables/invoiceable-orders"),
                            // V48: the Refunds and Write-offs tabs.
                            Read.all("/api/payables/refunds?status=all&limit=25"),
                            Read.all("/api/payables/write-offs?status=all&limit=25"),
                            Read.all("/api/payables/write-offs/policy"),
                            Read.all("/api/approval-policies"))),
            // V82: every role sees Workforce (own time and leave); supervisors, HR and FINANCE see more tabs.
            new Page(
                    "/workforce",
                    null,
                    f -> List.of(
                            Read.all("/api/workforce/me"),
                            Read.all("/api/workforce/employees?limit=50"),
                            Read.all("/api/workforce/leave/types"),
                            Read.all("/api/workforce/settings"),
                            Read.all("/api/workforce/rosters?week=" + f.monday()),
                            Read.only("/api/workforce/timesheets?week=" + f.monday(), "ADMIN", "HR", "PLANNER"),
                            Read.only("/api/workforce/timesheets/awaiting", "ADMIN", "HR", "PLANNER"),
                            Read.only("/api/workforce/attendance?limit=50", "ADMIN", "HR", "PLANNER"),
                            Read.only(
                                    "/api/workforce/leave/requests?status=PENDING&limit=50", "ADMIN", "HR", "PLANNER"),
                            Read.only("/api/workforce/linkable-users", "ADMIN", "HR"),
                            Read.only("/api/workforce/rates?limit=50", "ADMIN", "FINANCE"),
                            Read.only(
                                    "/api/workforce/labour-cost?from=" + f.monday() + "&to=" + f.monday(),
                                    "ADMIN",
                                    "FINANCE"),
                            Read.only(
                                    "/api/workforce/payroll?from=" + f.monday() + "&to=" + f.monday(),
                                    "ADMIN",
                                    "HR",
                                    "FINANCE"))),
            new Page(
                    "/settings",
                    null,
                    f -> List.of(
                            Read.only("/api/admin/users", "ADMIN"),
                            Read.only("/api/admin/approval-policies", "ADMIN"),
                            Read.only("/api/admin/audit", "ADMIN"),
                            Read.only("/api/admin/audit/facets", "ADMIN"),
                            Read.only("/api/telemetry/observations", "ADMIN"),
                            Read.only("/api/admin/backups", "ADMIN"),
                            Read.only("/api/admin/periods", "ADMIN"),
                            // V37: Administration → Site access.
                            Read.only("/api/admin/site-access", "ADMIN"),
                            // EP-1b sign-in activity and EP-1c credit policy (Administration, ADMIN).
                            Read.only("/api/admin/security-events", "ADMIN"),
                            Read.only("/api/sales/credit-policy", "ADMIN"),
                            // V83: Administration → Industry packages.
                            Read.only("/api/admin/industry-packages", "ADMIN"),
                            Read.only("/api/admin/industry-packages/applications", "ADMIN"),
                            Read.only(
                                    "/api/admin/industry-packages/plastics-packaging/versions/1.0.0/preview", "ADMIN"),
                            // V124: Administration → Notifications.
                            Read.only("/api/admin/notifications", "ADMIN"),
                            Read.only("/api/admin/notifications/templates", "ADMIN"),
                            Read.only("/api/admin/notifications/messages?limit=25", "ADMIN"),
                            Read.only("/api/admin/notifications/inbox", "ADMIN"),
                            Read.only("/api/admin/notifications/opt-outs", "ADMIN"))));

    /** The pages in each role's navigation, as documented (the expected matrix). */
    static final Map<String, List<String>> NAVIGATION = Map.ofEntries(
            Map.entry(
                    "ADMIN",
                    List.of(
                            "/",
                            "/sales",
                            "/inventory",
                            "/purchasing",
                            "/manufacturing",
                            "/planning",
                            "/boms",
                            "/routings",
                            "/schedule",
                            "/shopfloor",
                            "/quality",
                            "/traceability",
                            "/machines",
                            "/maintenance",
                            "/performance",
                            "/products",
                            "/reports",
                            "/costing",
                            "/analytics",
                            "/forecasts",
                            "/accounting",
                            "/receivables",
                            "/pos",
                            "/bake-plan",
                            "/margins",
                            "/waste",
                            "/branches",
                            "/wholesale",
                            "/payables",
                            "/workforce",
                            "/settings")),
            Map.entry(
                    "PLANNER",
                    List.of(
                            "/",
                            "/sales",
                            "/inventory",
                            "/purchasing",
                            "/manufacturing",
                            "/planning",
                            "/boms",
                            "/routings",
                            "/schedule",
                            "/shopfloor",
                            "/quality",
                            "/traceability",
                            "/machines",
                            "/maintenance",
                            "/performance",
                            "/products",
                            "/reports",
                            "/costing",
                            "/analytics",
                            "/forecasts",
                            "/bake-plan",
                            "/margins",
                            "/waste",
                            "/branches",
                            "/payables",
                            "/workforce",
                            "/settings")),
            Map.entry(
                    "WAREHOUSE",
                    List.of(
                            "/",
                            "/sales",
                            "/inventory",
                            "/purchasing",
                            "/manufacturing",
                            "/planning",
                            "/shopfloor",
                            "/quality",
                            "/traceability",
                            "/machines",
                            "/products",
                            "/branches",
                            "/wholesale",
                            "/payables",
                            "/workforce",
                            "/settings")),
            Map.entry(
                    "OPERATOR",
                    List.of(
                            "/",
                            "/inventory",
                            "/manufacturing",
                            "/schedule",
                            "/shopfloor",
                            "/quality",
                            "/traceability",
                            "/machines",
                            "/maintenance",
                            "/workforce",
                            "/settings")),
            Map.entry(
                    "QUALITY",
                    List.of(
                            "/",
                            "/inventory",
                            "/manufacturing",
                            "/shopfloor",
                            "/quality",
                            "/traceability",
                            "/machines",
                            "/performance",
                            "/workforce",
                            "/settings")),
            Map.entry(
                    "SALES",
                    List.of(
                            "/",
                            "/sales",
                            "/inventory",
                            "/manufacturing",
                            "/shopfloor",
                            "/quality",
                            "/traceability",
                            "/machines",
                            "/receivables",
                            "/pos",
                            "/bake-plan",
                            "/margins",
                            "/waste",
                            "/branches",
                            "/wholesale",
                            "/workforce",
                            "/settings")),
            Map.entry(
                    "VIEWER",
                    List.of(
                            "/",
                            "/inventory",
                            "/manufacturing",
                            "/schedule",
                            "/shopfloor",
                            "/quality",
                            "/traceability",
                            "/machines",
                            "/maintenance",
                            "/performance",
                            "/costing",
                            "/workforce",
                            "/settings")),
            Map.entry(
                    "MAINTENANCE",
                    List.of(
                            "/",
                            "/inventory",
                            "/manufacturing",
                            "/schedule",
                            "/shopfloor",
                            "/quality",
                            "/traceability",
                            "/machines",
                            "/maintenance",
                            "/performance",
                            "/workforce",
                            "/settings")),
            Map.entry(
                    "FINANCE",
                    List.of(
                            "/",
                            "/inventory",
                            "/manufacturing",
                            "/shopfloor",
                            "/quality",
                            "/traceability",
                            "/machines",
                            "/reports",
                            "/costing",
                            "/accounting",
                            "/receivables",
                            "/pos",
                            "/margins",
                            "/waste",
                            "/branches",
                            "/wholesale",
                            "/payables",
                            "/workforce",
                            "/settings")),
            Map.entry(
                    "HR",
                    List.of(
                            "/",
                            "/inventory",
                            "/manufacturing",
                            "/shopfloor",
                            "/quality",
                            "/traceability",
                            "/machines",
                            "/workforce",
                            "/settings")),
            Map.entry("CASHIER", List.of("/pos")));

    @Test
    void everyPageInARolesNavigationLoadsWithoutAccessDenied() throws Exception {
        // Data the pages read: a routed, released order on BM-1 and a published schedule.
        approvedRouting(bottle, "R1", op(10, "Blow", bm1), op(20, "Pack", pk1));
        releasedOrder("100", bm1, "NORMAL");
        String run = str(json(command(planner, "/api/schedule/runs", Map.of()).andExpect(status().isOk())), "id");
        command(planner, "/api/schedule/runs/" + run + "/publish", null).andExpect(status().isOk());
        LocalDate today = LocalDate.now();
        var fixture = new Fixture(
                bm1,
                run,
                bom,
                bottle,
                today.minusDays(6).toString(),
                today.plusDays(6).toString());
        var actors = new LinkedHashMap<String, Actor>();
        for (String role : ROLES) actors.put(role, createUser(t, role));

        var failures = new ArrayList<String>();
        for (String role : ROLES) {
            var visible =
                    PAGES.stream().filter(p -> sees(p, role)).map(Page::path).toList();
            assertThat(visible).as("navigation of " + role).containsExactlyElementsOf(NAVIGATION.get(role));
            for (var page : PAGES) {
                if (!visible.contains(page.path())) continue;
                for (var read : page.reads().apply(fixture)) {
                    if (read.roles() != null && !read.roles().contains(role)) continue;
                    int code = query(actors.get(role), read.path())
                            .andReturn()
                            .getResponse()
                            .getStatus();
                    if (code != 200) failures.add(role + " " + page.path() + " " + read.path() + " -> " + code);
                }
            }
        }
        assertThat(failures)
                .as("reads that fail for a role whose navigation shows the page")
                .isEmpty();
    }

    @Test
    void gatedReadsStayGatedForOtherRoles() throws Exception {
        var sales = createUser(t, "SALES");
        var maintenance = createUser(t, "MAINTENANCE");
        // The pages hide these reads from roles without the right; the server enforces it.
        query(sales, "/api/inventory/valuation").andExpect(status().isForbidden());
        query(maintenance, "/api/schedule/runs?limit=20").andExpect(status().isForbidden());
        query(operator, "/api/skills/users").andExpect(status().isForbidden());
        query(viewer, "/api/reports/costs").andExpect(status().isForbidden());
        query(quality, "/api/admin/users").andExpect(status().isForbidden());
        query(maintenance, "/api/planning/mrp").andExpect(status().isForbidden());
        query(sales, "/api/analytics/operations").andExpect(status().isForbidden());
        query(viewer, "/api/forecasting/items/" + bottle).andExpect(status().isForbidden());
        query(planner, "/api/telemetry/observations").andExpect(status().isForbidden());
        // V24: the general ledger is for FINANCE and ADMIN only; FINANCE is no administrator.
        var finance = createUser(t, "FINANCE");
        query(planner, "/api/accounting/accounts").andExpect(status().isForbidden());
        query(viewer, "/api/accounting/journals").andExpect(status().isForbidden());
        query(sales, "/api/admin/periods").andExpect(status().isForbidden());
        query(finance, "/api/admin/users").andExpect(status().isForbidden());
        // V79: year-end close and annual statements are FINANCE and ADMIN only.
        query(planner, "/api/accounting/year-end/years").andExpect(status().isForbidden());
        query(viewer, "/api/accounting/year-end/years/2025/statements").andExpect(status().isForbidden());
        // V27: payables are read by FINANCE, ADMIN, PLANNER and WAREHOUSE only.
        query(sales, "/api/payables/invoices").andExpect(status().isForbidden());
        query(viewer, "/api/payables/ageing").andExpect(status().isForbidden());
        query(maintenance, "/api/payables/payments").andExpect(status().isForbidden());
        // V46: refunds and write-offs are FINANCE and ADMIN only, although SALES reads the rest of receivables.
        query(sales, "/api/receivables/refunds").andExpect(status().isForbidden());
        query(sales, "/api/receivables/write-offs").andExpect(status().isForbidden());
        query(viewer, "/api/receivables/write-offs/policy").andExpect(status().isForbidden());

        // V47: dunning is read by FINANCE, ADMIN and SALES; only FINANCE and ADMIN preview runs.
        query(sales, "/api/dunning/preview").andExpect(status().isForbidden());
        query(planner, "/api/dunning/runs").andExpect(status().isForbidden());
        query(viewer, "/api/dunning/holds").andExpect(status().isForbidden());

        // V80: bank reconciliation is FINANCE and ADMIN only.
        query(planner, "/api/banking/accounts").andExpect(status().isForbidden());
        query(sales, "/api/banking/eligible-accounts").andExpect(status().isForbidden());
        query(viewer, "/api/banking/accounts").andExpect(status().isForbidden());

        // V48: refunds and write-offs follow the payables readers.
        query(sales, "/api/payables/refunds").andExpect(status().isForbidden());
        query(viewer, "/api/payables/write-offs").andExpect(status().isForbidden());
        // V37: the site directory and warehouse grants are ADMIN only.
        query(warehouse, "/api/admin/site-access").andExpect(status().isForbidden());
        query(finance, "/api/admin/site-access/users/" + warehouse.id()).andExpect(status().isForbidden());
        // V41: statutory tax review is for FINANCE and ADMIN.
        query(planner, "/api/tax/regimes").andExpect(status().isForbidden());
        // V82: labour rates and cost for FINANCE and ADMIN; payroll preparation also for HR; HR is no administrator.
        var hr = createUser(t, "HR");
        query(hr, "/api/workforce/rates").andExpect(status().isForbidden());
        query(planner, "/api/workforce/labour-cost?from=2030-03-04&to=2030-03-04")
                .andExpect(status().isForbidden());
        query(planner, "/api/workforce/payroll?from=2030-03-04&to=2030-03-04").andExpect(status().isForbidden());
        query(viewer, "/api/workforce/timesheets?week=2030-03-04").andExpect(status().isForbidden());
        query(hr, "/api/admin/users").andExpect(status().isForbidden());
        query(sales, "/api/tax/withholding/certificates").andExpect(status().isForbidden());
        query(viewer, "/api/tax/schedules/wht?from=2026-01-01&to=2026-01-31").andExpect(status().isForbidden());
        // V81: standard costs and variances are read by ADMIN, FINANCE, PLANNER and VIEWER.
        query(sales, "/api/costing/variances/orders").andExpect(status().isForbidden());
        query(operator, "/api/costing/standards").andExpect(status().isForbidden());
        query(maintenance, "/api/costing/variances/rollup").andExpect(status().isForbidden());
        query(warehouse, "/api/costing/work-centers").andExpect(status().isForbidden());
        // EP-1a: reads follow the pages (ReadAccess); purchasing is for ADMIN, PLANNER and WAREHOUSE.
        for (var actor : List.of(operator, viewer)) {
            query(actor, "/api/purchases/invoices").andExpect(status().isForbidden());
            query(actor, "/api/purchases/orders").andExpect(status().isForbidden());
        }
        query(quality, "/api/items").andExpect(status().isForbidden());
        query(warehouse, "/api/boms/" + bom + "/cost").andExpect(status().isForbidden());
        // V84: the cashier reads only the till, their own sessions and receipts; setup and reports are back office;
        // the till is for the roles that sell.
        var cashier = createUser(t, "CASHIER");
        for (String path : List.of(
                "/api/inventory/lots",
                "/api/manufacturing/orders?status=active",
                "/api/receivables/invoices",
                "/api/pos/registers",
                "/api/pos/payment-methods",
                "/api/pos/prices",
                "/api/pos/reports/summary",
                "/api/pos/export/report",
                "/api/item-categories",
                "/api/skills/mine",
                "/api/assistant/settings")) query(cashier, path).andExpect(status().isForbidden());
        query(finance, "/api/pos/till").andExpect(status().isForbidden());
        query(warehouse, "/api/pos/till").andExpect(status().isForbidden());
        query(planner, "/api/pos/sales").andExpect(status().isForbidden());
        query(viewer, "/api/pos/sessions").andExpect(status().isForbidden());
        // V42: no workspace role, ADMIN included, reaches the operator console.
        for (var actor : List.of(admin, finance, sales))
            query(actor, "/api/operator/workspaces")
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("OPERATOR_ONLY"));
    }

    /**
     * V82's HR role against the V79 to V83 features. HR runs people, rosters and payroll preparation, not money, costs
     * or workspace administration, so the year-end, bank reconciliation, ledger, costing and industry package
     * endpoints refuse it while its own workforce reads answer. Every role's {@code /api/state} carries exactly the
     * sections of these features its role may see: the Overview, the attention center and the header bell build their
     * items only from what arrives there, so a role never gets an item for a page it cannot open.
     */
    @Test
    void hrIsRefusedTheMoneyCostingAndPackageEndpointsAndEveryRoleGetsOnlyItsStateSections() throws Exception {
        var hr = createUser(t, "HR");
        // V79 year-end close, V24 ledger and V80 bank reconciliation: FINANCE and ADMIN only.
        query(hr, "/api/accounting/year-end/years").andExpect(status().isForbidden());
        query(hr, "/api/accounting/year-end/years/2025/statements").andExpect(status().isForbidden());
        query(hr, "/api/accounting/accounts").andExpect(status().isForbidden());
        query(hr, "/api/banking/accounts").andExpect(status().isForbidden());
        query(hr, "/api/banking/eligible-accounts").andExpect(status().isForbidden());
        query(hr, "/api/accounting/reconciliation/daily").andExpect(status().isForbidden());
        query(hr, "/api/accounting/reconciliation/days").andExpect(status().isForbidden());
        // V81 costing: ADMIN, FINANCE, PLANNER and VIEWER read it; HR is none of them.
        query(hr, "/api/costing/standards").andExpect(status().isForbidden());
        query(hr, "/api/costing/work-centers").andExpect(status().isForbidden());
        query(hr, "/api/costing/variances/orders").andExpect(status().isForbidden());
        query(hr, "/api/costing/variances/rollup").andExpect(status().isForbidden());
        // V83 industry starter packages: ADMIN only.
        query(hr, "/api/admin/industry-packages").andExpect(status().isForbidden());
        query(hr, "/api/admin/industry-packages/applications").andExpect(status().isForbidden());
        // What HR does own answers.
        query(hr, "/api/workforce/employees").andExpect(status().isOk());
        query(hr, "/api/workforce/leave/types").andExpect(status().isOk());
        query(hr, "/api/workforce/linkable-users").andExpect(status().isOk());

        var sections = new LinkedHashMap<String, Set<String>>();
        sections.put("year_end", Set.of("ADMIN", "FINANCE"));
        sections.put("banking", Set.of("ADMIN", "FINANCE"));
        sections.put("reconciliation", Set.of("ADMIN", "FINANCE"));
        sections.put("costing", Set.of("ADMIN", "FINANCE", "PLANNER", "VIEWER"));
        sections.put("workforce", Set.of("ADMIN", "HR", "PLANNER"));
        sections.put("industry_packages", Set.of("ADMIN", "PLANNER"));
        var failures = new ArrayList<String>();
        for (String role : ROLES) {
            var state = json(query(createUser(t, role), "/api/state?days=7").andExpect(status().isOk()));
            sections.forEach((key, roles) -> {
                if (state.containsKey(key) != roles.contains(role))
                    failures.add(role + (roles.contains(role) ? " lacks " : " must not see ") + key);
            });
        }
        assertThat(failures).as("/api/state sections of V79 to V83 per role").isEmpty();
    }
}
