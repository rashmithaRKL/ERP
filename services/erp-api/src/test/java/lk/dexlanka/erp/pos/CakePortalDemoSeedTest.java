package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.cakeportal.CakePortalDemoSeed;
import lk.dexlanka.erp.payments.PaymentsDemo;
import lk.dexlanka.erp.payments.PaymentsFixture;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * V131 Choice Of Collection online cake page demo (simulated PayHere sandbox, no external call): the page is on at
 * {@code /order/choice-of-collection} with four cakes; one request waits for its deposit, one was paid online and is a
 * cake order at the counter, and one wedding cake with a reference photo has a proposed change; the books stay balanced
 * and a second run adds nothing.
 */
class CakePortalDemoSeedTest extends IntegrationTestBase {
    @Autowired
    CakeRBakersDemoSeed seed;

    @Autowired
    CakeRBakersPaymentsDemoSeed payments;

    @Autowired
    CakePortalDemoSeed portal;

    @Autowired
    PaymentsDemo payhere;

    @Autowired
    WorkspaceLookup workspaces;

    private static final String COUNTS = """
            SELECT (SELECT count(*) FROM cake_portal_products WHERE tenant_id=?) AS products,
                   (SELECT count(*) FROM cake_portal_requests WHERE tenant_id=?) AS requests,
                   (SELECT count(*) FROM cake_portal_events WHERE tenant_id=?) AS events,
                   (SELECT count(*) FROM payment_intents WHERE tenant_id=?) AS intents,
                   (SELECT count(*) FROM journal_entries WHERE tenant_id=?) AS journals""";

    @Test
    void theSampleClientHasAnOrderPageWithThreeRequests() throws Exception {
        OperatorFixture.operator(db(), "unused");
        forget();
        try {
            seed.seed();
            PaymentsFixture.simulated(payhere);
            payments.seed();
            portal.seed();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);

            assertThat(row(
                            "SELECT enabled,slug,payhere,deposit_kind FROM cake_portal_settings WHERE tenant_id=?",
                            tenant))
                    .containsEntry("enabled", true)
                    .containsEntry("slug", "choice-of-collection")
                    .containsEntry("payhere", true)
                    .containsEntry("deposit_kind", "PERCENT");
            assertThat(rows(
                            "SELECT code FROM cake_portal_products WHERE tenant_id=? AND active ORDER BY sort_order",
                            tenant))
                    .extracting(p -> p.get("code"))
                    .containsExactly("CHOC-FUDGE", "RED-VELVET", "RIBBON", "WEDDING");
            var requests = rows(
                    "SELECT customer_name,status,pickup_id,paid_via FROM cake_portal_requests WHERE tenant_id=? ORDER BY created_at,id",
                    tenant);
            assertThat(requests)
                    .extracting(r -> r.get("customer_name") + " " + r.get("status"))
                    .containsExactly(
                            "Nimali Perera AWAITING_DEPOSIT",
                            "Kasun Fernando CONFIRMED",
                            "Priya Shanmugam CHANGE_PROPOSED");
            var paid = requests.get(1);
            assertThat(paid).containsEntry("paid_via", "PAYHERE");
            assertThat(row(
                            "SELECT kind,status FROM pos_pickup_orders WHERE tenant_id=? AND id=?",
                            tenant,
                            paid.get("pickup_id")))
                    .containsEntry("kind", "CAKE")
                    .containsEntry("status", "OPEN");
            assertThat(count("SELECT count(*) FROM cake_portal_photos WHERE tenant_id=?", tenant))
                    .isEqualTo(1);
            assertThat(rows(
                            "SELECT event_key FROM notification_event_channels WHERE tenant_id=? AND enabled AND event_key LIKE '%CAKE_REQUEST%'",
                            tenant))
                    .extracting(r -> r.get("event_key"))
                    .contains("CAKE_REQUEST_RECEIVED", "CAKE_REQUEST_ACCEPTED", "OWNER_CAKE_REQUEST");
            assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", tenant))
                    .isZero();

            // The page, signed out, under the client's name.
            var page = json(mvc.perform(MockMvcRequestBuilders.post("/api/public/cake-portal/shop")
                            .with(csrf())
                            .with(request -> {
                                request.setRemoteAddr("10.131.200.7");
                                return request;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(toJson(Map.of("slug", "choice-of-collection"))))
                    .andExpect(status().isOk()));
            assertThat(shop(page)).containsEntry("name", DemoAccounts.CLIENT);
            assertThat(products(page)).hasSize(4);

            var before = db().queryForMap(COUNTS, tenant, tenant, tenant, tenant, tenant);
            portal.seed();
            assertThat(db().queryForMap(COUNTS, tenant, tenant, tenant, tenant, tenant))
                    .isEqualTo(before);
        } finally {
            PaymentsFixture.off(payhere);
            forget();
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> shop(Map<String, Object> page) {
        return (Map<String, Object>) page.get("shop");
    }

    @SuppressWarnings("unchecked")
    private static List<Object> products(Map<String, Object> page) {
        return (List<Object>) page.get("products");
    }

    private void forget() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant != null) removeTenant(tenant);
        update("DELETE FROM platform_idempotency_keys WHERE request_key LIKE 'demo-cakerbakers-%'");
    }
}
