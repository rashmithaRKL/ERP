package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.branches.BranchCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;

/**
 * V132 branches on the till fixture: a single-shop workspace has one default branch and nothing visible changes (simple
 * mode, the same prices and receipts); a second branch has its own stock warehouse, a till whose receipt prefix starts
 * with the branch's, its own price (the register's own entry would still win), and sells from its own stock only; the
 * offline pack names the branch.
 */
class BranchTillTest extends PosTestSupport {
    static final String DEVICE = "device-branch-0001";

    @Test
    void aSingleShopWorkspaceHasOneDefaultBranchInSimpleMode() throws Exception {
        var branches = get(admin, "/api/branches");
        assertThat(branches).containsEntry("simple", true);
        assertThat(list(branches, "branches"))
                .singleElement()
                .satisfies(b -> assertThat(b)
                        .containsEntry("code", "MAIN")
                        .containsEntry("is_default", true)
                        .containsEntry("stock_warehouse_id", t.finishedWarehouse()));
        var state = get(admin, "/api/state?days=7");
        assertThat(map(state, "branches")).containsEntry("simple", true);
        // The till sells as before.
        assertThat(quote(cashier, cart(null, line(bottle, "2")))).isEqualByComparingTo("60.00");
        var pack = get(cashier, "/api/pos/offline/pack?registerId=" + register + "&deviceId=" + DEVICE);
        assertThat(map(pack, "branch")).containsEntry("code", "MAIN");
        // Cashiers do not read branches.
        query(cashier, "/api/branches").andExpect(status().isForbidden());
    }

    @Test
    void aSecondBranchSellsFromItsOwnStockAtItsOwnPriceUnderItsOwnPrefix() throws Exception {
        String main = str(list(get(admin, "/api/branches"), "branches").getFirst(), "id");
        // Only an administrator opens a branch.
        command(manager, "/api/branches", branch("MAHARAGAMA", "MH", null)).andExpect(status().isForbidden());
        var created = ok(admin, "/api/branches", branch("MAHARAGAMA", "MH", null));
        String shop = str(created, "id");
        String shopWarehouse = str(created, "stockWarehouseId");
        assertThat(shopWarehouse).isNotEqualTo(t.finishedWarehouse());
        command(admin, "/api/branches", branch("MAHARAGAMA", "MX", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("MAHARAGAMA")));
        assertThat(get(admin, "/api/branches")).containsEntry("simple", false);

        // Its till numbers receipts under the branch prefix.
        command(manager, "/api/pos/registers", register("MH-FRONT", "FX", shopWarehouse))
                .andExpect(status().isConflict());
        String till = str(ok(manager, "/api/pos/registers", register("MH-FRONT", "MH1", shopWarehouse)), "id");
        Actor shopCashier = createUser(t.id(), "CASHIER");
        ok(manager, "/api/pos/registers/" + till + "/cashiers", new PosCommands.Cashiers(List.of(shopCashier.id())));

        // Its own price for the bottle; the main shop keeps the workspace price.
        ok(
                manager,
                "/api/branches/" + shop + "/prices",
                new BranchCommands.Price(
                        bottle, "pcs", bd("35.00"), Store.today().minusDays(1).toString(), null));

        // Stock: 20 bottles at the main shop, 8 sent to Maharagama.
        String mainLot = lot(bottle, "20", "12", null);
        var transfer = ok(
                manager,
                "/api/branches/transfers",
                new BranchCommands.Transfer(
                        main, shop, null, "Morning van", List.of(new BranchCommands.Line(bottle, bd("8")))));
        String transferId = str(transfer, "id");
        ok(manager, "/api/branches/transfers/" + transferId + "/dispatch", Map.of());
        ok(manager, "/api/branches/transfers/" + transferId + "/receive", new BranchCommands.Receive(null, List.of()));
        assertThat(onHand(mainLot)).isEqualByComparingTo("12");

        String shopSession = open(shopCashier, till);
        var shopCart = cart(null, line(bottle, "3"));
        var quoted = ok(shopCashier, "/api/pos/registers/" + till + "/quote", shopCart);
        assertThat(dec(quoted.get("total_amount"))).isEqualByComparingTo("105.00");
        assertThat(quote(cashier, cart(null, line(bottle, "3")))).isEqualByComparingTo("90.00");
        var receipt = ok(
                shopCashier,
                "/api/pos/sales",
                new PosCommands.Complete(shopSession, shopCart, List.of(cash("105.00")), bd("105.00"), null, null));
        assertThat(str(sale(receipt), "number")).startsWith("MH1-");

        // The sale came out of Maharagama's stock; the main shop's lot is untouched.
        assertThat(onHand(mainLot)).isEqualByComparingTo("12");
        assertThat(decimal("""
                        SELECT COALESCE(SUM(b.quantity),0) FROM stock_balances b JOIN lots l ON l.tenant_id=b.tenant_id AND l.id=b.lot_id
                        WHERE b.tenant_id=? AND l.warehouse_id=? AND l.item_id=?""", t.id(), shopWarehouse, bottle)).isEqualByComparingTo("5");
        var stock = get(manager, "/api/branches/stock?branchId=" + shop);
        assertThat(list(stock, "rows"))
                .filteredOn(r -> bottle.equals(r.get("item_id")))
                .singleElement()
                .satisfies(r -> assertThat(dec(r.get("on_hand"))).isEqualByComparingTo("5"));

        // A register's own price still wins over the branch's.
        ok(
                manager,
                "/api/pos/prices",
                new PosCommands.PriceEntry(
                        "ITEM",
                        bottle,
                        "pcs",
                        null,
                        null,
                        till,
                        bd("33.00"),
                        false,
                        null,
                        null,
                        vat,
                        null,
                        Store.today().toString(),
                        null));
        assertThat(dec(ok(shopCashier, "/api/pos/registers/" + till + "/quote", cart(null, line(bottle, "1")))
                        .get("total_amount")))
                .isEqualByComparingTo("33.00");
        // A price is for a register or a branch, not both.
        command(
                        manager,
                        "/api/pos/prices",
                        new PosCommands.PriceEntry(
                                "ITEM",
                                bottle,
                                "pcs",
                                null,
                                null,
                                till,
                                bd("31.00"),
                                false,
                                null,
                                null,
                                vat,
                                null,
                                Store.today().toString(),
                                null,
                                shop))
                .andExpect(status().isConflict());

        // The offline pack carries the branch.
        var pack = get(shopCashier, "/api/pos/offline/pack?registerId=" + till + "&deviceId=" + DEVICE);
        assertThat(map(pack, "branch")).containsEntry("name", "Maharagama shop").containsEntry("receipt_prefix", "MH");
        trialBalanceBalances();
    }

    private static BranchCommands.Branch branch(String code, String prefix, String supplier) {
        return new BranchCommands.Branch(
                code,
                "Maharagama shop",
                "SHOP",
                "52 High Level Road",
                "011 000 0050",
                Map.of("mon", new BranchCommands.Hours("07:00", "20:00")),
                prefix,
                supplier);
    }

    private static PosCommands.Register register(String code, String prefix, String warehouse) {
        return new PosCommands.Register(
                code,
                "Maharagama counter",
                warehouse,
                prefix,
                "80",
                "Header",
                "Footer",
                true,
                bd("10"),
                false,
                bd("500"),
                bd("10000"),
                true);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> body, String key) {
        return (Map<String, Object>) body.get(key);
    }
}
