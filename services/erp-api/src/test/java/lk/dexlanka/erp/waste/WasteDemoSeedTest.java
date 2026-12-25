package lk.dexlanka.erp.waste;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.bakery.BakeryDemoSeed;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import lk.dexlanka.erp.pos.CakeRBakersDemoSeed;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V128 demo: on the Choice Of Collection sample (after its seed and the V125 bake plan), the waste seed adds the shop's
 * waste settings, an evening and a day-old markdown, four weeks of the paper waste book (bread a few per cent, cakes
 * less, one bad Poya day), a chilled delivery expiring this week with its alerts, and this morning's dropped tray
 * through the leftovers screen; today's leftovers wait for the evening, the books balance and a rerun adds nothing.
 */
class WasteDemoSeedTest extends IntegrationTestBase {
    @Autowired
    CakeRBakersDemoSeed cakeRBakers;

    @Autowired
    BakeryDemoSeed bakery;

    @Autowired
    WasteDemoSeed seed;

    @Autowired
    WorkspaceLookup workspaces;

    @Test
    void theCakeRBakersShopGetsAWasteBookMarkdownsExpiringStockAndTodaysLeftovers() throws Exception {
        OperatorFixture.operator(db(), "unused");
        forget();
        try {
            assertThat(seed.seed()).as("no workspace yet").isFalse();
            cakeRBakers.seed();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
            assertThat(seed.seed()).as("no bake plan data yet").isFalse();
            assertThat(bakery.seed()).isTrue();
            assertThat(seed.seed()).isTrue();
            var owner = actor(tenant, DemoAccounts.CLIENT_OWNER_EMAIL);
            LocalDate today = Store.today();

            assertThat(rows(
                            "SELECT kind,percent FROM markdown_rules WHERE tenant_id=? AND active ORDER BY kind",
                            tenant))
                    .extracting(r -> r.get("kind"))
                    .containsExactly("DAY_OLD", "EVENING");
            long days = count(
                    "SELECT COUNT(*) FROM waste_records WHERE tenant_id=? AND kind='IMPORTED' AND business_date BETWEEN ? AND ?",
                    tenant,
                    today.minusDays(WasteDemoSeed.HISTORY_DAYS),
                    today.minusDays(1));
            assertThat(days).isGreaterThanOrEqualTo(WasteDemoSeed.HISTORY_DAYS - 1);

            // Four weeks: bread and short eats a few per cent of what they sold, cakes less; the Poya day stands out.
            var report = json(query(
                            owner,
                            "/api/waste/report?from=" + today.minusDays(WasteDemoSeed.HISTORY_DAYS) + "&to="
                                    + today.minusDays(1) + "&group=week")
                    .andExpect(status().isOk()));
            var headline = map(report, "headline");
            assertThat(dec(headline.get("money_lost"))).isPositive();
            assertThat(dec(headline.get("waste_pct"))).isBetween(bd("2"), bd("12"));
            var products = list(report, "products");
            assertThat(products)
                    .filteredOn(p -> str(p, "sku").startsWith("BR-SANDWICH"))
                    .singleElement()
                    .satisfies(p -> assertThat(dec(p.get("waste_pct"))).isBetween(bd("3"), bd("12")));
            assertThat(products)
                    .filteredOn(p -> str(p, "sku").startsWith("CC-"))
                    .allSatisfy(p -> assertThat(dec(p.get("waste_pct"))).isLessThan(bd("6")));
            var poya = rows(
                    "SELECT day FROM bake_calendar_days WHERE tenant_id=? AND kind='POYA' AND day BETWEEN ? AND ?",
                    tenant,
                    today.minusDays(WasteDemoSeed.HISTORY_DAYS),
                    today.minusDays(1));
            assertThat(poya).hasSize(1);
            var daily = list(
                    json(query(
                                    owner,
                                    "/api/waste/report?from=" + today.minusDays(WasteDemoSeed.HISTORY_DAYS) + "&to="
                                            + today.minusDays(1) + "&group=day")
                            .andExpect(status().isOk())),
                    "trend");
            String poyaDay = String.valueOf(poya.getFirst().get("day"));
            var worst = daily.stream()
                    .max((x, y) -> dec(x.get("waste_pct")).compareTo(dec(y.get("waste_pct"))))
                    .orElseThrow();
            assertThat(worst).containsEntry("period", poyaDay);
            assertThat(dec(worst.get("waste_pct"))).isGreaterThan(bd("10"));

            // The chilled delivery: milk, cream and cream cheese expire this week, the eggs later.
            var expiry = json(query(owner, "/api/waste/expiry").andExpect(status().isOk()));
            assertThat(dec(map(expiry, "totals").get("week_value"))).isEqualByComparingTo("8880.00");
            assertThat(count("SELECT COUNT(*) FROM stock_expiry_alerts WHERE tenant_id=? AND status='OPEN'", tenant))
                    .isEqualTo(3);
            // The owner is told by SMS and e-mail: the scan's event waits in the outbox for the notifications centre.
            assertThat(count(
                            "SELECT COUNT(*) FROM notification_event_channels WHERE tenant_id=? AND event_key='STOCK_EXPIRING' AND enabled",
                            tenant))
                    .isEqualTo(2);
            assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='STOCK_EXPIRING'", tenant))
                    .isEqualTo(1);
            // This morning's dropped tray went through the leftovers screen; the evening's leftovers wait.
            assertThat(rows(
                            "SELECT kind,waste_value FROM waste_records WHERE tenant_id=? AND kind='LEFTOVERS' AND business_date=?",
                            tenant,
                            today))
                    .singleElement()
                    .satisfies(r -> assertThat(dec(r.get("waste_value"))).isPositive());
            assertThat(dec(decimal(
                            "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account='WASTE_EXPENSE'",
                            tenant)))
                    .isPositive();
            var leftovers = json(query(owner, "/api/waste/leftovers").andExpect(status().isOk()));
            assertThat(list(leftovers, "lines")).isNotEmpty();
            var state = json(query(owner, "/api/state?days=14").andExpect(status().isOk()));
            var waste = map(state, "waste");
            assertThat(((Number) map(waste, "leftovers").get("lots")).intValue())
                    .isPositive();
            assertThat(dec(map(waste, "expiring").get("week_value"))).isEqualByComparingTo("8880.00");
            // The bake plan's results show the waste of its days.
            var results = json(query(owner, "/api/bakery/results").andExpect(status().isOk()));
            assertThat(dec(results.get("waste_cost"))).isPositive();

            // The books balance.
            assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", tenant))
                    .isZero();

            // A rerun adds nothing.
            long keys = count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant);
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

    private Actor actor(String tenant, String email) {
        var u = row("SELECT id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?", tenant, email);
        return new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> body, String key) {
        return (List<Map<String, Object>>) body.get(key);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> body, String key) {
        return (Map<String, Object>) body.get(key);
    }
}
