package lk.dexlanka.erp.sites;

import static lk.dexlanka.erp.platform.Store.id;

import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.SeedsWorkspace;
import lk.dexlanka.erp.platform.Store;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Adds the raw-material warehouse persona once and preserves subsequent changes to their access. */
@Component
@Order(DemoSeed.ORDER + 370)
@SeedsWorkspace(DemoPersonas.TENANT)
public class SiteAccessDemoSeed implements ApplicationRunner {
    private static final String TENANT = DemoPersonas.TENANT;
    public static final String USER_ID = "demo-scoped";
    public static final String USER_EMAIL = "demo.scoped@dexlanka.test";

    private final Store s;
    private final PasswordEncoder passwords;
    private final boolean demo;

    SiteAccessDemoSeed(Store s, PasswordEncoder passwords, @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.passwords = passwords;
        this.demo = demo;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=? AND demo", TENANT).isEmpty()) return;
        if (!s.list("SELECT 1 FROM users WHERE tenant_id=? AND id=?", TENANT, USER_ID)
                .isEmpty()) return;
        int created = s.db().update("""
                INSERT INTO users(id,tenant_id,email,name,password_hash,role,warehouse_scoped)
                VALUES(?,?,?,'Nimashi Wijesinghe',?,'WAREHOUSE',true)
                ON CONFLICT DO NOTHING
                """, USER_ID, TENANT, USER_EMAIL, passwords.encode(id() + id()));
        if (created == 1)
            s.db().update(
                            "INSERT INTO user_warehouse_grants(tenant_id,user_id,warehouse_id) VALUES(?,?,'demo-raw')",
                            TENANT,
                            USER_ID);
    }
}
