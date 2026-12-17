package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import org.junit.jupiter.api.Test;

/**
 * V84 checkout: cash with change, FEFO/FIFO from released lots, the ledger and the tax register; split tenders, the
 * idempotent completion and the gap-free receipt counter; prices changed since the quote; discount and price-override
 * approvals; unit conversion and decimal quantities; on-account sales under the credit limit and store credit from
 * advances; parked carts and voids.
 */
class PosCheckoutTest extends PosTestSupport {

    @Test
    void scaleScanPricesAndSellsTheDecodedWeightWithExactBarcodePrecedence() throws Exception {
        String stock = lot(resin, "15", "85", null);
        ok(admin, "/api/items/" + resin + "/scale-label", Map.of("prefix", "2012345", "decimalPlaces", 3));
        String scan = "/api/pos/scan?registerId=" + register + "&code=";
        var hit = json(query(cashier, scan + "2012345003750").andExpect(status().isOk()));
        assertThat(hit).containsEntry("item_id", resin).containsEntry("unit", "kg");
        assertThat(dec(hit.get("quantity"))).isEqualByComparingTo("0.375");
        assertThat(dec(hit.get("unit_price"))).isEqualByComparingTo("120.00");
        query(cashier, scan + "2012345003751").andExpect(status().isConflict());

        var weighed = line(
                str(hit, "item_id"), str(hit, "unit"), dec(hit.get("quantity")).toPlainString());
        var receipt = sell(cart(null, weighed), total -> List.of(cash("100.00")));
        assertThat(dec(sale(receipt).get("total_amount"))).isEqualByComparingTo("45.00");
        assertThat(dec(sale(receipt).get("change_amount"))).isEqualByComparingTo("55.00");
        assertThat(onHand(stock)).isEqualByComparingTo("14.625");

        ok(admin, "/api/items/" + bottle + "/barcodes", Map.of("barcode", "2012345003750", "unit", "box"));
        var exact = json(query(cashier, scan + "2012345003750").andExpect(status().isOk()));
        assertThat(exact)
                .containsEntry("item_id", bottle)
                .containsEntry("unit", "box")
                .doesNotContainKey("quantity");
        assertThat(dec(exact.get("unit_price"))).isEqualByComparingTo("1400.00");
    }

    @Test
    void cashSaleWithChangeIssuesFefoThenFifoAndPostsTheLedger() throws Exception {
        String oldest = lot(bottle, "100", "12", null);
        String expiring = lot(bottle, "100", "14", LocalDate.now().plusDays(30));
        String expired = lot(bottle, "100", "10", LocalDate.now().minusDays(1));
        String quarantined = lot(bottle, "100", "9", null);
        update("UPDATE lots SET status='QUARANTINE' WHERE tenant_id=? AND id=?", t.id(), quarantined);
        String caps = lot(cap, "100", "2", null);
        BigDecimal float0 = balance("POS_CASH");

        var receipt = sell(cart(null, line(bottle, "10"), line(cap, "20")), total -> List.of(cash("500")));
        var sale = sale(receipt);
        assertThat(sale.get("number")).isEqualTo("FC-000001");
        assertThat(dec(sale.get("total_amount"))).isEqualByComparingTo("400.00");
        assertThat(dec(sale.get("tendered_amount"))).isEqualByComparingTo("500.00");
        assertThat(dec(sale.get("change_amount"))).isEqualByComparingTo("100.00");
        assertThat(dec(sale.get("net_amount")).add(dec(sale.get("tax_amount")))).isEqualByComparingTo("400.00");
        assertThat(dec(sale.get("tax_amount"))).isBetween(bd("61.00"), bd("61.02"));
        assertThat(receipt.get("copy")).isEqualTo(false);

        // The lot that expires first goes first; expired and quarantined lots are never sold.
        assertThat(onHand(expiring)).isEqualByComparingTo("90");
        assertThat(onHand(oldest)).isEqualByComparingTo("100");
        assertThat(onHand(expired)).isEqualByComparingTo("100");
        assertThat(onHand(quarantined)).isEqualByComparingTo("100");
        assertThat(onHand(caps)).isEqualByComparingTo("80");

        // Dr till cash 400 / Cr revenue and output VAT; Dr cost of goods sold / Cr finished goods (10 x 14 + 20 x 2).
        assertThat(balance("POS_CASH").subtract(float0)).isEqualByComparingTo("400.00");
        assertThat(balance("SALES_REVENUE").negate()).isEqualByComparingTo(dec(sale.get("net_amount")));
        assertThat(balance("COST_OF_GOODS_SOLD")).isEqualByComparingTo("180.00");
        // The cashier's receipt leaves the cost out (COST field group); the sale keeps it.
        assertThat(sale.get("cost_amount")).isNull();
        assertThat(decimal("SELECT cost_amount FROM pos_sales WHERE tenant_id=? AND id=?", t.id(), sale.get("id")))
                .isEqualByComparingTo("180.00");
        String vatAccount = str(
                row("SELECT output_account_code FROM tax_codes WHERE tenant_id=? AND id=?", t.id(), vat),
                "output_account_code");
        assertThat(balance(vatAccount).negate()).isEqualByComparingTo(dec(sale.get("tax_amount")));
        assertThat(count(
                        "SELECT COUNT(*) FROM tax_lines WHERE tenant_id=? AND source_type='POS_SALE' AND source_id=?",
                        t.id(),
                        sale.get("id")))
                .isEqualTo(2);
        assertThat(count(
                        "SELECT COUNT(*) FROM stock_ledger WHERE tenant_id=? AND reference=? AND reason='POS_SALE'",
                        t.id(),
                        "FC-000001"))
                .isEqualTo(2);
        trialBalanceBalances();
    }

    @Test
    void splitTendersReplayIdempotentlyAndReceiptNumbersHaveNoGaps() throws Exception {
        lot(bottle, "100", "12", null);
        var cart = cart(null, line(bottle, "10"));
        BigDecimal total = quote(cashier, cart);
        var split =
                new PosCommands.Complete(session, cart, List.of(card(bd("250.00")), cash("100")), total, null, null);
        String key = id();
        var first = json(command(cashier, "/api/pos/sales", split, key).andExpect(status().isOk()));
        var again = json(command(cashier, "/api/pos/sales", split, key).andExpect(status().isOk()));
        assertThat(sale(again).get("id")).isEqualTo(sale(first).get("id"));
        assertThat(dec(sale(first).get("change_amount"))).isEqualByComparingTo("50.00");
        assertThat(list(first, "tenders"))
                .extracting(x -> x.get("type") + ":" + dec(x.get("amount")).setScale(2))
                .containsExactly("CARD:250.00", "CASH:50.00");
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        // The same key with another body is refused.
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, cart, List.of(cash("400")), total, null, null),
                        key)
                .andExpect(status().isConflict());

        // Refusals leave no receipt and use no number.
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, cart, List.of(card(bd("301.00"))), total, null, null))
                .andExpect(status().isConflict());
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, cart, List.of(cash("299.99")), total, null, null))
                .andExpect(status().isConflict());
        var tooMany = cart(null, line(bottle, "1000"));
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, tooMany, List.of(cash("30000")), bd("30000.00"), null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("Not enough stock")));
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session, cart, List.of(method("ON_ACCOUNT", total)), total, null, null))
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);

        var next = sell(cart, x -> List.of(cash("300")));
        assertThat(sale(next).get("number")).isEqualTo("FC-000002");
        assertThat(row("SELECT last_receipt_no FROM pos_registers WHERE tenant_id=? AND id=?", t.id(), register)
                        .get("last_receipt_no"))
                .isEqualTo(2L);
        trialBalanceBalances();
    }

    @Test
    void pricesChangedSinceTheQuoteAreRefused() throws Exception {
        lot(bottle, "100", "12", null);
        var cart = cart(null, line(bottle, "2"));
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, cart, List.of(cash("100")), bd("50.00"), null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PRICES_CHANGED"))
                .andExpect(jsonPath("$.total").value(60.0));
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isZero();
    }

    @Test
    void discountsAboveTheLimitAndPriceOverridesNeedASingleUseApproval() throws Exception {
        lot(bottle, "100", "12", null);
        var discounted = new PosCommands.Cart(
                null,
                List.of(new PosCommands.Line(bottle, null, null, bd("10"), null, bd("15"), null)),
                null,
                null,
                null);
        var quote = ok(cashier, "/api/pos/registers/" + register + "/quote", discounted);
        var needed = list(quote, "overrides");
        assertThat(needed).hasSize(1);
        assertThat(needed.getFirst().get("action")).isEqualTo("DISCOUNT");
        BigDecimal total = dec(quote.get("total_amount"));
        assertThat(total).isEqualByComparingTo("255.00");
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, discounted, List.of(cash("300")), total, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));

        String approval = grant(
                "DISCOUNT",
                str(needed.getFirst(), "subject"),
                dec(needed.getFirst().get("amount")));
        var approved = new PosCommands.Cart(null, discounted.lines(), null, null, List.of(approval));
        var receipt = ok(
                cashier,
                "/api/pos/sales",
                new PosCommands.Complete(session, approved, List.of(cash("300")), total, null, null));
        assertThat(dec(sale(receipt).get("discount_total"))).isEqualByComparingTo("45.00");
        assertThat(row("SELECT status FROM pos_overrides WHERE tenant_id=? AND id=?", t.id(), approval)
                        .get("status"))
                .isEqualTo("USED");
        // Single use: the same approval does not cover a second sale.
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, approved, List.of(cash("300")), total, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));

        // A keyed price different from the price book is a price override; within the limit a discount needs none.
        var keyed = new PosCommands.Cart(
                null,
                List.of(new PosCommands.Line(bottle, null, null, bd("2"), bd("25.00"), bd("5"), null)),
                null,
                null,
                null);
        var keyedQuote = ok(cashier, "/api/pos/registers/" + register + "/quote", keyed);
        assertThat(list(keyedQuote, "overrides"))
                .extracting(x -> x.get("action"))
                .containsExactly("PRICE_OVERRIDE");
    }

    @Test
    void unitsDecimalQuantitiesAndOpenPricedCharges() throws Exception {
        String bottles = lot(bottle, "200", "12", null);
        String drum = lot(resin, "10", "300", null);
        var cart = cart(
                null,
                line(bottle, "box", "1"),
                line(resin, "kg", "2.5"),
                new PosCommands.Line(null, "DELIVERY", null, bd("1"), bd("750.00"), null, null));
        var receipt = sell(cart, total -> List.of(cash(total.toPlainString())));
        assertThat(dec(sale(receipt).get("total_amount"))).isEqualByComparingTo("2450.00");
        assertThat(onHand(bottles)).isEqualByComparingTo("150");
        assertThat(onHand(drum)).isEqualByComparingTo("7.5");
        // Resin is raw material: its cost leaves raw-material inventory (2.5 x 300); bottles leave finished goods.
        assertThat(balance("COST_OF_GOODS_SOLD")).isEqualByComparingTo("1350.00");
        // An open price outside its range is refused.
        command(
                        cashier,
                        "/api/pos/registers/" + register + "/quote",
                        cart(null, new PosCommands.Line(null, "DELIVERY", null, bd("1"), bd("3000.00"), null, null)))
                .andExpect(status().isConflict());
        trialBalanceBalances();
    }

    @Test
    void onAccountSalesRespectTheCreditLimitAndPostAReceivablesInvoice() throws Exception {
        lot(bottle, "200", "12", null);
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,credit_limit) VALUES(?,?,'Kandy Traders','CUSTOMER',1000)",
                customer,
                t.id());
        var receipt = sell(cart(customer, line(bottle, "20")), total -> List.of(method("ON_ACCOUNT", total)));
        var sale = sale(receipt);
        assertThat(sale.get("customer_name")).isEqualTo("Kandy Traders");
        var invoice = row("SELECT * FROM customer_invoices WHERE tenant_id=? AND id=?", t.id(), sale.get("invoice_id"));
        assertThat(invoice.get("status")).isEqualTo("POSTED");
        assertThat(dec(invoice.get("gross_amount"))).isEqualByComparingTo("600.00");
        assertThat(dec(invoice.get("open_amount"))).isEqualByComparingTo("600.00");
        assertThat(invoice.get("entry_id")).isEqualTo(sale.get("entry_id"));
        assertThat(invoice.get("customer_reference")).isEqualTo("FC-000001");
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("600.00");

        // 600 open + 600 more is over the 1,000 limit: refused, nothing kept.
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session,
                                cart(customer, line(bottle, "20")),
                                List.of(method("ON_ACCOUNT", bd("600.00"))),
                                bd("600.00"),
                                null,
                                null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CREDIT_BLOCKED"));
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        trialBalanceBalances();
    }

    @Test
    void storeCreditConsumesTheCustomersAdvance() throws Exception {
        lot(bottle, "200", "12", null);
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Galle Stores','CUSTOMER')", customer, t.id());
        ok(
                finance,
                "/api/receivables/receipts",
                new ReceivablesCommands.Receipt(
                        customer,
                        LocalDate.now().toString(),
                        bd("500.00"),
                        "BANK_TRANSFER",
                        "BANK",
                        "ADV-1",
                        null,
                        List.of()));
        var quote = ok(cashier, "/api/pos/registers/" + register + "/quote", cart(customer, line(bottle, "20")));
        assertThat(dec(quote.get("store_credit"))).isEqualByComparingTo("500.00");

        var receipt = sell(
                cart(customer, line(bottle, "20")),
                total -> List.of(method("STORE_CREDIT", bd("500.00")), cash("100")));
        var invoice = row(
                "SELECT * FROM customer_invoices WHERE tenant_id=? AND id=?",
                t.id(),
                sale(receipt).get("invoice_id"));
        assertThat(dec(invoice.get("gross_amount"))).isEqualByComparingTo("500.00");
        assertThat(dec(invoice.get("open_amount"))).isZero();
        assertThat(decimal(
                        "SELECT COALESCE(SUM(unallocated_amount),0) FROM customer_receipts WHERE tenant_id=? AND customer_id=? AND status='POSTED'",
                        t.id(),
                        customer))
                .isZero();
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isZero();
        // No advance left: a second store-credit payment is refused.
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session,
                                cart(customer, line(bottle, "1")),
                                List.of(method("STORE_CREDIT", bd("30.00"))),
                                bd("30.00"),
                                null,
                                null))
                .andExpect(status().isConflict());
        trialBalanceBalances();
    }

    @Test
    void parkedCartsResumeOnceAndVoidsAreRecorded() throws Exception {
        lot(bottle, "100", "12", null);
        var cart = cart(null, line(bottle, "3"));
        String parked = str(
                ok(cashier, "/api/pos/parked", new PosCommands.Park(session, "Customer fetching cash", cart)), "id");
        var till = get(cashier, "/api/pos/till?registerId=" + register);
        assertThat(list(till, "parked")).extracting(x -> x.get("id")).containsExactly(parked);

        var resumed = ok(cashier, "/api/pos/parked/" + parked + "/resume", null);
        assertThat(resumed).containsKey("cart");
        command(cashier, "/api/pos/parked/" + parked + "/resume", null).andExpect(status().isConflict());
        BigDecimal total = quote(cashier, cart);
        var receipt = ok(
                cashier,
                "/api/pos/sales",
                new PosCommands.Complete(session, cart, List.of(cash("100")), total, parked, null));
        assertThat(sale(receipt).get("parked_id")).isEqualTo(parked);

        String other = str(ok(cashier, "/api/pos/parked", new PosCommands.Park(session, null, cart)), "id");
        ok(cashier, "/api/pos/parked/" + other + "/cancel", new PosCommands.CancelParked("Customer left"));
        ok(
                cashier,
                "/api/pos/voids",
                new PosCommands.VoidEvent(session, "LINE", "500ml bottle", bd("1"), bd("30.00"), "Scanned twice"));
        // V99: the cancelled parked cart is logged as a whole-cart void too.
        assertThat(count("SELECT COUNT(*) FROM pos_void_events WHERE tenant_id=?", t.id()))
                .isEqualTo(2);
        assertThat(row("SELECT status FROM pos_parked_sales WHERE tenant_id=? AND id=?", t.id(), other)
                        .get("status"))
                .isEqualTo("CANCELLED");

        // A reprint says COPY and counts the prints.
        var copy = ok(cashier, "/api/pos/sales/" + sale(receipt).get("id") + "/reprint", new PosCommands.Reprint(null));
        assertThat(copy.get("copy")).isEqualTo(true);
        assertThat(sale(copy).get("print_count")).isEqualTo(2);
    }
}
