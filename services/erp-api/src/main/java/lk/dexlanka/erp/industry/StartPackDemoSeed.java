package lk.dexlanka.erp.industry;

import static lk.dexlanka.erp.platform.Store.str;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V133 demo data of the Choice Of Collection sample client (demo profile only, after its own seeds): the shop shows as
 * the bakery and cake shop start pack applied. Only the pack's shop profile section is applied, through the real apply
 * command as the owner ({@code demo-v133-} key), so every shop page and overview card the client uses stays on and no
 * sample product joins its real catalogue; the Shop type screen still previews the rest of the pack (its categories
 * show as existing, its sample products and till prices as new) and the other three packs.
 *
 * <p>Skipped once a {@code demo-v133-} key exists in the workspace or the workspace already has a shop profile. One
 * transaction, rolled back and logged on failure.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1330)
public class StartPackDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(StartPackDemoSeed.class);
    static final String K = "demo-v133-";
    static final String PACKAGE = "bakery-shop";
    static final String VERSION = "1.0.0";

    private final Store s;
    private final WorkspaceLookup workspaces;
    private final IndustryPackageService packages;
    private final TransactionTemplate tx;
    private final boolean demo;

    StartPackDemoSeed(
            Store s,
            WorkspaceLookup workspaces,
            IndustryPackageService packages,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.workspaces = workspaces;
        this.packages = packages;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (demo) seed();
    }

    /** Seeds the Choice Of Collection workspace once; false when it is missing, already seeded, or the run failed. */
    public boolean seed() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) return false;
        // tenants has no row-level security; only the demo workspace is ever seeded.
        if (s.list("SELECT 1 FROM tenants WHERE id=? AND demo AND name=?", tenant, DemoAccounts.CLIENT)
                .isEmpty()) return false;
        try {
            return Boolean.TRUE.equals(TenantContext.call(tenant, () -> tx.execute(status -> data(tenant))));
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection start pack demo data was not added: {}", e.getMessage());
            return false;
        }
    }

    boolean data(String tenant) {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE ? LIMIT 1", tenant, K + "%")
                        .isEmpty()
                || !s.list("SELECT 1 FROM shop_profiles WHERE tenant_id=?", tenant)
                        .isEmpty()) return false;
        var rows = s.list(
                "SELECT id,tenant_id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?",
                tenant,
                DemoAccounts.CLIENT_OWNER_EMAIL);
        if (rows.size() != 1) return false;
        var u = rows.getFirst();
        var owner = new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
        packages.apply(
                owner,
                PACKAGE,
                VERSION,
                new IndustryCommands.Apply(List.of(Section.SHOP_PROFILE.name()), Map.of(), List.of()),
                K + "bakery-profile");
        return true;
    }
}
