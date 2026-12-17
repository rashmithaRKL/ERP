package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * V99 review fixes (MB-10a): the register's void approval amount applies to the running total of a cart line (or of
 * the whole cart) in the session, so splitting a void does not avoid the approval; void and no-sale approvals are
 * bound to the session, cart and line; clients without a cart id keep the per-void check; a register edit that leaves
 * the threshold out keeps it; a cancelled parked sale is a whole-cart void under the same threshold.
 */
class PosVoidThresholdTest extends PosTestSupport {
    static final String CART = "6f1c2a1e-3b7d-4c55-9a51-0d6c1b2f9e10";

    void threshold(String amount) throws Exception {
        saveRegister(Optional.ofNullable(amount == null ? null : bd(amount)));
    }

    /** Saves register FC; {@code voidApprovalAmount} null = left out, empty = sent as JSON null. */
    void saveRegister(Optional<BigDecimal> voidApprovalAmount) throws Exception {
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
                        null));
    }

    PosCommands.VoidEvent voidOf(
            String sessionId, String kind, String quantity, String amount, String cartId, String lineKey, String ok) {
        return new PosCommands.VoidEvent(
                sessionId,
                kind,
                "Bottle crate",
                quantity == null ? null : bd(quantity),
                bd(amount),
                "Customer changed their mind",
                ok,
                cartId,
                lineKey);
    }

    PosCommands.VoidEvent line(String key, String quantity, String amount, String override) {
        return voidOf(session, "LINE", quantity, amount, CART, key, override);
    }

    BigDecimal thresholdNow() {
        Object v = row("SELECT void_approval_amount FROM pos_registers WHERE tenant_id=? AND id=?", t.id(), register)
                .get("void_approval_amount");
        return v == null ? null : dec(v);
    }

    // ------------------------------------------------------------------ running totals

    @Test
    void aSplitVoidOnOneLineNeedsAnApprovalOnceTheRunningTotalReachesTheThreshold() throws Exception {
        // Ten crates of Rs. 1,000 on one line, threshold Rs. 5,000: voids of 4,000 + 4,000 + 2,000.
        threshold("5000");
        String subject = session + ":" + CART + ":L1";
        var first = ok(cashier, "/api/pos/voids", line("L1", "4", "4000.00", null));
        assertThat(first.get("override_id")).isNull();

        command(cashier, "/api/pos/voids", line("L1", "4", "4000.00", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"))
                .andExpect(jsonPath("$.action").value("VOID_LINE"))
                .andExpect(jsonPath("$.subject").value(subject))
                .andExpect(jsonPath("$.amount").value(4000.0))
                .andExpect(jsonPath("$.overrides[0].subject").value(subject))
                .andExpect(jsonPath("$.detail")
                        .value(org.hamcrest.Matchers.containsString("voids of Rs. 8000.00 on this line reach")));
        ok(cashier, "/api/pos/voids", line("L1", "4", "4000.00", grant("VOID_LINE", subject, bd("4000.00"))));

        // The third is for its own amount; the total is now Rs. 10,000.
        command(cashier, "/api/pos/voids", line("L1", "2", "2000.00", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.subject").value(subject))
                .andExpect(jsonPath("$.amount").value(2000.0));
        ok(cashier, "/api/pos/voids", line("L1", "2", "2000.00", grant("VOID_LINE", subject, bd("2000.00"))));

        assertThat(rows(
                        "SELECT cart_id,line_key,amount,override_id FROM pos_void_events WHERE tenant_id=? ORDER BY created_at,id",
                        t.id()))
                .hasSize(3)
                .allSatisfy(v -> assertThat(v).containsEntry("cart_id", CART).containsEntry("line_key", "L1"))
                .extracting(v -> v.get("override_id") == null)
                .containsExactly(true, false, false);
    }

    @Test
    void linesAreIndependentAndAWholeCartVoidCountsEverythingVoidedFromTheCart() throws Exception {
        threshold("5000");
        ok(cashier, "/api/pos/voids", line("L1", "4", "4000.00", null));
        // Another line of the same cart starts from zero.
        ok(cashier, "/api/pos/voids", line("L2", "4", "4000.00", null));
        // The same line key in another cart is another line.
        ok(cashier, "/api/pos/voids", voidOf(session, "LINE", "4", "4000.00", "other-cart", "L1", null));

        // Cancelling the cart: Rs. 8,000 already voided from it plus Rs. 600.
        String cartSubject = session + ":" + CART + ":*";
        command(cashier, "/api/pos/voids", voidOf(session, "CART", null, "600.00", CART, "*", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.subject").value(cartSubject))
                .andExpect(jsonPath("$.amount").value(600.0));
        // A line approval of the same amount does not cover the cart.
        String forLine = grant("VOID_LINE", session + ":" + CART + ":L1", bd("600.00"));
        command(cashier, "/api/pos/voids", voidOf(session, "CART", null, "600.00", CART, "*", forLine))
                .andExpect(status().isConflict());
        // The line key may be left out on a whole-cart void.
        var cancelled = ok(
                cashier,
                "/api/pos/voids",
                voidOf(session, "CART", null, "600.00", CART, null, grant("VOID_LINE", cartSubject, bd("600.00"))));
        assertThat(row("SELECT line_key FROM pos_void_events WHERE tenant_id=? AND id=?", t.id(), cancelled.get("id")))
                .containsEntry("line_key", "*");

        // A fresh cart below the threshold is cancelled without an approval.
        ok(cashier, "/api/pos/voids", voidOf(session, "CART", null, "4999.99", "next-cart", "*", null));
    }

    @Test
    void anApprovalIsBoundToItsLineAndSession() throws Exception {
        threshold("1000");
        // An approval for line L1 does not cover line L2.
        String forL1 = grant("VOID_LINE", session + ":" + CART + ":L1", bd("1500.00"));
        command(cashier, "/api/pos/voids", line("L2", "1", "1500.00", forL1)).andExpect(status().isConflict());
        ok(cashier, "/api/pos/voids", line("L1", "1", "1500.00", forL1));

        // Close the session and open the next one on the same register.
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(
                        List.of(new PosCommands.Count(methods.get("CASH"), bd("5000.00"), null)), null, null));
        String previous = session;
        session = open(cashier, register);
        String subject = session + ":" + CART + ":L1";
        // An approval granted in the earlier session, even with the new subject, is refused.
        String stale = id();
        update("""
                INSERT INTO pos_overrides(id,tenant_id,register_id,session_id,action,subject,amount,requested_by,approved_by,expires_at)
                VALUES(?,?,?,?,'VOID_LINE',?,1500,?,?,now()+interval '15 minutes')""", stale, t.id(), register, previous, subject, cashier.id(), manager.id());
        command(cashier, "/api/pos/voids", line("L1", "1", "1500.00", stale))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.subject").value(subject));
        assertThat(row("SELECT status FROM pos_overrides WHERE tenant_id=? AND id=?", t.id(), stale))
                .containsEntry("status", "GRANTED");
        // So is the earlier session's no-sale approval.
        String oldNoSale = id();
        update("""
                INSERT INTO pos_overrides(id,tenant_id,register_id,session_id,action,subject,amount,requested_by,approved_by,expires_at)
                VALUES(?,?,?,?,'NO_SALE',?,0,?,?,now()+interval '15 minutes')""", oldNoSale, t.id(), register, previous, session + ":NO_SALE", cashier.id(), manager.id());
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("NO_SALE", bd("0"), null, "Change for a note", oldNoSale))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.subject").value(session + ":NO_SALE"));
        // An approval granted now is bound to this session and accepted.
        ok(cashier, "/api/pos/voids", line("L1", "1", "1500.00", grant("VOID_LINE", subject, bd("1500.00"))));
    }

    @Test
    void clientsWithoutACartIdKeepThePerVoidCheck() throws Exception {
        threshold("5000");
        // Without a cart id every void is judged alone (the V99 behaviour before the review).
        ok(cashier, "/api/pos/voids", voidOf(session, "LINE", "4", "4000.00", null, null, null));
        ok(cashier, "/api/pos/voids", voidOf(session, "LINE", "4", "4000.00", null, null, null));
        command(cashier, "/api/pos/voids", voidOf(session, "LINE", "5", "5000.00", null, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.subject").value(session + ":VOID"))
                .andExpect(jsonPath("$.amount").value(5000.0));
        ok(
                cashier,
                "/api/pos/voids",
                voidOf(
                        session,
                        "LINE",
                        "5",
                        "5000.00",
                        null,
                        null,
                        grant("VOID_LINE", session + ":VOID", bd("5000.00"))));
        // The V84 body (no override, cart or line fields) still works below the threshold.
        ok(
                cashier,
                "/api/pos/voids",
                new PosCommands.VoidEvent(session, "LINE", "500ml bottle", bd("1"), bd("30.00"), "Scanned twice"));
        assertThat(count("SELECT COUNT(*) FROM pos_void_events WHERE tenant_id=? AND cart_id IS NULL", t.id()))
                .isEqualTo(4);
    }

    @Test
    void cartAndLineKeysAreValidated() throws Exception {
        threshold("5000");
        // A line void with a cart id needs its line key; a whole-cart void uses '*'.
        command(cashier, "/api/pos/voids", line(null, "1", "30.00", null)).andExpect(status().isBadRequest());
        command(cashier, "/api/pos/voids", line("*", "1", "30.00", null)).andExpect(status().isBadRequest());
        command(cashier, "/api/pos/voids", voidOf(session, "CART", null, "30.00", CART, "L1", null))
                .andExpect(status().isBadRequest());
        command(cashier, "/api/pos/voids", line("L 1", "1", "30.00", null)).andExpect(status().isBadRequest());
        command(cashier, "/api/pos/voids", line("L".repeat(65), "1", "30.00", null))
                .andExpect(status().isBadRequest());
        command(cashier, "/api/pos/voids", voidOf(session, "LINE", "1", "30.00", "cart/1", "L1", null))
                .andExpect(status().isBadRequest());
        ok(cashier, "/api/pos/voids", line("item:6f1c_2a-1e*", "1", "30.00", null));
        ok(cashier, "/api/pos/voids", line("L".repeat(64), "1", "30.00", null));
        assertThat(count("SELECT COUNT(*) FROM pos_void_events WHERE tenant_id=?", t.id()))
                .isEqualTo(2);
    }

    // ------------------------------------------------------------------ register setting

    @Test
    void aRegisterEditThatLeavesTheThresholdOutKeepsItAndAnExplicitNullClearsIt() throws Exception {
        threshold("750");
        assertThat(thresholdNow()).isEqualByComparingTo("750");
        // Left out (an older client): kept.
        saveRegister(null);
        assertThat(thresholdNow()).isEqualByComparingTo("750");
        // The raw JSON the web sends: the field present with null clears it; present with a value sets it.
        var body = new LinkedHashMap<String, Object>(s.decode(s.encode(registerCommand("FC", "FC", true))));
        body.put("voidApprovalAmount", "900.00");
        ok(manager, "/api/pos/registers/" + register, body);
        assertThat(thresholdNow()).isEqualByComparingTo("900");
        body.remove("voidApprovalAmount");
        ok(manager, "/api/pos/registers/" + register, body);
        assertThat(thresholdNow()).isEqualByComparingTo("900");
        body.put("voidApprovalAmount", null);
        ok(manager, "/api/pos/registers/" + register, body);
        assertThat(thresholdNow()).isNull();
        // Still validated when present.
        body.put("voidApprovalAmount", "-1");
        command(manager, "/api/pos/registers/" + register, body).andExpect(status().isBadRequest());
        body.put("voidApprovalAmount", "1.234");
        command(manager, "/api/pos/registers/" + register, body).andExpect(status().isBadRequest());

        // A new register: left out or null = no threshold.
        var created = new LinkedHashMap<String, Object>(s.decode(s.encode(registerCommand("R2", "R2", true))));
        String r2 = str(ok(manager, "/api/pos/registers", created), "id");
        assertThat(row("SELECT void_approval_amount FROM pos_registers WHERE tenant_id=? AND id=?", t.id(), r2))
                .containsEntry("void_approval_amount", null);
        var withNull = new LinkedHashMap<String, Object>(s.decode(s.encode(registerCommand("R3", "R3", true))));
        withNull.put("voidApprovalAmount", null);
        String r3 = str(ok(manager, "/api/pos/registers", withNull), "id");
        assertThat(row("SELECT void_approval_amount FROM pos_registers WHERE tenant_id=? AND id=?", t.id(), r3))
                .containsEntry("void_approval_amount", null);
    }

    // ------------------------------------------------------------------ parked sales

    @Test
    void cancellingAParkedSaleAtOrAboveTheThresholdNeedsAnApprovalAndIsLoggedAsAVoid() throws Exception {
        lot(bottle, "100", "12", null);
        threshold("500");
        var big = cart(null, line(bottle, "20"));
        BigDecimal total = quote(cashier, big);
        assertThat(total).isEqualByComparingTo("600.00");
        String parked = str(ok(cashier, "/api/pos/parked", new PosCommands.Park(session, "Crate", big)), "id");
        String subject = session + ":PARKED:" + parked;

        command(cashier, "/api/pos/parked/" + parked + "/cancel", new PosCommands.CancelParked("Customer left"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"))
                .andExpect(jsonPath("$.action").value("VOID_LINE"))
                .andExpect(jsonPath("$.subject").value(subject))
                .andExpect(jsonPath("$.amount").value(600.0));
        assertThat(row("SELECT status FROM pos_parked_sales WHERE tenant_id=? AND id=?", t.id(), parked))
                .containsEntry("status", "PARKED");
        assertThat(count("SELECT COUNT(*) FROM pos_void_events WHERE tenant_id=?", t.id()))
                .isZero();

        String approval = grant("VOID_LINE", subject, bd("600.00"));
        var cancelled = ok(
                cashier,
                "/api/pos/parked/" + parked + "/cancel",
                new PosCommands.CancelParked("Customer left", approval));
        assertThat(cancelled).containsEntry("status", "CANCELLED").containsEntry("override_id", approval);
        assertThat(row(
                        "SELECT kind,amount,override_id,session_id,description FROM pos_void_events WHERE tenant_id=? AND id=?",
                        t.id(),
                        cancelled.get("void_id")))
                .containsEntry("kind", "CART")
                .containsEntry("override_id", approval)
                .containsEntry("session_id", session)
                .containsEntry("description", "Parked sale: Crate")
                .satisfies(v -> assertThat(dec(v.get("amount"))).isEqualByComparingTo("600.00"));
        assertThat(list(get(manager, "/api/pos/sessions/" + session + "/activity"), "voids"))
                .singleElement()
                .satisfies(v -> assertThat(v.get("approved_by_name")).isEqualTo(manager.name()));

        // Below the threshold: no approval, still logged.
        String small = str(
                ok(cashier, "/api/pos/parked", new PosCommands.Park(session, null, cart(null, line(bottle, "2")))),
                "id");
        var done = ok(cashier, "/api/pos/parked/" + small + "/cancel", new PosCommands.CancelParked("Duplicate"));
        assertThat(done.get("override_id")).isNull();
        assertThat(count("SELECT COUNT(*) FROM pos_void_events WHERE tenant_id=? AND kind='CART'", t.id()))
                .isEqualTo(2);

        // Cancelling needs the actor's own open session on the register.
        String third = str(
                ok(cashier, "/api/pos/parked", new PosCommands.Park(session, null, cart(null, line(bottle, "1")))),
                "id");
        command(manager, "/api/pos/parked/" + third + "/cancel", new PosCommands.CancelParked("Not needed"))
                .andExpect(status().isConflict());
        assertThat(row("SELECT status FROM pos_parked_sales WHERE tenant_id=? AND id=?", t.id(), third))
                .containsEntry("status", "PARKED");
    }
}
