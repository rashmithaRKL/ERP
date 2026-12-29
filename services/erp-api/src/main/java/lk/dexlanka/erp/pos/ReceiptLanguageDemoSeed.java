package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.List;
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
 * Choice Of Collection demo (demo profile only, after its own seeds): the shop prints its receipts in English. A demo
 * database where the first V135 seed set the front counter to English with Sinhala and the cake counter to Sinhala is
 * set back to English once per register, through the real register edit ({@code demo-v135-english-} keys). A fresh
 * demo is already English and is left untouched, and a language the owner chooses afterwards is kept.
 *
 * <p>One transaction, rolled back and logged on failure.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1350)
public class ReceiptLanguageDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(ReceiptLanguageDemoSeed.class);
    static final String K = "demo-v135-english-";
    /** The sample registers whose receipts print in English. */
    static final List<String> REGISTERS = List.of("FRONT", "CAKE");

    private final Store s;
    private final WorkspaceLookup workspaces;
    private final PosSetupService setup;
    private final TransactionTemplate tx;
    private final boolean demo;

    ReceiptLanguageDemoSeed(
            Store s,
            WorkspaceLookup workspaces,
            PosSetupService setup,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.workspaces = workspaces;
        this.setup = setup;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (demo) seed();
    }

    /** Seeds the Choice Of Collection workspace once; the number of registers changed (0 when skipped or failed). */
    public int seed() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) return 0;
        // tenants has no row-level security; only the demo workspace is ever seeded.
        if (s.list("SELECT 1 FROM tenants WHERE id=? AND demo AND name=?", tenant, DemoAccounts.CLIENT)
                .isEmpty()) return 0;
        try {
            Integer changed = TenantContext.call(tenant, () -> tx.execute(status -> data(tenant)));
            return changed == null ? 0 : changed;
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection receipts were not set back to English: {}", e.getMessage());
            return 0;
        }
    }

    int data(String tenant) {
        var rows = s.list(
                "SELECT id,tenant_id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?",
                tenant,
                DemoAccounts.CLIENT_OWNER_EMAIL);
        if (rows.size() != 1) return 0;
        var u = rows.getFirst();
        var owner = new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
        int changed = 0;
        for (String code : REGISTERS) {
            String key = K + code.toLowerCase();
            if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key=?", tenant, key)
                    .isEmpty()) continue;
            var found = s.list(
                    "SELECT * FROM pos_registers WHERE tenant_id=? AND code=? AND receipt_language<>'EN'",
                    tenant,
                    code);
            if (found.isEmpty()) continue;
            var r = found.getFirst();
            setup.updateRegister(
                    owner,
                    str(r, "id"),
                    new PosCommands.Register(
                            str(r, "code"),
                            str(r, "name"),
                            str(r, "warehouse_id"),
                            str(r, "receipt_prefix"),
                            str(r, "receipt_width"),
                            str(r, "header_text"),
                            str(r, "footer_text"),
                            (Boolean) r.get("prices_include_tax"),
                            (BigDecimal) r.get("max_discount_pct"),
                            (Boolean) r.get("second_person_override"),
                            (BigDecimal) r.get("variance_threshold"),
                            (BigDecimal) r.get("cash_out_limit"),
                            (Boolean) r.get("active"),
                            null,
                            null,
                            "EN"),
                    key);
            changed++;
        }
        return changed;
    }
}
