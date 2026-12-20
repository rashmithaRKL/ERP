package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

class PosShiftRecoveryTest extends PosTestSupport {
    @Autowired
    PosSessionService sessionService;

    @Autowired
    PlatformTransactionManager transactions;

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
    void zeroCashRecoveryStillRequiresAnOpenReviewDate() throws Exception {
        var outgoing = createUser(t.id(), "CASHIER");
        String earlier = earlierShift(recoveryRegister(true, outgoing), outgoing, 0);
        String path = "/api/pos/sessions/" + earlier;
        command(manager, path + "/recover", count("0", "Balanced empty drawer"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVIEW"));
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?,true)", t.id(), Store.today());
        command(admin, path + "/review", new PosCommands.ReviewSession("Checked empty drawer", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("The financial period covering " + Store.today() + " is closed"));
        assertThat(row("SELECT status,close_entry_id,close_posting_date FROM pos_sessions WHERE id=?", earlier))
                .containsEntry("status", "REVIEW")
                .containsEntry("close_entry_id", null)
                .containsEntry("close_posting_date", null);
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

    @Test
    void aDeactivatedCashiersEarlierShiftIsRecoveredByAManagerAndHandedOver() throws Exception {
        var outgoing = createUser(t.id(), "CASHIER");
        var incoming = createUser(t.id(), "CASHIER");
        String registerId = recoveryRegister(false, outgoing, incoming);
        String earlier = earlierShift(registerId, outgoing);
        String path = "/api/pos/sessions/" + earlier;
        command(admin, "/api/admin/users/" + outgoing.id() + "/deactivate", null)
                .andExpect(status().isOk());

        query(manager, "/api/pos/till?registerId=" + registerId)
                .andExpect(jsonPath("$.session.id").value(earlier))
                .andExpect(jsonPath("$.session.cashier_id").value(outgoing.id()))
                .andExpect(jsonPath("$.session_is_mine").value(false))
                .andExpect(jsonPath("$.session_stale").value(true));
        var open = new PosCommands.OpenSession(registerId, bd("0"), null);
        command(incoming, "/api/pos/sessions", open).andExpect(status().isConflict());

        var closed = json(command(manager, path + "/recover", count("100", "Cashier left the business"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED")));
        assertThat(closed.get("close_entry_id")).isNotNull();
        assertThat(row("SELECT cashier_id,counted_by,business_date::text AS d FROM pos_sessions WHERE id=?", earlier))
                .containsEntry("cashier_id", outgoing.id())
                .containsEntry("counted_by", manager.id())
                .containsEntry("d", Store.today().minusDays(1).toString());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_SESSION_RECOVERED' AND detail LIKE ?",
                        t.id(),
                        "Shift of CASHIER from " + Store.today().minusDays(1) + "%Cashier left the business"))
                .isEqualTo(1);
        String successor = str(ok(incoming, "/api/pos/sessions", open), "id");
        query(incoming, "/api/pos/sessions/" + successor)
                .andExpect(jsonPath("$.session.handover_from_number").value("BACK-S00001"));
        trialBalanceBalances();
    }

    @Test
    void concurrentRecoveriesCountTheShiftOnceAndTheNextOpenWaitsForIt() throws Exception {
        var outgoing = createUser(t.id(), "CASHIER");
        var incoming = createUser(t.id(), "CASHIER");
        String registerId = recoveryRegister(false, outgoing, incoming);
        String earlier = earlierShift(registerId, outgoing);
        String path = "/api/pos/sessions/" + earlier + "/recover";
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Callable<Integer>> attempts = List.of(
                    () -> command(manager, path, count("100", "First manager's count"))
                            .andReturn()
                            .getResponse()
                            .getStatus(),
                    () -> command(admin, path, count("100", "Second manager's count"))
                            .andReturn()
                            .getResponse()
                            .getStatus());
            var results = executor.invokeAll(attempts, 20, TimeUnit.SECONDS);
            assertThat(List.of(results.getFirst().get(), results.getLast().get()))
                    .containsExactlyInAnyOrder(200, 409);
        }
        String number = str(row("SELECT number FROM pos_sessions WHERE id=?", earlier), "number");
        assertThat(count("SELECT COUNT(*) FROM pos_session_counts WHERE tenant_id=? AND session_id=?", t.id(), earlier))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND reference=? AND description LIKE 'Close of till session%'",
                        t.id(), number))
                .isEqualTo(1);

        String staleRegister = str(ok(manager, "/api/pos/registers", registerCommand("R4", "R4", false)), "id");
        ok(
                manager,
                "/api/pos/registers/" + staleRegister + "/cashiers",
                new PosCommands.Cashiers(List.of(outgoing.id(), incoming.id())));
        String stale = earlierShift(staleRegister, outgoing);
        var open = new PosCommands.OpenSession(staleRegister, bd("0"), null);
        int opened;
        int recovered;
        try (var executor = Executors.newFixedThreadPool(2)) {
            var recovery = executor.submit(() -> command(
                            manager, "/api/pos/sessions/" + stale + "/recover", count("100", "Recovered while opening"))
                    .andReturn()
                    .getResponse()
                    .getStatus());
            var opening = executor.submit(() -> command(incoming, "/api/pos/sessions", open)
                    .andReturn()
                    .getResponse()
                    .getStatus());
            recovered = recovery.get(20, TimeUnit.SECONDS);
            opened = opening.get(20, TimeUnit.SECONDS);
        }
        assertThat(recovered).isEqualTo(200);
        assertThat(opened).isIn(200, 409);
        var openRows = rows(
                "SELECT cashier_id,handover_from_session_id FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN'",
                t.id(),
                staleRegister);
        assertThat(openRows).hasSize(opened == 200 ? 1 : 0);
        if (opened == 200)
            assertThat(openRows.getFirst())
                    .containsEntry("cashier_id", incoming.id())
                    .containsEntry("handover_from_session_id", stale);
        trialBalanceBalances();
    }

    @Test
    void aClosedCurrentPeriodBlocksRecoveryWithoutKeepingAPartialCount() throws Exception {
        var outgoing = createUser(t.id(), "CASHIER");
        String registerId = recoveryRegister(false, outgoing);
        String earlier = earlierShift(registerId, outgoing);
        update("INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES(?,?,true)", t.id(), Store.today());

        command(manager, "/api/pos/sessions/" + earlier + "/recover", count("100", "Late count after close"))
                .andExpect(status().isConflict());
        assertThat(row("SELECT status,recovery_reason,counted_by,close_entry_id FROM pos_sessions WHERE id=?", earlier))
                .containsEntry("status", "OPEN")
                .containsEntry("recovery_reason", null)
                .containsEntry("counted_by", null)
                .containsEntry("close_entry_id", null);
        assertThat(count("SELECT COUNT(*) FROM pos_session_counts WHERE tenant_id=? AND session_id=?", t.id(), earlier))
                .isZero();
    }

    @Test
    void twoCashiersOnTwoTillsReconcileIndependently() throws Exception {
        lot(bottle, "100", "10", null);
        var second = createUser(t.id(), "CASHIER");
        String otherRegister = str(ok(manager, "/api/pos/registers", registerCommand("R2", "R2", false)), "id");
        ok(
                manager,
                "/api/pos/registers/" + otherRegister + "/cashiers",
                new PosCommands.Cashiers(List.of(second.id())));
        String otherSession = str(
                ok(second, "/api/pos/sessions", new PosCommands.OpenSession(otherRegister, bd("2000.00"), null)), "id");

        BigDecimal firstTotal =
                dec(sale(sell(cart(null, line(bottle, "2")), total -> tenders(cash(total.toPlainString()))))
                        .get("total_amount"));
        var otherCart = cart(null, line(bottle, "5"));
        BigDecimal otherTotal = dec(ok(second, "/api/pos/registers/" + otherRegister + "/quote", otherCart)
                .get("total_amount"));
        ok(
                second,
                "/api/pos/sales",
                new PosCommands.Complete(
                        otherSession, otherCart, tenders(cash(otherTotal.toPlainString())), otherTotal, null, null));

        BigDecimal firstDrawer = bd("5000.00").add(firstTotal);
        BigDecimal otherDrawer = bd("2000.00").add(otherTotal);
        command(cashier, "/api/pos/sessions/" + otherSession + "/close", cashCount(otherDrawer.toPlainString()))
                .andExpect(status().isNotFound());
        command(
                        second,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session, otherCart, tenders(cash(otherTotal.toPlainString())), otherTotal, null, null))
                .andExpect(status().isNotFound());

        var first = json(command(
                        cashier,
                        "/api/pos/sessions/" + session + "/close",
                        cashCount(firstDrawer.subtract(bd("10")).toPlainString()))
                .andExpect(status().isOk()));
        assertThat(first).containsEntry("status", "CLOSED");
        assertThat(dec(first.get("expected_cash"))).isEqualByComparingTo(firstDrawer);
        assertThat(dec(first.get("variance"))).isEqualByComparingTo("-10");
        query(manager, "/api/pos/sessions/" + otherSession)
                .andExpect(jsonPath("$.session.status").value("OPEN"));
        assertThat(balance(PosLedger.POS_CASH)).isEqualByComparingTo(otherDrawer);

        var other = json(
                command(second, "/api/pos/sessions/" + otherSession + "/close", cashCount(otherDrawer.toPlainString()))
                        .andExpect(status().isOk()));
        assertThat(other).containsEntry("status", "CLOSED");
        assertThat(dec(other.get("expected_cash"))).isEqualByComparingTo(otherDrawer);
        assertThat(dec(other.get("variance"))).isZero();
        assertThat(balance(PosLedger.POS_CASH)).isZero();
        assertThat(balance(PosLedger.OVER_SHORT)).isEqualByComparingTo("10");
        trialBalanceBalances();
    }

    @Test
    void recoveryRefusesUnauthorizedSameDayAndRepeatedRequests() throws Exception {
        var outgoing = createUser(t.id(), "CASHIER");
        var colleague = createUser(t.id(), "CASHIER");
        String registerId = recoveryRegister(false, outgoing, colleague);
        String earlier = earlierShift(registerId, outgoing);
        String path = "/api/pos/sessions/" + earlier + "/recover";
        var input = count("100", "Shift left open overnight");

        command(finance, path, input).andExpect(status().isForbidden());
        command(colleague, path, input).andExpect(status().isForbidden());
        command(manager, "/api/pos/sessions/" + session + "/recover", input)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Only an earlier-day open shift can be recovered"));
        for (String reason : new String[] {" no ", "      ", "\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00"})
            command(manager, path, count("100", reason))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value("Enter a recovery reason of at least five characters"));
        command(manager, path, cashCount("100")).andExpect(status().isBadRequest());
        command(outgoing, "/api/pos/parked", new PosCommands.Park(earlier, "Later", cart(null, line(bottle, "1"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SHIFT_RECOVERY_REQUIRED"))
                .andExpect(
                        jsonPath("$.detail")
                                .value(
                                        "This shift belongs to a different business date. Ask a POS manager to recover it before selling."));
        assertThat(row("SELECT status FROM pos_sessions WHERE id=?", earlier)).containsEntry("status", "OPEN");

        String key = id();
        var first = json(command(manager, path, input, key).andExpect(status().isOk()));
        var replay = json(command(manager, path, input, key).andExpect(status().isOk()));
        assertThat(first).containsEntry("status", "CLOSED");
        assertThat(replay.get("close_entry_id")).isNotNull().isEqualTo(first.get("close_entry_id"));
        command(manager, path, count("90", "Shift left open overnight"), key)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Idempotency key was already used for a different request"));
        command(admin, path, input).andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM pos_session_counts WHERE tenant_id=? AND session_id=?", t.id(), earlier))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND entity_id=? AND action='POS_SESSION_RECOVERED'",
                        t.id(),
                        earlier))
                .isEqualTo(1);
    }

    @Test
    void managementQueuesStayReachableWhileTillsAreOccupiedOrStale() throws Exception {
        var outgoing = createUser(t.id(), "CASHIER");
        String registerId = recoveryRegister(false, outgoing);
        String earlier = earlierShift(registerId, outgoing);

        query(manager, "/api/pos/till?registerId=" + register)
                .andExpect(jsonPath("$.session.id").value(session))
                .andExpect(jsonPath("$.session_is_mine").value(false))
                .andExpect(jsonPath("$.session_stale").value(false));
        var stale = json(query(manager, "/api/pos/sessions?status=stale").andExpect(status().isOk()));
        assertThat(list(stale, "items")).extracting(r -> r.get("id")).containsExactly(earlier);
        assertThat(((Number) ((java.util.Map<?, ?>) stale.get("counts")).get("stale")).intValue())
                .isEqualTo(1);
        query(finance, "/api/pos/sessions?status=stale").andExpect(status().isOk());
        query(manager, "/api/pos/sessions/" + earlier)
                .andExpect(jsonPath("$.can_recover").value(true));
        query(manager, "/api/pos/pickups/monitor").andExpect(status().isOk());
        query(manager, "/api/pos/reports/summary").andExpect(status().isOk());
        query(finance, "/api/pos/reports/summary").andExpect(status().isOk());
    }

    @Test
    void everySessionBoundCommandRefusesAnEarlierDayShiftWhileARecordedSaleReplays() throws Exception {
        lot(bottle, "100", "10", null);
        var one = cart(null, line(bottle, "1"));
        BigDecimal total = quote(cashier, one);
        var completion =
                new PosCommands.Complete(session, one, tenders(cash(total.toPlainString())), total, null, null);
        String saleKey = id();
        var receipt =
                json(command(cashier, "/api/pos/sales", completion, saleKey).andExpect(status().isOk()));
        String voidable = str(sale(sell(one, due -> tenders(cash(due.toPlainString())))), "id");
        String resumable =
                str(ok(cashier, "/api/pos/parked", new PosCommands.Park(session, "Resume later", one)), "id");
        String parked = str(ok(cashier, "/api/pos/parked", new PosCommands.Park(session, "Cancel later", one)), "id");
        String customer = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Pickup Customer','CUSTOMER')",
                customer,
                t.id());
        var booking = new PosCommands.BookPickup(
                session,
                "RESERVATION",
                Store.today().plusDays(1) + "T14:00",
                "Hold for the afternoon",
                bd("0"),
                total,
                cart(customer, line(bottle, "1")));
        String pickup = str(ok(cashier, "/api/pos/pickups", booking), "id");
        String lineId = str(row("SELECT id FROM pos_sale_lines WHERE sale_id=?", voidable), "id");
        backdate(session);

        var replay =
                json(command(cashier, "/api/pos/sales", completion, saleKey).andExpect(status().isOk()));
        assertThat(sale(replay).get("number")).isEqualTo(sale(receipt).get("number"));
        assertThat(sale(replay).get("id")).isEqualTo(sale(receipt).get("id"));

        var refused = List.of(
                command(cashier, "/api/pos/sales", completion),
                command(
                        cashier,
                        "/api/pos/returns",
                        new PosCommands.Return(
                                session,
                                voidable,
                                null,
                                "Customer changed their mind",
                                null,
                                List.of(new PosCommands.ReturnLine(
                                        lineId, null, null, null, bd("1"), null, "ORIGINAL_LOT")),
                                List.of(new PosCommands.Refund(methods.get("CASH"), total, null)))),
                command(
                        cashier,
                        "/api/pos/sales/" + voidable + "/void",
                        new PosCommands.PostVoid(session, "Wrong item", "no-approval")),
                command(cashier, "/api/pos/pickups", booking),
                command(
                        cashier,
                        "/api/pos/pickups/" + pickup + "/cancel",
                        new PosCommands.CancelPickup(session, "Customer cancelled")),
                command(cashier, "/api/pos/parked", new PosCommands.Park(session, "Too late", one)),
                command(
                        cashier,
                        "/api/pos/parked/" + parked + "/cancel",
                        new PosCommands.CancelParked("Customer left")),
                command(cashier, "/api/pos/parked/" + resumable + "/resume", null),
                command(
                        cashier,
                        "/api/pos/voids",
                        new PosCommands.VoidEvent(
                                session, "LINE", "500ml bottle", bd("1"), total, "Customer changed their mind", null)),
                command(
                        cashier,
                        "/api/pos/sessions/" + session + "/cash",
                        new PosCommands.CashMovement("IN", bd("10"), null, "Float top-up", null)));
        for (var result : refused)
            result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SHIFT_RECOVERY_REQUIRED"));
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=? AND session_id=?", t.id(), session))
                .isEqualTo(2);
        assertThat(count(
                        "SELECT COUNT(*) FROM pos_parked_sales WHERE tenant_id=? AND status='PARKED' AND id IN (?,?)",
                        t.id(),
                        resumable,
                        parked))
                .isEqualTo(2);
        assertThat(str(row("SELECT status FROM pos_pickup_orders WHERE id=?", pickup), "status"))
                .isEqualTo("OPEN");
        assertThat(str(row("SELECT status FROM pos_sales WHERE id=?", voidable), "status"))
                .isEqualTo("COMPLETED");
    }

    @Test
    void recoveryIsRefusedOutsideTheWarehouseScopeAndOnACountedShift() throws Exception {
        var outgoing = createUser(t.id(), "CASHIER");
        String registerId = recoveryRegister(true, outgoing);
        String earlier = earlierShift(registerId, outgoing);
        String path = "/api/pos/sessions/" + earlier + "/recover";
        var input = count("100", "Shift left open overnight");

        Actor scoped = createUser(t.id(), "SALES");
        update("UPDATE users SET warehouse_scoped=true WHERE tenant_id=? AND id=?", t.id(), scoped.id());
        update(
                "INSERT INTO user_warehouse_grants(tenant_id,user_id,warehouse_id) VALUES(?,?,?)",
                t.id(),
                scoped.id(),
                t.rawWarehouse());
        command(scoped, path, input).andExpect(status().isForbidden());
        assertThatThrownBy(() -> sessionService.recover(scoped, earlier, input, id()))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));

        command(manager, path, input)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVIEW"));
        command(admin, path, input)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Session BACK-S00001 is already counted"));
        query(admin, "/api/pos/sessions/" + earlier)
                .andExpect(jsonPath("$.can_recover").value(false));
        ok(admin, "/api/pos/sessions/" + earlier + "/review", new PosCommands.ReviewSession("Counted again", null));
        command(admin, path, input).andExpect(status().isConflict());
    }

    @Test
    void theShiftsOwnCashierNeverRecoversOrReviewsIt() throws Exception {
        String registerId = str(ok(manager, "/api/pos/registers", registerCommand("R6", "R6", false)), "id");
        String own = earlierShift(registerId, manager);
        String path = "/api/pos/sessions/" + own;

        command(manager, path + "/recover", count("50", "My own shift left open"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Another manager must recover your own shift"));
        query(manager, path)
                .andExpect(jsonPath("$.can_recover").value(false))
                .andExpect(jsonPath("$.blind").value(true))
                .andExpect(jsonPath("$.stale").value(true));
        // The counting manager sees no expected amount before submitting: the recovery count is blind.
        var before = json(query(admin, path).andExpect(status().isOk()));
        assertThat(before).containsEntry("can_recover", true).containsEntry("blind", true);
        assertThat(before).doesNotContainKey("expected_cash").doesNotContainKey("methods");
        assertThat(((java.util.Map<?, ?>) before.get("session")).containsKey("expected_cash"))
                .isFalse();

        var counted = json(command(admin, path + "/recover", count("700", "Counted for the manager"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVIEW")));
        assertThat(dec(counted.get("expected_cash"))).isEqualByComparingTo("100");
        assertThat(dec(counted.get("variance"))).isEqualByComparingTo("600");
        command(manager, path + "/review", new PosCommands.ReviewSession("Approving my own", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Another manager must review this shift"));
        query(manager, path).andExpect(jsonPath("$.can_review").value(false));
        ok(admin, path + "/review", new PosCommands.ReviewSession("Shortage explained", null));
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND entity_id=? AND action='POS_SESSION_RECOVERY_REVIEW' AND detail LIKE 'Shift of SALES from %'",
                        t.id(), own))
                .isEqualTo(1);

        // The rule holds on a same-day count too, whatever the register's second-person setting.
        String today = open(manager, registerId);
        command(manager, "/api/pos/sessions/" + today + "/close", cashCount("1"))
                .andExpect(jsonPath("$.status").value("REVIEW"));
        command(manager, "/api/pos/sessions/" + today + "/review", new PosCommands.ReviewSession("Mine", null))
                .andExpect(status().isConflict());
        ok(admin, "/api/pos/sessions/" + today + "/review", new PosCommands.ReviewSession("Checked", null));
        trialBalanceBalances();
    }

    @Test
    void aHandoverLinksTheLatestCountedShiftOfAnotherCashier() throws Exception {
        var first = createUser(t.id(), "CASHIER");
        var second = createUser(t.id(), "CASHIER");
        String registerId = str(ok(manager, "/api/pos/registers", registerCommand("R5", "R5", false)), "id");
        ok(
                manager,
                "/api/pos/registers/" + registerId + "/cashiers",
                new PosCommands.Cashiers(List.of(first.id(), second.id())));
        var open = new PosCommands.OpenSession(registerId, bd("100"), null);

        String a = str(ok(first, "/api/pos/sessions", open), "id");
        assertThat(row("SELECT handover_from_session_id FROM pos_sessions WHERE id=?", a))
                .containsEntry("handover_from_session_id", null);
        command(first, "/api/pos/sessions/" + a + "/close", cashCount("700"))
                .andExpect(jsonPath("$.status").value("REVIEW"));

        String b = str(ok(second, "/api/pos/sessions", open), "id");
        query(second, "/api/pos/sessions/" + b)
                .andExpect(jsonPath("$.session.handover_from_number").value("R5-S00001"));
        command(second, "/api/pos/sessions/" + b + "/close", cashCount("100"))
                .andExpect(jsonPath("$.status").value("CLOSED"));

        String c = str(ok(second, "/api/pos/sessions", open), "id");
        assertThat(row("SELECT handover_from_session_id FROM pos_sessions WHERE id=?", c))
                .containsEntry("handover_from_session_id", null);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_SESSION_OPENED' AND detail LIKE '%after shift R5-S00001'",
                        (Object) t.id()))
                .isEqualTo(1);
    }

    private void backdate(String sessionId) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            update("SET LOCAL session_replication_role = replica");
            update(
                    "UPDATE pos_sessions SET business_date=business_date-1 WHERE tenant_id=? AND id=?",
                    t.id(),
                    sessionId);
        });
    }

    private PosCommands.CloseSession cashCount(String amount) {
        return count(amount, (String) null);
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
        return earlierShift(registerId, outgoing, 100);
    }

    private String earlierShift(String registerId, Actor outgoing, int openingFloat) {
        String older = id();
        String code = str(row("SELECT code FROM pos_registers WHERE id=?", registerId), "code");
        update("UPDATE pos_registers SET last_session_no=1 WHERE id=?", registerId);
        update(
                """
                INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,business_date,opening_float)
                VALUES(?,?,?,?,?,?,?)
                """,
                older,
                t.id(),
                code + "-S00001",
                registerId,
                outgoing.id(),
                Store.today().minusDays(1),
                openingFloat);
        return older;
    }
}
