package lk.dexlanka.erp.branches;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import lk.dexlanka.erp.waste.WasteDemoSeed;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V132 demo: on the Choice Of Collection sample (after its seed, bake plan and waste book), Nugegoda becomes the central
 * bakery and Maharagama opens with its own till (receipt prefix MH) and tea-bun price; Maharagama's order for tomorrow
 * is on Nugegoda's bake plan; this morning's transfer arrived two fish buns short with the reason; a café has a standing
 * order of 30 tea buns and a supermarket on 30-day credit with a price list had today's order delivered and invoiced.
 * The books balance, the cashier still sells at the Nugegoda till, and a rerun adds nothing.
 */
class BranchDemoSeedTest extends IntegrationTestBase {
    @Autowired
    CakeRBakersDemoSeed cakeRBakers;

    @Autowired
    BakeryDemoSeed bakery;

    @Autowired
    WasteDemoSeed waste;

    @Autowired
    BranchDemoSeed seed;

    @Autowired
    WorkspaceLookup workspaces;

    @Test
    void choiceOfCollectionGetsASecondShopABranchOrderATransferAndWholesaleCustomers() throws Exception {
        OperatorFixture.operator(db(), "unused");
        forget();
        try {
            assertThat(seed.seed()).as("no workspace yet").isFalse();
            cakeRBakers.seed();
            bakery.seed();
            waste.seed();
            assertThat(seed.seed()).isTrue();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
            Actor owner = actor(tenant, DemoAccounts.CLIENT_OWNER_EMAIL);
            var tomorrow = Store.today().plusDays(1);

            var branches = json(query(owner, "/api/branches").andExpect(status().isOk()));
            assertThat(branches).containsEntry("simple", false);
            assertThat(list(branches, "branches"))
                    .extracting(b -> b.get("name") + "/" + b.get("kind"))
                    .containsExactlyInAnyOrder(
                            "Choice Of Collection Nugegoda/CENTRAL", BranchDemoSeed.SECOND_SHOP + "/SHOP");
            assertThat(rows(
                            "SELECT r.receipt_prefix FROM pos_registers r JOIN branches b ON b.tenant_id=r.tenant_id"
                                    + " AND b.stock_warehouse_id=r.warehouse_id WHERE r.tenant_id=? AND b.code='MAHARAGAMA'",
                            tenant))
                    .extracting(r -> r.get("receipt_prefix"))
                    .containsExactly("MH");

            // Maharagama's order for tomorrow counts on Nugegoda's bake plan.
            assertThat(rows("SELECT status,delivery_date FROM branch_orders WHERE tenant_id=?", tenant))
                    .singleElement()
                    .satisfies(o -> assertThat(o).containsEntry("status", "SUBMITTED"));
            var plan = json(query(owner, "/api/bakery/plan?date=" + tomorrow).andExpect(status().isOk()));
            assertThat(list(plan, "suggestions").toString()).contains(BranchDemoSeed.SECOND_SHOP + " order");

            // This morning's transfer arrived two fish buns short, with the reason, written off at cost.
            var transfer = row("SELECT id,status,loss_value FROM branch_transfers WHERE tenant_id=?", tenant);
            assertThat(transfer).containsEntry("status", "RECEIVED");
            assertThat(dec(transfer.get("loss_value"))).isPositive();
            assertThat(rows(
                            "SELECT short_quantity,reason FROM branch_transfer_lines WHERE tenant_id=? AND short_quantity>0",
                            tenant))
                    .singleElement()
                    .satisfies(l -> {
                        assertThat(dec(l.get("short_quantity"))).isEqualByComparingTo("2");
                        assertThat(String.valueOf(l.get("reason"))).contains("fish buns");
                    });

            // Wholesale: a café on a standing order, a supermarket on 30 days with a price list, delivered and
            // invoiced.
            var wholesale = json(query(owner, "/api/wholesale").andExpect(status().isOk()));
            assertThat(list(wholesale, "customers"))
                    .extracting(c -> c.get("name") + "/" + c.get("payment_days"))
                    .containsExactlyInAnyOrder(BranchDemoSeed.CAFE + "/7", BranchDemoSeed.SUPERMARKET + "/30");
            assertThat(list(wholesale, "standing_orders"))
                    .singleElement()
                    .satisfies(o -> assertThat(o).containsEntry("customer_name", BranchDemoSeed.CAFE));
            assertThat(list(wholesale, "price_lists")).hasSize(2);
            assertThat(rows(
                            "SELECT o.status,o.delivery_note,o.invoice_id FROM wholesale_orders o JOIN partners p"
                                    + " ON p.tenant_id=o.tenant_id AND p.id=o.customer_id WHERE o.tenant_id=? AND p.name=?",
                            tenant,
                            BranchDemoSeed.SUPERMARKET))
                    .singleElement()
                    .satisfies(o -> {
                        assertThat(o).containsEntry("status", "INVOICED");
                        assertThat(String.valueOf(o.get("delivery_note"))).startsWith("DN-");
                        assertThat(o.get("invoice_id")).isNotNull();
                    });
            // Tomorrow's café order was made from the standing order.
            assertThat(count(
                            "SELECT COUNT(*) FROM wholesale_orders WHERE tenant_id=? AND delivery_date=? AND standing_order_id IS NOT NULL",
                            tenant,
                            tomorrow))
                    .isEqualTo(1);

            // The books balance.
            assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", tenant))
                    .isZero();
            // The Nugegoda tills still open for the cashier, who also serves the Maharagama till.
            Actor cashier = actor(tenant, DemoAccounts.CLIENT_CASHIER_EMAIL);
            var till = json(query(cashier, "/api/pos/till").andExpect(status().isOk()));
            assertThat(list(till, "registers")).extracting(r -> r.get("code")).contains("FRONT", "MAHARAGAMA");
            assertThat(count(
                            "SELECT COUNT(*) FROM pos_register_cashiers c JOIN pos_registers r ON r.tenant_id=c.tenant_id AND r.id=c.register_id WHERE c.tenant_id=? AND r.code='MAHARAGAMA' AND c.user_id=?",
                            tenant,
                            cashier.id()))
                    .isEqualTo(1);
            query(cashier, "/api/branches").andExpect(status().isForbidden());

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
}
