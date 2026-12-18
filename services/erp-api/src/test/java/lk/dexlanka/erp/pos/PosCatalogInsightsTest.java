package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;

/**
 * Bakery POS Phase 2 till (no migration): {@code /api/pos/insights/items} lists the cashier's own recent items and the
 * register's most-sold items of the last 30 days, top-N bounded and priced like catalog rows;
 * {@code /api/pos/insights/details} gives sellable stock (unexpired, unreserved), expired-only stock, reorder level,
 * selling-unit factors, category with subcategory and variant attributes. Both follow the till's register access:
 * another register, another tenant or a back-office role is refused. Also proves that a double-clicked or resent Pay
 * (same idempotency key, in parallel or after a dropped answer) records exactly one sale.
 */
class PosCatalogInsightsTest extends PosTestSupport {

    private Map<String, Object> insights(Actor a, String registerId, int limit) throws Exception {
        return get(a, "/api/pos/insights/items?registerId=" + registerId + "&limit=" + limit);
    }

    private static List<String> names(Map<String, Object> body, String key) {
        return list(body, key).stream().map(r -> String.valueOf(r.get("name"))).toList();
    }

    @Test
    void recentItemsAreTheCashiersOwnAndFrequentItemsAreTheRegistersTopSellers() throws Exception {
        lot(bottle, "100", "12", null);
        lot(cap, "100", "1", null);
        // Two receipts with bottles, then one with a cap: the cap is the most recent, bottles the most frequent.
        sell(cart(null, line(bottle, "2")), x -> List.of(cash(x.toPlainString())));
        sell(cart(null, line(bottle, "1")), x -> List.of(cash(x.toPlainString())));
        sell(cart(null, line(cap, "1")), x -> List.of(cash(x.toPlainString())));

        var mine = insights(cashier, register, 12);
        assertThat(names(mine, "recent")).containsExactly("28mm cap", "500ml bottle");
        assertThat(names(mine, "frequent")).containsExactly("500ml bottle", "28mm cap");
        var top = list(mine, "frequent").getFirst();
        assertThat(top.get("item_id")).isEqualTo(bottle);
        assertThat(top.get("unit")).isEqualTo("pcs");
        assertThat(dec(top.get("unit_price"))).isEqualByComparingTo("30.00");
        assertThat(dec(top.get("available"))).isEqualByComparingTo("97");
        assertThat(((Number) top.get("receipts")).intValue()).isEqualTo(2);
        assertThat(mine.get("frequent_days")).isEqualTo(30);
        // Cost never appears.
        assertThat(top).doesNotContainKeys("cost_amount", "unit_cost");

        // Top-N bounded.
        var one = insights(cashier, register, 1);
        assertThat(names(one, "recent")).containsExactly("28mm cap");
        assertThat(names(one, "frequent")).containsExactly("500ml bottle");
        query(cashier, "/api/pos/insights/items?registerId=" + register + "&limit=0")
                .andExpect(status().isConflict());
        query(cashier, "/api/pos/insights/items?registerId=" + register + "&limit=21")
                .andExpect(status().isConflict());

        // A second register shared by both cashiers: another cashier's sale there is in its frequent list, but in
        // nobody else's recent list, and never in register FC's lists.
        Actor other = createUser(t.id(), "CASHIER");
        String second = str(ok(manager, "/api/pos/registers", registerCommand("R2", "R2", true)), "id");
        ok(
                manager,
                "/api/pos/registers/" + second + "/cashiers",
                new PosCommands.Cashiers(List.of(other.id(), cashier.id())));
        String otherSession = open(other, second);
        var resinCart = cart(null, line(resin, "2.5"));
        lot(resin, "50", "300", null);
        BigDecimal total = dec(
                ok(other, "/api/pos/registers/" + second + "/quote", resinCart).get("total_amount"));
        ok(
                other,
                "/api/pos/sales",
                new PosCommands.Complete(
                        otherSession, resinCart, List.of(cash(total.toPlainString())), total, null, null));
        var shared = insights(cashier, second, 12);
        assertThat(list(shared, "recent")).isEmpty();
        assertThat(names(shared, "frequent")).containsExactly("HDPE resin");
        assertThat(names(insights(other, second, 12), "recent")).containsExactly("HDPE resin");
        assertThat(names(insights(cashier, register, 12), "frequent")).doesNotContain("HDPE resin");

        // An item made inactive drops out (the till could not sell it).
        update("UPDATE items SET active=false WHERE tenant_id=? AND id=?", t.id(), cap);
        assertThat(names(insights(cashier, register, 12), "recent")).containsExactly("500ml bottle");
    }

    @Test
    void openPricedChargesAreListedWithTheirPriceBookName() throws Exception {
        lot(bottle, "10", "12", null);
        var delivery = new PosCommands.Line(null, "DELIVERY", null, bd("1"), bd("400.00"), null, null);
        var withCharge = cart(null, line(bottle, "1"), delivery);
        sell(withCharge, x -> List.of(cash(x.toPlainString())));
        var body = insights(cashier, register, 12);
        var charge = list(body, "recent").stream()
                .filter(r -> "DELIVERY".equals(r.get("charge_code")))
                .findFirst()
                .orElseThrow();
        assertThat(charge.get("name")).isEqualTo("Delivery charge");
        assertThat(charge.get("open_price")).isEqualTo(true);
        assertThat(charge.get("item_id")).isNull();
        assertThat(charge).doesNotContainKey("available");
    }

    @Test
    void theInsightsFollowTheTillsRegisterAccess() throws Exception {
        String items = "/api/pos/insights/items?registerId=" + register;
        String details = "/api/pos/insights/details?registerId=" + register + "&itemIds=" + bottle;
        // A cashier not assigned to the register, a cashier of another tenant and a finance user are refused.
        Actor unassigned = createUser(t.id(), "CASHIER");
        query(unassigned, items).andExpect(status().isNotFound());
        query(unassigned, details).andExpect(status().isNotFound());
        var otherTenant = createTenant("Another shop");
        Actor stranger = createUser(otherTenant.id(), "CASHIER");
        query(stranger, items).andExpect(status().isNotFound());
        query(stranger, details).andExpect(status().isNotFound());
        query(finance, items).andExpect(status().isForbidden());
        query(finance, details).andExpect(status().isForbidden());
        // The assigned cashier and the manager read them.
        query(cashier, items).andExpect(status().isOk());
        query(manager, details).andExpect(status().isOk());
        // Another tenant's item ids are simply not there.
        String foreign = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,?,?,?,?,?,0)",
                foreign,
                otherTenant.id(),
                "X-1",
                "Foreign item",
                "FINISHED_GOOD",
                "pcs",
                bd("1"));
        var mixed =
                get(cashier, "/api/pos/insights/details?registerId=" + register + "&itemIds=" + bottle + "," + foreign);
        assertThat(list(mixed, "items")).extracting(r -> r.get("item_id")).containsExactly(bottle);
    }

    @Test
    void detailsGiveSellableAndExpiredStockCategoriesVariantsAndPackFactors() throws Exception {
        LocalDate today = LocalDate.now();
        lot(bottle, "8", "12", null);
        lot(bottle, "5", "12", today.minusDays(1)); // expired: never sold
        lot(cap, "3", "1", today.minusDays(2)); // only expired stock left
        update("UPDATE items SET reorder_level=10 WHERE tenant_id=? AND id=?", t.id(), bottle);
        String parent = id();
        String child = id();
        update("INSERT INTO item_categories(id,tenant_id,name) VALUES(?,?,'Cake tools')", parent, t.id());
        update(
                "INSERT INTO item_categories(id,tenant_id,name,parent_id) VALUES(?,?,'Piping nozzles',?)",
                child,
                t.id(),
                parent);
        String family = id();
        update(
                "INSERT INTO item_templates(id,tenant_id,code,name,type,uom,category_id,attributes) VALUES(?,?,'BTL','Bottle',"
                        + "'FINISHED_GOOD','pcs',?,'[{\"name\":\"Size\",\"values\":[\"500ml\",\"1L\"]}]'::jsonb)",
                family,
                t.id(),
                child);
        update(
                "UPDATE items SET category_id=?,template_id=?,variant_key='{\"Size\":\"500ml\"}',variant_label='500ml'"
                        + " WHERE tenant_id=? AND id=?",
                child,
                family,
                t.id(),
                bottle);
        update("UPDATE items SET category_id=? WHERE tenant_id=? AND id=?", parent, t.id(), cap);

        var body = get(cashier, "/api/pos/insights/details?registerId=" + register + "&itemIds=" + bottle + "," + cap);
        var rows = list(body, "items");
        var b = rows.stream()
                .filter(r -> bottle.equals(r.get("item_id")))
                .findFirst()
                .orElseThrow();
        var c = rows.stream()
                .filter(r -> cap.equals(r.get("item_id")))
                .findFirst()
                .orElseThrow();
        assertThat(dec(b.get("sellable"))).isEqualByComparingTo("8");
        assertThat(dec(b.get("expired"))).isEqualByComparingTo("5");
        assertThat(dec(b.get("reorder_level"))).isEqualByComparingTo("10");
        assertThat(b.get("category")).isEqualTo("Cake tools");
        assertThat(b.get("subcategory")).isEqualTo("Piping nozzles");
        assertThat(b.get("family")).isEqualTo("Bottle");
        assertThat(b.get("variant")).isEqualTo(Map.of("Size", "500ml"));
        assertThat(b.get("variant_label")).isEqualTo("500ml");
        @SuppressWarnings("unchecked")
        var units = (Map<String, Object>) b.get("units");
        assertThat(dec(units.get("box"))).isEqualByComparingTo("50");
        assertThat(dec(c.get("sellable"))).isZero();
        assertThat(dec(c.get("expired"))).isEqualByComparingTo("3");
        assertThat(c.get("category")).isEqualTo("Cake tools");
        assertThat(c.get("subcategory")).isNull();
        assertThat(c.get("variant")).isEqualTo(Map.of());
        assertThat(b).doesNotContainKeys("standard_cost", "unit_cost", "cost_amount");

        // A reservation (pickup hold) lowers what is sellable, exactly as checkout sees it.
        update(
                "UPDATE stock_balances SET reserved=2 WHERE tenant_id=? AND lot_id IN (SELECT id FROM lots WHERE tenant_id=? AND item_id=? AND expiry_date IS NULL)",
                t.id(),
                t.id(),
                bottle);
        var after = get(cashier, "/api/pos/insights/details?registerId=" + register + "&itemIds=" + bottle);
        assertThat(dec(list(after, "items").getFirst().get("sellable"))).isEqualByComparingTo("6");

        // Bounded: at most 100 ids per read, and at least one.
        var many = new ArrayList<String>();
        for (int i = 0; i < 101; i++) many.add("i" + i);
        query(cashier, "/api/pos/insights/details?registerId=" + register + "&itemIds=" + String.join(",", many))
                .andExpect(status().isConflict());
        query(cashier, "/api/pos/insights/details?registerId=" + register + "&itemIds=")
                .andExpect(status().is4xxClientError());
    }

    @Test
    void aDoubleSubmittedOrResentPaymentRecordsOneSale() throws Exception {
        String lotId = lot(bottle, "20", "12", null);
        var cart = cart(null, line(bottle, "3"));
        BigDecimal total = quote(cashier, cart);
        var pay = new PosCommands.Complete(session, cart, List.of(cash("100")), total, null, null);
        String key = id();

        // A double click: two requests with the same key at the same moment.
        var pool = Executors.newFixedThreadPool(2);
        try {
            var start = new CountDownLatch(1);
            Callable<Map<String, Object>> click = () -> {
                start.await();
                return json(command(cashier, "/api/pos/sales", pay, key).andExpect(status().isOk()));
            };
            Future<Map<String, Object>> first = pool.submit(click);
            Future<Map<String, Object>> second = pool.submit(click);
            start.countDown();
            assertThat(sale(first.get()).get("id")).isEqualTo(sale(second.get()).get("id"));
        } finally {
            pool.shutdownNow();
        }
        // The network dropped the answer: the till resends the saved key after reconnecting.
        var resent = json(command(cashier, "/api/pos/sales", pay, key).andExpect(status().isOk()));
        assertThat(sale(resent).get("number")).isEqualTo("FC-000001");
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM pos_sale_lines WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(onHand(lotId)).isEqualByComparingTo("17");
        assertThat(row("SELECT last_receipt_no FROM pos_registers WHERE tenant_id=? AND id=?", t.id(), register)
                        .get("last_receipt_no"))
                .isEqualTo(1L);
        trialBalanceBalances();
    }
}
