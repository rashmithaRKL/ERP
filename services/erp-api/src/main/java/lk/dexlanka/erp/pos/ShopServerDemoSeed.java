package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.TenantScope;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V126 demo: the Choice Of Collection sample client ({@link CakeRBakersDemoSeed}) has one paired "Front shop server" for its
 * bakery and shop, online, with two earlier forwarding runs (one after a 38-minute internet outage: 37 offline sales
 * synced, 2 needed review). Demo data only: no shop server computer exists, so its credential is a hash of a secret
 * nobody holds, and while the demo runs its heartbeat is refreshed every minute so it stays online.
 *
 * <p>Demo profile only (never the hosted demo); once per workspace (skipped when a shop server of that name exists).
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1260)
public class ShopServerDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(ShopServerDemoSeed.class);
    static final String NAME = "Front shop server";

    private final Store s;
    private final WorkspaceLookup workspaces;
    private final TransactionTemplate tx;
    private final boolean demo;

    ShopServerDemoSeed(
            Store s,
            WorkspaceLookup workspaces,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.workspaces = workspaces;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo) return;
        String tenant = client();
        if (tenant == null) return;
        try {
            TenantContext.run(tenant, () -> tx.executeWithoutResult(status -> seedInto(tenant, "FRONT")));
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection shop server demo was not added: {}", e.getMessage());
        }
    }

    /** While the demo runs, the sample shop server keeps reporting in. */
    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    void heartbeat() {
        if (!demo) return;
        String tenant = client();
        if (tenant != null) TenantScope.run(tenant, "Demo shop server heartbeat", () -> beat(tenant));
    }

    private String client() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) return null;
        // tenants has no row-level security; only the demo client is ever touched.
        return s.list("SELECT 1 FROM tenants WHERE id=? AND demo AND name=?", tenant, DemoAccounts.CLIENT)
                        .isEmpty()
                ? null
                : tenant;
    }

    /**
     * The sample shop server of the site of register {@code registerCode}, created by the workspace's first
     * administrator; false when it exists already or the workspace lacks the register or an administrator.
     */
    boolean seedInto(String tenant, String registerCode) {
        if (!s.list("SELECT 1 FROM shop_servers WHERE tenant_id=? AND name=?", tenant, NAME)
                .isEmpty()) return false;
        var site = s.list("""
                SELECT w.factory_id FROM pos_registers r JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id
                WHERE r.tenant_id=? AND r.code=?""", tenant, registerCode);
        var admin = s.list(
                "SELECT id FROM users WHERE tenant_id=? AND role='ADMIN' AND active ORDER BY created_at,id LIMIT 1",
                tenant);
        if (site.isEmpty() || admin.isEmpty()) return false;
        if (!s.list(
                        "SELECT 1 FROM shop_servers WHERE tenant_id=? AND site_id=? AND status<>'REVOKED'",
                        tenant,
                        site.getFirst().get("factory_id"))
                .isEmpty()) return false;
        String id = Store.id();
        OffsetDateTime now = OffsetDateTime.now(Store.BUSINESS_ZONE);
        s.db().update(
                        """
                        INSERT INTO shop_servers(id,tenant_id,site_id,name,status,credential_hash,paired_at,paired_host,created_by,
                            created_at,last_heartbeat_at,last_address,version,connectivity,last_sync_at)
                        VALUES(?,?,?,?,'PAIRED',?,?,'FRONT-COUNTER-PC',?,?,now(),'192.168.1.20','0.1.0','ONLINE',?)""",
                        id,
                        tenant,
                        site.getFirst().get("factory_id"),
                        NAME,
                        Store.sha256(ShopServerService.secret()),
                        now.minusDays(9),
                        str(admin.getFirst(), "id"),
                        now.minusDays(9),
                        now.minusDays(1).with(LocalTime.of(19, 5)));
        // Three days ago the shop's internet was down 10:42 to 11:20; the shop server held the sales and forwarded
        // them.
        var outage = now.minusDays(3).with(LocalTime.of(10, 42));
        run(tenant, id, "demo-v126-run-outage", outage, outage.plusMinutes(39), 37, 35, 2, 0);
        var evening = now.minusDays(1).with(LocalTime.of(19, 2));
        run(tenant, id, "demo-v126-run-evening", evening, evening.plusMinutes(3), 6, 6, 0, 0);
        return true;
    }

    private void run(
            String tenant,
            String server,
            String key,
            OffsetDateTime offlineSince,
            OffsetDateTime finished,
            int sent,
            int posted,
            int flagged,
            int held) {
        s.db().update(
                        """
                        INSERT INTO shop_server_syncs(id,tenant_id,shop_server_id,run_key,status,started_at,finished_at,offline_since,
                            sent,posted,flagged,held,refused)
                        VALUES(?,?,?,?,'FINISHED',?,?,?,?,?,?,?,0)""",
                        Store.id(),
                        tenant,
                        server,
                        key,
                        finished.minusMinutes(1),
                        finished,
                        offlineSince,
                        sent,
                        posted,
                        flagged,
                        held);
    }

    private void beat(String tenant) {
        s.db().update("""
                UPDATE shop_servers SET last_heartbeat_at=now(),connectivity='ONLINE',offline_since=NULL,queue_length=0
                WHERE tenant_id=? AND name=? AND status='PAIRED'""", tenant, NAME);
    }
}
