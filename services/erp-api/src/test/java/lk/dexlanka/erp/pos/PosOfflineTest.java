package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.serials.SerialCommands;
import lk.dexlanka.erp.serials.UnitCodeCommands;
import org.junit.jupiter.api.Test;

/**
 * V123 (Phase A) offline till: receipt blocks never overlap and each offline number is received once; an imported sale
 * posts exactly like an online one (same totals, tax, cost, stock, ledger, drawer and daily reconciliation) and is
 * idempotent per key; conflicts (a changed price, an inactive item, a unit code sold elsewhere, missing stock) are
 * flagged, never dropped; a sale whose shift was counted is held and a manager posts it against the counted over;
 * other workspaces and other cashiers cannot import into a register's blocks.
 */
class PosOfflineTest extends PosTestSupport {
    static final String DEVICE = "device-aaaa-0001";
    static final String OTHER_DEVICE = "device-bbbb-0002";
    static final String DAILY = "/api/accounting/reconciliation/daily";

    Map<String, Object> reserve(Actor a, String device) throws Exception {
        return ok(a, "/api/pos/offline/blocks", new PosOfflineCommands.Block(register, device));
    }

    static String now() {
        return OffsetDateTime.now(ZoneOffset.UTC)
                .truncatedTo(ChronoUnit.SECONDS)
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    PosOfflineCommands.Sale sale(
            String block,
            long no,
            PosCommands.Cart cart,
            List<BigDecimal> packPrices,
            BigDecimal total,
            List<PosCommands.Tender> tenders) {
        return new PosOfflineCommands.Sale(
                register,
                session,
                block,
                DEVICE,
                no,
                "FC-O-" + String.format("%06d", no),
                now(),
                "pack-v1",
                cart,
                packPrices,
                tenders,
                total);
    }

    /** Two bottles at the pack's Rs. 30, paid with Rs. 100 cash. */
    PosOfflineCommands.Sale bottles(String block, long no) {
        return sale(block, no, cart(null, line(bottle, "2")), List.of(bd("30")), bd("60"), List.of(cash("100")));
    }

    Map<String, Object> receive(PosOfflineCommands.Sale sale, String key) throws Exception {
        return json(command(cashier, "/api/pos/offline/sales", sale, key).andExpect(status().isOk()));
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> conflicts(Map<String, Object> result) {
        return (List<Map<String, Object>>) result.get("conflicts");
    }

    static List<Object> codes(Map<String, Object> result) {
        return conflicts(result).stream().map(c -> c.get("code")).toList();
    }

    private List<Map<String, Object>> reconciled() throws Exception {
        var lines = list(get(finance, DAILY), "sections").stream()
                .flatMap(section -> list(section, "lines").stream())
                .toList();
        assertThat(lines).allSatisfy(l -> assertThat(l).containsEntry("flagged", false));
        return lines;
    }

    @Test
    void blocksNeverOverlapAndThePackCarriesTheShiftPricesAndTheDevicesBlock() throws Exception {
        var first = reserve(cashier, DEVICE);
        assertThat(first)
                .containsEntry("first_no", 1)
                .containsEntry("last_no", 200)
                .containsEntry("prefix", "FC-O-");
        var other = reserve(manager, OTHER_DEVICE);
        assertThat(other).containsEntry("first_no", 201).containsEntry("last_no", 400);
        var next = reserve(cashier, DEVICE);
        assertThat(next).containsEntry("first_no", 401);
        assertThat(str(
                        row(
                                "SELECT status FROM pos_offline_blocks WHERE tenant_id=? AND id=?",
                                t.id(),
                                first.get("id")),
                        "status"))
                .isEqualTo("RETIRED");
        // A block's range is fixed and blocks of a register never overlap, even written directly.
        assertThat(count("SELECT COUNT(*) FROM pos_offline_blocks WHERE tenant_id=?", t.id()))
                .isEqualTo(3);

        var pack = get(cashier, "/api/pos/offline/pack?registerId=" + register + "&deviceId=" + DEVICE);
        assertThat(pack).containsKeys("version", "generated_at", "expires_at", "items", "units", "methods");
        assertThat(((Map<?, ?>) pack.get("session")).get("id")).isEqualTo(session);
        assertThat(((Map<?, ?>) pack.get("block")).get("id")).isEqualTo(next.get("id"));
        assertThat(list(pack, "methods")).extracting(m -> m.get("type")).containsOnly("CASH", "CARD");
        assertThat(list(pack, "items")).anySatisfy(i -> {
            assertThat(i).containsEntry("item_id", bottle).containsEntry("unit", "pcs");
            assertThat(dec(i.get("unit_price"))).isEqualByComparingTo("30");
            assertThat(dec(i.get("tax_rate"))).isEqualByComparingTo("18");
        });
        // The same content gives the same version.
        assertThat(get(cashier, "/api/pos/offline/pack?registerId=" + register + "&deviceId=" + DEVICE)
                        .get("version"))
                .isEqualTo(pack.get("version"));
        // Another workspace does not see the register.
        var stranger = createUser(createTenant("Other shop").id(), "SALES");
        query(stranger, "/api/pos/offline/pack?registerId=" + register + "&deviceId=" + DEVICE)
                .andExpect(status().isNotFound());
    }

    @Test
    void anImportedSalePostsLikeAnOnlineSaleOnceWithItsOfflineNumber() throws Exception {
        String lot = lot(bottle, "100", "12", null);
        var receipt = sale(sell(cart(null, line(bottle, "2")), total -> List.of(cash("100"))));
        var online = row("SELECT * FROM pos_sales WHERE tenant_id=? AND id=?", t.id(), receipt.get("id"));
        String block = str(reserve(cashier, DEVICE), "id");

        var first = bottles(block, 1);
        var result = receive(first, "offline-sale-0001");
        assertThat(result)
                .containsEntry("status", "POSTED")
                .containsEntry("review_status", "NONE")
                .containsEntry("sale_number", "FC-O-000001");
        assertThat(conflicts(result)).isEmpty();
        // The same key replays the stored answer: one sale, one stock issue (the same body: soldAt is read once).
        assertThat(receive(first, "offline-sale-0001")).isEqualTo(result);
        assertThat(count("SELECT COUNT(*) FROM pos_offline_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);

        var offline = row("SELECT * FROM pos_sales WHERE tenant_id=? AND id=?", t.id(), result.get("sale_id"));
        assertThat(offline.get("receipt_no")).isNull();
        assertThat(((Number) offline.get("offline_no")).longValue()).isEqualTo(1);
        assertThat(offline).containsEntry("receipt_status", "PRINTED").containsEntry("cashier_id", cashier.id());
        for (String column : List.of("total_amount", "tax_amount", "net_amount", "cost_amount", "change_amount"))
            assertThat(dec(offline.get(column))).as(column).isEqualByComparingTo(dec(online.get(column)));
        assertThat(onHand(lot)).isEqualByComparingTo("96");
        trialBalanceBalances();
        reconciled();

        var report = get(manager, "/api/pos/sessions/" + session);
        assertThat(dec(report.get("expected_cash"))).isEqualByComparingTo("5120");
        assertThat((Map<String, Object>) report.get("offline")).containsEntry("sales", 1);
        var sessions = list(get(manager, "/api/pos/sessions?registerId=" + register), "items");
        assertThat(sessions.getFirst()).containsEntry("offline_sales", 1);
    }

    @Test
    void anOfflineNumberIsReceivedOnceAndOnlyFromTheCashiersOwnBlock() throws Exception {
        lot(bottle, "100", "12", null);
        String block = str(reserve(cashier, DEVICE), "id");
        receive(bottles(block, 1), "offline-sale-0001");
        command(cashier, "/api/pos/offline/sales", bottles(block, 1), "offline-sale-0002")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OFFLINE_NUMBER_USED"));
        command(cashier, "/api/pos/offline/sales", bottles(block, 201), "offline-sale-0003")
                .andExpect(status().isConflict());
        var misnumbered = new PosOfflineCommands.Sale(
                register,
                session,
                block,
                DEVICE,
                2L,
                "FC-O-000009",
                now(),
                "pack-v1",
                cart(null, line(bottle, "1")),
                List.of(bd("30")),
                List.of(cash("30")),
                bd("30"));
        command(cashier, "/api/pos/offline/sales", misnumbered, "offline-sale-0004")
                .andExpect(status().isConflict());
        // Another cashier, or another workspace, cannot use the block.
        command(manager, "/api/pos/offline/sales", bottles(block, 2), "offline-sale-0005")
                .andExpect(status().isNotFound());
        var otherTenant = createTenant("Other shop");
        var stranger = createUser(otherTenant.id(), "CASHIER");
        command(stranger, "/api/pos/offline/sales", bottles(block, 2), "offline-sale-0006")
                .andExpect(status().isNotFound());
        assertThat(count("SELECT COUNT(*) FROM pos_offline_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=? AND offline_no IS NOT NULL", t.id()))
                .isEqualTo(1);
    }

    @Test
    void aChangedPriceAnInactiveItemAndMissingStockAreFlaggedNotDropped() throws Exception {
        String lot = lot(bottle, "1", "12", null);
        String block = str(reserve(cashier, DEVICE), "id");
        update("UPDATE pos_price_entries SET price=35 WHERE tenant_id=? AND item_id=? AND unit='pcs'", t.id(), bottle);
        update("UPDATE items SET sold_at_pos=false WHERE tenant_id=? AND id=?", t.id(), cap);
        var sale = sale(
                block,
                1,
                cart(null, line(bottle, "2"), line(cap, "1")),
                List.of(bd("30"), bd("5")),
                bd("65"),
                List.of(cash("65")));
        var result = receive(sale, "offline-sale-0001");
        assertThat(result).containsEntry("status", "POSTED").containsEntry("review_status", "OPEN");
        assertThat(codes(result)).contains("PRICE_CHANGED", "ITEM_INACTIVE", "STOCK_SHORT");
        assertThat(dec(row(
                                "SELECT total_amount FROM pos_sales WHERE tenant_id=? AND id=?",
                                t.id(),
                                result.get("sale_id"))
                        .get("total_amount")))
                .isEqualByComparingTo("65");
        // The free bottle was issued; balances never go below zero, the rest waits on the manager.
        assertThat(onHand(lot)).isZero();
        assertThat(conflicts(result))
                .filteredOn(c -> "STOCK_SHORT".equals(c.get("code")))
                .anySatisfy(c -> assertThat(dec(c.get("quantity"))).isEqualByComparingTo("1"));
        trialBalanceBalances();

        var review = get(manager, "/api/pos/offline/sales");
        assertThat(list(review, "items")).extracting(i -> i.get("number")).containsExactly("FC-O-000001");
        query(cashier, "/api/pos/offline/sales").andExpect(status().isForbidden());
        command(
                        cashier,
                        "/api/pos/offline/sales/" + result.get("id") + "/resolve",
                        new PosOfflineCommands.Resolve("ok"))
                .andExpect(status().isForbidden());
        var resolved = ok(
                manager,
                "/api/pos/offline/sales/" + result.get("id") + "/resolve",
                new PosOfflineCommands.Resolve("Delivery counted in the morning"));
        assertThat(resolved).containsEntry("review_status", "RESOLVED");
        assertThat(list(get(manager, "/api/pos/offline/sales"), "items")).isEmpty();
    }

    @Test
    void aUnitCodeSoldElsewhereIsReplacedAndFlaggedAndHeldWhenNoUnitIsLeft() throws Exception {
        String cake = item("CK-1", "Chocolate cake", "FINISHED_GOOD", "pcs", "1800");
        price(cake, "pcs", "3000.00");
        ok(admin, "/api/serials/items/" + cake + "/settings", new SerialCommands.Settings(true, "ANY", null, null));
        lot(cake, "2", "1800", null);
        @SuppressWarnings("unchecked")
        var units = (List<Map<String, Object>>) ok(
                        admin,
                        "/api/serials/items/" + cake + "/unit-codes/generate",
                        new UnitCodeCommands.Generate(null, null))
                .get("units");
        String sold = str(units.get(0), "code");
        String left = str(units.get(1), "code");
        String block = str(reserve(cashier, DEVICE), "id");
        // The till sold the first unit online on another device while this one was offline.
        var unit = new PosCommands.Line(cake, null, null, bd("1"), null, null, null, List.of(sold));
        sell(new PosCommands.Cart(null, List.of(unit), null, null, null), total -> List.of(cash("3000")));

        var offline = sale(
                block,
                1,
                new PosCommands.Cart(null, List.of(unit), null, null, null),
                List.of(bd("3000")),
                bd("3000"),
                List.of(cash("3000")));
        var result = receive(offline, "offline-sale-0001");
        assertThat(result).containsEntry("status", "POSTED").containsEntry("review_status", "OPEN");
        assertThat(conflicts(result)).singleElement().satisfies(c -> {
            assertThat(c).containsEntry("code", "UNIT_ALREADY_SOLD").containsEntry("serial", sold);
            assertThat(c).containsEntry("substitute", left);
        });
        assertThat(str(
                        row("SELECT status FROM serial_units WHERE tenant_id=? AND serial_no=?", t.id(), left),
                        "status"))
                .isEqualTo("SOLD");

        // No unit left: the sale is held for the manager, never dropped.
        var again = receive(
                sale(
                        block,
                        2,
                        new PosCommands.Cart(null, List.of(unit), null, null, null),
                        List.of(bd("3000")),
                        bd("3000"),
                        List.of(cash("3000"))),
                "offline-sale-0002");
        assertThat(again).containsEntry("status", "HELD").containsEntry("review_status", "OPEN");
        assertThat(codes(again)).contains("UNIT_ALREADY_SOLD", "NOT_POSTED");
        assertThat(again.get("sale_id")).isNull();
        trialBalanceBalances();
    }

    @Test
    void aSaleArrivingAfterItsShiftWasCountedIsHeldAndPostsAgainstTheCountedOver() throws Exception {
        String lot = lot(bottle, "100", "12", null);
        String block = str(reserve(cashier, DEVICE), "id");
        // The offline sale's Rs. 60 is in the drawer when the shift is counted, before the sale syncs.
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(
                        List.of(new PosCommands.Count(methods.get("CASH"), bd("5060"), null)), null, null));
        var held = receive(bottles(block, 1), "offline-sale-0001");
        assertThat(held).containsEntry("status", "HELD").containsEntry("review_status", "OPEN");
        assertThat(codes(held)).containsExactly("SHIFT_CLOSED");
        assertThat(onHand(lot)).isEqualByComparingTo("100");
        reconciled();

        command(cashier, "/api/pos/offline/sales/" + held.get("id") + "/post", new PosOfflineCommands.Post(null))
                .andExpect(status().isForbidden());
        // A held sale is not closed without saying why.
        command(manager, "/api/pos/offline/sales/" + held.get("id") + "/resolve", new PosOfflineCommands.Resolve(null))
                .andExpect(status().isConflict());
        var posted = ok(
                manager,
                "/api/pos/offline/sales/" + held.get("id") + "/post",
                new PosOfflineCommands.Post("Cash was in the drawer at the count"));
        assertThat(posted).containsEntry("status", "POSTED").containsEntry("review_status", "OPEN");
        var sale = row("SELECT * FROM pos_sales WHERE tenant_id=? AND id=?", t.id(), posted.get("sale_id"));
        assertThat(sale).containsEntry("settled_after_close", true).containsEntry("session_id", session);
        assertThat(str(
                        row(
                                "SELECT account FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=?",
                                t.id(),
                                sale.get("id")),
                        "account"))
                .isEqualTo("CASH_OVER_SHORT");
        // The count's over (credit 60) is settled by the sale (debit 60).
        assertThat(balance("CASH_OVER_SHORT")).isZero();
        assertThat(onHand(lot)).isEqualByComparingTo("98");
        trialBalanceBalances();
        reconciled();
        var report = get(manager, "/api/pos/sessions/" + session);
        assertThat(dec(((Map<?, ?>) report.get("offline")).get("settled_after_count")))
                .isEqualByComparingTo("60");

        assertThat(ok(
                        manager,
                        "/api/pos/offline/sales/" + held.get("id") + "/resolve",
                        new PosOfflineCommands.Resolve(null)))
                .containsEntry("review_status", "RESOLVED");
    }

    @Test
    void theDeviceReportsItsQueueForTheShiftsWaitingCount() throws Exception {
        String block = str(reserve(cashier, DEVICE), "id");
        ok(cashier, "/api/pos/offline/status", new PosOfflineCommands.Status(register, DEVICE, block, 3L, 3));
        var report = get(manager, "/api/pos/sessions/" + session);
        assertThat(((Map<?, ?>) report.get("offline")).get("waiting")).isEqualTo(3);
        assertThat(list(get(manager, "/api/pos/sessions?registerId=" + register), "items")
                        .getFirst())
                .containsEntry("waiting_sync", 3);
        command(cashier, "/api/pos/offline/status", new PosOfflineCommands.Status(register, DEVICE, block, 500L, 0))
                .andExpect(status().isConflict());
        command(manager, "/api/pos/offline/status", new PosOfflineCommands.Status(register, DEVICE, block, 3L, 0))
                .andExpect(status().isNotFound());
    }
}
