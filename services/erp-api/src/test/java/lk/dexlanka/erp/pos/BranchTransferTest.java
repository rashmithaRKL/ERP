package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.bakery.BakeryCommands;
import lk.dexlanka.erp.branches.BranchCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.wholesale.WholesaleCommands;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * V132 branch transfers and branch orders on the till fixture (the fixture's site is the central bakery): a transfer
 * leaves the sender at dispatch into the receiver's in-transit warehouse (no journal), is received with short and
 * damaged quantities and their reason, and the loss is written off at its lot cost (Dr TRANSFER_LOSS / Cr FG_INVENTORY,
 * the receiving branch on the journal line); a shop's submitted order for tomorrow and a café's standing order count
 * on the central bakery's plan.
 */
class BranchTransferTest extends PosTestSupport {
    String central;
    String shop;
    String shopWarehouse;
    Actor storeman;

    @BeforeEach
    void branches() throws Exception {
        storeman = createUser(t.id(), "WAREHOUSE");
        central = str(list(get(admin, "/api/branches"), "branches").getFirst(), "id");
        ok(
                admin,
                "/api/branches/" + central,
                new BranchCommands.BranchUpdate(
                        "CENTRAL", "Central bakery", "CENTRAL", null, null, null, null, null, null, true));
        var created = ok(
                admin,
                "/api/branches",
                new BranchCommands.Branch("SHOP2", "Second shop", "SHOP", null, null, null, "S2", central));
        shop = str(created, "id");
        shopWarehouse = str(created, "stockWarehouseId");
    }

    @Test
    void aTransferIsInTransitUntilReceivedAndItsLossIsWrittenOffAtCost() throws Exception {
        String early = lot(bottle, "12", "10", Store.today().plusDays(3));
        String late = lot(bottle, "20", "14", Store.today().plusDays(9));
        var transfer = ok(
                manager,
                "/api/branches/transfers",
                new BranchCommands.Transfer(
                        central, shop, null, "Van", List.of(new BranchCommands.Line(bottle, bd("20")))));
        String id = str(transfer, "id");
        ok(storeman, "/api/branches/transfers/" + id + "/dispatch", Map.of());

        // First expiry first: all 12 of the early lot and 8 of the late one left the central shop.
        assertThat(onHand(early)).isZero();
        assertThat(onHand(late)).isEqualByComparingTo("12");
        var detail = get(manager, "/api/branches/transfers/" + id);
        assertThat(detail).containsEntry("status", "DISPATCHED");
        assertThat(list(detail, "lots")).hasSize(2);
        // Value-neutral at dispatch: no journal yet.
        assertThat(balance("TRANSFER_LOSS")).isZero();
        var transit = list(get(manager, "/api/branches/stock?branchId=" + shop), "rows");
        assertThat(transit).singleElement().satisfies(r -> {
            assertThat(dec(r.get("in_transit"))).isEqualByComparingTo("20");
            assertThat(dec(r.get("on_hand"))).isZero();
        });
        // A finance user reads the value; the shop manager does not (stock value).
        assertThat(get(finance, "/api/branches/transfers/" + id)).containsKey("dispatched_value");
        assertThat(get(manager, "/api/branches/transfers/" + id)).doesNotContainKey("dispatched_value");

        String line = str(list(detail, "lines").getFirst(), "id");
        // Short or damaged needs a reason; the quantities must add up to what was sent.
        command(
                        manager,
                        "/api/branches/transfers/" + id + "/receive",
                        new BranchCommands.Receive(
                                null, List.of(new BranchCommands.Receipt(line, bd("17"), bd("2"), bd("1"), null))))
                .andExpect(status().isConflict());
        command(
                        manager,
                        "/api/branches/transfers/" + id + "/receive",
                        new BranchCommands.Receive(
                                null, List.of(new BranchCommands.Receipt(line, bd("17"), bd("2"), bd("2"), "Van"))))
                .andExpect(status().isConflict());
        ok(
                manager,
                "/api/branches/transfers/" + id + "/receive",
                new BranchCommands.Receive(
                        "Counted at the counter",
                        List.of(new BranchCommands.Receipt(
                                line, bd("17"), bd("2"), bd("1"), "Two missing, one crushed in the van"))));

        var received = get(finance, "/api/branches/transfers/" + id);
        assertThat(received).containsEntry("status", "RECEIVED");
        assertThat(list(received, "lines")).singleElement().satisfies(l -> {
            assertThat(dec(l.get("received_quantity"))).isEqualByComparingTo("17");
            assertThat(dec(l.get("short_quantity"))).isEqualByComparingTo("2");
            assertThat(dec(l.get("damaged_quantity"))).isEqualByComparingTo("1");
            assertThat(l).containsEntry("reason", "Two missing, one crushed in the van");
        });
        // The early lot's 12 at 10 arrived first; the 3 lost were of the late lot at 14: Rs. 42 at cost.
        assertThat(dec(received.get("loss_value"))).isEqualByComparingTo("42");
        assertThat(balance("TRANSFER_LOSS")).isEqualByComparingTo("42");
        assertThat(rows("SELECT branch_id FROM journal_lines WHERE tenant_id=? AND account='TRANSFER_LOSS'", t.id()))
                .extracting(r -> r.get("branch_id"))
                .containsOnly(shop);
        var stock = list(get(manager, "/api/branches/stock?branchId=" + shop), "rows");
        assertThat(stock).singleElement().satisfies(r -> {
            assertThat(dec(r.get("on_hand"))).isEqualByComparingTo("17");
            assertThat(dec(r.get("in_transit"))).isZero();
        });
        assertThat(rows(
                        "SELECT DISTINCT reason FROM stock_ledger WHERE tenant_id=? AND reference=? ORDER BY reason",
                        t.id(),
                        str(transfer, "number")))
                .extracting(r -> r.get("reason"))
                .containsExactly(
                        "BRANCH_DAMAGED",
                        "BRANCH_DISPATCH",
                        "BRANCH_IN_TRANSIT",
                        "BRANCH_RECEIPT",
                        "BRANCH_SHORT",
                        "BRANCH_TRANSIT_OUT");
        // Losses by branch on the owner's view.
        var performance = get(finance, "/api/branches/performance?branchId=" + shop);
        assertThat(list(performance, "branches"))
                .singleElement()
                .satisfies(r -> assertThat(dec(r.get("loss_value"))).isEqualByComparingTo("42"));
        trialBalanceBalances();
        // A received transfer cannot be received twice, and another workspace does not see it.
        command(manager, "/api/branches/transfers/" + id + "/receive", new BranchCommands.Receive(null, List.of()))
                .andExpect(status().isConflict());
        var stranger = createUser(createTenant("Other shop").id(), "SALES");
        query(stranger, "/api/branches/transfers/" + id).andExpect(status().isNotFound());
    }

    @Test
    void aShopsOrderAndAStandingOrderCountOnTheCentralBakePlan() throws Exception {
        Actor planner = createUser(t.id(), "PLANNER");
        String flour = item("RM-FLOUR", "Wheat flour", "RAW_MATERIAL", "kg", "240");
        String bun = item("PS-BUN", "Fish bun", "FINISHED_GOOD", "pcs", "20");
        price(bun, "pcs", "120.00");
        ok(
                planner,
                "/api/bakery/recipes",
                new BakeryCommands.Recipe(
                        bun,
                        bd("40"),
                        bd("10"),
                        bd("300"),
                        bd("100"),
                        1,
                        "Short eats",
                        true,
                        null,
                        List.of(new BakeryCommands.RecipeLine(flour, bd("2"))),
                        null));
        LocalDate tomorrow = Store.today().plusDays(1);
        var order = ok(
                manager,
                "/api/branches/orders",
                new BranchCommands.Order(
                        shop, tomorrow.toString(), null, List.of(new BranchCommands.Line(bun, bd("25")))));
        // A draft does not count yet.
        var draftPlan = get(planner, "/api/bakery/plan?date=" + tomorrow);
        assertThat(dec(byItem(list(draftPlan, "suggestions"), bun).get("orders_quantity")))
                .isZero();
        ok(manager, "/api/branches/orders/" + str(order, "id") + "/submit", Map.of());
        // One open order per branch and day.
        command(
                        manager,
                        "/api/branches/orders",
                        new BranchCommands.Order(
                                shop, tomorrow.toString(), null, List.of(new BranchCommands.Line(bun, bd("5")))))
                .andExpect(status().isConflict());

        // A café on a standing order of 30 buns every day, supplied by the central bakery.
        String cafe = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,payment_days) VALUES(?,?,'Corner café','CUSTOMER',7)",
                cafe,
                t.id());
        ok(manager, "/api/wholesale/customers", new WholesaleCommands.Customer(cafe, null, central, null, null, true));
        ok(
                manager,
                "/api/wholesale/standing-orders",
                new WholesaleCommands.StandingOrder(
                        cafe,
                        List.of(1, 2, 3, 4, 5, 6, 7),
                        Store.today().toString(),
                        null,
                        null,
                        true,
                        List.of(new WholesaleCommands.Line(bun, bd("30")))));

        var plan = get(planner, "/api/bakery/plan?date=" + tomorrow);
        assertThat(plan).containsEntry("warehouse_id", t.finishedWarehouse());
        var line = byItem(list(plan, "suggestions"), bun);
        assertThat(dec(line.get("orders_quantity"))).isEqualByComparingTo("55");
        assertThat(list(line, "other_orders"))
                .extracting(o -> o.get("label") + " "
                        + dec(o.get("quantity")).stripTrailingZeros().toPlainString())
                .containsExactlyInAnyOrder("Second shop order 25", "Standing orders 30");

        // Once the standing order's order for tomorrow is made, it counts once, as a wholesale order.
        ok(manager, "/api/wholesale/standing-orders/run", new WholesaleCommands.Run(tomorrow.toString()));
        var after = byItem(list(get(planner, "/api/bakery/plan?date=" + tomorrow), "suggestions"), bun);
        assertThat(dec(after.get("orders_quantity"))).isEqualByComparingTo("55");
        assertThat(list(after, "other_orders"))
                .extracting(o -> o.get("label"))
                .containsExactlyInAnyOrder("Second shop order", "Wholesale orders");
        // The shop's plan is not the central's: the order does not count on the shop's own warehouse.
        var shopPlan = get(planner, "/api/bakery/plan?date=" + tomorrow + "&warehouseId=" + shopWarehouse);
        assertThat(dec(byItem(list(shopPlan, "suggestions"), bun).get("orders_quantity")))
                .isZero();
        // The branch order shows on the demand view.
        var demand = get(planner, "/api/branches/demand?date=" + tomorrow);
        assertThat(demand.toString()).contains("Second shop");
    }

    private static Map<String, Object> byItem(List<Map<String, Object>> rows, String item) {
        return rows.stream()
                .filter(r -> item.equals(r.get("item_id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no row for " + item + " in " + rows));
    }
}
