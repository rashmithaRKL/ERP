package lk.dexlanka.erp.backdating;

import java.time.LocalDate;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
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
 * MB-27h demo data (fictional), after every other demo seed (their backdated demonstration documents are already
 * posted): the demo administrator switches the backdating window on (30 days), and the accountant persona asks to
 * record a customer receipt dated 45 days ago (or the first open day after a closed period, if still before the
 * window), which waits for the administrator's approval in the attention center.
 *
 * <p>Idempotent: skipped once a {@code demo-v102-} key exists; runs in its own transaction.
 */
@Component
@Order(DemoSeed.ORDER + 1020)
@SeedsWorkspace(DemoPersonas.TENANT)
public class BackdatingDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(BackdatingDemoSeed.class);
    static final String CUSTOMER = "Ceylon Beverage Industries";

    private final Store s;
    private final BackdatingService service;
    private final TransactionTemplate tx;
    private final boolean demo;

    BackdatingDemoSeed(
            Store s,
            BackdatingService service,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.service = service;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo
                || s.list("SELECT 1 FROM tenants WHERE id=?", DemoPersonas.TENANT)
                        .isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Backdating window demo data (V102) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v102-} command has run. */
    public void seed() {
        String t = DemoPersonas.TENANT;
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v102-%' LIMIT 1", t)
                .isEmpty()) return;
        service.settings(
                DemoPersonas.ADMIN,
                new BackdatingCommands.Settings(true, BackdatingControl.DEFAULT_WINDOW_DAYS),
                "demo-v102-settings");
        var customer = s.list("SELECT id FROM partners WHERE tenant_id=? AND name=? LIMIT 1", t, CUSTOMER);
        if (customer.isEmpty()
                || s.list("SELECT 1 FROM users WHERE tenant_id=? AND id=?", t, DemoPersonas.FINANCE.id())
                        .isEmpty()) return;
        LocalDate start = Store.today().minusDays(BackdatingControl.DEFAULT_WINDOW_DAYS);
        LocalDate date = Store.today().minusDays(45);
        var closed = s.list(
                "SELECT MAX(end_date)::text AS end_date FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed",
                t);
        Object lastClosed = closed.getFirst().get("end_date");
        if (lastClosed != null) {
            LocalDate firstOpen = LocalDate.parse(lastClosed.toString()).plusDays(1);
            if (date.isBefore(firstOpen)) date = firstOpen;
        }
        if (!date.isBefore(start)
                || !s.list(
                                "SELECT 1 FROM fiscal_years WHERE tenant_id=? AND in_company(fiscal_years.company_id) AND status='CLOSED' AND start_date<=? AND end_date>=?",
                                t,
                                date,
                                date)
                        .isEmpty()) return;
        service.request(
                DemoPersonas.FINANCE,
                new BackdatingCommands.Request(
                        BackdatingDocument.CUSTOMER_RECEIPT.name(),
                        String.valueOf(customer.getFirst().get("id")),
                        date.toString(),
                        "Demonstration: cheque handed to the sales office on this date and found in the safe today"),
                "demo-v102-request-receipt");
    }
}
