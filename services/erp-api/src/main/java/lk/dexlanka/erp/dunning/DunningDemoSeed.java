package lk.dexlanka.erp.dunning;

import static lk.dexlanka.erp.platform.Store.str;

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
 * V47 demo data (fictional), through the real commands as the demo personas, on top of the V26 receivables demo:
 *
 * <ul>
 *   <li>the default levels (seeded for every tenant by the migration and the tenant trigger);
 *   <li>one run issued by the accountant as of today to every customer due: the overdue Lanka Fresh Dairy invoice
 *       (second notice) and the older Serendib Foods invoice (final notice, which places Serendib on credit hold);
 *   <li>a dispute on the Island Consumer Products invoice (the freight charge) and a dunning block on Ceylon Beverage
 *       Industries, both after the run so that they do not change it.
 * </ul>
 *
 * Idempotent: skipped once any {@code demo-v47-} key exists; runs in its own transaction and is skipped when the
 * accountant persona is missing.
 */
@Component
@Order(DemoSeed.ORDER + 470)
@SeedsWorkspace(DemoPersonas.TENANT)
public class DunningDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DunningDemoSeed.class);
    private static final Actor FINANCE = DemoPersonas.FINANCE;
    private static final String T = DemoPersonas.TENANT;

    private final Store s;
    private final DunningService dunning;
    private final TransactionTemplate tx;
    private final boolean demo;

    DunningDemoSeed(
            Store s,
            DunningService dunning,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.dunning = dunning;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        if (s.list("SELECT 1 FROM users WHERE id=?", FINANCE.id()).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Dunning demo data (V47) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v47-} command has run. */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v47-%' LIMIT 1", T)
                .isEmpty()) return;
        var today = Store.today();
        var due = DunningRules.evaluate(s, T, today).proposals().stream()
                .map(DunningRules.Proposal::customerId)
                .toList();
        if (!due.isEmpty())
            dunning.issue(
                    FINANCE,
                    new DunningCommands.Issue(today.toString(), due, "Monthly collections run (demonstration data)"),
                    "demo-v47-run-1");

        var island = s.list(
                "SELECT id FROM customer_invoices WHERE tenant_id=? AND in_company(customer_invoices.company_id) AND customer_id='island' AND posted_at IS NOT NULL ORDER BY invoice_date,number LIMIT 1",
                T);
        if (!island.isEmpty())
            dunning.dispute(
                    FINANCE,
                    new DunningCommands.Dispute(
                            str(island.getFirst(), "id"),
                            "Customer disputes the freight charge for the second lorry load; awaiting the delivery note."),
                    "demo-v47-dispute-island");

        if (!s.list("SELECT 1 FROM partners WHERE tenant_id=? AND id='ceylon'", T)
                .isEmpty())
            dunning.block(
                    FINANCE,
                    new DunningCommands.Block(
                            "ceylon",
                            "Key account: collections handled by the sales director until the annual contract review.",
                            today.plusDays(60).toString()),
                    "demo-v47-block-ceylon");
    }
}
