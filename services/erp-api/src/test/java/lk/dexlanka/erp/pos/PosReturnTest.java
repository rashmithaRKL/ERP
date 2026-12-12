package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * V84 returns and post-voids: never more than sold less returned, refund shares that add up exactly to the receipt,
 * refunds to the original card tender, cash or store credit, restock into the original lot or quarantine, returns
 * without a receipt only with an approval, and the post-void that reverses a receipt of the same session in full.
 */
class PosReturnTest extends PosTestSupport {

    @SuppressWarnings("unchecked")
    static Map<String, Object> ret(Map<String, Object> receipt) {
        return (Map<String, Object>) receipt.get("return");
    }

    PosCommands.Return giveBack(
            String saleId,
            String customer,
            String lineId,
            String quantity,
            String restock,
            PosCommands.Refund... refunds) {
        return new PosCommands.Return(
                session,
                saleId,
                customer,
                "Customer changed their mind",
                null,
                List.of(new PosCommands.ReturnLine(lineId, null, null, null, bd(quantity), null, restock)),
                List.of(refunds));
    }

    PosCommands.Refund refund(String code, String amount) {
        return new PosCommands.Refund(methods.get(code), bd(amount), null);
    }

    private PosCommands.Return approved(PosCommands.Return command) throws Exception {
        var quote = ok(
                cashier,
                "/api/pos/returns/quote",
                new PosCommands.ReturnQuote(
                        command.sessionId(), command.saleId(), command.customerId(), command.lines()));
        @SuppressWarnings("unchecked")
        var requirement = (Map<String, Object>) quote.get("approval");
        return withApproval(
                command,
                grant(str(requirement, "action"), str(requirement, "subject"), dec(requirement.get("amount"))));
    }

    private static PosCommands.Return withApproval(PosCommands.Return command, String id) {
        return new PosCommands.Return(
                command.sessionId(),
                command.saleId(),
                command.customerId(),
                command.reason(),
                id,
                command.lines(),
                command.refunds());
    }

    @Test
    void returnsWithAReceiptStayWithinWhatWasSoldAndAddUpExactly() throws Exception {
        String lot = lot(bottle, "100", "12", null);
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Matara Mart','CUSTOMER')", customer, t.id());
        var receipt = sell(cart(null, line(bottle, "10")), total -> List.of(card(bd("100.00")), cash("200")));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        BigDecimal revenue = balance("SALES_REVENUE");

        var firstReturn = giveBack(saleId, null, lineId, "3", null, refund("CASH", "90.00"));
        var quote = ok(
                cashier,
                "/api/pos/returns/quote",
                new PosCommands.ReturnQuote(session, saleId, null, firstReturn.lines()));
        assertThat(dec(quote.get("total_amount"))).isEqualByComparingTo("90.00");
        assertThat(quote).containsEntry("approval_required", true);
        assertThat(onHand(lot)).isEqualByComparingTo("90");
        assertThat(decimal("SELECT returned_quantity FROM pos_sale_lines WHERE tenant_id=? AND id=?", t.id(), lineId))
                .isZero();
        command(cashier, "/api/pos/returns", firstReturn)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        var approvedFirst = approved(firstReturn);
        var differentStockAction = giveBack(saleId, null, lineId, "3", "QUARANTINE", refund("CASH", "90.00"));
        command(cashier, "/api/pos/returns", withApproval(differentStockAction, approvedFirst.overrideId()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        assertThat(onHand(lot)).isEqualByComparingTo("90");
        var first = ok(cashier, "/api/pos/returns", approvedFirst);
        assertThat(ret(first).get("number")).isEqualTo("FC-R000001");
        assertThat(dec(ret(first).get("total_amount"))).isEqualByComparingTo("90.00");
        assertThat(onHand(lot)).isEqualByComparingTo("93");
        assertThat(balance("COST_OF_GOODS_SOLD")).isEqualByComparingTo("84.00");

        // More than is left, refunds that do not add up, and more than the card paid are refused.
        command(cashier, "/api/pos/returns", giveBack(saleId, null, lineId, "8", null, refund("CASH", "240.00")))
                .andExpect(status().isConflict());
        var second =
                approved(giveBack(saleId, null, lineId, "4", null, refund("CARD", "100.00"), refund("CASH", "20.00")));
        command(
                        cashier,
                        "/api/pos/returns",
                        withApproval(
                                giveBack(saleId, null, lineId, "4", null, refund("CASH", "100.00")),
                                second.overrideId()))
                .andExpect(status().isConflict());
        command(
                        cashier,
                        "/api/pos/returns",
                        withApproval(
                                giveBack(saleId, null, lineId, "4", null, refund("CARD", "120.00")),
                                second.overrideId()))
                .andExpect(status().isConflict());

        ok(cashier, "/api/pos/returns", second);
        assertThat(decimal(
                        "SELECT refunded_amount FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=? AND type='CARD'",
                        t.id(),
                        saleId))
                .isEqualByComparingTo("100.00");

        // The last three are damaged: quarantine, refunded as store credit for a named customer.
        var last = ok(
                cashier,
                "/api/pos/returns",
                approved(giveBack(saleId, customer, lineId, "3", "QUARANTINE", refund("STORE_CREDIT", "90.00"))));
        assertThat(dec(ret(last).get("total_amount"))).isEqualByComparingTo("90.00");
        assertThat(onHand(lot)).isEqualByComparingTo("97");
        String quarantine = str(
                row(
                        "SELECT lot_id FROM pos_return_lots WHERE tenant_id=? AND return_line_id=(SELECT id FROM pos_return_lines WHERE tenant_id=? AND return_id=?)",
                        t.id(),
                        t.id(),
                        ret(last).get("id")),
                "lot_id");
        assertThat(row("SELECT status FROM lots WHERE tenant_id=? AND id=?", t.id(), quarantine)
                        .get("status"))
                .isEqualTo("QUARANTINE");
        assertThat(onHand(quarantine)).isEqualByComparingTo("3");
        assertThat(count("SELECT COUNT(*) FROM inspections WHERE tenant_id=? AND lot_id=?", t.id(), quarantine))
                .isEqualTo(1);
        assertThat(decimal(
                        "SELECT COALESCE(SUM(unallocated_amount),0) FROM customer_receipts WHERE tenant_id=? AND customer_id=? AND status='POSTED'",
                        t.id(),
                        customer))
                .isEqualByComparingTo("90.00");
        assertThat(balance("CUSTOMER_ADVANCES")).isEqualByComparingTo("-90.00");

        // Everything is back: the refunds add up to the receipt; revenue and cost of goods sold are fully reversed.
        assertThat(decimal("SELECT SUM(total_amount) FROM pos_returns WHERE tenant_id=? AND sale_id=?", t.id(), saleId))
                .isEqualByComparingTo("300.00");
        assertThat(decimal("SELECT returned_quantity FROM pos_sale_lines WHERE tenant_id=? AND id=?", t.id(), lineId))
                .isEqualByComparingTo("10");
        assertThat(balance("SALES_RETURNS")).isEqualByComparingTo(revenue.negate());
        assertThat(balance("COST_OF_GOODS_SOLD")).isZero();
        command(cashier, "/api/pos/returns", giveBack(saleId, null, lineId, "1", null, refund("CASH", "30.00")))
                .andExpect(status().isConflict());
        trialBalanceBalances();
    }

    @Test
    void aReturnWithoutAReceiptNeedsAnApprovalAndGoesToQuarantine() throws Exception {
        var noReceipt = new PosCommands.Return(
                session,
                null,
                null,
                "Bought last week, receipt lost",
                null,
                List.of(new PosCommands.ReturnLine(null, bottle, null, null, bd("2"), null, null)),
                List.of(refund("CASH", "60.00")));
        command(cashier, "/api/pos/returns", noReceipt)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        String approval = grant("RETURN_NO_RECEIPT", "RETURN", bd("60.00"));
        var done = ok(
                cashier,
                "/api/pos/returns",
                new PosCommands.Return(
                        session, null, null, noReceipt.reason(), approval, noReceipt.lines(), noReceipt.refunds()));
        assertThat(ret(done).get("override_id")).isEqualTo(approval);
        String lot = str(row("SELECT lot_id FROM pos_return_lots WHERE tenant_id=?", t.id()), "lot_id");
        assertThat(row("SELECT status FROM lots WHERE tenant_id=? AND id=?", t.id(), lot)
                        .get("status"))
                .isEqualTo("QUARANTINE");
        // At the item's standard cost: 2 x 12.
        assertThat(balance("FG_INVENTORY")).isEqualByComparingTo("24.00");
        assertThat(balance("COST_OF_GOODS_SOLD")).isEqualByComparingTo("-24.00");
        assertThat(balance("POS_CASH")).isEqualByComparingTo("4940.00");
        // A card refund needs the receipt it goes back to.
        String again = grant("RETURN_NO_RECEIPT", "RETURN", bd("30.00"));
        command(
                        cashier,
                        "/api/pos/returns",
                        new PosCommands.Return(
                                session,
                                null,
                                null,
                                "No receipt",
                                again,
                                List.of(new PosCommands.ReturnLine(null, bottle, null, null, bd("1"), null, null)),
                                List.of(refund("CARD", "30.00"))))
                .andExpect(status().isConflict());
        trialBalanceBalances();
    }

    @Test
    void aPostVoidReversesTheReceiptInFullInTheSameSessionOnly() throws Exception {
        String lot = lot(bottle, "100", "12", null);
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Jaffna Agencies','CUSTOMER')",
                customer,
                t.id());
        var cart = new PosCommands.Cart(
                customer,
                List.of(
                        line(bottle, "10"),
                        new PosCommands.Line(null, "DELIVERY", null, bd("1"), bd("500.00"), null, null)),
                null,
                null,
                null);
        var receipt = sell(cart, total -> List.of(method("ON_ACCOUNT", bd("500.00")), cash("300")));
        var sale = sale(receipt);
        String saleId = str(sale, "id");
        assertThat(dec(sale.get("total_amount"))).isEqualByComparingTo("800.00");
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("500.00");

        command(
                        cashier,
                        "/api/pos/sales/" + saleId + "/void",
                        new PosCommands.PostVoid(session, "Wrong customer", id()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        String approval = grant("VOID_SALE", str(sale, "number"), bd("800.00"));
        var voided = ok(
                cashier,
                "/api/pos/sales/" + saleId + "/void",
                new PosCommands.PostVoid(session, "Wrong customer", approval));
        assertThat(ret(voided).get("kind")).isEqualTo("POST_VOID");
        assertThat(row("SELECT status,void_return_id FROM pos_sales WHERE tenant_id=? AND id=?", t.id(), saleId))
                .containsEntry("status", "VOIDED")
                .containsEntry("void_return_id", ret(voided).get("id"));
        assertThat(onHand(lot)).isEqualByComparingTo("100");
        assertThat(balance("POS_CASH")).isEqualByComparingTo("5000.00");
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isZero();
        assertThat(balance("CUSTOMER_ADVANCES")).isZero();
        assertThat(balance("SALES_REVENUE")).isZero();
        assertThat(balance("COST_OF_GOODS_SOLD")).isZero();
        assertThat(decimal(
                        "SELECT open_amount FROM customer_invoices WHERE tenant_id=? AND id=?",
                        t.id(),
                        sale.get("invoice_id")))
                .isZero();
        assertThat(decimal("SELECT COALESCE(SUM(tax),0) FROM tax_lines WHERE tenant_id=?", t.id()))
                .isZero();
        command(cashier, "/api/pos/sales/" + saleId + "/void", new PosCommands.PostVoid(session, "Again", approval))
                .andExpect(status().isConflict());

        // A receipt of an earlier session is returned, not post-voided.
        var older = sale(sell(cart(null, line(bottle, "2")), total -> List.of(cash("60"))));
        BigDecimal expected = dec(get(manager, "/api/pos/sessions/" + session).get("expected_cash"));
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(
                        List.of(new PosCommands.Count(methods.get("CASH"), expected, null)), null, null));
        String next = open(cashier, register);
        String late = grant("VOID_SALE", str(older, "number"), bd("60.00"));
        command(
                        cashier,
                        "/api/pos/sales/" + older.get("id") + "/void",
                        new PosCommands.PostVoid(next, "Too late", late))
                .andExpect(status().isConflict());
        trialBalanceBalances();
    }

    @Test
    void anExchangeIsAReturnFollowedByASaleThatNamesIt() throws Exception {
        lot(bottle, "100", "12", null);
        lot(cap, "100", "2", null);
        var receipt = sell(cart(null, line(bottle, "2")), total -> List.of(cash("60")));
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        var back = ok(
                cashier,
                "/api/pos/returns",
                approved(giveBack(str(sale(receipt), "id"), null, lineId, "2", null, refund("CASH", "60.00"))));
        var cart = cart(null, line(cap, "12"));
        BigDecimal total = quote(cashier, cart);
        var exchange = ok(
                cashier,
                "/api/pos/sales",
                new PosCommands.Complete(session, cart, List.of(cash("60")), total, null, str(ret(back), "id")));
        assertThat(sale(exchange).get("exchange_return_id")).isEqualTo(ret(back).get("id"));
        trialBalanceBalances();
    }
}
