package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.str;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;

/**
 * V84 till sessions: the float, cash in and out (with the drawer limit and a CASH_OUT approval), the blind X report,
 * the close within the variance threshold (over/short posted) and above it (a second manager reviews), one open
 * session per register and cashier, and closed periods.
 */
class PosSessionTest extends PosTestSupport {

    @Test
    void floatCashMovementsAndABlindCloseWithASmallShortage() throws Exception {
        assertThat(row("SELECT number FROM pos_sessions WHERE tenant_id=? AND id=?", t.id(), session)
                        .get("number"))
                .isEqualTo("FC-S00001");
        assertThat(balance("POS_CASH")).isEqualByComparingTo("5000.00");
        assertThat(balance("CASH")).isEqualByComparingTo("-5000.00");
        // One open session per register, and per cashier.
        command(manager, "/api/pos/sessions", new PosCommands.OpenSession(register, bd("100"), null))
                .andExpect(status().isConflict());

        ok(
                cashier,
                "/api/pos/sessions/" + session + "/cash",
                new PosCommands.CashMovement("IN", bd("1000"), null, "Change from the bank", null));
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/cash",
                new PosCommands.CashMovement("OUT", bd("200"), null, "Courier paid", null));
        // V99: a no-sale needs a manager's approval by default.
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/cash",
                new PosCommands.CashMovement(
                        "NO_SALE",
                        bd("0"),
                        null,
                        "Change for a note",
                        grant("NO_SALE", session + ":NO_SALE", bd("0"))));
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("OUT", bd("9000"), null, "Too much", null))
                .andExpect(status().isConflict());
        lot(bottle, "100", "12", null);
        sell(cart(null, line(bottle, "10")), x -> List.of(cash("300")));
        assertThat(balance("POS_CASH")).isEqualByComparingTo("6100.00");

        // The cashier's X report is blind; the manager's shows the expected drawer.
        var blind = get(cashier, "/api/pos/sessions/" + session);
        assertThat(blind.get("kind")).isEqualTo("X");
        assertThat(blind.get("blind")).isEqualTo(true);
        assertThat(blind).doesNotContainKeys("expected_cash", "methods");
        var x = get(manager, "/api/pos/sessions/" + session);
        assertThat(dec(x.get("expected_cash"))).isEqualByComparingTo("6100.00");

        // Counted 6,080 (denominations add up): Rs. 20 short, under the Rs. 500 threshold, so it closes.
        var counted = new PosCommands.Count(
                methods.get("CASH"),
                bd("6080"),
                List.of(
                        new PosCommands.Denomination(bd("5000"), 1),
                        new PosCommands.Denomination(bd("1000"), 1),
                        new PosCommands.Denomination(bd("50"), 1),
                        new PosCommands.Denomination(bd("20"), 1),
                        new PosCommands.Denomination(bd("10"), 1)));
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/close",
                        new PosCommands.CloseSession(
                                List.of(new PosCommands.Count(
                                        methods.get("CASH"),
                                        bd("6000"),
                                        List.of(new PosCommands.Denomination(bd("5000"), 1)))),
                                null,
                                null))
                .andExpect(status().isConflict());
        var closed = ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(List.of(counted), null, "Short 20"));
        assertThat(closed.get("status")).isEqualTo("CLOSED");
        assertThat(dec(closed.get("variance"))).isEqualByComparingTo("-20.00");
        assertThat(balance("POS_CASH")).isZero();
        assertThat(balance("CASH_OVER_SHORT")).isEqualByComparingTo("20.00");
        // Float -5,000, cash in -1,000, cash out +200, the counted drawer back +6,080.
        assertThat(balance("CASH")).isEqualByComparingTo("280.00");

        var z = get(manager, "/api/pos/sessions/" + session);
        assertThat(z.get("kind")).isEqualTo("Z");
        assertThat(list(z, "counts")).hasSize(1);
        // Closed: no more sales, counts or cash.
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/close",
                        new PosCommands.CloseSession(List.of(counted), null, null))
                .andExpect(status().isConflict());
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session, cart(null, line(bottle, "1")), List.of(cash("30")), bd("30"), null, null))
                .andExpect(status().isConflict());
        // A closed session's rows are frozen in the database too.
        assertThatThrownBy(() ->
                        update("UPDATE pos_sessions SET counted_cash=0 WHERE tenant_id=? AND id=?", t.id(), session))
                .hasMessageContaining("closed");
        trialBalanceBalances();
    }

    @Test
    void aVarianceAboveTheThresholdWaitsForAnotherManagersReview() throws Exception {
        var closed = ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(
                        List.of(new PosCommands.Count(methods.get("CASH"), bd("4000"), null)), null, null));
        assertThat(closed.get("status")).isEqualTo("REVIEW");
        assertThat(closed.get("close_entry_id")).isNull();
        assertThat(balance("POS_CASH")).isEqualByComparingTo("5000.00");
        assertThat(list(get(manager, "/api/pos/sessions?status=review&registerId=" + register), "items"))
                .extracting(row -> row.get("id"))
                .containsExactly(session);
        query(manager, "/api/pos/sessions/" + session)
                .andExpect(jsonPath("$.can_review").value(true));
        query(finance, "/api/pos/sessions/" + session)
                .andExpect(jsonPath("$.can_review").value(false));
        command(cashier, "/api/pos/sessions/" + session + "/review", new PosCommands.ReviewSession("Looks fine", null))
                .andExpect(status().isForbidden());
        var reviewed = ok(
                manager,
                "/api/pos/sessions/" + session + "/review",
                new PosCommands.ReviewSession("Recounted: a Rs. 1,000 note was in the wrong tray", bd("4990")));
        assertThat(reviewed.get("status")).isEqualTo("CLOSED");
        assertThat(dec(reviewed.get("variance"))).isEqualByComparingTo("-10.00");
        assertThat(balance("POS_CASH")).isZero();
        assertThat(balance("CASH_OVER_SHORT")).isEqualByComparingTo("10.00");
        assertThat(list(get(manager, "/api/pos/sessions?status=review"), "items"))
                .isEmpty();
        query(manager, "/api/pos/sessions/" + session)
                .andExpect(jsonPath("$.can_review").value(false));

        // A manager's own session in review needs another manager.
        String own = open(manager, register);
        ok(
                manager,
                "/api/pos/sessions/" + own + "/close",
                new PosCommands.CloseSession(
                        List.of(new PosCommands.Count(methods.get("CASH"), bd("100"), null)), null, null));
        query(manager, "/api/pos/sessions/" + own)
                .andExpect(jsonPath("$.can_review").value(false));
        query(admin, "/api/pos/sessions/" + own)
                .andExpect(jsonPath("$.can_review").value(true));
        command(manager, "/api/pos/sessions/" + own + "/review", new PosCommands.ReviewSession("Mine", null))
                .andExpect(status().isConflict());
        assertThat(ok(admin, "/api/pos/sessions/" + own + "/review", new PosCommands.ReviewSession("Checked", null))
                        .get("status"))
                .isEqualTo("CLOSED");
        trialBalanceBalances();
    }

    @Test
    void monitorFiltersEarlierShiftsWithoutExposingAnotherCashiersShift() throws Exception {
        String second = str(ok(manager, "/api/pos/registers", registerCommand("R2", "R2", true)), "id");
        String older = id();
        update("""
                INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,business_date,opening_float)
                VALUES(?,?,'R2-S00001',?,?,?,0)""", older, t.id(), second, manager.id(), Store.today().minusDays(1));

        var result = get(manager, "/api/pos/sessions?status=stale");
        assertThat(list(result, "items")).extracting(row -> row.get("id")).containsExactly(older);
        query(manager, "/api/pos/sessions?status=stale")
                .andExpect(jsonPath("$.counts.open").value(2))
                .andExpect(jsonPath("$.counts.stale").value(1));
        query(manager, "/api/pos/sessions?status=stale&registerId=" + register)
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.counts.stale").value(0));
        query(cashier, "/api/pos/sessions?status=stale")
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.counts.stale").value(0));
    }

    @Test
    void aCashOutAboveTheRegisterLimitNeedsAnApproval() throws Exception {
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/cash",
                new PosCommands.CashMovement("IN", bd("20000"), null, "Bank change", null));
        var out = new PosCommands.CashMovement("OUT", bd("12000"), "BANK", "Cash to the bank", null);
        command(cashier, "/api/pos/sessions/" + session + "/cash", out)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("OVERRIDE_REQUIRED"));
        String approval = grant("CASH_OUT", "CASH_OUT", bd("12000"));
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/cash",
                new PosCommands.CashMovement("OUT", bd("12000"), "BANK", "Cash to the bank", approval));
        assertThat(balance("POS_CASH")).isEqualByComparingTo("13000.00");
        // The till's own cash account and non-cash accounts are refused as counter accounts.
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("IN", bd("10"), "POS_CASH", "Loop", null))
                .andExpect(status().isConflict());
        command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("IN", bd("10"), "SALES_REVENUE", "Wrong", null))
                .andExpect(status().isConflict());
    }

    @Test
    void aClosedPeriodRefusesANewSession() throws Exception {
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(
                        List.of(new PosCommands.Count(methods.get("CASH"), bd("5000"), null)), null, null));
        LocalDate today = Store.today();
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?,true)", t.id(), today.plusDays(1));
        command(cashier, "/api/pos/sessions", new PosCommands.OpenSession(register, bd("5000"), null))
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM pos_sessions WHERE tenant_id=? AND status='OPEN'", t.id()))
                .isZero();
    }
}
