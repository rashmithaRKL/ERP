package lk.dexlanka.erp.companies;

import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.SeedsWorkspace;
import lk.dexlanka.erp.platform.Store;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * MB-28a demo: a second, empty company "DexLanka Exports (demo)" (code {@code EXPORT}) in the demo workspace, with the
 * administrator (who creates it) and the accountant (FINANCE) as members, so the company switcher and the isolation of
 * every page can be tried. Created once through the company commands (keys {@code demo-v121-…}); changes made later in
 * the demo are kept.
 */
@Component
@Order(DemoSeed.ORDER + 1210)
@SeedsWorkspace(DemoPersonas.TENANT)
public class CompanyDemoSeed implements ApplicationRunner {
    static final String CODE = "EXPORT";

    private final Store s;
    private final CompanyService companies;
    private final boolean demo;

    CompanyDemoSeed(Store s, CompanyService companies, @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.companies = companies;
        this.demo = demo;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (demo) seed();
    }

    /** Creates the demo company once (no-op without the demo workspace or when {@code EXPORT} exists). */
    @Transactional
    public void seed() {
        String tenant = DemoPersonas.TENANT;
        if (s.list("SELECT 1 FROM tenants WHERE id=? AND demo", tenant).isEmpty()) return;
        if (!s.list("SELECT 1 FROM companies WHERE tenant_id=? AND code=?", tenant, CODE)
                .isEmpty()) return;
        if (s.list("SELECT 1 FROM users WHERE tenant_id=? AND id=? AND active", tenant, DemoPersonas.ADMIN.id())
                .isEmpty()) return;
        String id = Store.str(
                companies.create(
                        DemoPersonas.ADMIN,
                        new CompanyCommands.Create(
                                CODE, "DexLanka Exports (demo)", "DexLanka Exports (Private) Limited"),
                        "demo-v121-company-export"),
                "id");
        if (!s.list("SELECT 1 FROM users WHERE tenant_id=? AND id=? AND active", tenant, DemoPersonas.FINANCE.id())
                .isEmpty())
            companies.grant(
                    DemoPersonas.ADMIN,
                    id,
                    new CompanyCommands.Member(DemoPersonas.FINANCE.id(), "FINANCE"),
                    "demo-v121-member-finance");
    }
}
