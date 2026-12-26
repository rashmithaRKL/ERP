package lk.dexlanka.erp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * MB-28a: every read of a company-owned table carries the company scope. A static scan of the SQL string literals in
 * {@code src/main/java} (no Spring context), like the tenant scan of the Phase 0 audit: each {@code FROM}/{@code JOIN} of a
 * table that has a {@code company_id} column (from the migrations) must have {@code in_company(<alias>.company_id)} in the
 * same literal. {@code DELETE FROM}, {@code INSERT INTO} and {@code UPDATE} targets are not reads (new rows are stamped by
 * the {@code company_fill} trigger; writes follow a scoped read).
 *
 * <p>The exceptions are listed exactly below: the demo seeds and the backup job run without a session, and the
 * plant-level engines (scheduling inputs, OEE, the busy checks of a work center, routing usage) read manufacturing orders
 * across the companies that share the plant's work centers; what they show of another company's orders is reduced to
 * booked time or "another company". A new unscoped read fails this test; scope it, or add it here with its reason.
 */
class CompanyScopeScanTest {
    private static final Path SOURCES = Path.of("src/main/java/lk/dexlanka/erp");
    private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");

    /** Packages that run outside a session: every company. */
    private static final Set<String> SYSTEM_PACKAGES = Set.of("demo/", "backup/");

    /** Tables with company_id that are not company-scoped reads themselves. */
    private static final Set<String> NOT_SCOPED = Set.of("company_memberships");

    /**
     * Deliberate tenant-wide reads, "file|table" → occurrences. Work centers are shared by the companies of a tenant, so
     * the plant-level engines read every company's orders: the scheduling engine's inputs and its stale-schedule count,
     * OEE and its quality losses per work center, the routing usage count, the busy check of a work center (Shop floor
     * start and maintenance start; another company's order is not named). Import and lot numbers are unique per tenant
     * (database constraints), so their availability checks read every company (MB-28a: also the product import's lot
     * numbers and the import job's batch numbers). MB-28a: the subscription page's provider notices are workspace-level
     * (they read the audit trail of every company), and a timesheet counts a
     * person's shop-floor time on the shared work centers whichever company's order it was. The fiscal-year start month
     * is one per workspace, so a closed or closing year of any company locks it. V127: payment and payout numbers and
     * payout references are unique per workspace, so their availability checks read every company; a provider
     * notification and the signed-out payment page find a payment by its id or link token whatever company it belongs
     * to (the notification then runs in the payment's company). V132: branch codes and receipt prefixes, branch order,
     * transfer, transit lot, standing order and delivery note numbers are unique per workspace, so their checks read
     * every company; a customer is a wholesale customer of one company (refused for another); the standing-order job
     * finds the companies with standing orders, then runs in each.
     */
    private static final Map<String, Integer> TENANT_WIDE = Map.ofEntries(
            Map.entry("admin/ImportService.java|import_batches", 1),
            Map.entry("accounting/YearEndQuery.java|fiscal_years", 1),
            Map.entry("branches/BranchOrderService.java|branch_orders", 1),
            Map.entry("branches/BranchService.java|branches", 2),
            Map.entry("branches/BranchTransferService.java|branch_transfers", 1),
            Map.entry("branches/BranchTransferService.java|lots", 1),
            Map.entry("accounting/YearEndService.java|fiscal_years", 1),
            Map.entry("admin/ImportJobService.java|import_batches", 1),
            Map.entry("admin/OpeningStockImport.java|lots", 1),
            Map.entry("admin/ProductImport.java|lots", 1),
            Map.entry("inventory/InventoryRules.java|lots", 1),
            Map.entry("maintenance/MaintenanceRules.java|mo_operations", 1),
            Map.entry("manufacturing/OperationService.java|mo_operation_time_logs", 1),
            Map.entry("manufacturing/OperationService.java|mo_operations", 1),
            Map.entry("operator/SubscriptionStateSections.java|audit_events", 1),
            Map.entry("payments/PaymentIntents.java|payment_intents", 2),
            Map.entry("payments/PaymentIntents.java|payment_payouts", 1),
            Map.entry("payments/PublicPayments.java|payment_intents", 1),
            Map.entry("performance/OeeEngine.java|manufacturing_orders", 3),
            Map.entry("performance/OeeEngine.java|mo_operation_reports", 1),
            Map.entry("performance/OeeEngine.java|mo_operation_time_logs", 1),
            Map.entry("performance/OeeEngine.java|mo_operations", 2),
            Map.entry("performance/OeeEngine.java|production_actuals", 1),
            Map.entry("performance/PerformanceDemoSeed.java|manufacturing_orders", 1),
            Map.entry("performance/PerformanceDemoSeed.java|mo_operation_time_logs", 2),
            Map.entry("performance/PerformanceQuery.java|lots", 2),
            Map.entry("performance/PerformanceQuery.java|manufacturing_orders", 2),
            Map.entry("performance/PerformanceQuery.java|mo_operations", 1),
            Map.entry("performance/PerformanceQuery.java|ncr_dispositions", 1),
            Map.entry("performance/PerformanceQuery.java|rework_orders", 1),
            Map.entry("procurement/PurchaseRules.java|lots", 1),
            Map.entry("routing/RoutingQuery.java|manufacturing_orders", 1),
            Map.entry("scheduling/ScheduleChanges.java|audit_events", 1),
            Map.entry("scheduling/ScheduleChanges.java|manufacturing_orders", 1),
            Map.entry("scheduling/ScheduleInputs.java|manufacturing_orders", 4),
            Map.entry("scheduling/ScheduleInputs.java|mo_operation_time_logs", 1),
            Map.entry("scheduling/ScheduleInputs.java|mo_operations", 3),
            Map.entry("wholesale/StandingOrderJob.java|standing_orders", 1),
            Map.entry("wholesale/WholesaleService.java|standing_orders", 1),
            Map.entry("wholesale/WholesaleService.java|wholesale_customers", 1),
            Map.entry("wholesale/WholesaleService.java|wholesale_orders", 1),
            Map.entry("workforce/Timesheets.java|mo_operation_time_logs", 1));

    private static final String KEYWORDS =
            "ON|WHERE|JOIN|LEFT|RIGHT|INNER|CROSS|FULL|GROUP|ORDER|LIMIT|USING|SET|UNION|"
                    + "FOR|WINDOW|HAVING|AND|OR|NATURAL|OFFSET|RETURNING|EXCEPT|INTERSECT|LATERAL|VALUES|SELECT";

    @Test
    void everyReadOfACompanyOwnedTableIsScoped() throws IOException {
        var tables = companyTables();
        assertThat(tables)
                .contains("journal_entries", "sales_orders", "purchase_orders", "lots", "manufacturing_orders")
                .contains("financial_periods", "approval_policies", "tax_settings", "customer_invoices");
        var occurrence = Pattern.compile("\\b(FROM|JOIN)\\s+(" + String.join("|", tables)
                + ")\\b(?!\\.)(?:\\s+(?:AS\\s+)?(?!(?:" + KEYWORDS + ")\\b)([A-Za-z_]\\w*))?");
        var unscoped = new TreeMap<String, Integer>();
        try (var files = Files.walk(SOURCES)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String rel = SOURCES.relativize(file).toString().replace('\\', '/');
                if (SYSTEM_PACKAGES.stream().anyMatch(rel::startsWith)) continue;
                for (String literal : literals(Files.readString(file))) {
                    var m = occurrence.matcher(literal);
                    while (m.find()) {
                        if (m.group(1).equals("FROM")
                                && literal.substring(Math.max(0, m.start() - 12), m.start())
                                        .matches("(?s).*DELETE\\s+$")) continue;
                        String alias = m.group(3) != null ? m.group(3) : m.group(2);
                        if (!literal.contains("in_company(" + alias + ".company_id)"))
                            unscoped.merge(rel + "|" + m.group(2), 1, Integer::sum);
                    }
                }
            }
        }
        assertThat(unscoped)
                .as("reads of company-owned tables without in_company(<alias>.company_id)")
                .isEqualTo(new TreeMap<>(TENANT_WIDE));
    }

    /** Tables that get a company_id column in a migration ({@code ALTER TABLE x ADD COLUMN company_id}). */
    private static Set<String> companyTables() throws IOException {
        var out = new TreeSet<String>();
        var add = Pattern.compile("ALTER TABLE (\\w+) ADD COLUMN company_id\\b");
        var create = Pattern.compile("(?s)CREATE TABLE (\\w+) \\((.*?)\\);");
        try (var files = Files.list(MIGRATIONS)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".sql")).toList()) {
                String sql = Files.readString(file);
                var m = add.matcher(sql);
                while (m.find()) out.add(m.group(1));
                var c = create.matcher(sql);
                while (c.find()) if (c.group(2).matches("(?s).*\\bcompany_id text NOT NULL\\b.*")) out.add(c.group(1));
            }
        }
        out.remove("companies");
        out.removeAll(NOT_SCOPED);
        return out;
    }

    /** The contents of the string literals and text blocks of a Java source (comments and char literals skipped). */
    static java.util.List<String> literals(String src) {
        var out = new java.util.ArrayList<String>();
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (src.startsWith("//", i)) {
                int j = src.indexOf('\n', i);
                i = j < 0 ? n : j;
            } else if (src.startsWith("/*", i)) {
                int j = src.indexOf("*/", i + 2);
                i = j < 0 ? n : j + 2;
            } else if (src.startsWith("\"\"\"", i)) {
                int j = src.indexOf("\"\"\"", i + 3);
                while (src.charAt(j - 1) == '\\') j = src.indexOf("\"\"\"", j + 1);
                out.add(src.substring(i + 3, j));
                i = j + 3;
            } else if (c == '"' || c == '\'') {
                int j = i + 1;
                while (src.charAt(j) != c) j += src.charAt(j) == '\\' ? 2 : 1;
                if (c == '"') out.add(src.substring(i + 1, j));
                i = j + 1;
            } else i++;
        }
        return out;
    }
}
