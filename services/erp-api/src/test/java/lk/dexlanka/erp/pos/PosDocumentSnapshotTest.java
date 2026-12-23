package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.snapshots.LegacyWorkspace;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * V100 (MB-27b): POS receipts and return receipts reprint with the workspace name, register texts, customer, items and
 * tax codes as they were when the sale or return posted; a replayed completion answers with the same snapshot. Till
 * responses never carry the customer's contact or tax details. An on-account invoice's rate comes from its receipt's tax
 * register lines; pickup advances and store credit are snapshotted receipts.
 */
class PosDocumentSnapshotTest extends PosTestSupport {
    private static final List<String> CONTACT =
            List.of("party_email", "party_phone", "billing_address", "tax_id", "tax_exemption_reference");

    @Autowired
    PlatformTransactionManager transactions;

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private PosCommands.Return returnOne(String saleId, String lineId, String amount) throws Exception {
        return returnOne(saleId, lineId, null, "CASH", amount);
    }

    private PosCommands.Return returnOne(String saleId, String lineId, String customer, String method, String amount)
            throws Exception {
        var lines = List.of(new PosCommands.ReturnLine(lineId, null, null, null, bd("1"), null, null));
        var quote =
                ok(cashier, "/api/pos/returns/quote", new PosCommands.ReturnQuote(session, saleId, customer, lines));
        var approval = map(quote.get("approval"));
        String overrideId = grant(str(approval, "action"), str(approval, "subject"), dec(approval.get("amount")));
        return new PosCommands.Return(
                session,
                saleId,
                customer,
                "Customer changed their mind",
                overrideId,
                lines,
                List.of(new PosCommands.Refund(methods.get(method), bd(amount), null)));
    }

    /** No contact or tax detail of the customer in a till response; the keys stay. */
    private static void printedOnly(Object snapshot) {
        assertThat(map(snapshot)).containsKeys(CONTACT.toArray(String[]::new));
        for (String key : CONTACT) assertThat(map(snapshot).get(key)).as(key).isNull();
    }

    private String customer(String name) {
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,credit_limit,billing_address,tax_id,email,phone) VALUES(?,?,?,'CUSTOMER',5000,'1 Temple Road','123456789-7000','buyer@example.lk','0771234567')",
                customer,
                t.id(),
                name);
        return customer;
    }

    private String book(String customer, String advance) throws Exception {
        var booking = new PosCommands.BookPickup(
                session,
                "CAKE",
                lk.dexlanka.erp.platform.Store.today().plusDays(1) + "T14:00",
                "Chocolate",
                bd(advance),
                bd("90"),
                cart(customer, line(bottle, "3")));
        return str(
                row(
                        "SELECT advance_receipt_id FROM pos_pickup_orders WHERE tenant_id=? AND id=?",
                        t.id(),
                        str(ok(cashier, "/api/pos/pickups", booking), "id")),
                "advance_receipt_id");
    }

    @Test
    void receiptsAndReturnsReprintAsPostedAfterTheShopDetailsChange() throws Exception {
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,billing_address,tax_id) VALUES(?,?,'Snapshot Customer','CUSTOMER','1 Temple Road','123456789-7000')",
                customer,
                t.id());
        lot(bottle, "20", "12", null);
        var cart = cart(customer, line(bottle, "3"));
        BigDecimal total = quote(cashier, cart);
        var complete = new PosCommands.Complete(session, cart, List.of(cash(total.toPlainString())), total, null, null);
        String key = id();
        var receipt = json(command(cashier, "/api/pos/sales", complete, key).andExpect(status().isOk()));
        var replay = json(command(cashier, "/api/pos/sales", complete, key).andExpect(status().isOk()));
        for (var field : List.of("document_id", "document_number", "party_name", "snapshot_source", "captured_at"))
            assertThat(map(replay.get("snapshot")).get(field))
                    .isEqualTo(map(receipt.get("snapshot")).get(field));
        String saleId = str(sale(receipt), "id");
        assertThat(count(
                        "SELECT COUNT(*) FROM document_snapshots WHERE tenant_id=? AND document_type='POS_SALE' AND document_id=?",
                        t.id(),
                        saleId))
                .isEqualTo(1);
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        var returned = ok(cashier, "/api/pos/returns", returnOne(saleId, lineId, "30.00"));
        String returnId = str(map(returned.get("return")), "id");
        assertThat(map(returned.get("snapshot"))).containsEntry("document_type", "POS_RETURN");
        printedOnly(receipt.get("snapshot"));
        printedOnly(returned.get("snapshot"));
        printedOnly(get(cashier, "/api/pos/lookup?number=" + sale(receipt).get("number"))
                .get("snapshot"));

        // The shop, register, customer, item and tax code all change afterwards.
        update("UPDATE tenants SET name='Renamed shop' WHERE id=?", t.id());
        update(
                "UPDATE pos_registers SET name='Renamed register',header_text='New header',footer_text='New footer' WHERE tenant_id=? AND id=?",
                t.id(),
                register);
        update("UPDATE partners SET name='Renamed customer' WHERE tenant_id=? AND id=?", t.id(), customer);
        update("UPDATE items SET name='Renamed bottle' WHERE tenant_id=? AND id=?", t.id(), bottle);
        update("UPDATE tax_codes SET name='Renamed VAT' WHERE tenant_id=? AND id=?", t.id(), vat);

        var read = get(manager, "/api/pos/sales/" + saleId);
        assertThat(sale(read))
                .containsEntry("company", "POS fixture")
                .containsEntry("register_name", "Front counter FC")
                .containsEntry("header_text", "Header")
                .containsEntry("footer_text", "Footer")
                .containsEntry("customer_name", "Snapshot Customer");
        var line = list(read, "lines").getFirst();
        assertThat(line).containsEntry("tax_code", "VAT-STD").containsEntry("sku", "FG-B");
        assertThat(dec(line.get("unit_price"))).isEqualByComparingTo("30");
        var snapshot = map(read.get("snapshot"));
        printedOnly(snapshot);
        assertThat(snapshot)
                .containsEntry("document_type", "POS_SALE")
                .containsEntry("snapshot_source", "POSTED")
                .containsEntry("party_type", "CUSTOMER")
                .containsEntry("party_name", "Snapshot Customer")
                .containsEntry("seller_name", "POS fixture")
                .containsEntry("register_code", "FC")
                .containsEntry("register_name", "Front counter FC")
                .containsEntry("receipt_header", "Header")
                .containsEntry("receipt_footer", "Footer")
                .containsEntry("prices_include_tax", true)
                .containsEntry("party_changed", true);
        @SuppressWarnings("unchecked")
        var snapshotLine = ((List<Map<String, Object>>) snapshot.get("lines")).getFirst();
        assertThat(snapshotLine)
                .containsEntry("line_id", line.get("id"))
                .containsEntry("kind", "ITEM")
                .containsEntry("item_name", "500ml bottle")
                .containsEntry("tax_code", "VAT-STD")
                .containsEntry("discount_pct", null);
        assertThat(dec(snapshotLine.get("tax_rate"))).isEqualByComparingTo("18");
        assertThat(snapshotLine).containsEntry("rate_source", "TAX_REGISTER");
        assertThat(dec(snapshotLine.get("quantity"))).isEqualByComparingTo("3");
        assertThat(dec(snapshotLine.get("discount_amount"))).isZero();

        var copy = ok(cashier, "/api/pos/sales/" + saleId + "/reprint", new PosCommands.Reprint(null));
        assertThat(copy.get("copy")).isEqualTo(true);
        assertThat(sale(copy)).containsEntry("company", "POS fixture").containsEntry("header_text", "Header");
        assertThat(copy.get("snapshot")).isEqualTo(read.get("snapshot"));

        var ret = get(manager, "/api/pos/returns/" + returnId);
        printedOnly(ret.get("snapshot"));
        printedOnly(get(cashier, "/api/pos/returns/" + returnId).get("snapshot"));
        assertThat(map(ret.get("return")))
                .containsEntry("company", "POS fixture")
                .containsEntry("register_name", "Front counter FC")
                .containsEntry("header_text", "Header")
                .containsEntry("customer_name", "Snapshot Customer");
        var returnLine = list(ret, "lines").getFirst();
        assertThat(returnLine).containsEntry("tax_code", "VAT-STD");
        @SuppressWarnings("unchecked")
        var returnSnapshotLine =
                ((List<Map<String, Object>>) map(ret.get("snapshot")).get("lines")).getFirst();
        assertThat(returnSnapshotLine)
                .containsEntry("line_id", returnLine.get("id"))
                .containsEntry("item_name", "500ml bottle");
        assertThat(dec(returnSnapshotLine.get("unit_price"))).isEqualByComparingTo("30");
    }

    @Test
    void aWalkInReceiptKeepsTheReceiptName() throws Exception {
        lot(bottle, "5", "12", null);
        var receipt = sell(cart(null, line(bottle, "1")), total -> List.of(cash(total.toPlainString())));
        assertThat(sale(receipt)).containsEntry("customer_name", "Walk-in customer");
        assertThat(map(receipt.get("snapshot")))
                .containsEntry("party_id", null)
                .containsEntry("party_type", null)
                .containsEntry("party_name", "Walk-in customer")
                .containsEntry("party_changed", false);
    }

    @Test
    void onAccountInvoicesPickupAdvancesAndStoreCreditAreSnapshotted() throws Exception {
        lot(bottle, "50", "12", null);
        String buyer = customer("Account Buyer");
        var onAccount = sell(cart(buyer, line(bottle, "10")), total -> List.of(method("ON_ACCOUNT", total)));
        printedOnly(onAccount.get("snapshot"));
        String invoiceId = str(sale(onAccount), "invoice_id");
        String advance = book(buyer, "40");
        var cashSale = sell(cart(buyer, line(bottle, "2")), total -> List.of(cash(total.toPlainString())));
        String saleId = str(sale(cashSale), "id");
        var credit = ok(
                cashier,
                "/api/pos/returns",
                returnOne(saleId, str(list(cashSale, "lines").getFirst(), "id"), buyer, "STORE_CREDIT", "30.00"));
        String creditReceipt = str(
                row(
                        "SELECT id FROM customer_receipts WHERE tenant_id=? AND customer_id=? AND id<>? ORDER BY created_at DESC LIMIT 1",
                        t.id(),
                        buyer,
                        advance),
                "id");
        assertThat(map(credit.get("snapshot"))).containsEntry("party_name", "Account Buyer");
        update("UPDATE partners SET name='Renamed buyer',tax_id='999' WHERE tenant_id=? AND id=?", t.id(), buyer);

        // FINANCE reads the on-account invoice with the full party block; its rate is the receipt's, as posted.
        var invoice =
                json(query(finance, "/api/receivables/invoices/" + invoiceId).andExpect(status().isOk()));
        var invoiceSnapshot = map(invoice.get("snapshot"));
        assertThat(invoiceSnapshot)
                .containsEntry("document_type", "CUSTOMER_INVOICE")
                .containsEntry("party_name", "Account Buyer")
                .containsEntry("tax_id", "123456789-7000")
                .containsEntry("billing_address", "1 Temple Road");
        @SuppressWarnings("unchecked")
        var invoiceLines = (List<Map<String, Object>>) invoiceSnapshot.get("lines");
        assertThat(invoiceLines).hasSize(1);
        assertThat(invoiceLines.getFirst())
                .containsEntry("tax_code", "VAT-STD")
                .containsEntry("rate_source", "TAX_REGISTER");
        assertThat(dec(invoiceLines.getFirst().get("tax_rate"))).isEqualByComparingTo("18");

        for (String receipt : List.of(advance, creditReceipt)) {
            var read =
                    json(query(finance, "/api/receivables/receipts/" + receipt).andExpect(status().isOk()));
            assertThat(map(read.get("receipt"))).containsEntry("customer", "Account Buyer");
            assertThat(map(read.get("snapshot")))
                    .containsEntry("document_type", "CUSTOMER_RECEIPT")
                    .containsEntry("snapshot_source", "POSTED")
                    .containsEntry("tax_id", "123456789-7000");
        }
    }

    @Test
    void theBackfillCapturesEveryPosDocumentWithItsReceiptRates() throws Exception {
        lot(bottle, "50", "12", null);
        String buyer = customer("Account Buyer");
        var onAccount = sell(cart(buyer, line(bottle, "10")), total -> List.of(method("ON_ACCOUNT", total)));
        String advance = book(buyer, "40");
        var cashSale = sell(cart(null, line(bottle, "2")), total -> List.of(cash(total.toPlainString())));
        ok(
                cashier,
                "/api/pos/returns",
                returnOne(
                        str(sale(cashSale), "id"),
                        str(list(cashSale, "lines").getFirst(), "id"),
                        buyer,
                        "STORE_CREDIT",
                        "30.00"));

        try (var legacy = LegacyWorkspace.copy(s, transactions, testDatabase(), t.id())) {
            String component = str(
                    legacy.rows("SELECT id FROM tax_components WHERE tenant_id=? AND tax_code_id=?", t.id(), vat)
                            .getFirst(),
                    "id");
            // The rate table changed underneath: the register rate is the one posted.
            legacy.force(
                    "INSERT INTO tax_rate_versions(id,tenant_id,component_id,effective_from,rate) VALUES(?,?,?,current_date-1,20)",
                    id(),
                    t.id(),
                    component);
            legacy.migrate();

            assertThat(legacy.rows(
                            "SELECT document_type FROM document_snapshots WHERE tenant_id=? AND snapshot_source='BACKFILL' ORDER BY 1",
                            t.id()))
                    .extracting(r -> r.get("document_type"))
                    .containsExactly(
                            "CUSTOMER_INVOICE",
                            "CUSTOMER_RECEIPT",
                            "CUSTOMER_RECEIPT",
                            "POS_RETURN",
                            "POS_SALE",
                            "POS_SALE");
            assertThat(legacy.rows("""
                            SELECT d.document_type,l.tax_rate,l.rate_source FROM document_snapshots d
                            JOIN document_snapshot_lines l ON l.snapshot_id=d.id WHERE d.tenant_id=?""", t.id()))
                    .extracting(r -> r.get("document_type") + ":"
                            + dec(r.get("tax_rate")).stripTrailingZeros().toPlainString() + ":" + r.get("rate_source"))
                    .containsExactlyInAnyOrder(
                            "CUSTOMER_INVOICE:18:TAX_REGISTER",
                            "POS_SALE:18:TAX_REGISTER",
                            "POS_SALE:18:TAX_REGISTER",
                            "POS_RETURN:18:TAX_REGISTER");
            assertThat(legacy.rows(
                            "SELECT party_name FROM document_snapshots WHERE tenant_id=? AND document_id=?",
                            t.id(),
                            advance))
                    .extracting(r -> r.get("party_name"))
                    .containsExactly("Account Buyer");
            assertThat(legacy.rows(
                            "SELECT 1 FROM document_snapshots WHERE tenant_id=? AND document_id=?",
                            t.id(),
                            str(sale(onAccount), "invoice_id")))
                    .hasSize(1);
        }
    }
}
