package lk.dexlanka.erp.industry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import lk.dexlanka.erp.pos.CakeRBakersDemoSeed;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V133 demo: the Choice Of Collection sample shows the bakery and cake shop start pack applied (its shop profile only:
 * every page and card stays on, no sample product joins the real catalogue), the Shop type screen previews the rest of
 * the pack with the shop's own categories as existing, and a rerun adds nothing.
 */
class StartPackDemoSeedTest extends IntegrationTestBase {
    @Autowired
    CakeRBakersDemoSeed cakeRBakers;

    @Autowired
    StartPackDemoSeed seed;

    @Autowired
    WorkspaceLookup workspaces;

    @Test
    @SuppressWarnings("unchecked")
    void theChoiceOfCollectionShopShowsTheBakeryPackApplied() throws Exception {
        OperatorFixture.operator(db(), "unused");
        forget();
        try {
            assertThat(seed.seed()).as("no workspace yet").isFalse();
            cakeRBakers.seed();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
            long items = count("SELECT COUNT(*) FROM items WHERE tenant_id=?", tenant);
            assertThat(seed.seed()).isTrue();
            var owner = actor(tenant, DemoAccounts.CLIENT_OWNER_EMAIL);

            assertThat(row(
                            "SELECT shop_type,package_code,package_version FROM shop_profiles WHERE tenant_id=?",
                            tenant))
                    .containsEntry("shop_type", "BAKERY")
                    .containsEntry("package_code", "bakery-shop")
                    .containsEntry("package_version", "1.0.0");
            assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=?", tenant))
                    .isEqualTo(items);
            assertThat(count("SELECT COUNT(*) FROM industry_package_objects WHERE tenant_id=? AND sample", tenant))
                    .isZero();
            assertThat(count(
                            "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='SHOP_PROFILE_SET'",
                            tenant))
                    .isEqualTo(1);

            var me = (Map<String, Object>) json(query(owner, "/api/auth/me")).get("shop");
            assertThat(me.get("type")).isEqualTo("BAKERY");
            assertThat((List<String>) me.get("hiddenPages")).isEmpty();

            var overview = json(query(owner, "/api/admin/start-pack").andExpect(status().isOk()));
            assertThat(overview.get("firstRun")).isEqualTo(false);
            assertThat((Map<String, Object>) overview.get("profile")).containsEntry("package", "bakery-shop");
            assertThat((List<Object>) overview.get("packs")).hasSize(4);

            // The rest of the pack previews against the shop's own records: its categories and till exist.
            var preview = json(query(owner, "/api/admin/industry-packages/bakery-shop/versions/1.0.0/preview")
                    .andExpect(status().isOk()));
            var entries = (List<Map<String, Object>>) preview.get("entries");
            assertThat(entries)
                    .filteredOn(e -> "CATEGORIES:Cakes".equals(e.get("key")))
                    .singleElement()
                    .satisfies(e -> assertThat(e.get("status")).isEqualTo("EXISTS"));
            assertThat(entries)
                    .filteredOn(e -> "TILL".equals(e.get("section")))
                    .singleElement()
                    .satisfies(e -> assertThat(e.get("status")).isEqualTo("EXISTS"));
            assertThat(entries)
                    .filteredOn(e -> "SHOP_PROFILE".equals(e.get("section")))
                    .singleElement()
                    .satisfies(e -> assertThat(e.get("status")).isEqualTo("EXISTS"));

            // A rerun adds nothing.
            long keys = count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant);
            assertThat(seed.seed()).isFalse();
            assertThat(count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant))
                    .isEqualTo(keys);
        } finally {
            forget();
        }
    }

    @Test
    void anOrdinaryWorkspaceIsNeverSeeded() {
        // Another test class may have left the sample client's workspace behind: without it nothing is seeded.
        forget();
        var t = createTenant();
        assertThat(seed.seed()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM shop_profiles WHERE tenant_id=?", t.id()))
                .isZero();
    }

    private void forget() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant != null) removeTenant(tenant);
        update("DELETE FROM platform_idempotency_keys WHERE request_key LIKE 'demo-cakerbakers-%'");
    }

    private Actor actor(String tenant, String email) {
        var u = row("SELECT id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?", tenant, email);
        return new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
    }
}
