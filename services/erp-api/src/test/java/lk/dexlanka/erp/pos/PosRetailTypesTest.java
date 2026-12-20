package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.ItemCommands;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.traceability.RecallCommands;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

/**
 * V104 at the till: services, non-stock and digital items post revenue and tax only; a kit issues its components
 * FEFO with their cost and returns or post-voids put them back; a made-to-order item sells only through a cake order;
 * the till's catalog carries the type, availability and retail fields; items kept off the till are refused; weight,
 * volume and pack units sell exactly (P0.4).
 */
class PosRetailTypesTest extends PosTestSupport {

    // ------------------------------------------------------------------ helpers

    @SuppressWarnings("unchecked")
    static Map<String, Object> ret(Map<String, Object> body) {
        return (Map<String, Object>) body.get("return");
    }

    PosCommands.Refund refund(String code, String amount) {
        return new PosCommands.Refund(methods.get(code), bd(amount), null);
    }

    /** Returns lines of a receipt (or without one), with the supervisor approval the quote asks for. */
    Map<String, Object> giveBack(String saleId, List<PosCommands.ReturnLine> lines, String refund) throws Exception {
        var quote = ok(cashier, "/api/pos/returns/quote", new PosCommands.ReturnQuote(session, saleId, null, lines));
        assertThat(dec(quote.get("total_amount"))).isEqualByComparingTo(refund);
        @SuppressWarnings("unchecked")
        var approval = (Map<String, Object>) quote.get("approval");
        String overrideId = approval == null
                ? null
                : grant(str(approval, "action"), str(approval, "subject"), dec(approval.get("amount")));
        return ok(
                cashier,
                "/api/pos/returns",
                new PosCommands.Return(
                        session,
                        saleId,
                        null,
                        "Customer changed their mind",
                        overrideId,
                        lines,
                        List.of(refund("CASH", refund))));
    }

    static PosCommands.ReturnLine back(String saleLineId, String quantity, String restock) {
        return new PosCommands.ReturnLine(saleLineId, null, null, null, bd(quantity), null, restock);
    }

    Map<String, Object> catalogRow(String sku) throws Exception {
        var rows = list(get(cashier, "/api/pos/catalog?registerId=" + register + "&q=" + sku), "items");
        assertThat(rows).hasSize(1);
        return rows.getFirst();
    }

    PosCommands.BookPickup booking(String kind, String advance, String total, PosCommands.Cart cart) {
        return new PosCommands.BookPickup(
                session,
                kind,
                Store.today().plusDays(2) + "T10:00",
                "Two tiers, pink roses",
                bd(advance),
                bd(total),
                cart);
    }

    String customer() {
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Party Customer','CUSTOMER')",
                customer,
                t.id());
        return customer;
    }

    BigDecimal saleLineCost(String saleId) {
        return decimal(
                "SELECT COALESCE(SUM(cost_amount),0) FROM pos_sale_lines WHERE tenant_id=? AND sale_id=?",
                t.id(),
                saleId);
    }

    String vatAccount() {
        return str(
                row("SELECT output_account_code FROM tax_codes WHERE tenant_id=? AND id=?", t.id(), vat),
                "output_account_code");
    }

    /** A hamper of 2 bottles, 3 caps and 1 greeting card (a trading good valued in raw inventory). */
    String hamper(String card) throws Exception {
        String hamper = item("KT-HAM", "Celebration hamper", "KIT", "pcs", "0");
        ok(
                admin,
                "/api/items/" + hamper + "/kit",
                new ItemCommands.Kit(List.of(
                        new ItemCommands.KitComponent(bottle, bd("2")),
                        new ItemCommands.KitComponent(cap, bd("3")),
                        new ItemCommands.KitComponent(card, bd("1")))));
        price(hamper, "pcs", "2360.00");
        return hamper;
    }

    // ------------------------------------------------------------------ services, non-stock, digital

    @Test
    void servicesNonStockAndDigitalItemsPostRevenueAndTaxOnly() throws Exception {
        String decoration = item("SV-DEC", "Cake decoration", "SERVICE", "pcs", "300");
        String delivery = item("NS-DEL", "Delivery in town", "NON_STOCK", "pcs", "0");
        String voucher = item("DG-GV", "Gift voucher e-code", "DIGITAL", "pcs", "0");
        price(decoration, "pcs", "1180.00");
        price(delivery, "pcs", "354.00");
        price(voucher, "pcs", "2000.00");
        assertThat(catalogRow("SV-DEC"))
                .containsEntry("type", "SERVICE")
                .containsEntry("availability", "AVAILABLE")
                .containsEntry("stocked", false)
                .containsEntry("storage_condition", "AMBIENT")
                .containsEntry("available", null);

        BigDecimal float0 = balance("POS_CASH");
        var cart = cart(null, line(decoration, "1"), line(delivery, "1"), line(voucher, "2"));
        BigDecimal total = quote(cashier, cart);
        assertThat(total).isEqualByComparingTo("5534.00");
        String key = id();
        var complete = new PosCommands.Complete(session, cart, List.of(cash("5534.00")), total, null, null);
        var receipt = json(command(cashier, "/api/pos/sales", complete, key).andExpect(status().isOk()));
        var replay = json(command(cashier, "/api/pos/sales", complete, key).andExpect(status().isOk()));
        String saleId = str(sale(receipt), "id");
        assertThat(sale(replay).get("id")).isEqualTo(saleId);
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);

        // No lots, stock movements or cost; Dr cash / Cr revenue and output VAT only.
        assertThat(count("SELECT COUNT(*) FROM pos_sale_line_lots WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM stock_ledger WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(saleLineCost(saleId)).isZero();
        assertThat(balance("COST_OF_GOODS_SOLD")).isZero();
        assertThat(balance("POS_CASH").subtract(float0)).isEqualByComparingTo("5534.00");
        BigDecimal net = dec(row("SELECT net_amount FROM pos_sales WHERE tenant_id=? AND id=?", t.id(), saleId)
                .get("net_amount"));
        BigDecimal tax = dec(row("SELECT tax_amount FROM pos_sales WHERE tenant_id=? AND id=?", t.id(), saleId)
                .get("tax_amount"));
        assertThat(net.add(tax)).isEqualByComparingTo("5534.00");
        assertThat(balance("SALES_REVENUE").negate()).isEqualByComparingTo(net);
        assertThat(balance(vatAccount()).negate()).isEqualByComparingTo(tax);
        trialBalanceBalances();

        // A returned service puts nothing back in stock (whatever the till sends as restock) and reverses no cost.
        String serviceLine = str(
                row(
                        "SELECT id FROM pos_sale_lines WHERE tenant_id=? AND sale_id=? AND item_id=?",
                        t.id(),
                        saleId,
                        decoration),
                "id");
        var returned = giveBack(saleId, List.of(back(serviceLine, "1", "QUARANTINE")), "1180.00");
        assertThat(row(
                        "SELECT restock,cost_amount FROM pos_return_lines WHERE tenant_id=? AND return_id=?",
                        t.id(),
                        ret(returned).get("id")))
                .containsEntry("restock", "NONE");
        assertThat(count("SELECT COUNT(*) FROM pos_return_lots WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=?", t.id())).isZero();
        assertThat(balance("COST_OF_GOODS_SOLD")).isZero();
        // A digital item returned without a receipt creates no quarantine lot either.
        String approval = grant("RETURN_NO_RECEIPT", "RETURN", bd("2000.00"));
        ok(
                cashier,
                "/api/pos/returns",
                new PosCommands.Return(
                        session,
                        null,
                        null,
                        "Code never used",
                        approval,
                        List.of(new PosCommands.ReturnLine(null, voucher, null, null, bd("1"), null, null)),
                        List.of(refund("CASH", "2000.00"))));
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=?", t.id())).isZero();
        assertThat(balance("COST_OF_GOODS_SOLD")).isZero();
        assertThat(balance("POS_CASH").subtract(float0)).isEqualByComparingTo("2354.00");
        trialBalanceBalances();
    }

    // ------------------------------------------------------------------ kits

    @Test
    void aKitIssuesItsComponentsFefoWithTheirCostAndReturnsPutThemBack() throws Exception {
        String card = item("TG-CARD", "Greeting card", "TRADING_GOOD", "pcs", "5");
        String hamper = hamper(card);
        String older = lot(bottle, "3", "10", LocalDate.now().plusDays(5));
        String newer = lot(bottle, "10", "14", LocalDate.now().plusDays(30));
        String caps = lot(cap, "20", "2", null);
        String cards = lot(card, "5", "5", null);
        // 13 bottles make 6 hampers, 20 caps 6, 5 cards 5.
        var row = catalogRow("KT-HAM");
        assertThat(row)
                .containsEntry("type", "KIT")
                .containsEntry("stocked", false)
                .containsEntry("availability", "AVAILABLE");
        assertThat(dec(row.get("available"))).isEqualByComparingTo("5");
        BigDecimal fg = balance("FG_INVENTORY");
        BigDecimal raw = balance("RAW_INVENTORY");

        var cart = cart(null, line(hamper, "2"));
        BigDecimal total = quote(cashier, cart);
        assertThat(total).isEqualByComparingTo("4720.00");
        String key = id();
        var complete = new PosCommands.Complete(session, cart, List.of(cash("5000")), total, null, null);
        var receipt = json(command(cashier, "/api/pos/sales", complete, key).andExpect(status().isOk()));
        json(command(cashier, "/api/pos/sales", complete, key).andExpect(status().isOk()));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");

        // FEFO within each component: 3 bottles from the lot expiring first, 1 from the next.
        assertThat(onHand(older)).isZero();
        assertThat(onHand(newer)).isEqualByComparingTo("9");
        assertThat(onHand(caps)).isEqualByComparingTo("14");
        assertThat(onHand(cards)).isEqualByComparingTo("3");
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_sale_line_lots WHERE tenant_id=? AND sale_line_id=?", t.id(), lineId))
                .isEqualTo(4);
        // Cost 3 x 10 + 1 x 14 + 6 x 2 = 56 finished goods, 2 x 5 = 10 trading goods.
        assertThat(saleLineCost(saleId)).isEqualByComparingTo("66.00");
        assertThat(balance("COST_OF_GOODS_SOLD")).isEqualByComparingTo("66.00");
        assertThat(balance("FG_INVENTORY").subtract(fg)).isEqualByComparingTo("-56.00");
        assertThat(balance("RAW_INVENTORY").subtract(raw)).isEqualByComparingTo("-10.00");
        assertThat(dec(catalogRow("KT-HAM").get("available"))).isEqualByComparingTo("3");
        trialBalanceBalances();

        // Returning one hamper to stock puts back half of what was issued of each component, at its issue cost.
        var first = giveBack(saleId, List.of(back(lineId, "1", null)), "2360.00");
        assertThat(onHand(older).add(onHand(newer))).isEqualByComparingTo("11");
        assertThat(onHand(caps)).isEqualByComparingTo("17");
        assertThat(onHand(cards)).isEqualByComparingTo("4");
        BigDecimal back = decimal(
                "SELECT SUM(l.cost_amount) FROM pos_return_lots l JOIN pos_return_lines r ON r.id=l.return_line_id WHERE r.tenant_id=? AND r.return_id=?",
                t.id(),
                ret(first).get("id"));
        // 2 bottles from the issued lots in issue-row order (2 x 10, or 1 x 14 + 1 x 10), 3 caps x 2, 1 card x 5.
        assertThat(List.of("31.00", "35.00")).anySatisfy(v -> assertThat(back).isEqualByComparingTo(v));
        assertThat(balance("COST_OF_GOODS_SOLD"))
                .isEqualByComparingTo(bd("66.00").subtract(back));
        assertThat(balance("RAW_INVENTORY").subtract(raw)).isEqualByComparingTo("-5.00");

        // The last hamper goes to quarantine: one quarantine lot per component, and everything adds up to zero.
        var second = giveBack(saleId, List.of(back(lineId, "1", "QUARANTINE")), "2360.00");
        var quarantined = rows("""
                SELECT DISTINCT i.sku,b.quantity FROM pos_return_lots rl JOIN pos_return_lines r ON r.id=rl.return_line_id
                JOIN lots l ON l.id=rl.lot_id JOIN items i ON i.id=l.item_id
                JOIN stock_balances b ON b.lot_id=l.id
                WHERE r.tenant_id=? AND r.return_id=? AND l.status='QUARANTINE' ORDER BY i.sku""", t.id(), ret(second).get("id"));
        assertThat(quarantined).extracting(q -> q.get("sku")).containsExactly("FG-B", "FG-C", "TG-CARD");
        assertThat(quarantined)
                .extracting(q -> dec(q.get("quantity")).stripTrailingZeros().toPlainString())
                .containsExactly("2", "3", "1");
        assertThat(balance("COST_OF_GOODS_SOLD")).isZero();
        assertThat(balance("FG_INVENTORY")).isEqualByComparingTo(fg);
        assertThat(balance("RAW_INVENTORY")).isEqualByComparingTo(raw);
        assertThat(decimal(
                        "SELECT SUM(quantity-returned_quantity) FROM pos_sale_line_lots WHERE tenant_id=? AND sale_line_id=?",
                        t.id(),
                        lineId))
                .isZero();
        command(
                        cashier,
                        "/api/pos/returns/quote",
                        new PosCommands.ReturnQuote(session, saleId, null, List.of(back(lineId, "1", null))))
                .andExpect(status().isConflict());
        trialBalanceBalances();
    }

    @Test
    void aKitPostVoidRestoresEveryLotAndAKitWithoutAReceiptIsQuarantinedAtStandardCost() throws Exception {
        String card = item("TG-CARD", "Greeting card", "TRADING_GOOD", "pcs", "5");
        String hamper = hamper(card);
        String bottles = lot(bottle, "10", "13", null);
        String caps = lot(cap, "10", "2", null);
        String cards = lot(card, "10", "4", null);
        var sale = sale(sell(cart(null, line(hamper, "1")), total -> List.of(cash("2360.00"))));
        assertThat(balance("COST_OF_GOODS_SOLD")).isEqualByComparingTo("36.00");
        String approval = grant("VOID_SALE", str(sale, "number"), bd("2360.00"));
        ok(
                cashier,
                "/api/pos/sales/" + sale.get("id") + "/void",
                new PosCommands.PostVoid(session, "Wrong item", approval));
        assertThat(onHand(bottles)).isEqualByComparingTo("10");
        assertThat(onHand(caps)).isEqualByComparingTo("10");
        assertThat(onHand(cards)).isEqualByComparingTo("10");
        assertThat(balance("COST_OF_GOODS_SOLD")).isZero();

        // Without a receipt: 2 x 12 + 3 x 2 finished goods and 1 x 5 trading goods at standard cost, in quarantine.
        BigDecimal fg = balance("FG_INVENTORY");
        BigDecimal raw = balance("RAW_INVENTORY");
        String noReceipt = grant("RETURN_NO_RECEIPT", "RETURN", bd("2360.00"));
        ok(
                cashier,
                "/api/pos/returns",
                new PosCommands.Return(
                        session,
                        null,
                        null,
                        "Gift returned, no receipt",
                        noReceipt,
                        List.of(new PosCommands.ReturnLine(null, hamper, null, null, bd("1"), null, null)),
                        List.of(refund("CASH", "2360.00"))));
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=? AND status='QUARANTINE'", t.id()))
                .isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=? AND item_id=?", t.id(), hamper))
                .isZero();
        assertThat(balance("FG_INVENTORY").subtract(fg)).isEqualByComparingTo("30.00");
        assertThat(balance("RAW_INVENTORY").subtract(raw)).isEqualByComparingTo("5.00");
        assertThat(balance("COST_OF_GOODS_SOLD")).isEqualByComparingTo("-35.00");
        trialBalanceBalances();
    }

    @Test
    void theTillStockDetailsCountKitsAndLeaveItemsWithoutStockUncounted() throws Exception {
        String card = item("TG-CARD", "Greeting card", "TRADING_GOOD", "pcs", "5");
        String hamper = hamper(card);
        String decoration = item("SV-DEC", "Cake decoration", "SERVICE", "pcs", "300");
        String cake = item("MT-CAKE", "Custom celebration cake", "MADE_TO_ORDER", "kg", "0");
        price(decoration, "pcs", "1180.00");
        price(cake, "kg", "4000.00");
        LocalDate date = Store.today();
        lot(bottle, "9", "10", date.plusDays(10));
        lot(bottle, "4", "10", date.minusDays(1));
        lot(cap, "20", "2", null);
        lot(card, "6", "5", null);
        String heldLot = lot(bottle, "8", "10", null);
        // Containment leaves this lot awaiting inspection and holds it while its quality status is still RELEASED.
        update("INSERT INTO inspections(id,tenant_id,lot_id,type) VALUES(?,?,?,'OPENING')", id(), t.id(), heldLot);
        var quality = createUser(t.id(), "QUALITY");
        String recall = str(
                ok(
                        quality,
                        "/api/recalls",
                        new RecallCommands.Open(
                                "Bottle recall",
                                "Supplier identified a defect",
                                "MAJOR",
                                "FORWARD",
                                "LOTS",
                                List.of(heldLot),
                                null,
                                null,
                                null,
                                null,
                                "CONT",
                                null)),
                "id");
        ok(quality, "/api/recalls/" + recall + "/contain", null);
        assertThat(row("SELECT status,active_recall_hold(tenant_id,id) AS recall FROM lots WHERE id=?", heldLot))
                .containsEntry("status", "RELEASED")
                .doesNotContainEntry("recall", null);

        // Sellable stock excludes expired and recall-held lots (9 bottles make 4 kits).
        var hamperRow = catalogRow("KT-HAM");
        assertThat(dec(hamperRow.get("available"))).isEqualByComparingTo("4");
        assertThat(hamperRow).containsEntry("availability", "AVAILABLE");
        var bottleRows = list(get(cashier, "/api/pos/catalog?registerId=" + register + "&q=FG-B"), "items");
        assertThat(bottleRows)
                .hasSize(2)
                .allSatisfy(row -> assertThat(dec(row.get("available"))).isEqualByComparingTo("9"));

        // Details and shortcuts agree with the catalog and leave services and made-to-order cakes uncounted.
        var details = list(
                get(
                        cashier,
                        "/api/pos/insights/details?registerId=" + register + "&itemIds=" + hamper + "," + decoration
                                + "," + cake + "," + card),
                "items");
        var byId = new java.util.HashMap<String, Map<String, Object>>();
        for (var d : details) byId.put(str(d, "item_id"), d);
        assertThat(byId.get(hamper)).containsEntry("type", "KIT");
        assertThat(dec(byId.get(hamper).get("sellable"))).isEqualByComparingTo("4");
        assertThat(byId.get(decoration)).containsEntry("type", "SERVICE").containsEntry("sellable", null);
        assertThat(byId.get(cake)).containsEntry("type", "MADE_TO_ORDER").containsEntry("sellable", null);
        assertThat(dec(byId.get(card).get("sellable"))).isEqualByComparingTo("6");

        // GET /pos/insights/items: the same rule on recent and frequent rows, and an item taken off the till drops out.
        var receipt = sell(
                cart(null, line(hamper, "pcs", "1"), line(decoration, "pcs", "1")),
                total -> List.of(cash(total.toPlainString())));
        assertThat(sale(receipt)).isNotNull();
        var recent = list(get(cashier, "/api/pos/insights/items?registerId=" + register + "&limit=12"), "recent");
        var rows = new java.util.HashMap<String, Map<String, Object>>();
        for (var r : recent) rows.put(str(r, "item_id"), r);
        assertThat(rows.get(hamper)).containsEntry("type", "KIT");
        assertThat(dec(rows.get(hamper).get("available"))).isEqualByComparingTo("3");
        assertThat(rows.get(decoration)).containsEntry("type", "SERVICE").containsEntry("available", null);
        update("UPDATE items SET sold_at_pos=false WHERE id=?", decoration);
        var after = list(get(cashier, "/api/pos/insights/items?registerId=" + register + "&limit=12"), "recent");
        assertThat(after).extracting(r -> r.get("item_id")).contains(hamper).doesNotContain(decoration);
        trialBalanceBalances();
    }

    @Test
    void aKitNeedsItsComponentsInStock() throws Exception {
        String card = item("TG-CARD", "Greeting card", "TRADING_GOOD", "pcs", "5");
        String hamper = hamper(card);
        lot(bottle, "10", "13", null);
        lot(cap, "10", "2", null);
        var cart = cart(null, line(hamper, "1"));
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, cart, List.of(cash("2360.00")), bd("2360.00"), null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("TG-CARD")));
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(balance("COST_OF_GOODS_SOLD")).isZero();
        // A kit cannot be issued as itself, even outside the till.
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=? AND item_id=?", t.id(), hamper))
                .isZero();
    }

    // ------------------------------------------------------------------ made to order

    @Test
    void aMadeToOrderCakeIsBookedWithoutStockAndCollectedWithoutCost() throws Exception {
        String cake = item("MT-CAKE", "Custom celebration cake", "MADE_TO_ORDER", "kg", "0");
        price(cake, "kg", "4000.00");
        assertThat(catalogRow("MT-CAKE"))
                .containsEntry("type", "MADE_TO_ORDER")
                .containsEntry("availability", "MADE_TO_ORDER")
                .containsEntry("available", null);
        String customer = customer();
        var cart = cart(customer, line(cake, "kg", "1.5"));
        assertThat(quote(cashier, cart)).isEqualByComparingTo("6000.00");
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, cart, List.of(cash("6000")), bd("6000.00"), null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("cake order")));
        command(cashier, "/api/pos/pickups", booking("RESERVATION", "0", "6000.00", cart))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("cake order")));

        var saved = ok(cashier, "/api/pos/pickups", booking("CAKE", "1000.00", "6000.00", cart));
        assertThat(count("SELECT COUNT(*) FROM lots WHERE tenant_id=?", t.id())).isZero();
        assertThat(decimal("SELECT COALESCE(SUM(reserved),0) FROM stock_balances WHERE tenant_id=?", t.id()))
                .isZero();
        BigDecimal revenue = balance("SALES_REVENUE");
        var receipt = ok(
                cashier,
                "/api/pos/sales",
                new PosCommands.Complete(
                        session, cart, List.of(cash("5000.00")), bd("6000.00"), null, null, str(saved, "id")));
        String saleId = str(sale(receipt), "id");
        assertThat(count("SELECT COUNT(*) FROM pos_sale_line_lots WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM stock_ledger WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(saleLineCost(saleId)).isZero();
        assertThat(balance("COST_OF_GOODS_SOLD")).isZero();
        assertThat(balance("SALES_REVENUE").subtract(revenue).negate())
                .isEqualByComparingTo(bd("6000.00").subtract(vatOf(bd("6000.00"))));
        assertThat(balance("CUSTOMER_ADVANCES")).isZero();
        assertThat(str(
                        row("SELECT status FROM pos_pickup_orders WHERE tenant_id=? AND id=?", t.id(), saved.get("id")),
                        "status"))
                .isEqualTo("COLLECTED");
        trialBalanceBalances();
    }

    // ------------------------------------------------------------------ type changes and till availability

    @Test
    void theTypeChangesWithOnlyPricesButNotWithAnOpenOrderParkedSaleOrSale() throws Exception {
        String topper = item("TG-TOP", "Cake topper", "TRADING_GOOD", "pcs", "20");
        price(topper, "pcs", "236.00");
        // Price entries and quick keys are setup, not history.
        var changed = ok(admin, "/api/items/" + topper + "/type", new ItemCommands.SetType("CONSUMABLE"));
        assertThat(changed).containsEntry("type", "CONSUMABLE");

        var order =
                ok(cashier, "/api/pos/pickups", booking("CAKE", "0", "236.00", cart(customer(), line(topper, "1"))));
        command(admin, "/api/items/" + topper + "/type", new ItemCommands.SetType("TRADING_GOOD"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString(str(order, "number"))));

        String candle = item("TG-CAN", "Number candle", "TRADING_GOOD", "pcs", "20");
        price(candle, "pcs", "118.00");
        ok(cashier, "/api/pos/parked", new PosCommands.Park(session, "Back soon", cart(null, line(candle, "2"))));
        command(admin, "/api/items/" + candle + "/type", new ItemCommands.SetType("CONSUMABLE"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("parked")));

        String ribbon = item("TG-RIB", "Satin ribbon", "TRADING_GOOD", "pcs", "10");
        price(ribbon, "pcs", "59.00");
        lot(ribbon, "5", "10", null);
        sell(cart(null, line(ribbon, "1")), total -> List.of(cash("59.00")));
        command(admin, "/api/items/" + ribbon + "/type", new ItemCommands.SetType("CONSUMABLE"))
                .andExpect(status().isConflict());
        command(cashier, "/api/items/" + ribbon + "/type", new ItemCommands.SetType("CONSUMABLE"))
                .andExpect(status().isForbidden());
    }

    @Test
    void anItemKeptOffTheTillIsHiddenAndRefused() throws Exception {
        String mould = item("TG-MLD", "Silicone mould", "TRADING_GOOD", "pcs", "100");
        price(mould, "pcs", "590.00");
        lot(mould, "5", "100", null);
        ok(admin, "/api/items/" + mould + "/barcodes", Map.of("barcode", "4790000000017"));
        var scanned = get(cashier, "/api/pos/scan?registerId=" + register + "&code=4790000000017");
        assertThat(scanned).containsEntry("type", "TRADING_GOOD").containsEntry("stocked", true);
        assertThat(dec(catalogRow("TG-MLD").get("available"))).isEqualByComparingTo("5");

        // The till's browse fields: an item in a child category has its parent as category and its own as subcategory;
        // a stocked item with nothing to issue is OUT_OF_STOCK.
        String tools =
                str(ok(admin, "/api/item-categories", new ItemCommands.Category("Cake tools", null, null)), "id");
        String moulds = str(ok(admin, "/api/item-categories", new ItemCommands.Category("Moulds", tools, null)), "id");
        update("UPDATE items SET category_id=?, brand='Sugarcraft Co' WHERE id=?", moulds, mould);
        assertThat(catalogRow("TG-MLD"))
                .containsEntry("category", "Cake tools")
                .containsEntry("subcategory", "Moulds")
                .containsEntry("top_category", "Cake tools")
                .containsEntry("brand", "Sugarcraft Co")
                .containsEntry("availability", "AVAILABLE");
        update("UPDATE items SET category_id=? WHERE id=?", tools, mould);
        assertThat(catalogRow("TG-MLD")).containsEntry("category", "Cake tools").containsEntry("subcategory", null);
        String spatula = item("TG-SPT", "Offset spatula", "TRADING_GOOD", "pcs", "80");
        price(spatula, "pcs", "450.00");
        assertThat(catalogRow("TG-SPT")).containsEntry("availability", "OUT_OF_STOCK");

        ok(admin, "/api/pos/quick-keys", new PosCommands.QuickKey(register, "Tools", 1, "Mould", mould, "pcs", null));
        ok(admin, "/api/pos/quick-keys", new PosCommands.QuickKey(null, "Tools", 2, "Spatula", spatula, "pcs", null));
        String till = "/api/pos/till?registerId=" + register;
        assertThat(list(get(cashier, till), "quick_keys"))
                .extracting(k -> k.get("item_id"))
                .contains(mould, spatula);

        ok(
                admin,
                "/api/items/" + mould + "/retail",
                new ItemCommands.Retail(null, null, null, "AMBIENT", null, false, true));
        assertThat(list(get(cashier, "/api/pos/catalog?registerId=" + register + "&q=TG-MLD"), "items"))
                .isEmpty();
        command(cashier, "/api/pos/registers/" + register + "/quote", cart(null, line(mould, "1")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail", Matchers.containsString("not sold at the till")));
        query(cashier, "/api/pos/scan?registerId=" + register + "&code=4790000000017")
                .andExpect(status().isConflict());
        assertThat(list(get(cashier, till), "quick_keys"))
                .extracting(k -> k.get("item_id"))
                .contains(spatula)
                .doesNotContain(mould);
        update("UPDATE items SET active=false WHERE id=?", spatula);
        assertThat(list(get(cashier, till), "quick_keys"))
                .extracting(k -> k.get("item_id"))
                .doesNotContain(spatula);
    }

    // ------------------------------------------------------------------ units (P0.4)

    @Test
    void weightVolumeAndPackUnitsSellExactly() throws Exception {
        String sugar = item("CN-SUG", "Icing sugar", "CONSUMABLE", "kg", "400");
        price(sugar, "kg", "800.00");
        price(sugar, "g", "0.80");
        String sugarLot = lot(sugar, "5", "400", null);
        String cream = item("CN-CRM", "Whipping cream", "CONSUMABLE", "l", "900");
        price(cream, "ml", "1.20");
        String creamLot = lot(cream, "4", "900", null);
        String balloon = item("TG-BAL", "Foil balloon", "TRADING_GOOD", "pcs", "20");
        ok(admin, "/api/items/" + balloon + "/conversions", new ItemCommands.Conversion("box", bd("6"), true, true));
        price(balloon, "pcs", "50.00");
        price(balloon, "box", "270.00");
        String balloonLot = lot(balloon, "30", "20", null);

        var receipt = sell(
                cart(
                        null,
                        line(sugar, "kg", "0.25"),
                        line(sugar, "g", "250"),
                        line(cream, "ml", "500"),
                        line(balloon, "box", "1"),
                        line(balloon, "pcs", "4")),
                total -> List.of(cash(total.toPlainString())));
        var lines = list(receipt, "lines");
        assertThat(lines)
                .extracting(l -> dec(l.get("amount")).setScale(2).toPlainString())
                .containsExactly("200.00", "200.00", "600.00", "270.00", "200.00");
        assertThat(rows(
                        "SELECT base_quantity FROM pos_sale_lines WHERE tenant_id=? AND sale_id=? ORDER BY line_no",
                        t.id(),
                        sale(receipt).get("id")))
                .extracting(
                        l -> dec(l.get("base_quantity")).stripTrailingZeros().toPlainString())
                .containsExactly("0.25", "0.25", "0.5", "6", "4");
        assertThat(dec(sale(receipt).get("total_amount"))).isEqualByComparingTo("1470.00");
        assertThat(onHand(sugarLot)).isEqualByComparingTo("4.5");
        assertThat(onHand(creamLot)).isEqualByComparingTo("3.5");
        assertThat(onHand(balloonLot)).isEqualByComparingTo("20");
        // 0.5 kg x 400 + 0.5 l x 900 + 10 x 20.
        assertThat(balance("COST_OF_GOODS_SOLD")).isEqualByComparingTo("850.00");

        // Precision: more decimals than the unit allows, part of a single piece, and cent rounding.
        command(cashier, "/api/pos/registers/" + register + "/quote", cart(null, line(sugar, "g", "0.0001")))
                .andExpect(status().isConflict());
        command(cashier, "/api/pos/registers/" + register + "/quote", cart(null, line(balloon, "pcs", "1.5")))
                .andExpect(status().isConflict());
        String chocolate = item("CN-CHO", "Couverture chocolate", "CONSUMABLE", "kg", "500");
        price(chocolate, "kg", "799.99");
        assertThat(quote(cashier, cart(null, line(chocolate, "kg", "0.333")))).isEqualByComparingTo("266.40");

        // A pack as the base unit cannot be broken into singles.
        String plates = item("TG-PLT", "Party plates pack", "TRADING_GOOD", "box", "60");
        command(
                        admin,
                        "/api/items/" + plates + "/conversions",
                        new ItemCommands.Conversion("pcs", bd("0.1"), true, true))
                .andExpect(status().isConflict());
        trialBalanceBalances();
    }
}
