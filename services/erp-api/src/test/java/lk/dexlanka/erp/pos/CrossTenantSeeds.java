package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;

import lk.dexlanka.erp.bakery.BakeryDemoSeed;
import lk.dexlanka.erp.branches.BranchDemoSeed;
import lk.dexlanka.erp.notifications.NotificationTestSupport;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import lk.dexlanka.erp.waste.WasteDemoSeed;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MB-1g test access: the Choice Of Collection sample workspace with everything its demo seeds add (V113 catalogue,
 * tills, sales, pickups and books; V119 photos; V124 notifications; V125 bake plan; V126 shop server; V127 payments;
 * V128 waste book; V132 second shop, branch order and transfer, wholesale customers), the
 * richest workspace the test database can hold, as the cross-tenant suite's target. Every seed is idempotent, and other
 * test classes share the same workspace.
 */
public final class CrossTenantSeeds {
    private CrossTenantSeeds() {}

    /** Seeds (or finds) the Choice Of Collection workspace and returns its owner. */
    public static Actor cakeRBakers(ApplicationContext context, JdbcTemplate fixtures) {
        OperatorFixture.operator(fixtures, "unused");
        context.getBean(CakeRBakersDemoSeed.class).seed();
        context.getBean(BakeryDemoSeed.class).seed();
        context.getBean(CakeRBakersPaymentsDemoSeed.class).seed();
        String tenant = context.getBean(WorkspaceLookup.class).ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) throw new IllegalStateException("The Choice Of Collection workspace was not seeded");
        var s = context.getBean(Store.class);
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        Actor owner = TenantContext.call(tenant, () -> {
            var u = s.one(
                    "SELECT id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?",
                    tenant,
                    DemoAccounts.CLIENT_OWNER_EMAIL);
            return new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
        });
        context.getBean(CakeRBakersImageSeed.class).add(owner);
        TenantContext.run(
                tenant,
                () -> tx.execute(
                        status -> context.getBean(ShopServerDemoSeed.class).seedInto(tenant, "FRONT")));
        NotificationTestSupport.runDemoSeed(context);
        context.getBean(WasteDemoSeed.class).seed();
        context.getBean(BranchDemoSeed.class).seed();
        return owner;
    }

    /** A shop server credential (V126) naming {@code tenant} and {@code serverId}, with {@code secret}. */
    public static String credential(String tenant, String serverId, String secret) {
        return ShopServerService.token(ShopServerService.CREDENTIAL_PREFIX, tenant, serverId, secret);
    }

    /** The workspace, shop server id and secret of a credential. */
    public static String[] parts(String credential) {
        return ShopServerService.parse(ShopServerService.CREDENTIAL_PREFIX, credential);
    }
}
