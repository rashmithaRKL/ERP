package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * V100 (MB-27b): POS receipts and return receipts reprint with the workspace name, register texts, customer, items and
 * tax codes as they were when the sale or return posted; a replayed completion answers with the same snapshot.
 */
class PosDocumentSnapshotTest extends PosTestSupport {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    private PosCommands.Return returnOne(String saleId, String lineId, String amount) throws Exception {
        var lines = List.of(new PosCommands.ReturnLine(lineId, null, null, null, bd("1"), null, null));
        var quote = ok(cashier, "/api/pos/returns/quote", new PosCommands.ReturnQuote(session, saleId, null, lines));
        var approval = map(quote.get("approval"));
        String overrideId = grant(str(approval, "action"), str(approval, "subject"), dec(approval.get("amount")));
        return new PosCommands.Return(
                session,
                saleId,
                null,
                "Customer changed their mind",
                overrideId,
                lines,
                List.of(new PosCommands.Refund(methods.get("CASH"), bd(amount), null)));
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
        assertThat(snapshot)
                .containsEntry("document_type", "POS_SALE")
                .containsEntry("snapshot_source", "POSTED")
                .containsEntry("party_type", "CUSTOMER")
                .containsEntry("party_name", "Snapshot Customer")
                .containsEntry("billing_address", "1 Temple Road")
                .containsEntry("tax_id", "123456789-7000")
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
        assertThat(dec(snapshotLine.get("quantity"))).isEqualByComparingTo("3");
        assertThat(dec(snapshotLine.get("discount_amount"))).isZero();

        var copy = ok(cashier, "/api/pos/sales/" + saleId + "/reprint", new PosCommands.Reprint(null));
        assertThat(copy.get("copy")).isEqualTo(true);
        assertThat(sale(copy)).containsEntry("company", "POS fixture").containsEntry("header_text", "Header");
        assertThat(copy.get("snapshot")).isEqualTo(read.get("snapshot"));

        var ret = get(manager, "/api/pos/returns/" + returnId);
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
}
