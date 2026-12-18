package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.ErrorResponseException;

/**
 * Independent review of V99 (MB-10a) as financial controls at the till, ported from the second computer's review to
 * this version's API (approvals bound to the session, {@code CancelParked}): two refunds against one receipt at the
 * same time (one wins, the other gets a clean 409 and changes nothing), an idempotent retry of an approved cash refund,
 * the drawer, X and Z reports and over/short after voids, an approved no-sale and a cash refund above the cash taken,
 * approvals bound to their register and requester, no self-approval, other workspaces and unassigned cashiers
 * refused, and a parked cart cancelled like a cart void.
 */
class PosControlReviewTest extends PosTestSupport {
    @Autowired
    PosReturnService returns;

    PosCommands.Refund refund(String code, String amount) {
        return new PosCommands.Refund(methods.get(code), bd(amount), null);
    }

    static PosCommands.ReturnLine back(String lineId, String quantity) {
        return new PosCommands.ReturnLine(lineId, null, null, null, bd(quantity), null, null);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Map<String, Object> body, String key) {
        return (Map<String, Object>) body.get(key);
    }

    /** The cashier's receipt-correction approval for {@code lines}, as the quote asks for it. */
    String receiptApproval(String saleId, List<PosCommands.ReturnLine> lines) throws Exception {
        var approval = map(
                ok(cashier, "/api/pos/returns/quote", new PosCommands.ReturnQuote(session, saleId, null, lines, null)),
                "approval");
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

    PosCommands.VoidEvent voidOf(String sessionId, String kind, String quantity, String amount, String overrideId) {
        return new PosCommands.VoidEvent(
                sessionId,
                kind,
                "500ml bottle",
                quantity == null ? null : bd(quantity),
                bd(amount),
                "Customer changed their mind",
                overrideId);
    }

    /** Sets a register's void approval amount (null = never), keeping its other settings. */
    void voidAmount(String registerId, String code, BigDecimal amount) throws Exception {
        var c = registerCommand(code, code, true);
        ok(
                manager,
                "/api/pos/registers/" + registerId,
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
                        Optional.ofNullable(amount),
                        null));
    }

    /** Runs both commands at the same moment on two threads; each outcome is its result or its refusal. */
    static List<Object> race(Callable<Map<String, Object>> one, Callable<Map<String, Object>> two) throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var gate = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<Object>>();
            for (var work : List.of(one, two))
                futures.add(pool.submit(() -> {
                    gate.await();
                    try {
                        return work.call();
                    } catch (ErrorResponseException refused) {
                        return refused;
                    }
                }));
            gate.countDown();
            var out = new ArrayList<Object>();
            for (var f : futures) out.add(f.get(60, TimeUnit.SECONDS));
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    static ErrorResponseException refusal(List<Object> outcomes) {
        assertThat(outcomes).filteredOn(o -> o instanceof Map).hasSize(1);
        return (ErrorResponseException) outcomes.stream()
                .filter(o -> o instanceof ErrorResponseException)
                .findFirst()
                .orElseThrow();
    }

    // ------------------------------------------------------------------ concurrency

    @Test
    void twoCashRefundsAtOnceCannotBothUseTheCashTheReceiptKept() throws Exception {
        String lot = lot(bottle, "100", "12", null);
        // Rs. 120: Rs. 60 by card and Rs. 60 in cash, so the receipt can refund Rs. 60 in cash without an approval.
        var receipt = sell(cart(null, line(bottle, "4")), total -> List.of(card(bd("60.00")), cash("60.00")));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        var two = List.of(back(lineId, "2"));
        BigDecimal drawer = balance("POS_CASH");
        var first = giveBack(saleId, two, receiptApproval(saleId, two), null, refund("CASH", "60.00"));
        var second = giveBack(saleId, two, receiptApproval(saleId, two), null, refund("CASH", "60.00"));

        var refused =
                refusal(race(() -> returns.create(cashier, first, id()), () -> returns.create(cashier, second, id())));
        // The loser sees the cash already refunded: a clean 409 asking for the tender approval, nothing written.
        assertThat(refused.getStatusCode().value()).isEqualTo(409);
        assertThat(refused.getBody().getProperties()).containsEntry("code", "OVERRIDE_REQUIRED");
        assertThat(count("SELECT COUNT(*) FROM pos_returns WHERE tenant_id=? AND sale_id=?", t.id(), saleId))
                .isEqualTo(1);
        assertThat(balance("POS_CASH")).isEqualByComparingTo(drawer.subtract(bd("60.00")));
        assertThat(decimal("SELECT returned_quantity FROM pos_sale_lines WHERE tenant_id=? AND id=?", t.id(), lineId))
                .isEqualByComparingTo("2");
        assertThat(onHand(lot)).isEqualByComparingTo("98");
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_overrides WHERE tenant_id=? AND action='RETURN_WITH_RECEIPT' AND status='GRANTED'",
                        t.id()))
                .isEqualTo(1);
        trialBalanceBalances();
    }

    @Test
    void twoReturnsOfTheLastUnitsAtOnceGiveOneRefundAndOneCleanRefusal() throws Exception {
        String lot = lot(bottle, "100", "12", null);
        var receipt = sell(cart(null, line(bottle, "2")), total -> List.of(cash("60.00")));
        String saleId = str(sale(receipt), "id");
        String lineId = str(list(receipt, "lines").getFirst(), "id");
        var both = List.of(back(lineId, "2"));
        BigDecimal drawer = balance("POS_CASH");
        var first = giveBack(saleId, both, receiptApproval(saleId, both), null, refund("CASH", "60.00"));
        var second = giveBack(saleId, both, receiptApproval(saleId, both), null, refund("CASH", "60.00"));

        var refused =
                refusal(race(() -> returns.create(cashier, first, id()), () -> returns.create(cashier, second, id())));
        assertThat(refused.getStatusCode().value()).isEqualTo(409);
        assertThat(refused.getBody().getDetail()).contains("can still be returned");
        assertThat(count("SELECT COUNT(*) FROM pos_refunds WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(balance("POS_CASH")).isEqualByComparingTo(drawer.subtract(bd("60.00")));
        assertThat(onHand(lot)).isEqualByComparingTo("100");
        trialBalanceBalances();
    }

    // ------------------------------------------------------------------ idempotency

    @Test
    void aRetriedApprovedCashRefundRefundsOnceAndItsApprovalsCannotBeReplayed() throws Exception {
        lot(bottle, "100", "12", null);
        var receipt = sell(cart(null, line(bottle, "4")), total -> List.of(card(total)));
        String saleId = str(sale(receipt), "id");
        var two = List.of(back(str(list(receipt, "lines").getFirst(), "id"), "2"));
        var command = giveBack(
                saleId,
                two,
                receiptApproval(saleId, two),
                grant("REFUND_TENDER_CHANGE", saleId, bd("60.00")),
                refund("CASH", "60.00"));
        String key = "return-" + id();
        var first = json(command(cashier, "/api/pos/returns", command, key).andExpect(status().isOk()));
        var again = json(command(cashier, "/api/pos/returns", command, key).andExpect(status().isOk()));
        assertThat(map(again, "return").get("id"))
                .isEqualTo(map(first, "return").get("id"));
        assertThat(count("SELECT COUNT(*) FROM pos_refunds WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(balance("POS_CASH")).isEqualByComparingTo("4940.00");

        // The same approvals under a new key: both were used once, so nothing more is refunded.
        command(cashier, "/api/pos/returns", command, "return-" + id())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"))
                .andExpect(jsonPath("$.overrides.length()").value(2));
        assertThat(count("SELECT COUNT(*) FROM pos_returns WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(balance("POS_CASH")).isEqualByComparingTo("4940.00");
        trialBalanceBalances();
    }

    // ------------------------------------------------------------------ drawer, X and Z

    @Test
    void voidsAnApprovedNoSaleAndACashRefundAboveTheCashTakenKeepTheDrawerAndReportsExact() throws Exception {
        String lot = lot(bottle, "100", "12", null);
        var receipt = sell(cart(null, line(bottle, "4")), total -> List.of(card(total)));
        String saleId = str(sale(receipt), "id");
        var two = List.of(back(str(list(receipt, "lines").getFirst(), "id"), "2"));

        // Voids are a loss-prevention log: no journal line and no stock movement.
        long journal = count("SELECT COUNT(*) FROM journal_lines WHERE tenant_id=?", t.id());
        long stock = count("SELECT COUNT(*) FROM stock_ledger WHERE tenant_id=?", t.id());
        ok(cashier, "/api/pos/voids", voidOf(session, "QUANTITY", "1", "30.00", null));
        ok(cashier, "/api/pos/voids", voidOf(session, "LINE", "1", "30.00", null));
        ok(cashier, "/api/pos/voids", voidOf(session, "CART", null, "120.00", null));
        assertThat(count("SELECT COUNT(*) FROM journal_lines WHERE tenant_id=?", t.id()))
                .isEqualTo(journal);
        assertThat(count("SELECT COUNT(*) FROM stock_ledger WHERE tenant_id=?", t.id()))
                .isEqualTo(stock);
        assertThat(onHand(lot)).isEqualByComparingTo("96");

        // An approved no-sale moves no money.
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/cash",
                new PosCommands.CashMovement(
                        "NO_SALE",
                        bd("0"),
                        null,
                        "Change for a note",
                        grant("NO_SALE", session + ":NO_SALE", bd("0"))));
        assertThat(balance("POS_CASH")).isEqualByComparingTo("5000.00");

        // Rs. 60 in cash against a card-only receipt, approved: the drawer pays it, the goods go back to their lot.
        var done = ok(
                cashier,
                "/api/pos/returns",
                giveBack(
                        saleId,
                        two,
                        receiptApproval(saleId, two),
                        grant("REFUND_TENDER_CHANGE", saleId, bd("60.00")),
                        refund("CASH", "60.00")));
        var ret = row(
                "SELECT * FROM pos_returns WHERE tenant_id=? AND id=?",
                t.id(),
                map(done, "return").get("id"));
        assertThat(dec(ret.get("total_amount"))).isEqualByComparingTo("60.00");
        assertThat(balance("POS_CASH")).isEqualByComparingTo("4940.00");
        assertThat(balance("SALES_RETURNS")).isEqualByComparingTo(dec(ret.get("net_amount")));
        assertThat(dec(ret.get("net_amount")).add(dec(ret.get("tax_amount")))).isEqualByComparingTo("60.00");
        assertThat(balance("FG_INVENTORY")).isEqualByComparingTo("1176.00");
        assertThat(balance("COST_OF_GOODS_SOLD")).isEqualByComparingTo("24.00");
        assertThat(onHand(lot)).isEqualByComparingTo("98");
        assertThat(decimal(
                        "SELECT refunded_amount FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=?", t.id(), saleId))
                .isZero();

        // The manager's X report: the drawer expects the float less the cash refund; voids and approvals are counted.
        var x = get(manager, "/api/pos/sessions/" + session);
        assertThat(x.get("kind")).isEqualTo("X");
        assertThat(dec(x.get("expected_cash"))).isEqualByComparingTo("4940.00");
        assertThat(dec(map(x, "voids").get("events"))).isEqualByComparingTo("3");
        assertThat(dec(map(x, "voids").get("amount"))).isEqualByComparingTo("180.00");
        assertThat(dec(map(x, "cash").get("no_sales"))).isEqualByComparingTo("1");
        assertThat(list(x, "methods"))
                .filteredOn(m -> "CASH".equals(m.get("code")))
                .singleElement()
                .satisfies(m -> {
                    assertThat(dec(m.get("taken"))).isZero();
                    assertThat(dec(m.get("refunded"))).isEqualByComparingTo("60.00");
                });
        assertThat(list(x, "methods"))
                .filteredOn(m -> "CARD".equals(m.get("code")))
                .singleElement()
                .satisfies(m -> assertThat(dec(m.get("net"))).isEqualByComparingTo("120.00"));
        assertThat(list(x, "overrides"))
                .extracting(o -> o.get("action") + ":" + o.get("used"))
                .containsExactly("NO_SALE:1", "REFUND_TENDER_CHANGE:1", "RETURN_WITH_RECEIPT:1");

        // Counting exactly what the drawer holds closes the session with no over/short.
        var closed = ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(
                        List.of(new PosCommands.Count(methods.get("CASH"), bd("4940"), null)), null, null));
        assertThat(closed.get("status")).isEqualTo("CLOSED");
        assertThat(dec(closed.get("variance"))).isZero();
        assertThat(balance("POS_CASH")).isZero();
        assertThat(balance("CASH_OVER_SHORT")).isZero();
        var z = get(manager, "/api/pos/sessions/" + session);
        assertThat(z.get("kind")).isEqualTo("Z");
        assertThat(dec(z.get("expected_cash"))).isEqualByComparingTo("4940.00");
        trialBalanceBalances();
    }

    // ------------------------------------------------------------------ binding, self-approval and isolation

    @Test
    void anApprovalIsBoundToItsRegisterAndRequesterAndOthersAreRefusedWithoutAWrite() throws Exception {
        lot(bottle, "100", "12", null);
        var receipt = sell(cart(null, line(bottle, "2")), total -> List.of(cash("60.00")));
        String saleId = str(sale(receipt), "id");
        voidAmount(register, "FC", bd("100"));

        // Granted on another register the cashier also works (the subject is the till's own, so only the register
        // differs).
        String other = str(ok(manager, "/api/pos/registers", registerCommand("B2", "B2", true)), "id");
        ok(manager, "/api/pos/registers/" + other + "/cashiers", new PosCommands.Cashiers(List.of(cashier.id())));
        String atOther = str(
                ok(
                        cashier,
                        "/api/pos/overrides",
                        new PosCommands.OverrideRequest(
                                other, "VOID_LINE", session + ":VOID", bd("150.00"), manager.id(), PIN)),
                "id");
        command(cashier, "/api/pos/voids", voidOf(session, "LINE", "5", "150.00", atOther))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        // Requested by someone else (the manager, approved by the administrator).
        ok(admin, "/api/pos/pin", new PosCommands.Pin("615283"));
        String managers = str(
                ok(
                        manager,
                        "/api/pos/overrides",
                        new PosCommands.OverrideRequest(
                                register, "VOID_LINE", session + ":VOID", bd("150.00"), admin.id(), "615283")),
                "id");
        command(cashier, "/api/pos/voids", voidOf(session, "LINE", "5", "150.00", managers))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        assertThat(count("SELECT COUNT(*) FROM pos_void_events WHERE tenant_id=?", t.id()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM pos_overrides WHERE tenant_id=? AND status='USED'", t.id()))
                .isZero();

        // Another workspace and an unassigned cashier of this one reach none of the till's controls.
        long voids = count("SELECT COUNT(*) FROM pos_void_events WHERE tenant_id=?", t.id());
        long movements = count("SELECT COUNT(*) FROM pos_cash_movements WHERE tenant_id=?", t.id());
        long approvals = count("SELECT COUNT(*) FROM pos_overrides WHERE tenant_id=?", t.id());
        var lines = List.of(back(str(list(receipt, "lines").getFirst(), "id"), "1"));
        for (var outsider :
                List.of(createUser(createTenant("Other shop").id(), "CASHIER"), createUser(t.id(), "CASHIER"))) {
            command(outsider, "/api/pos/voids", voidOf(session, "LINE", "1", "30.00", null))
                    .andExpect(status().is4xxClientError());
            command(
                            outsider,
                            "/api/pos/sessions/" + session + "/cash",
                            new PosCommands.CashMovement("NO_SALE", bd("0"), null, "Change for a note", null))
                    .andExpect(status().is4xxClientError());
            command(outsider, "/api/pos/returns/quote", new PosCommands.ReturnQuote(session, saleId, null, lines, null))
                    .andExpect(status().is4xxClientError());
            command(outsider, "/api/pos/returns", giveBack(saleId, lines, null, null, refund("CASH", "30.00")))
                    .andExpect(status().is4xxClientError());
            command(
                            outsider,
                            "/api/pos/overrides",
                            new PosCommands.OverrideRequest(
                                    register, "NO_SALE", session + ":NO_SALE", bd("0"), manager.id(), PIN))
                    .andExpect(status().is4xxClientError());
        }
        assertThat(count("SELECT COUNT(*) FROM pos_void_events WHERE tenant_id=?", t.id()))
                .isEqualTo(voids);
        assertThat(count("SELECT COUNT(*) FROM pos_cash_movements WHERE tenant_id=?", t.id()))
                .isEqualTo(movements);
        assertThat(count("SELECT COUNT(*) FROM pos_overrides WHERE tenant_id=?", t.id()))
                .isEqualTo(approvals);
        assertThat(count("SELECT COUNT(*) FROM pos_returns WHERE tenant_id=?", t.id()))
                .isZero();
        // Their attempts never reached the PIN check, so they cannot lock the manager out.
        assertThat(count("SELECT COUNT(*) FROM pos_pin_attempts WHERE tenant_id=?", t.id()))
                .isZero();
    }

    @Test
    void voidsAndNoSalesCannotBeSelfApproved() throws Exception {
        // A cashier cannot hold a supervisor PIN, so cannot approve anything, not even with their own name.
        command(cashier, "/api/pos/pin", new PosCommands.Pin("615283")).andExpect(status().isForbidden());
        command(
                        cashier,
                        "/api/pos/overrides",
                        new PosCommands.OverrideRequest(
                                register, "NO_SALE", session + ":NO_SALE", bd("0"), cashier.id(), "615283"))
                .andExpect(status().isForbidden());

        // A manager working the till of a second-person register cannot approve their own no-sale or void.
        String own = str(ok(manager, "/api/pos/registers", registerCommand("B3", "B3", true)), "id");
        ok(manager, "/api/pos/registers/" + own + "/cashiers", new PosCommands.Cashiers(List.of(manager.id())));
        voidAmount(own, "B3", bd("100"));
        String mine = open(manager, own);
        for (var action : List.of("NO_SALE", "VOID_LINE"))
            command(
                            manager,
                            "/api/pos/overrides",
                            new PosCommands.OverrideRequest(
                                    own,
                                    action,
                                    mine + (action.equals("NO_SALE") ? ":NO_SALE" : ":VOID"),
                                    action.equals("NO_SALE") ? bd("0") : bd("150.00"),
                                    manager.id(),
                                    PIN))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.detail")
                            .value("This register needs a second person: another manager must approve"));
        command(
                        manager,
                        "/api/pos/sessions/" + mine + "/cash",
                        new PosCommands.CashMovement("NO_SALE", bd("0"), null, "Change for a note", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        command(manager, "/api/pos/voids", voidOf(mine, "LINE", "5", "150.00", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));

        // Another manager approves; the activity names them.
        ok(admin, "/api/pos/pin", new PosCommands.Pin("615283"));
        String byAdmin = str(
                ok(
                        manager,
                        "/api/pos/overrides",
                        new PosCommands.OverrideRequest(
                                own, "NO_SALE", mine + ":NO_SALE", bd("0"), admin.id(), "615283")),
                "id");
        ok(
                manager,
                "/api/pos/sessions/" + mine + "/cash",
                new PosCommands.CashMovement("NO_SALE", bd("0"), null, "Change for a note", byAdmin));
        assertThat(list(get(manager, "/api/pos/sessions/" + mine + "/activity"), "movements"))
                .singleElement()
                .satisfies(m -> assertThat(m.get("approved_by_name")).isEqualTo(admin.name()));
        assertThat(row(
                        "SELECT requested_by,approved_by FROM pos_overrides WHERE tenant_id=? AND id=?",
                        t.id(),
                        byAdmin))
                .containsEntry("requested_by", manager.id())
                .containsEntry("approved_by", admin.id());
    }

    // ------------------------------------------------------------------ parked carts

    @Test
    void cancellingAParkedCartAtOrAboveTheVoidAmountNeedsAVoidLineApproval() throws Exception {
        voidAmount(register, "FC", bd("100"));
        // Rs. 150 parked (priced by the server), then abandoned: the same rule as a cart void.
        String big = str(
                ok(
                        cashier,
                        "/api/pos/parked",
                        new PosCommands.Park(session, "Wallet in the car", cart(null, line(bottle, "5")))),
                "id");
        String subject = session + ":PARKED:" + big;
        command(cashier, "/api/pos/parked/" + big + "/cancel", new PosCommands.CancelParked("Customer left"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"))
                .andExpect(jsonPath("$.overrides[0].action").value("VOID_LINE"))
                .andExpect(jsonPath("$.overrides[0].subject").value(subject))
                .andExpect(jsonPath("$.overrides[0].amount").value(150.0));
        assertThat(row("SELECT status FROM pos_parked_sales WHERE tenant_id=? AND id=?", t.id(), big))
                .containsEntry("status", "PARKED");
        assertThat(count("SELECT COUNT(*) FROM pos_void_events WHERE tenant_id=?", t.id()))
                .isZero();
        String approval = grant("VOID_LINE", subject, bd("150.00"));
        var cancelled = ok(
                cashier, "/api/pos/parked/" + big + "/cancel", new PosCommands.CancelParked("Customer left", approval));
        assertThat(cancelled).containsEntry("status", "CANCELLED").containsEntry("override_id", approval);
        assertThat(row("SELECT status,used_reference FROM pos_overrides WHERE tenant_id=? AND id=?", t.id(), approval))
                .containsEntry("status", "USED")
                .containsEntry(
                        "used_reference",
                        str(
                                row("SELECT number FROM pos_sessions WHERE tenant_id=? AND id=?", t.id(), session),
                                "number"));
        // Cancelling is logged as a whole-cart void of the parked total.
        assertThat(row(
                        "SELECT kind,amount,override_id FROM pos_void_events WHERE tenant_id=? AND id=?",
                        t.id(),
                        cancelled.get("void_id")))
                .containsEntry("kind", "CART")
                .containsEntry("override_id", approval)
                .satisfies(v -> assertThat(dec(v.get("amount"))).isEqualByComparingTo("150.00"));
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_PARKED_CANCELLED' AND detail LIKE '%· approved'",
                        t.id()))
                .isEqualTo(1);

        // Below the amount (Rs. 60) a parked cart is cancelled with its reason alone.
        String small = str(
                ok(cashier, "/api/pos/parked", new PosCommands.Park(session, null, cart(null, line(bottle, "2")))),
                "id");
        assertThat(ok(cashier, "/api/pos/parked/" + small + "/cancel", new PosCommands.CancelParked("Customer left")))
                .containsEntry("status", "CANCELLED")
                .containsEntry("override_id", null);
    }
}
