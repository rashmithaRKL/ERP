package lk.dexlanka.erp.bakery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import lk.dexlanka.erp.pos.CakeRBakersDemoSeed;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V125 demo: on the Choice Of Collection sample, the bake plan seed adds the ingredients with their stock, the recipes (with
 * sub-recipes), eight weeks of sales from the old till, the Poya days, last week's plans and one supplier price rise
 * that takes the fish bun below its target margin; the owner's screens read it, the books balance, a rerun adds nothing.
 */
class BakeryDemoSeedTest extends IntegrationTestBase {
    @Autowired
    CakeRBakersDemoSeed cakeRBakers;

    @Autowired
    BakeryDemoSeed seed;

    @Autowired
    WorkspaceLookup workspaces;

    @Test
    void theCakeRBakersShopGetsRecipesHistoryPoyaDaysPlansAndOneMarginAlert() throws Exception {
        OperatorFixture.operator(db(), "unused");
        forget();
        try {
            assertThat(seed.seed()).as("no workspace yet").isFalse();
            cakeRBakers.seed();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
            assertThat(seed.seed()).isTrue();

            assertThat(count("SELECT count(*) FROM items WHERE tenant_id=? AND type='RAW_MATERIAL'", tenant))
                    .isEqualTo(BakeryDemoSeed.INGREDIENTS.length);
            assertThat(count("SELECT count(*) FROM bake_recipes WHERE tenant_id=? AND active", tenant))
                    .isEqualTo(BakeryDemoSeed.RECIPES.length);
            assertThat(count("SELECT count(*) FROM bake_calendar_days WHERE tenant_id=? AND kind='POYA'", tenant))
                    .isEqualTo(3);
            assertThat(count("SELECT count(*) FROM bake_sales_history WHERE tenant_id=?", tenant))
                    .isGreaterThan(20L * BakeryDemoSeed.DAILY.size());
            assertThat(count("SELECT count(*) FROM bake_plans WHERE tenant_id=? AND status='CONFIRMED'", tenant))
                    .isEqualTo(7);
            // Every ingredient's opening stock came in through posted adjustments, under the approval limit.
            assertThat(count(
                            "SELECT count(*) FROM stock_adjustments WHERE tenant_id=? AND status='POSTED' AND notes LIKE 'Demo opening stock of baking%'",
                            tenant))
                    .isPositive();
            assertThat(count(
                            "SELECT count(*) FROM stock_adjustments WHERE tenant_id=? AND status<>'POSTED' AND notes LIKE 'Demo opening stock of baking%'",
                            tenant))
                    .isZero();

            // The mackerel rise is the one alert: the fish bun, below the workspace's 25 %.
            var owner = actor(tenant, DemoAccounts.CLIENT_OWNER_EMAIL);
            var margins = json(query(owner, "/api/bakery/margins").andExpect(status().isOk()));
            var products = list(margins, "products");
            var alerts = rows(
                    "SELECT i.sku,m.cause,m.margin_pct FROM margin_alerts m JOIN items i ON i.tenant_id=m.tenant_id AND i.id=m.item_id WHERE m.tenant_id=? AND m.status='OPEN'",
                    tenant);
            assertThat(alerts).as("open alerts; margins: %s", summary(products)).hasSize(1);
            assertThat(alerts.getFirst()).containsEntry("sku", "PS-FISHBUN");
            assertThat(str(alerts.getFirst(), "cause")).contains("Canned mackerel Rs. 2000/kg");
            assertThat(dec(alerts.getFirst().get("margin_pct"))).isBetween(bd("15"), bd("25"));
            assertThat(products)
                    .allSatisfy(p -> assertThat(p.get("price") == null || p.get("unit_cost") != null)
                            .isTrue());

            // Tomorrow's plan suggests every daily product and the sheet has its sections.
            var plan = json(query(owner, "/api/bakery/plan").andExpect(status().isOk()));
            var suggestions = list(plan, "suggestions");
            assertThat(suggestions).extracting(x -> x.get("sku")).containsAll(BakeryDemoSeed.DAILY.keySet());
            assertThat(suggestions)
                    .extracting(x -> x.get("section"))
                    .contains("Bread", "Cakes", "Short eats", "Pastries");
            assertThat(suggestions)
                    .filteredOn(x -> "AVAILABLE".equals(x.get("status")))
                    .hasSizeGreaterThanOrEqualTo(BakeryDemoSeed.DAILY.size());
            var results = json(query(owner, "/api/bakery/results").andExpect(status().isOk()));
            assertThat(list(results, "plans")).hasSize(7);
            assertThat(results.get("accuracy_pct")).isNotNull();
            var state = json(query(owner, "/api/state?days=14").andExpect(status().isOk()));
            @SuppressWarnings("unchecked")
            var bakery = (Map<String, Object>) state.get("bakery");
            assertThat(bakery).containsEntry("below_margin", 1);
            @SuppressWarnings("unchecked")
            var tomorrow = (Map<String, Object>) bakery.get("tomorrow");
            assertThat(tomorrow).containsEntry("status", "SUGGESTED");
            assertThat(((Number) tomorrow.get("products")).intValue()).isPositive();
            // Bread sells the day it is baked: the opening loaves that came in today are not tomorrow's stock.
            assertThat(suggestions)
                    .filteredOn(x -> "Bread".equals(x.get("section")))
                    .isNotEmpty()
                    .allSatisfy(x -> {
                        assertThat(dec(x.get("on_hand")))
                                .as("%s on hand", x.get("sku"))
                                .isZero();
                        assertThat(dec(x.get("suggested_quantity")))
                                .as("%s", x.get("reason"))
                                .isPositive();
                    });

            // The books balance.
            assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", tenant))
                    .isZero();

            // A rerun adds nothing.
            long keys = count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant);
            assertThat(seed.seed()).isFalse();
            assertThat(count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant))
                    .isEqualTo(keys);

            // A workspace seeded with the first V125 shelf lives (days after baking, opening bread kept three days) is
            // corrected once on the next start, through the recipe command.
            for (var e : BakeryDemoSeed.V125_SHELF_LIFE.entrySet())
                update(
                        "UPDATE bake_recipes SET shelf_life_days=? WHERE tenant_id=? AND item_id=(SELECT id FROM items WHERE tenant_id=? AND sku=?)",
                        e.getValue(),
                        tenant,
                        tenant,
                        e.getKey());
            update(
                    "UPDATE lots SET expiry_date=expiry_date+2 WHERE tenant_id=? AND source_id='CAKER-OPENING' AND item_id IN (SELECT id FROM items WHERE tenant_id=? AND sku LIKE 'BR-%')",
                    tenant, tenant);
            assertThat(dec(bread(owner).get("on_hand"))).isPositive();
            assertThat(seed.seed()).isFalse();
            assertThat(count(
                            "SELECT count(*) FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v125-shelf-life-fix-%'",
                            tenant))
                    .isEqualTo(BakeryDemoSeed.V125_SHELF_LIFE.size());
            assertThat(count(
                            "SELECT count(*) FROM bake_recipes b JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.item_id WHERE b.tenant_id=? AND i.sku LIKE 'BR-%' AND b.shelf_life_days<>1",
                            tenant))
                    .isZero();
            assertThat(dec(bread(owner).get("on_hand"))).isZero();
            assertThat(count(
                            "SELECT count(*) FROM lots l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id WHERE l.tenant_id=? AND l.source_id='CAKER-OPENING' AND i.sku LIKE 'BR-%' AND l.expiry_date<>?",
                            tenant, Store.today()))
                    .isZero();
            keys = count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant);
            assertThat(seed.seed()).isFalse();
            assertThat(count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant))
                    .isEqualTo(keys);
        } finally {
            forget();
        }
    }

    private void forget() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant != null) removeTenant(tenant);
        update("DELETE FROM platform_idempotency_keys WHERE request_key LIKE 'demo-cakerbakers-%'");
    }

    /** Tomorrow's sandwich loaf line. */
    private Map<String, Object> bread(Actor owner) throws Exception {
        var plan = json(query(owner, "/api/bakery/plan").andExpect(status().isOk()));
        return list(plan, "suggestions").stream()
                .filter(x -> "BR-SANDWICH".equals(x.get("sku")))
                .findFirst()
                .orElseThrow();
    }

    private Actor actor(String tenant, String email) {
        var u = row("SELECT id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?", tenant, email);
        return new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> body, String key) {
        return (List<Map<String, Object>>) body.get(key);
    }

    private static String summary(List<Map<String, Object>> products) {
        return products.stream()
                .map(p -> p.get("sku") + " cost " + p.get("unit_cost") + " net " + p.get("price") + " margin "
                        + p.get("margin_pct") + "% (target " + p.get("threshold_pct") + ")")
                .toList()
                .toString();
    }
}
