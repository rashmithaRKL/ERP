package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lk.dexlanka.erp.platform.SecurityEvents;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

/**
 * V99 (MB-10a) POS control fixes: cash refunds against a receipt are capped at the cash it kept unless a manager
 * approves the tender change; card refunds still go back to the card; voids at or above the register's void approval
 * amount need a VOID_LINE approval; quantity reductions are logged as voids; a no-sale needs a NO_SALE approval unless
 * the register turns it off; wrong supervisor PINs are counted in the database with one lockout event.
 */
class PosControlTest extends PosTestSupport {
    @Autowired
    SecurityEvents events;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    PinAttempts attempts;

    PosCommands.Refund refund(String code, String amount) {
        return new PosCommands.Refund(methods.get(code), bd(amount), null);
    }

    PosCommands.ReturnLine back(String lineId, String quantity) {
        return new PosCommands.ReturnLine(lineId, null, null, null, bd(quantity), null, null);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Map<String, Object> body, String key) {
        return (Map<String, Object>) body.get(key);
    }

    /** The return quote for {@code lines}, with the refunds the cashier is about to submit (null = none given). */
    Map<String, Object> quoteReturn(String saleId, List<PosCommands.ReturnLine> lines, List<PosCommands.Refund> refunds)
            throws Exception {
        return ok(
                cashier, "/api/pos/returns/quote", new PosCommands.ReturnQuote(session, saleId, null, lines, refunds));
    }

    /** The cashier's receipt-correction approval for {@code lines} (as the quote asks for it). */
    String receiptApproval(String saleId, List<PosCommands.ReturnLine> lines) throws Exception {
        var approval = map(quoteReturn(saleId, lines, null), "approval");
        return grant(str(approval, "action"), str(approval, "subject"), dec(approval.get("amount")));
    }

    PosCommands.Return giveBack(
            String saleId,
            List<PosCommands.ReturnLine> lines,
            String overrideId,
            String tenderOverrideId,
            PosCommands.Refund... refunds) {
        return new PosCommands.Return(
                session,
                saleId,
                null,
                "Customer changed their mind",
                overrideId,
                lines,
                List.of(refunds),
                tenderOverrideId);
    }

    /** Saves the register with {@code voidApprovalAmount} (null = sent as JSON null, which clears it). */
    void registerControls(BigDecimal voidApprovalAmount, Boolean noSaleRequiresApproval) throws Exception {
        saveRegister(Optional.ofNullable(voidApprovalAmount), noSaleRequiresApproval);
    }

    /** Saves the register; {@code voidApprovalAmount} null = left out of the request. */
    void saveRegister(Optional<BigDecimal> voidApprovalAmount, Boolean noSaleRequiresApproval) throws Exception {
        var c = registerCommand("FC", "FC", true);
        ok(
                manager,
                "/api/pos/registers/" + register,
                new PosCommands.Register(
                        c.code(),
                        c.name(),
                        c.warehouseId(),
                        c.receiptPrefix(),
                        c.receiptWidth(),
                        c.headerText(),
                        c.footerText(),
                        c.pricesIncludeTax(),
                        c.maxDiscountPct(),
                        c.secondPersonOverride(),
                        c.varianceThreshold(),
                        c.cashOutLimit(),
                        c.active(),
                        voidApprovalAmount,
                        noSaleRequiresApproval));
    }

    PosCommands.VoidEvent voidOf(String kind, String quantity, String amount, String overrideId) {
        return new PosCommands.VoidEvent(
                session,
                kind,
                "500ml bottle",
                quantity == null ? null : bd(quantity),
                bd(amount),
                "Customer changed their mind",
                overrideId);
    }

    // ------------------------------------------------------------------ refund cap

    @Test
    void aCashRefundAboveTheCashTheReceiptKeptNeedsATenderApproval() throws Exception {
        lot(bottle, "100", "12", null);
        // Rs. 300: Rs. 200 by card, Rs. 500 cash handed over for the Rs. 100 due (Rs. 400 change): Rs. 100 kept in
        // cash.
        var receipt = sell(cart(null, line(bottle, "10")), total -> List.of(card(bd("200.00")), cash("500")));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");

        // Within the cash kept: no tender approval.
        var three = List.of(back(lineId, "3"));
        var quote = quoteReturn(saleId, three, List.of(refund("CASH", "90.00")));
        assertThat(dec(quote.get("cash_refundable"))).isEqualByComparingTo("100.00");
        assertThat(quote).doesNotContainKey("tender_approval");
        ok(
                cashier,
                "/api/pos/returns",
                giveBack(saleId, three, receiptApproval(saleId, three), null, refund("CASH", "90.00")));

        // Rs. 10 of cash left to refund; Rs. 60 in cash needs an approval for the Rs. 50 above it.
        var two = List.of(back(lineId, "2"));
        quote = quoteReturn(saleId, two, List.of(refund("CASH", "60.00")));
        assertThat(dec(quote.get("cash_refundable"))).isEqualByComparingTo("10.00");
        var tender = map(quote, "tender_approval");
        assertThat(tender).containsEntry("action", "REFUND_TENDER_CHANGE").containsEntry("subject", saleId);
        assertThat(dec(tender.get("amount"))).isEqualByComparingTo("50.00");
        // The quoted refunds never change what the receipt correction's approval is bound to.
        assertThat(map(quote, "approval")).isEqualTo(map(quoteReturn(saleId, two, null), "approval"));
        // Without refund lines the quote assumes the whole total in cash; a card refund needs no tender approval.
        assertThat(dec(map(quoteReturn(saleId, two, null), "tender_approval").get("amount")))
                .isEqualByComparingTo("50.00");
        assertThat(quoteReturn(saleId, two, List.of(refund("CARD", "60.00")))).doesNotContainKey("tender_approval");

        String receiptOk = receiptApproval(saleId, two);
        command(cashier, "/api/pos/returns", giveBack(saleId, two, receiptOk, null, refund("CASH", "60.00")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"))
                .andExpect(jsonPath("$.overrides.length()").value(1))
                .andExpect(jsonPath("$.overrides[0].action").value("REFUND_TENDER_CHANGE"))
                .andExpect(jsonPath("$.overrides[0].subject").value(saleId))
                .andExpect(jsonPath("$.overrides[0].amount").value(50.0));
        // Bound to the amount: an approval for Rs. 40 does not cover Rs. 50.
        String tooSmall = grant("REFUND_TENDER_CHANGE", saleId, bd("40.00"));
        command(cashier, "/api/pos/returns", giveBack(saleId, two, receiptOk, tooSmall, refund("CASH", "60.00")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        String approved = grant("REFUND_TENDER_CHANGE", saleId, bd("50.00"));
        var done = ok(cashier, "/api/pos/returns", giveBack(saleId, two, receiptOk, approved, refund("CASH", "60.00")));
        @SuppressWarnings("unchecked")
        var ret = (Map<String, Object>) done.get("return");
        assertThat(row(
                        "SELECT override_id,tender_override_id FROM pos_returns WHERE tenant_id=? AND id=?",
                        t.id(),
                        ret.get("id")))
                .containsEntry("override_id", receiptOk)
                .containsEntry("tender_override_id", approved);
        assertThat(row("SELECT status,used_reference FROM pos_overrides WHERE tenant_id=? AND id=?", t.id(), approved))
                .containsEntry("status", "USED")
                .containsEntry("used_reference", ret.get("number"));

        // Nothing left in cash: the next cash refund needs an approval for all of it; card goes back to the card.
        var one = List.of(back(lineId, "1"));
        assertThat(dec(quoteReturn(saleId, one, List.of(refund("CASH", "30.00")))
                        .get("cash_refundable")))
                .isZero();
        ok(
                cashier,
                "/api/pos/returns",
                giveBack(saleId, one, receiptApproval(saleId, one), null, refund("CARD", "30.00")));
        assertThat(decimal(
                        "SELECT refunded_amount FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=? AND type='CARD'",
                        t.id(),
                        saleId))
                .isEqualByComparingTo("30.00");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_RETURN_POSTED' AND detail LIKE '%cash above%'",
                        t.id()))
                .isEqualTo(1);
        trialBalanceBalances();
    }

    @Test
    void aCashRefundOnACardOnlySaleNeedsAnApprovalAndCardRefundsGoBackToTheCard() throws Exception {
        lot(bottle, "100", "12", null);
        var receipt = sell(cart(null, line(bottle, "4")), total -> List.of(card(total)));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        var two = List.of(back(lineId, "2"));

        var quote = quoteReturn(saleId, two, List.of(refund("CASH", "60.00")));
        assertThat(dec(quote.get("cash_refundable"))).isZero();
        assertThat(dec(map(quote, "tender_approval").get("amount"))).isEqualByComparingTo("60.00");
        String receiptOk = receiptApproval(saleId, two);
        command(cashier, "/api/pos/returns", giveBack(saleId, two, receiptOk, null, refund("CASH", "60.00")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.overrides[0].action").value("REFUND_TENDER_CHANGE"));
        // Both missing: one refusal lists both approvals.
        command(cashier, "/api/pos/returns", giveBack(saleId, two, null, null, refund("CASH", "60.00")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.overrides.length()").value(2))
                .andExpect(jsonPath("$.overrides[0].action").value("RETURN_WITH_RECEIPT"))
                .andExpect(jsonPath("$.overrides[1].action").value("REFUND_TENDER_CHANGE"));
        BigDecimal drawer = balance("POS_CASH");
        ok(
                cashier,
                "/api/pos/returns",
                giveBack(
                        saleId,
                        two,
                        receiptOk,
                        grant("REFUND_TENDER_CHANGE", saleId, bd("60.00")),
                        refund("CASH", "60.00")));
        assertThat(balance("POS_CASH")).isEqualByComparingTo(drawer.subtract(bd("60.00")));
        assertThat(decimal(
                        "SELECT refunded_amount FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=?", t.id(), saleId))
                .isZero();

        // The rest goes back to the card without a tender approval, never more than the card has left.
        var rest = List.of(back(lineId, "2"));
        ok(
                cashier,
                "/api/pos/returns",
                giveBack(saleId, rest, receiptApproval(saleId, rest), null, refund("CARD", "60.00")));
        assertThat(decimal(
                        "SELECT refunded_amount FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=?", t.id(), saleId))
                .isEqualByComparingTo("60.00");
        assertThat(rows(
                        "SELECT f.type,f.sale_tender_id FROM pos_refunds f JOIN pos_returns r ON r.tenant_id=f.tenant_id AND r.id=f.return_id WHERE f.tenant_id=? AND r.sale_id=? AND f.type='CARD'",
                        t.id(),
                        saleId))
                .singleElement()
                .satisfies(r -> assertThat(r.get("sale_tender_id")).isNotNull());

        // A card refund on a cash-only receipt is still refused: card refunds go to the receipt's own card tender.
        var cashSale = sell(cart(null, line(bottle, "2")), total -> List.of(cash("100")));
        String cashSaleId = str(sale(cashSale), "id");
        var lines = List.of(back(str(list(cashSale, "lines").getFirst(), "id"), "1"));
        command(
                        cashier,
                        "/api/pos/returns",
                        giveBack(cashSaleId, lines, receiptApproval(cashSaleId, lines), null, refund("CARD", "30.00")))
                .andExpect(status().isConflict());
        trialBalanceBalances();
    }

    // ------------------------------------------------------------------ voids

    @Test
    void voidsAtOrAboveTheRegisterAmountNeedAVoidLineApproval() throws Exception {
        // No threshold (the default): any void is logged without an approval.
        ok(cashier, "/api/pos/voids", voidOf("CART", null, "25000.00", null));
        var till = get(cashier, "/api/pos/till");
        assertThat(map(till, "register"))
                .containsEntry("void_approval_amount", null)
                .containsEntry("no_sale_requires_approval", true);

        registerControls(bd("500"), null);
        assertThat(list(get(manager, "/api/pos/registers"), "items").getFirst())
                .containsEntry("no_sale_requires_approval", true)
                .satisfies(r -> assertThat(dec(r.get("void_approval_amount"))).isEqualByComparingTo("500"));
        assertThat(dec(map(get(cashier, "/api/pos/till"), "register").get("void_approval_amount")))
                .isEqualByComparingTo("500");

        // Below the threshold: no approval.
        ok(cashier, "/api/pos/voids", voidOf("LINE", "1", "499.99", null));
        // At the threshold: 409 with the requirement; the retry carries the approval under a new key.
        command(cashier, "/api/pos/voids", voidOf("LINE", "2", "500.00", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"))
                .andExpect(jsonPath("$.overrides[0].action").value("VOID_LINE"))
                .andExpect(jsonPath("$.overrides[0].subject").value(session + ":VOID"))
                .andExpect(jsonPath("$.overrides[0].amount").value(500.0))
                .andExpect(jsonPath("$.action").value("VOID_LINE"))
                .andExpect(jsonPath("$.subject").value(session + ":VOID"))
                .andExpect(jsonPath("$.amount").value(500.0));
        String approval = grant("VOID_LINE", session + ":VOID", bd("500.00"));
        var logged = ok(cashier, "/api/pos/voids", voidOf("LINE", "2", "500.00", approval));
        assertThat(logged).containsEntry("override_id", approval);
        assertThat(row("SELECT override_id FROM pos_void_events WHERE tenant_id=? AND id=?", t.id(), logged.get("id")))
                .containsEntry("override_id", approval);
        // Single use, and a whole cart above the threshold needs one too.
        command(cashier, "/api/pos/voids", voidOf("LINE", "2", "500.00", approval))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        command(cashier, "/api/pos/voids", voidOf("CART", null, "800.00", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.overrides[0].amount").value(800.0));

        // Clearing the threshold (null = never) and turning the no-sale rule off are both kept.
        registerControls(null, false);
        ok(cashier, "/api/pos/voids", voidOf("CART", null, "800.00", null));
        registerControls(null, null);
        assertThat(row(
                        "SELECT void_approval_amount,no_sale_requires_approval FROM pos_registers WHERE tenant_id=? AND id=?",
                        t.id(),
                        register))
                .containsEntry("void_approval_amount", null)
                .containsEntry("no_sale_requires_approval", false);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_REGISTER_UPDATED' AND jsonb_exists(changes->'after','void_approval_amount')",
                        t.id()))
                .isEqualTo(2);
    }

    @Test
    void quantityReductionsAreLoggedAsVoidsAndListedInSessionActivity() throws Exception {
        registerControls(bd("100"), null);
        var reduced = voidOf("QUANTITY", "3", "90.00", null);
        String key = "void-" + id();
        var first = json(command(cashier, "/api/pos/voids", reduced, key).andExpect(status().isOk()));
        // Idempotent: the same key and body return the same void.
        assertThat(json(command(cashier, "/api/pos/voids", reduced, key).andExpect(status().isOk())))
                .containsEntry("id", first.get("id"));
        // A quantity reduction (and a line void) needs the units removed.
        command(cashier, "/api/pos/voids", voidOf("QUANTITY", null, "30.00", null))
                .andExpect(status().isBadRequest());
        command(cashier, "/api/pos/voids", voidOf("QUANTITY", "0", "30.00", null))
                .andExpect(status().isBadRequest());
        command(cashier, "/api/pos/voids", voidOf("LINE", null, "30.00", null)).andExpect(status().isBadRequest());
        // Above the threshold it needs an approval like any void.
        command(cashier, "/api/pos/voids", voidOf("QUANTITY", "5", "150.00", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.overrides[0].action").value("VOID_LINE"));
        ok(
                cashier,
                "/api/pos/voids",
                voidOf("QUANTITY", "5", "150.00", grant("VOID_LINE", session + ":VOID", bd("150.00"))));

        var voids = list(get(manager, "/api/pos/sessions/" + session + "/activity"), "voids");
        assertThat(voids).extracting(v -> v.get("kind")).containsExactly("QUANTITY", "QUANTITY");
        assertThat(dec(voids.getFirst().get("quantity"))).isEqualByComparingTo("3");
        assertThat(voids.getFirst().get("approved_by_name")).isNull();
        assertThat(voids.getLast().get("approved_by_name")).isEqualTo(manager.name());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_VOID_RECORDED' AND detail LIKE 'Quantity reduced by 3:%'",
                        t.id()))
                .isEqualTo(1);
    }

    // ------------------------------------------------------------------ no-sale

    @Test
    void aNoSaleNeedsAnApprovalByDefaultAndNotWhenTheRegisterTurnsItOff() throws Exception {
        var noSale = new PosCommands.CashMovement("NO_SALE", bd("0"), null, "Change for a note", null);
        command(cashier, "/api/pos/sessions/" + session + "/cash", noSale)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"))
                .andExpect(jsonPath("$.overrides[0].action").value("NO_SALE"))
                .andExpect(jsonPath("$.overrides[0].subject").value(session + ":NO_SALE"))
                .andExpect(jsonPath("$.overrides[0].amount").value(0.0))
                .andExpect(jsonPath("$.subject").value(session + ":NO_SALE"));
        // A CASH_OUT approval does not open the drawer, nor does the V99 subject without the session.
        String wrongAction = grant("CASH_OUT", session + ":NO_SALE", bd("0"));
        String unbound = grant("NO_SALE", "NO_SALE", bd("0"));
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("NO_SALE", bd("0"), null, "Change for a note", unbound))
                .andExpect(status().isConflict());
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("NO_SALE", bd("0"), null, "Change for a note", wrongAction))
                .andExpect(status().isConflict());
        String approval = grant("NO_SALE", session + ":NO_SALE", bd("0"));
        var done = ok(
                cashier,
                "/api/pos/sessions/" + session + "/cash",
                new PosCommands.CashMovement("NO_SALE", bd("0"), null, "Change for a note", approval));
        assertThat(row(
                        "SELECT kind,override_id FROM pos_cash_movements WHERE tenant_id=? AND id=?",
                        t.id(),
                        done.get("id")))
                .containsEntry("kind", "NO_SALE")
                .containsEntry("override_id", approval);
        assertThat(list(get(manager, "/api/pos/sessions/" + session + "/activity"), "movements"))
                .singleElement()
                .satisfies(m -> assertThat(m.get("approved_by_name")).isEqualTo(manager.name()));

        registerControls(null, false);
        ok(cashier, "/api/pos/sessions/" + session + "/cash", noSale);
        assertThat(map(get(cashier, "/api/pos/till"), "register")).containsEntry("no_sale_requires_approval", false);
        assertThat(count("SELECT COUNT(*) FROM pos_cash_movements WHERE tenant_id=? AND kind='NO_SALE'", t.id()))
                .isEqualTo(2);
    }

    // ------------------------------------------------------------------ approvals and PINs

    @Test
    void anApprovalIsSingleUseAndBoundToItsSubjectAndAmount() throws Exception {
        lot(bottle, "100", "12", null);
        var a = sell(cart(null, line(bottle, "2")), total -> List.of(card(total)));
        var b = sell(cart(null, line(bottle, "2")), total -> List.of(card(total)));
        String saleA = str(sale(a), "id");
        String saleB = str(sale(b), "id");
        var linesB = List.of(back(str(list(b, "lines").getFirst(), "id"), "1"));
        // An approval for receipt A does not cover the same cash refund on receipt B.
        String forA = grant("REFUND_TENDER_CHANGE", saleA, bd("30.00"));
        String receiptB = receiptApproval(saleB, linesB);
        command(cashier, "/api/pos/returns", giveBack(saleB, linesB, receiptB, forA, refund("CASH", "30.00")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        String forB = grant("REFUND_TENDER_CHANGE", saleB, bd("30.00"));
        ok(cashier, "/api/pos/returns", giveBack(saleB, linesB, receiptB, forB, refund("CASH", "30.00")));
        assertThat(row("SELECT status FROM pos_overrides WHERE tenant_id=? AND id=?", t.id(), forA))
                .containsEntry("status", "GRANTED");

        // Used once: the same approval cannot cover a second return of B.
        var again = List.of(back(str(list(b, "lines").getFirst(), "id"), "1"));
        command(
                        cashier,
                        "/api/pos/returns",
                        giveBack(saleB, again, receiptApproval(saleB, again), forB, refund("CASH", "30.00")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.overrides[0].action").value("REFUND_TENDER_CHANGE"));
        assertThatThrownBy(() -> update("UPDATE pos_overrides SET amount=1 WHERE tenant_id=? AND id=?", t.id(), forB))
                .hasMessageContaining("already used");

        // A void approval is bound to the amount too.
        registerControls(bd("100"), null);
        String voidApproval = grant("VOID_LINE", session + ":VOID", bd("150.00"));
        command(cashier, "/api/pos/voids", voidOf("LINE", "6", "180.00", voidApproval))
                .andExpect(status().isConflict());
        ok(cashier, "/api/pos/voids", voidOf("LINE", "5", "150.00", voidApproval));
    }

    @Test
    void wrongPinsAreCountedInTheDatabaseWithOneLockoutEvent() throws Exception {
        var wrong = new PosCommands.OverrideRequest(register, "NO_SALE", "NO_SALE", bd("0"), manager.id(), "902713");
        for (int i = 0; i < PinAttempts.MAX_FAILURES; i++)
            command(cashier, "/api/pos/overrides", wrong).andExpect(status().isForbidden());
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_pin_attempts WHERE tenant_id=? AND approver_id=? AND requested_by=? AND register_id=?",
                        t.id(),
                        manager.id(),
                        cashier.id(),
                        register))
                .isEqualTo(5);
        // Locked: 429 even with the right PIN; refusals write nothing more.
        command(cashier, "/api/pos/overrides", wrong).andExpect(status().isTooManyRequests());
        command(
                        cashier,
                        "/api/pos/overrides",
                        new PosCommands.OverrideRequest(register, "NO_SALE", "NO_SALE", bd("0"), manager.id(), PIN))
                .andExpect(status().isTooManyRequests());
        assertThat(count("SELECT COUNT(*) FROM pos_pin_attempts WHERE tenant_id=?", t.id()))
                .isEqualTo(5);
        assertThat(count(
                        "SELECT COUNT(*) FROM security_events WHERE tenant_id=? AND user_id=? AND account=lower(?) AND event='POS_PIN_FAILED'",
                        t.id(),
                        manager.id(),
                        manager.email()))
                .isEqualTo(5);
        assertThat(count(
                        "SELECT COUNT(*) FROM security_events WHERE tenant_id=? AND user_id=? AND event='POS_PIN_LOCKED'",
                        t.id(),
                        manager.id()))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM security_events WHERE tenant_id=? AND (detail LIKE ? OR detail LIKE ?)",
                        t.id(),
                        "%902713%",
                        "%" + PIN + "%"))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM pos_overrides WHERE tenant_id=?", t.id()))
                .isZero();

        // Another instance (a restart, another API process) sees the same lockout; it lifts when the window passes.
        var other = new PinAttempts(s, events, transactions);
        // MB-1c: without a workspace context the counter is not read as zero: the check fails closed.
        assertThatThrownBy(() -> other.check(t.id(), manager.id(), cashier.id()))
                .hasStackTraceContaining("No workspace context");
        assertThatThrownBy(() -> TenantContext.run(t.id(), () -> other.check(t.id(), manager.id(), cashier.id())))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Too many incorrect supervisor PINs");
        other.clock(() -> Instant.now().plusSeconds(PinAttempts.WINDOW_MINUTES * 60 + 1));
        TenantContext.run(t.id(), () -> other.check(t.id(), manager.id(), cashier.id()));
        // Scoped per approver: another manager still approves.
        var second = createUser(t.id(), "SALES");
        ok(second, "/api/pos/pin", new PosCommands.Pin("731946"));
        ok(
                cashier,
                "/api/pos/overrides",
                new PosCommands.OverrideRequest(register, "NO_SALE", "NO_SALE", bd("0"), second.id(), "731946"));

        // The administrator's sign-in history lists the lockout.
        query(admin, "/api/admin/security-events?event=POS_PIN_LOCKED")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].account").value(manager.email().toLowerCase()))
                .andExpect(jsonPath("$.summary.lockouts").value(1))
                .andExpect(jsonPath("$.summary.failures").value(5));
    }

    @Test
    void aCorrectPinClearsTheFailuresAndTheWindowSlides() throws Exception {
        var wrong = new PosCommands.OverrideRequest(register, "NO_SALE", "NO_SALE", bd("0"), manager.id(), "902713");
        for (int i = 0; i < 3; i++)
            command(cashier, "/api/pos/overrides", wrong).andExpect(status().isForbidden());
        assertThat(count("SELECT COUNT(*) FROM pos_pin_attempts WHERE tenant_id=?", t.id()))
                .isEqualTo(3);
        grant("NO_SALE", "NO_SALE", bd("0"));
        assertThat(count("SELECT COUNT(*) FROM pos_pin_attempts WHERE tenant_id=?", t.id()))
                .isZero();

        // Failures older than the window no longer count and are removed by the next failure.
        try {
            attempts.clock(() -> Instant.now().minusSeconds(PinAttempts.WINDOW_MINUTES * 60 + 60));
            for (int i = 0; i < 4; i++)
                command(cashier, "/api/pos/overrides", wrong).andExpect(status().isForbidden());
        } finally {
            attempts.clock(null);
        }
        command(cashier, "/api/pos/overrides", wrong).andExpect(status().isForbidden());
        assertThat(count("SELECT COUNT(*) FROM pos_pin_attempts WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM security_events WHERE tenant_id=? AND event='POS_PIN_LOCKED'", t.id()))
                .isZero();
        grant("NO_SALE", "NO_SALE", bd("0"));
    }

    // ------------------------------------------------------------------ V99 review: PIN limits per requester

    PosCommands.OverrideRequest noSaleBy(String approverId, String pin) {
        return new PosCommands.OverrideRequest(register, "NO_SALE", session + ":NO_SALE", bd("0"), approverId, pin);
    }

    /** A cashier assigned to register FC (with the fixture's cashier and manager). */
    lk.dexlanka.erp.platform.Actor tillUser(List<String> assigned) throws Exception {
        var user = createUser(t.id(), "CASHIER");
        var ids = new java.util.ArrayList<>(assigned);
        ids.add(user.id());
        ok(manager, "/api/pos/registers/" + register + "/cashiers", new PosCommands.Cashiers(ids));
        assigned.add(user.id());
        return user;
    }

    long pinFailures() {
        return count("SELECT COUNT(*) FROM pos_pin_attempts WHERE tenant_id=?", t.id());
    }

    @Test
    void oneRequestersWrongPinsDoNotLockTheManagerOutForOthers() throws Exception {
        var assigned = new java.util.ArrayList<>(List.of(cashier.id(), manager.id()));
        var colleague = tillUser(assigned);
        for (int i = 0; i < PinAttempts.MAX_FAILURES; i++)
            command(cashier, "/api/pos/overrides", noSaleBy(manager.id(), "902713"))
                    .andExpect(status().isForbidden());
        command(cashier, "/api/pos/overrides", noSaleBy(manager.id(), PIN)).andExpect(status().isTooManyRequests());

        // The colleague still gets the manager's approval; their correct PIN clears only their own failures.
        command(colleague, "/api/pos/overrides", noSaleBy(manager.id(), "902713"))
                .andExpect(status().isForbidden());
        assertThat(pinFailures()).isEqualTo(6);
        ok(colleague, "/api/pos/overrides", noSaleBy(manager.id(), PIN));
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_pin_attempts WHERE tenant_id=? AND approver_id=? AND requested_by=?",
                        t.id(),
                        manager.id(),
                        cashier.id()))
                .isEqualTo(5);
        assertThat(pinFailures()).isEqualTo(5);
        command(cashier, "/api/pos/overrides", noSaleBy(manager.id(), PIN)).andExpect(status().isTooManyRequests());
        assertThat(count(
                        "SELECT COUNT(*) FROM security_events WHERE tenant_id=? AND event='POS_PIN_LOCKED' AND detail LIKE ?",
                        t.id(),
                        "%requests by " + cashier.name() + "%"))
                .isEqualTo(1);
    }

    @Test
    void anApproverHasAnOverallCeilingAcrossRequestersThatAnAdministratorCanClear() throws Exception {
        var assigned = new java.util.ArrayList<>(List.of(cashier.id(), manager.id()));
        var requesters = new java.util.ArrayList<>(List.of(cashier));
        while (requesters.size() < PinAttempts.MAX_APPROVER_FAILURES / PinAttempts.MAX_FAILURES)
            requesters.add(tillUser(assigned));
        var last = tillUser(assigned);
        for (var requester : requesters)
            for (int i = 0; i < PinAttempts.MAX_FAILURES; i++)
                command(requester, "/api/pos/overrides", noSaleBy(manager.id(), "902713"))
                        .andExpect(status().isForbidden());
        assertThat(pinFailures()).isEqualTo(PinAttempts.MAX_APPROVER_FAILURES);
        // At the ceiling a requester with no failures of their own is refused too, and nothing more is counted.
        command(last, "/api/pos/overrides", noSaleBy(manager.id(), PIN)).andExpect(status().isTooManyRequests());
        command(last, "/api/pos/overrides", noSaleBy(manager.id(), "902713")).andExpect(status().isTooManyRequests());
        assertThat(pinFailures()).isEqualTo(PinAttempts.MAX_APPROVER_FAILURES);
        assertThat(count(
                        "SELECT COUNT(*) FROM security_events WHERE tenant_id=? AND user_id=? AND event='POS_PIN_FAILED'",
                        t.id(),
                        manager.id()))
                .isEqualTo(PinAttempts.MAX_APPROVER_FAILURES);
        assertThat(count(
                        "SELECT COUNT(*) FROM security_events WHERE tenant_id=? AND user_id=? AND event='POS_PIN_LOCKED' AND detail LIKE 'Supervisor approvals locked for every requester%'",
                        t.id(), manager.id()))
                .isEqualTo(1);
        // Another manager is not affected.
        var second = createUser(t.id(), "SALES");
        ok(second, "/api/pos/pin", new PosCommands.Pin("731946"));
        ok(last, "/api/pos/overrides", noSaleBy(second.id(), "731946"));

        // Only an administrator clears the lockout; it is audited.
        command(manager, "/api/pos/approvers/" + manager.id() + "/unlock", null).andExpect(status().isForbidden());
        command(cashier, "/api/pos/approvers/" + manager.id() + "/unlock", null).andExpect(status().isForbidden());
        command(admin, "/api/pos/approvers/" + id() + "/unlock", null).andExpect(status().isNotFound());
        assertThat(pinFailures()).isEqualTo(PinAttempts.MAX_APPROVER_FAILURES);
        var unlocked = ok(admin, "/api/pos/approvers/" + manager.id() + "/unlock", null);
        assertThat(unlocked)
                .containsEntry("approverId", manager.id())
                .containsEntry("cleared", PinAttempts.MAX_APPROVER_FAILURES);
        assertThat(pinFailures()).isZero();
        assertThat(row(
                        "SELECT actor_id,reference,entity_id FROM audit_events WHERE tenant_id=? AND action='POS_PIN_UNLOCKED'",
                        t.id()))
                .containsEntry("actor_id", admin.id())
                .containsEntry("reference", manager.email())
                .containsEntry("entity_id", manager.id());
        ok(last, "/api/pos/overrides", noSaleBy(manager.id(), PIN));
        ok(cashier, "/api/pos/overrides", noSaleBy(manager.id(), PIN));
    }

    @Test
    void anApproverWhoCannotApproveIsRefusedLikeAWrongPinAndNothingIsRecorded() throws Exception {
        var noPin = createUser(t.id(), "SALES");
        var inactive = createUser(t.id(), "SALES");
        ok(inactive, "/api/pos/pin", new PosCommands.Pin("731946"));
        update("UPDATE users SET active=false WHERE tenant_id=? AND id=?", t.id(), inactive.id());
        var otherTenant = createUser(createTenant("Elsewhere").id(), "SALES");

        String wrongPin = command(cashier, "/api/pos/overrides", noSaleBy(manager.id(), "902713"))
                .andExpect(status().isForbidden())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String pinEvents =
                "SELECT COUNT(*) FROM security_events WHERE tenant_id=? AND event IN ('POS_PIN_FAILED','POS_PIN_LOCKED')";
        assertThat(pinFailures()).isEqualTo(1);
        assertThat(count(pinEvents, t.id())).isEqualTo(1);

        var detail = s.decode(wrongPin).get("detail");
        assertThat(detail).isEqualTo("The supervisor PIN was not accepted");
        for (String approver :
                List.of(cashier.id(), finance.id(), noPin.id(), inactive.id(), otherTenant.id(), id(), "not-a-user"))
            for (String pin : List.of("902713", "731946", PIN))
                command(cashier, "/api/pos/overrides", noSaleBy(approver, pin))
                        .andExpect(status().isForbidden())
                        .andExpect(jsonPath("$.detail").value(detail));
        assertThat(pinFailures()).isEqualTo(1);
        assertThat(count(pinEvents, t.id())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM pos_overrides WHERE tenant_id=?", t.id()))
                .isZero();
        // Ineligible attempts never lock anyone: far past the limit the manager still approves.
        ok(cashier, "/api/pos/overrides", noSaleBy(manager.id(), PIN));
    }
}
