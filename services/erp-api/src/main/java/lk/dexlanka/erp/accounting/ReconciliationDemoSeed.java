package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.List;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.SeedsWorkspace;
import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MB-27f demo (fictional): one deliberate, clearly labelled reconciliation difference on the day the seed runs, so
 * the daily reconciliation shows what a break looks like while every earlier demo day stays clean. The accountant
 * persona posts a manual journal to materials inventory (a "count gain" booked by journal instead of a stock
 * adjustment, approved by the administrator): the stock ledger never sees it, so Accounting → Reconciliation flags
 * the stock lines of that day (valuation, materials account and the day's movements) and points at the journal. It
 * stays until someone reverses the journal, which the report never does itself.
 *
 * <p>Runs after every other seed ({@code ORDER + 1190}), through the public journal commands, in its own transaction.
 * Idempotent: skipped once any {@code demo-v119-} key exists, without the demo tenant, or when today's period is
 * closed.
 */
@Component
@Order(DemoSeed.ORDER + 1190)
@SeedsWorkspace(DemoPersonas.TENANT)
public class ReconciliationDemoSeed implements ApplicationRunner {
    /** The journal's narration starts with this label (tests and the docs find the difference by it). */
    public static final String LABEL = "MB-27f demo: deliberate reconciliation difference";

    static final BigDecimal AMOUNT = new BigDecimal("1250.00");

    private static final Logger log = LoggerFactory.getLogger(ReconciliationDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;
    private static final Actor ADMIN = DemoPersonas.ADMIN;
    private static final Actor FINANCE = DemoPersonas.FINANCE;

    private final Store s;
    private final ManualJournalService journals;
    private final TransactionTemplate tx;
    private final boolean demo;

    ReconciliationDemoSeed(
            Store s,
            ManualJournalService journals,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.journals = journals;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Reconciliation demo difference (MB-27f) was not added: {}", e.getMessage());
        }
    }

    /** True once the seed's commands have run. */
    public boolean seeded() {
        return !s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v119-%' LIMIT 1", T)
                .isEmpty();
    }

    public void seed() {
        if (seeded()) return;
        var today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        T,
                        today)
                .isEmpty()) return;
        if (s.list("SELECT 1 FROM users WHERE tenant_id=? AND id=?", T, FINANCE.id())
                .isEmpty()) return;
        String id = str(
                journals.create(
                        FINANCE,
                        new AccountingCommands.Journal(
                                today.toString(),
                                LABEL + ". Resin count gain booked by journal instead of a stock adjustment, so the"
                                        + " stock ledger never saw it. Reverse this journal to clear the difference.",
                                List.of(
                                        new AccountingCommands.Line(
                                                "RAW_INVENTORY", AMOUNT, null, "Count gain (not in the stock ledger)"),
                                        new AccountingCommands.Line(
                                                "INVENTORY_ADJUSTMENT", null, AMOUNT, "Count gain"))),
                        "demo-v119-difference"),
                "id");
        journals.submit(FINANCE, id, "demo-v119-difference-submit");
        if ("SUBMITTED"
                .equals(str(
                        s.one(
                                "SELECT status FROM manual_journals WHERE tenant_id=? AND in_company(manual_journals.company_id) AND id=?",
                                T,
                                id),
                        "status"))) journals.approve(ADMIN, id, "demo-v119-difference-approve");
    }
}
