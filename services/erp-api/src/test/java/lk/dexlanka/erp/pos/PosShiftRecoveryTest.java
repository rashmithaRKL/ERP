package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;

class PosShiftRecoveryTest extends PosTestSupport {
    @Test
    void earlierShiftWaitsForIndependentReviewThenHandsOverToTheNextCashier() throws Exception {
        var outgoing = createUser(t.id(), "CASHIER");
        var incoming = createUser(t.id(), "CASHIER");
        String registerId = recoveryRegister(true, outgoing, incoming);
        String earlier = earlierShift(registerId, outgoing);
        String path = "/api/pos/sessions/" + earlier;
        String tillPath = "/api/pos/till?registerId=" + registerId;
        var count = count("100", "Outgoing cashier unavailable");
        String key = id();

        query(outgoing, tillPath).andExpect(jsonPath("$.session_stale").value(true));
        query(incoming, "/api/pos/till?registerId=" + register).andExpect(status().isNotFound());
        query(finance, path).andExpect(jsonPath("$.can_recover").value(false));
        query(manager, path)
                .andExpect(jsonPath("$.can_recover").value(true))
                .andExpect(jsonPath("$.recovery_methods[0].type").value("CASH"));
        query(manager, "/api/pos/pickups/monitor").andExpect(status().isOk());
        var outsider = createUser(createTenant().id(), "ADMIN");
        command(outsider, path + "/recover", count).andExpect(status().isNotFound());
        command(outgoing, path + "/recover", count).andExpect(status().isForbidden());
        command(outgoing, path + "/close", count).andExpect(status().isConflict());
        command(outgoing, path + "/cash", new PosCommands.CashMovement("IN", bd("10"), null, "Counted money", null))
                .andExpect(status().isConflict());

        command(manager, path + "/recover", count, key)
                .andExpect(jsonPath("$.status").value("REVIEW"));
        command(manager, path + "/recover", count, key)
                .andExpect(jsonPath("$.status").value("REVIEW"));
        query(incoming, tillPath)
                .andExpect(jsonPath("$.session").isEmpty())
                .andExpect(jsonPath("$.register_recovery_pending").value(true));
        var open = new PosCommands.OpenSession(registerId, bd("0"), null);
        command(incoming, "/api/pos/sessions", open).andExpect(status().isConflict());
        var review = new PosCommands.ReviewSession("Reconciled drawer", null);
        command(manager, path + "/review", review).andExpect(status().isConflict());
        String reviewKey = id();
        var closed = json(command(admin, path + "/review", review, reviewKey).andExpect(status().isOk()));
        var replay = json(command(admin, path + "/review", review, reviewKey).andExpect(status().isOk()));
        assertThat(replay.get("close_entry_id")).isEqualTo(closed.get("close_entry_id"));
        assertThat(row("SELECT posting_date FROM journal_entries WHERE id=?", closed.get("close_entry_id"))
                        .get("posting_date")
                        .toString())
                .isEqualTo(Store.today().toString());
        query(manager, path)
                .andExpect(jsonPath("$.session.business_date")
                        .value(Store.today().minusDays(1).toString()))
                .andExpect(jsonPath("$.session.close_posting_date")
                        .value(Store.today().toString()))
                .andExpect(jsonPath("$.session.recovery_reason").value("Outgoing cashier unavailable"));
        String successor = str(ok(incoming, "/api/pos/sessions", open), "id");
        query(incoming, "/api/pos/sessions/" + successor)
                .andExpect(jsonPath("$.session.handover_from_number").value("BACK-S00001"));
        command(outgoing, "/api/pos/sessions", open).andExpect(status().isConflict());
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN'",
                        t.id(),
                        registerId))
                .isEqualTo(1);
        trialBalanceBalances();
    }

    @Test
    void recoverySkipsClosedEarlierPeriodAndKeepsACountWhenCurrentPeriodBlocksApproval() throws Exception {
        var outgoing = createUser(t.id(), "CASHIER");
        String first = recoveryRegister(false, outgoing);
        String earlier = earlierShift(first, outgoing);
        String path = "/api/pos/sessions/" + earlier;
        update(
                "INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?,true)",
                t.id(),
                Store.today().minusDays(1));
        command(manager, path + "/recover", count("100", "Balanced late count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"));

        String next = str(ok(manager, "/api/pos/registers", registerCommand("R3", "R3", true)), "id");
        String stale = earlierShift(next, outgoing);
        String pending = "/api/pos/sessions/" + stale;
        command(manager, pending + "/recover", count("100", "Requires an independent count"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVIEW"));
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?,true)", t.id(), Store.today());
        command(admin, pending + "/review", new PosCommands.ReviewSession("Checked", bd("90")))
                .andExpect(status().isConflict());
        query(admin, pending)
                .andExpect(jsonPath("$.session.status").value("REVIEW"))
                .andExpect(jsonPath("$.session.counted_cash").value(100))
                .andExpect(jsonPath("$.session.close_posting_date").isEmpty());
    }

    @Test
    void twoCashiersCannotOpenTheNextRegisterShiftConcurrently() throws Exception {
        var first = createUser(t.id(), "CASHIER");
        var second = createUser(t.id(), "CASHIER");
        String registerId = recoveryRegister(false, first, second);
        var input = new PosCommands.OpenSession(registerId, bd("0"), null);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Callable<Integer>> attempts = List.of(
                    () -> command(first, "/api/pos/sessions", input)
                            .andReturn()
                            .getResponse()
                            .getStatus(),
                    () -> command(second, "/api/pos/sessions", input)
                            .andReturn()
                            .getResponse()
                            .getStatus());
            var results = executor.invokeAll(attempts, 20, TimeUnit.SECONDS);
            assertThat(List.of(results.getFirst().get(), results.getLast().get()))
                    .containsExactlyInAnyOrder(200, 409);
        }
        assertThat(count(
                        "SELECT count(*) FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN'",
                        t.id(),
                        registerId))
                .isEqualTo(1);
    }

    private PosCommands.CloseSession count(String amount, String reason) {
        return new PosCommands.CloseSession(
                List.of(new PosCommands.Count(methods.get("CASH"), bd(amount), null)), null, reason);
    }

    private String recoveryRegister(boolean secondPerson, Actor... staff) throws Exception {
        String registerId = str(ok(manager, "/api/pos/registers", registerCommand("BACK", "BACK", secondPerson)), "id");
        ok(
                manager,
                "/api/pos/registers/" + registerId + "/cashiers",
                new PosCommands.Cashiers(
                        java.util.Arrays.stream(staff).map(Actor::id).toList()));
        return registerId;
    }

    private String earlierShift(String registerId, Actor outgoing) {
        String older = id();
        String code = str(row("SELECT code FROM pos_registers WHERE id=?", registerId), "code");
        update("UPDATE pos_registers SET last_session_no=1 WHERE id=?", registerId);
        update(
                """
                INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,business_date,opening_float)
                VALUES(?,?,?,?,?,?,100)
                """,
                older,
                t.id(),
                code + "-S00001",
                registerId,
                outgoing.id(),
                Store.today().minusDays(1));
        return older;
    }
}
