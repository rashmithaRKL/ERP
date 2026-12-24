package lk.dexlanka.erp.industry;

import java.util.List;
import java.util.Map;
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
 * V83 demo data (fictional), through the real apply command as the demo administrator: a small, non-conflicting part
 * of the plastics and packaging package version 1.0.0 — its units, categories, template items, scrap reason codes,
 * quality plans and BOM drafts — so the applied history, the created drafts waiting for review and the attention item
 * appear. Work centers, routings, maintenance plans, accounts and approval policies stay previewable, as does the newer
 * version 1.1.0 and the food and beverage package. Template items carry no safety stock, so planning is unchanged.
 *
 * <p>Idempotent: skipped once a {@code demo-v53-} key exists; runs in its own transaction.
 */
@Component
@Order(DemoSeed.ORDER + 530)
@SeedsWorkspace(DemoPersonas.TENANT)
public class IndustryDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(IndustryDemoSeed.class);
    static final String PACKAGE = "plastics-packaging";
    static final String VERSION = "1.0.0";
    static final List<String> SECTIONS =
            List.of("UNITS", "CATEGORIES", "ITEMS", "REASON_CODES", "QUALITY_PLANS", "BOMS");

    private final Store s;
    private final IndustryPackageService packages;
    private final TransactionTemplate tx;
    private final boolean demo;

    IndustryDemoSeed(
            Store s,
            IndustryPackageService packages,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.packages = packages;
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
            log.warn("Industry package demo data (V83) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v53-} command has run. */
    public void seed() {
        if (!s.list(
                        "SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v53-%' LIMIT 1",
                        DemoPersonas.TENANT)
                .isEmpty()) return;
        packages.apply(
                DemoPersonas.ADMIN,
                PACKAGE,
                VERSION,
                new IndustryCommands.Apply(SECTIONS, Map.of(), List.of()),
                "demo-v53-plastics-1");
    }
}
