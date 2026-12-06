package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import lk.dexlanka.erp.IntegrationTestBase;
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
 * starts the runners ({@code DemoSeed} through {@code CostingDemoSeed}) against an empty database, so the V49 seed
 * (order +490) closes the previous fiscal year before the V50 (+500) and V51 (+510) seeds run. No seed may log a warning
 * (a failed seed rolls back and only logs one), the three features' data must all be there, and nothing may be posted
 * into the closed year after its closing journal. The individual {@code *DemoSeedTest}s build their chains by hand and
 * never run these three together.
 *
 * <p>Skipped in the first 60 days after a fiscal year ends, when the V49 seed legitimately leaves the year open because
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
    void theSeedsOfV49V50AndV51CoexistInStartupOrder() {
        LocalDate today = Store.today();
        LocalDate previousEnd = LocalDate.of(today.getMonthValue() >= 4 ? today.getYear() : today.getYear() - 1, 3, 31);
        LocalDate previousStart = previousEnd.minusYears(1).plusDays(1);
        assumeTrue(
                ChronoUnit.DAYS.between(previousEnd, today) > 60,
                "other demo seeds may date drafts in the fiscal year that just ended");

        // No seed (their loggers are named ...Seed) logged a warning or an error: none rolled back.
        assertThat(problems.events).as("all warnings and errors").noneMatch(e -> e.contains("Seed"));

        // V49: the previous fiscal year is closed by a posted closing journal; the current year stays open.
        assertThat(row("SELECT status FROM fiscal_years WHERE tenant_id=? AND start_date=?", T, previousStart))
                .containsEntry("status", "CLOSED");
        var closing = row(
                "SELECT created_at,posting_date::text AS d FROM journal_entries WHERE tenant_id=? AND source='CLOSING'",
                T);
        assertThat(closing).containsEntry("d", previousEnd.toString());
        assertThat(count(
                        "SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v49-%'", T))
                .isPositive();

        // V50: BANK is registered, the earlier statement (which includes the V49 postings dated in the closed year) is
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

        // V51: standards are approved, one draft awaits approval and the timed preform order was run and completed.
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
    }
}
