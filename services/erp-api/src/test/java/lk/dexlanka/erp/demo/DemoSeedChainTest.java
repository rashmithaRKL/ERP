package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.DailyReconciliationQuery;
import lk.dexlanka.erp.accounting.ReconciliationDemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestPropertySource;

/**
 * Every demo seed in its real startup order, as the application runs them with {@code app.demo=true}: this context
 * starts the runners ({@code DemoSeed} through {@code PosDemoSeed}) against an empty database, so the V79 seed
 * (order +490) closes the previous fiscal year before the V80 (+500), V81 (+510), V82 (+520), V83 (+530)
 * and V84 (+840) seeds run.
 * No seed may log a warning (a failed seed rolls back and only logs one), the five features' data must all be there,
 * and nothing may be posted into the closed year after its closing journal: the V82 workforce seed posts no journal at
 * all and the V83 package apply posts neither journals nor stock, so the year lock never had anything to refuse. The
 * individual {@code *DemoSeedTest}s build their chains by hand and never run these five together.
 *
 * <p>Skipped in the first 60 days after a fiscal year ends, when the V79 seed legitimately leaves the year open because
 * other seeds date drafts in it.
 */
@TestPropertySource(properties = "app.demo=true")
class DemoSeedChainTest extends IntegrationTestBase {
    private static final String T = DemoPersonas.TENANT;

    /** Collects every WARN or ERROR event from the moment the context is built, before the runners start. */
    static class Problems extends AppenderBase<ILoggingEvent> implements DisposableBean {
        final List<String> events = new CopyOnWriteArrayList<>();
        private final Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);

        Problems() {
            setContext(root.getLoggerContext());
            setName("demo-seed-chain-problems");
            start();
            root.addAppender(this);
        }

        @Override
        protected void append(ILoggingEvent event) {
            if (event.getLevel().isGreaterOrEqual(Level.WARN))
                events.add(event.getLevel() + " " + event.getLoggerName() + ": " + event.getFormattedMessage());
        }

        @Override
        public void destroy() {
            root.detachAppender(this);
            stop();
        }
    }

    @TestConfiguration
    static class Capture {
        @Bean
        Problems demoSeedChainProblems() {
            return new Problems();
        }
    }

    @Autowired
    Problems problems;

    @Test
    void theSeedsOfV79ToV83CoexistWithEveryOtherSeedInStartupOrder() throws Exception {
        LocalDate today = Store.today();
        LocalDate previousEnd = LocalDate.of(today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1, 3, 31);
        LocalDate previousStart = previousEnd.minusYears(1).plusDays(1);
        assumeTrue(
                ChronoUnit.DAYS.between(previousEnd, today) > 60,
                "other demo seeds may date drafts in the fiscal year that just ended");

        // No seed (their loggers are named ...Seed) logged a warning or an error: none rolled back.
        assertThat(problems.events).as("all warnings and errors").noneMatch(e -> e.contains("Seed"));

        // V79: the previous fiscal year is closed by a posted closing journal; the current year stays open.
        assertThat(row("SELECT status FROM fiscal_years WHERE tenant_id=? AND start_date=?", T, previousStart))
                .containsEntry("status", "CLOSED");
        var closing = row(
                "SELECT created_at,posting_date::text AS d FROM journal_entries WHERE tenant_id=? AND source='CLOSING'",
                T);
        assertThat(closing).containsEntry("d", previousEnd.toString());
        assertThat(count(
                        "SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v49-%'", T))
                .isPositive();

        // V80: BANK is registered, the earlier statement (which includes the V79 postings dated in the closed year) is
        // matched and reconciled, the current statement is imported and partly matched.
        assertThat(row("SELECT account_last4 FROM bank_accounts WHERE tenant_id=?", T))
                .containsEntry("account_last4", "4821");
        assertThat(row("SELECT status,end_date::text AS d FROM bank_reconciliations WHERE tenant_id=?", T))
                .containsEntry("status", "FINALISED")
                .containsEntry("d", today.minusDays(10).toString());
        assertThat(count(
                        "SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=? AND txn_date BETWEEN ? AND ?",
                        T,
                        previousStart,
                        previousEnd))
                .as("statement lines inside the closed year")
                .isPositive();
        assertThat(count(
                        "SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id=? AND match_id IS NULL AND (description LIKE 'SERVICE CHARGE%' OR description LIKE 'INTEREST CREDIT%')",
                        T))
                .isEqualTo(2);

        // V81: standards are approved, one draft awaits approval and the timed preform order was run and completed.
        assertThat(count("SELECT COUNT(*) FROM standard_cost_versions WHERE tenant_id=? AND status='APPROVED'", T))
                .isGreaterThanOrEqualTo(8);
        assertThat(count("SELECT COUNT(*) FROM standard_cost_versions WHERE tenant_id=? AND status='DRAFT'", T))
                .isOne();
        assertThat(count(
                        "SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=? AND request_key='demo-v51-mo-complete'",
                        T))
                .isOne();

        // Nothing entered the closed year after its closing journal (a posting there would have been refused), and
        // every entry still balances.
        assertThat(count(
                        "SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND posting_date BETWEEN ? AND ? AND source NOT IN ('CLOSING','REVERSAL') AND created_at>?",
                        T,
                        previousStart,
                        previousEnd,
                        closing.get("created_at")))
                .isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM (SELECT entry_id FROM journal_lines WHERE tenant_id=? GROUP BY entry_id HAVING SUM(debit)<>SUM(credit)) x",
                        T))
                .isZero();

        // V82: the HR persona, employees (five fictional, three linked to the personas the seed names), this week's
        // roster with one crew gap, one timesheet and one leave request awaiting the planner, rates.
        assertThat(row("SELECT role FROM users WHERE id=?", DemoPersonas.HR.id()))
                .containsEntry("role", "HR");
        assertThat(count("SELECT COUNT(*) FROM employees WHERE tenant_id=? AND user_id IS NULL", T))
                .isEqualTo(5);
        assertThat(count(
                        "SELECT COUNT(*) FROM employees WHERE tenant_id=? AND user_id IN ('demo-operator','demo-hr','demo-planner')",
                        T))
                .isEqualTo(3);
        var monday = today.minusDays(today.getDayOfWeek().getValue() - 1);
        assertThat(count("SELECT COUNT(*) FROM roster_assignments WHERE tenant_id=? AND week_start=?", T, monday))
                .isEqualTo(6);
        assertThat(rows("SELECT x.day::text AS day FROM roster_exceptions x WHERE x.tenant_id=? AND x.kind='OFF'", T))
                .extracting(r -> r.get("day"))
                .containsExactly(monday.plusDays(4).toString());
        assertThat(count(
                        "SELECT COUNT(*) FROM timesheets t JOIN employees e ON e.id=t.employee_id WHERE t.tenant_id=? AND t.status='SUBMITTED' AND e.user_id='demo-operator'",
                        T))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM leave_requests WHERE tenant_id=? AND status='PENDING'", T))
                .isOne();
        assertThat(count("SELECT COUNT(*) FROM labour_rates WHERE tenant_id=?", T))
                .isEqualTo(6);
        // The planner (never the employee himself) sees them in /api/state: one timesheet, one leave request and
        // exactly one crew gap; HR sees the same workforce section and none of the finance, costing or package ones.
        var plannerState = json(query(DemoPersonas.PLANNER, "/api/state?days=7").andExpect(status().isOk()));
        var workforce = section(plannerState, "workforce");
        assertThat(num(workforce.get("timesheets_awaiting_my_approval"))).isOne();
        assertThat(num(workforce.get("leave_awaiting_my_approval"))).isOne();
        assertThat(num(workforce.get("roster_gaps"))).isOne();
        var hrState = json(query(DemoPersonas.HR, "/api/state?days=7").andExpect(status().isOk()));
        assertThat(hrState).containsKey("workforce");
        assertThat(hrState).doesNotContainKeys("year_end", "banking", "costing", "industry_packages");
        // V82 and V83 post nothing. V84 starts selling and posting stock and journals after both seeds.
        var posStarted = row(
                        "SELECT MIN(created_at) AS started FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v84-%'",
                        T)
                .get("started");
        assertThat(posStarted).as("the POS demo seed ran").isNotNull();
        assertThat(count("""
                        SELECT COUNT(*) FROM journal_entries
                        WHERE tenant_id=? AND created_at < ?
                          AND created_at >= (SELECT MIN(created_at) FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v52-%')
                        """, T, posStarted, T))
                .as("journal entries created by the V82 and V83 seeds")
                .isZero();

        // V83: one application of the plastics package 1.0.0 by the demo administrator, four BOM drafts waiting for
        // review (never approved), the chart of accounts untouched, nothing posted into the closed year.
        assertThat(count(
                        "SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=? AND request_key='demo-v53-plastics-1'",
                        T))
                .isOne();
        assertThat(row(
                        "SELECT package_code,package_version,applied_by FROM industry_package_applications WHERE tenant_id=?",
                        T))
                .containsEntry("package_code", "plastics-packaging")
                .containsEntry("package_version", "1.0.0")
                .containsEntry("applied_by", DemoPersonas.ADMIN.id());
        assertThat(count(
                        "SELECT COUNT(*) FROM industry_package_objects o JOIN boms b ON b.tenant_id=o.tenant_id AND b.id=o.object_id WHERE o.tenant_id=? AND o.object_kind='BOM' AND b.status='DRAFT'",
                        T))
                .isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM gl_accounts WHERE tenant_id=? AND code LIKE 'PKG-%'", T))
                .isZero();
        assertThat(count("""
                        SELECT COUNT(*) FROM stock_ledger
                        WHERE tenant_id=? AND created_at < ?
                          AND created_at >= (SELECT applied_at FROM industry_package_applications WHERE tenant_id=?)
                        """, T, posStarted, T))
                .as("stock movements created by the V83 apply")
                .isZero();
        for (var actor : List.of(DemoPersonas.ADMIN, DemoPersonas.PLANNER)) {
            var industry =
                    section(json(query(actor, "/api/state?days=7").andExpect(status().isOk())), "industry_packages");
            assertThat(num(industry.get("boms")))
                    .as("draft BOMs waiting for review")
                    .isEqualTo(4);
        }
        // The year lock still holds after every seed: the previous year is closed and has its one closing journal.
        assertThat(row("SELECT status FROM fiscal_years WHERE tenant_id=? AND start_date=?", T, previousStart))
                .containsEntry("status", "CLOSED");
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND source='CLOSING'", T))
                .isOne();
    }

    @Autowired
    DailyReconciliationQuery reconciliation;

    /**
     * MB-27f: every demo workspace reconciles on every day the demo posted something, except the one deliberate,
     * labelled difference of the V119 seed (a manual journal to materials inventory, today), and the reconciliation
     * state key reports the latest closed day.
     */
    @Test
    @SuppressWarnings("unchecked")
    void theDailyReconciliationBalancesOnEveryDemoDayButTheDeliberateDifference() throws Exception {
        LocalDate today = Store.today();
        var days =
                rows("""
                        SELECT DISTINCT d::text AS d FROM (
                          SELECT posting_date AS d FROM journal_entries WHERE tenant_id=?
                          UNION SELECT (created_at AT TIME ZONE 'Asia/Colombo')::date FROM stock_ledger WHERE tenant_id=?
                          UNION SELECT business_date FROM pos_sessions WHERE tenant_id=?) x
                        WHERE d<=? ORDER BY 1""", T, T, T, today).stream().map(r -> (String) r.get("d")).toList();
        assertThat(days).contains(today.toString());
        var difference = row(
                "SELECT j.number,j.entry_id FROM manual_journals j WHERE j.tenant_id=? AND j.narration LIKE ? AND j.status='POSTED'",
                T,
                ReconciliationDemoSeed.LABEL + "%");
        var flags = new ArrayList<String>();
        var deliberate = new ArrayList<String>();
        for (String day : days) {
            var report = reconciliation.daily(DemoPersonas.FINANCE, day);
            for (var section : (List<Map<String, Object>>) report.get("sections"))
                for (var line : (List<Map<String, Object>>) section.get("lines")) {
                    if (!Boolean.TRUE.equals(line.get("flagged"))) continue;
                    var references = (List<Map<String, Object>>) line.get("references");
                    boolean labelled = day.equals(today.toString())
                            && new java.math.BigDecimal(line.get("difference").toString())
                                            .compareTo(new java.math.BigDecimal("-1250"))
                                    == 0
                            && references.stream()
                                    .anyMatch(r -> "JOURNAL_ENTRY".equals(r.get("type"))
                                            && difference.get("entry_id").equals(r.get("document_id")));
                    (labelled ? deliberate : flags)
                            .add(day + " " + line.get("code") + " " + line.get("scope") + ": " + line.get("source")
                                    + " vs " + line.get("ledger") + " refs " + references + " · "
                                    + line.get("detail"));
                }
        }
        assertThat(flags)
                .as("flagged reconciliation lines on the demo days " + days)
                .isEmpty();
        // The V119 seed's one labelled difference: the valuation, the materials account and the day's movements.
        assertThat(deliberate).hasSize(3).allSatisfy(l -> assertThat(l).startsWith(today.toString()));
        assertThat(String.join("\n", deliberate))
                .contains("STOCK_VALUE ", "STOCK_VALUE_ACCOUNT ", "STOCK_MOVEMENT ", "RAW_INVENTORY");

        // The state key: yesterday's result for FINANCE and ADMIN, nothing for the planner.
        var state = json(query(DemoPersonas.FINANCE, "/api/state?days=7").andExpect(status().isOk()));
        assertThat(section(state, "reconciliation"))
                .containsEntry("date", today.minusDays(1).toString())
                .containsEntry("balanced", true);
        assertThat(json(query(DemoPersonas.PLANNER, "/api/state?days=7").andExpect(status().isOk())))
                .doesNotContainKey("reconciliation");

        // The trial client (POS + Accounts + Inventory) starts empty and balanced.
        var trial = rows("""
                SELECT u.id,u.tenant_id,u.email,u.name FROM users u JOIN tenants t ON t.id=u.tenant_id
                WHERE lower(u.email)='demo.trial@dexlanka.test'""");
        assertThat(trial).as("the trial persona").hasSize(1);
        var trialAdmin = new Actor(
                (String) trial.getFirst().get("id"),
                (String) trial.getFirst().get("tenant_id"),
                (String) trial.getFirst().get("email"),
                (String) trial.getFirst().get("name"),
                "ADMIN");
        var trialReport = reconciliation.daily(trialAdmin, null);
        assertThat((Map<String, Object>) trialReport.get("summary")).containsEntry("balanced", true);

        // The Choice Of Collection demo client (POS + Accounts + Inventory, seeded after every other seed) balances
        // today.
        var client = rows("""
                SELECT u.id,u.tenant_id,u.email,u.name FROM users u JOIN tenants t ON t.id=u.tenant_id
                WHERE lower(u.email)='accounts@choiceofcollection.demo' AND t.name='Choice Of Collection' AND t.demo""");
        assertThat(client).as("the Choice Of Collection accountant").hasSize(1);
        var clientFinance = new Actor(
                (String) client.getFirst().get("id"),
                (String) client.getFirst().get("tenant_id"),
                (String) client.getFirst().get("email"),
                (String) client.getFirst().get("name"),
                "FINANCE");
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", clientFinance.tenant()))
                .isPositive();
        var clientFlags = new ArrayList<String>();
        var clientReport = reconciliation.daily(clientFinance, today.toString());
        for (var section : (List<Map<String, Object>>) clientReport.get("sections"))
            for (var line : (List<Map<String, Object>>) section.get("lines"))
                if (Boolean.TRUE.equals(line.get("flagged")))
                    clientFlags.add(line.get("code") + " " + line.get("scope") + ": " + line.get("detail"));
        assertThat(clientFlags)
                .as("flagged Choice Of Collection reconciliation lines today")
                .isEmpty();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> section(Map<String, Object> state, String key) {
        assertThat(state).as("/api/state").containsKey(key);
        return (Map<String, Object>) state.get(key);
    }

    private static long num(Object value) {
        return ((Number) value).longValue();
    }
}
