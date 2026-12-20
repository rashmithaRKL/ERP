package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import lk.dexlanka.erp.platform.Actor;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MB-10e (V103) receipt recovery: a printer failure (an offline printer, a cancelled print dialog, a tab closed after
 * the sale posted) never repeats, cancels or voids the posted sale. Printing is a separate, audited step on the sale's
 * original receipt; the till recovers an unprinted receipt from {@code GET /pos/till}.
 */
class PosReceiptRecoveryTest extends PosTestSupport {
    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void aPrinterFailureNeverRepeatsOrCancelsThePostedSale() throws Exception {
        String lot = lot(bottle, "100", "12", null);
        var cart = cart(null, line(bottle, "3"));
        BigDecimal total = quote(cashier, cart);
        var completion = new PosCommands.Complete(session, cart, tenders(cash("100")), total, null, null);
        String saleKey = id();
        var sale = sale(
                json(command(cashier, "/api/pos/sales", completion, saleKey).andExpect(status().isOk())));
        String saleId = str(sale, "id");
        String number = str(sale, "number");
        assertThat(sale).containsEntry("receipt_status", "PENDING").containsEntry("print_attempts", 0);
        long entries = count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", t.id());
        long taxLines = count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", t.id());

        // Reload: the till recovers the receipt that was never printed.
        assertThat(unprinted(cashier)).containsEntry("id", saleId).containsEntry("print_attempts", 0);
        assertThat(till(cashier).get("unprinted_receipts")).isEqualTo(1);

        // The first print is the original, recorded on the sale only.
        var first = print(cashier, saleId, "PRINT", null);
        assertThat(first).containsEntry("copy", false).containsEntry("print_attempt", 1);
        assertThat(sale(first)).containsEntry("receipt_status", "PENDING").containsEntry("print_attempts", 1);
        assertThat(audits("POS_RECEIPT_PRINT_RETRIED")).isZero();

        // Nothing came out of the printer: the retry is attempt 2 (printed REPRINT) and audited.
        var retry = print(cashier, saleId, "PRINT", null);
        assertThat(retry).containsEntry("copy", false).containsEntry("print_attempt", 2);
        assertThat(audits("POS_RECEIPT_PRINT_RETRIED")).isEqualTo(1);
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='POS_RECEIPT_PRINT_RETRIED'",
                                t.id()),
                        "detail"))
                .contains("attempt 2");

        // The tab closed before the answer arrived: resending the completion with its key replays the same receipt.
        var replay = sale(
                json(command(cashier, "/api/pos/sales", completion, saleKey).andExpect(status().isOk())));
        assertThat(replay).containsEntry("id", saleId).containsEntry("number", number);
        assertThat(unprinted(cashier)).containsEntry("id", saleId).containsEntry("print_attempts", 2);

        // Exactly one sale: one receipt number, one tender, one issue of stock, no new posting from printing.
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
        assertThat(count("SELECT last_receipt_no FROM pos_registers WHERE id=?", register))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM pos_sale_tenders WHERE tenant_id=? AND sale_id=?", t.id(), saleId))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=?", t.id()))
                .isEqualTo(entries);
        assertThat(count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", t.id()))
                .isEqualTo(taxLines);
        assertThat(onHand(lot)).isEqualByComparingTo("97");

        // It printed: confirmed, the till has nothing left to recover, and every later print is a copy.
        var printed = print(cashier, saleId, "PRINTED", null);
        assertThat(printed).doesNotContainKey("print_attempt");
        assertThat(sale(printed))
                .containsEntry("receipt_status", "PRINTED")
                .containsEntry("print_attempts", 2)
                .containsEntry("receipt_resolved_by", cashier.id());
        assertThat(sale(printed).get("receipt_resolved_at")).isNotNull();
        assertThat(till(cashier)).containsEntry("unprinted_receipt", null).containsEntry("unprinted_receipts", 0);
        printCommand(cashier, saleId, "PRINT", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECEIPT_RESOLVED"))
                .andExpect(jsonPath("$.receipt_status").value("PRINTED"))
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("Print a copy instead")));
        var copy = ok(cashier, "/api/pos/sales/" + saleId + "/reprint", new PosCommands.Reprint("Customer asked"));
        assertThat(copy).containsEntry("copy", true);
        assertThat(sale(copy)).containsEntry("print_count", 2).containsEntry("receipt_status", "PRINTED");
        assertThat(audits("POS_RECEIPT_REPRINTED")).isEqualTo(1);

        assertThat(row("SELECT status,total_amount,print_attempts FROM pos_sales WHERE id=?", saleId))
                .containsEntry("status", "COMPLETED")
                .containsEntry("print_attempts", 2);
        assertThat(count("SELECT COUNT(*) FROM pos_returns WHERE tenant_id=?", t.id()))
                .isZero();
        trialBalanceBalances();
    }

    @Test
    void printStepsReplayTheirKeyAndRefuseOutOfOrderOrInvalidRequests() throws Exception {
        lot(bottle, "100", "12", null);
        String saleId = str(sale(sell(cart(null, line(bottle, "1")), due -> tenders(cash("50")))), "id");

        printCommand(cashier, saleId, "PRINTED", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("before confirming it")));
        printCommand(cashier, saleId, "VOID", null).andExpect(status().isBadRequest());
        printCommand(cashier, saleId, "NO_RECEIPT", "x".repeat(201)).andExpect(status().isBadRequest());

        // A double click or a resend with the same key counts the attempt once.
        String key = id();
        var once = json(command(
                        cashier,
                        "/api/pos/sales/" + saleId + "/print",
                        new PosCommands.ReceiptPrint("PRINT", null),
                        key)
                .andExpect(status().isOk()));
        var again = json(command(
                        cashier,
                        "/api/pos/sales/" + saleId + "/print",
                        new PosCommands.ReceiptPrint("PRINT", null),
                        key)
                .andExpect(status().isOk()));
        assertThat(again).isEqualTo(once);
        assertThat(count("SELECT print_attempts FROM pos_sales WHERE id=?", saleId))
                .isEqualTo(1);
        command(cashier, "/api/pos/sales/" + saleId + "/print", new PosCommands.ReceiptPrint("PRINTED", null), key)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("different request")));

        // A printer problem closed without a receipt is audited with the reason; then the original is closed.
        var closed = print(cashier, saleId, "NO_RECEIPT", " Printer out of paper ");
        assertThat(sale(closed))
                .containsEntry("receipt_status", "NOT_PRINTED")
                .containsEntry("receipt_resolved_by", cashier.id());
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='POS_RECEIPT_NOT_PRINTED'",
                                t.id()),
                        "detail"))
                .isEqualTo("Closed without a receipt after 1 print attempt · Printer out of paper");
        for (String action : List.of("PRINT", "PRINTED", "NO_RECEIPT"))
            printCommand(cashier, saleId, action, null)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("RECEIPT_RESOLVED"))
                    .andExpect(jsonPath("$.receipt_status").value("NOT_PRINTED"));
        assertThat(ok(cashier, "/api/pos/sales/" + saleId + "/reprint", new PosCommands.Reprint(null)))
                .containsEntry("copy", true);

        // A customer who wants no receipt: closed on the sale, no audit event.
        String declined = str(sale(sell(cart(null, line(bottle, "1")), due -> tenders(cash("50")))), "id");
        assertThat(sale(print(cashier, declined, "NO_RECEIPT", null)))
                .containsEntry("receipt_status", "NOT_PRINTED")
                .containsEntry("print_attempts", 0);
        assertThat(audits("POS_RECEIPT_NOT_PRINTED")).isEqualTo(1);
        assertThat(till(cashier)).containsEntry("unprinted_receipt", null);
    }

    @Test
    void onlyTheReceiptsReadersPrintAndTheTillRecoversTheLatestOneOfTheOwnSession() throws Exception {
        lot(bottle, "100", "12", null);
        String older = str(sale(sell(cart(null, line(bottle, "1")), due -> tenders(cash("50")))), "id");
        String latest = str(sale(sell(cart(null, line(bottle, "2")), due -> tenders(cash("100")))), "id");
        assertThat(unprinted(cashier)).containsEntry("id", latest);
        assertThat(till(cashier).get("unprinted_receipts")).isEqualTo(2);
        // A manager at the register sees the cashier's session, not the cashier's receipts to recover.
        assertThat(till(manager)).containsEntry("session_is_mine", false).containsEntry("unprinted_receipt", null);

        var other = createUser(t.id(), "CASHIER");
        ok(
                manager,
                "/api/pos/registers/" + register + "/cashiers",
                new PosCommands.Cashiers(List.of(cashier.id(), manager.id(), other.id())));
        printCommand(other, latest, "PRINT", null).andExpect(status().isNotFound());
        printCommand(finance, latest, "PRINT", null).andExpect(status().isForbidden());
        assertThat(count("SELECT print_attempts FROM pos_sales WHERE id=?", latest))
                .isZero();

        // A manager helping at the till may print and confirm.
        print(manager, latest, "PRINT", null);
        assertThat(sale(print(manager, latest, "PRINTED", null))).containsEntry("receipt_resolved_by", manager.id());
        assertThat(unprinted(cashier)).containsEntry("id", older);
        assertThat(till(cashier).get("unprinted_receipts")).isEqualTo(1);
    }

    @Test
    void twoDevicesCannotResolveOneReceiptTwice() throws Exception {
        lot(bottle, "100", "12", null);
        String saleId = str(sale(sell(cart(null, line(bottle, "1")), due -> tenders(cash("50")))), "id");
        print(cashier, saleId, "PRINT", null);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var confirmed = pool.submit(() -> {
                start.await();
                return printCommand(cashier, saleId, "PRINTED", null);
            });
            var declined = pool.submit(() -> {
                start.await();
                return printCommand(manager, saleId, "NO_RECEIPT", "Printer offline");
            });
            start.countDown();
            var printed = confirmed.get(30, TimeUnit.SECONDS);
            var closed = declined.get(30, TimeUnit.SECONDS);
            boolean didPrint = printed.andReturn().getResponse().getStatus() == 200;
            String outcome = didPrint ? "PRINTED" : "NOT_PRINTED";
            (didPrint ? printed : closed).andExpect(status().isOk());
            (didPrint ? closed : printed)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.code").value("RECEIPT_RESOLVED"))
                    .andExpect(jsonPath("$.receipt_status").value(outcome));
            assertThat(row(
                            "SELECT receipt_status,receipt_resolved_by,print_attempts FROM pos_sales WHERE id=?",
                            saleId))
                    .containsEntry("receipt_status", outcome)
                    .containsEntry("receipt_resolved_by", didPrint ? cashier.id() : manager.id())
                    .containsEntry("print_attempts", 1);
            assertThat(audits("POS_RECEIPT_NOT_PRINTED")).isEqualTo(didPrint ? 0 : 1);
        }
        assertThat(till(cashier)).containsEntry("unprinted_receipts", 0);
    }

    @Test
    void allReplaysCheckRegisterAccessAndOnlyTheOriginalActorReplaysPaymentOrPrintStatus() throws Exception {
        lot(bottle, "100", "12", null);
        var cart = cart(null, line(bottle, "1"));
        var completion = new PosCommands.Complete(session, cart, tenders(cash("50")), quote(cashier, cart), null, null);
        String saleKey = id();
        var receipt =
                json(command(cashier, "/api/pos/sales", completion, saleKey).andExpect(status().isOk()));
        String saleId = str(sale(receipt), "id");
        String path = "/api/pos/sales/" + saleId;
        var print = new PosCommands.ReceiptPrint("PRINT", null);
        var copy = new PosCommands.Reprint("Customer copy");
        String printKey = id();
        String copyKey = id();
        command(cashier, path + "/print", print, printKey).andExpect(status().isOk());
        command(cashier, path + "/reprint", copy, copyKey).andExpect(status().isOk());
        // Copy requests keep the V84 key format across an upgrade.
        assertThat(row("SELECT action FROM idempotency_keys WHERE tenant_id=? AND request_key=?", t.id(), copyKey))
                .containsEntry("action", "pos-reprint:" + saleId);
        command(cashier, path + "/reprint", copy, copyKey).andExpect(status().isOk());

        // Managers have receipt access, but may not replay someone else's payment or print action.
        command(manager, "/api/pos/sales", completion, saleKey).andExpect(status().isConflict());
        command(manager, path + "/print", print, printKey).andExpect(status().isConflict());
        BigDecimal expected = dec(get(manager, "/api/pos/sessions/" + session).get("expected_cash"));
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(
                        List.of(new PosCommands.Count(methods.get("CASH"), expected, null)), null, null));
        // The cashier can still confirm a lost payment response after counting, until their assignment ends.
        assertThat(json(command(cashier, "/api/pos/sales", completion, saleKey).andExpect(status().isOk())))
                .isEqualTo(receipt);
        ok(manager, "/api/pos/registers/" + register + "/cashiers", new PosCommands.Cashiers(List.of(manager.id())));
        command(cashier, "/api/pos/sales", completion, saleKey).andExpect(status().isNotFound());
        command(cashier, path + "/print", print, printKey).andExpect(status().isNotFound());
        command(cashier, path + "/reprint", copy, copyKey).andExpect(status().isNotFound());
        assertThat(row("SELECT print_count,print_attempts FROM pos_sales WHERE id=?", saleId))
                .containsEntry("print_count", 2)
                .containsEntry("print_attempts", 1);
        assertThat(audits("POS_RECEIPT_REPRINTED")).isEqualTo(1);
    }

    @Test
    void anEarlierDayShiftStillPrintsWhileSellingWaitsForRecovery() throws Exception {
        lot(bottle, "100", "12", null);
        String saleId = str(sale(sell(cart(null, line(bottle, "1")), due -> tenders(cash("50")))), "id");
        backdate(session);

        var till = till(cashier);
        assertThat(till).containsEntry("session_stale", true);
        assertThat(unprinted(cashier)).containsEntry("id", saleId);
        var next = cart(null, line(bottle, "1"));
        BigDecimal total = quote(cashier, next);
        command(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(session, next, tenders(cash("50")), total, null, null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("SHIFT_RECOVERY_REQUIRED"));

        assertThat(print(cashier, saleId, "PRINT", null)).containsEntry("print_attempt", 1);
        assertThat(sale(print(cashier, saleId, "PRINTED", null))).containsEntry("receipt_status", "PRINTED");
        assertThat(count("SELECT COUNT(*) FROM pos_sales WHERE tenant_id=?", t.id()))
                .isEqualTo(1);
    }

    @Test
    void aCountedShiftOrAVoidedSalePrintsCopiesOnly() throws Exception {
        lot(bottle, "100", "12", null);
        var voided = sale(sell(cart(null, line(bottle, "2")), due -> tenders(cash("100"))));
        assertThat(dec(voided.get("total_amount"))).isEqualByComparingTo("60.00");
        String approval = grant("VOID_SALE", str(voided, "number"), bd("60.00"));
        ok(
                cashier,
                "/api/pos/sales/" + voided.get("id") + "/void",
                new PosCommands.PostVoid(session, "Wrong items", approval));
        assertThat(till(cashier)).containsEntry("unprinted_receipt", null);
        printCommand(cashier, str(voided, "id"), "PRINT", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECEIPT_RESOLVED"))
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("was voided")));
        assertThatThrownBy(() -> update("UPDATE pos_sales SET print_attempts=1 WHERE id=?", voided.get("id")))
                .hasMessageContaining("is voided");
        assertThat(ok(cashier, "/api/pos/sales/" + voided.get("id") + "/reprint", new PosCommands.Reprint(null)))
                .containsEntry("copy", true);

        String counted = str(sale(sell(cart(null, line(bottle, "1")), due -> tenders(cash("50")))), "id");
        BigDecimal expected = dec(get(manager, "/api/pos/sessions/" + session).get("expected_cash"));
        ok(
                cashier,
                "/api/pos/sessions/" + session + "/close",
                new PosCommands.CloseSession(
                        List.of(new PosCommands.Count(methods.get("CASH"), expected, null)), null, null));
        printCommand(cashier, counted, "PRINT", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("is counted")));
        assertThat(row("SELECT receipt_status,print_attempts FROM pos_sales WHERE id=?", counted))
                .containsEntry("receipt_status", "PENDING")
                .containsEntry("print_attempts", 0);
        assertThat(ok(cashier, "/api/pos/sales/" + counted + "/reprint", new PosCommands.Reprint(null)))
                .containsEntry("copy", true);
    }

    @Test
    void theDatabaseMovesThePrintStatusForwardOnlyAndOlderSalesStayUntracked() throws Exception {
        lot(bottle, "100", "12", null);
        String saleId = str(sale(sell(cart(null, line(bottle, "1")), due -> tenders(cash("50")))), "id");
        assertThatThrownBy(() -> update("UPDATE pos_sales SET receipt_status='NOT_PRINTED' WHERE id=?", saleId))
                .hasMessageContaining("pos_sales_receipt_resolved_check");
        assertThatThrownBy(() -> update(
                        "UPDATE pos_sales SET receipt_status='PRINTED',receipt_resolved_at=now(),receipt_resolved_by=? WHERE id=?",
                        cashier.id(),
                        saleId))
                .hasMessageContaining("pos_sales_receipt_printed_check");
        var outsider = createUser(createTenant().id(), "CASHIER");
        assertThatThrownBy(() -> update(
                        "UPDATE pos_sales SET receipt_status='NOT_PRINTED',receipt_resolved_at=now(),receipt_resolved_by=? WHERE id=?",
                        outsider.id(),
                        saleId))
                .hasMessageContaining("pos_sales_receipt_resolver_fk");
        assertThatThrownBy(() -> update("UPDATE pos_sales SET print_attempts=2 WHERE id=?", saleId))
                .hasMessageContaining("counts print attempts upward");
        assertThatThrownBy(() -> update(
                        "UPDATE pos_sales SET print_attempts=1,receipt_status='PRINTED',receipt_resolved_at=now(),receipt_resolved_by=? WHERE id=?",
                        cashier.id(),
                        saleId))
                .hasMessageContaining("counts print attempts upward");
        update("UPDATE pos_sales SET print_attempts=1 WHERE id=?", saleId);
        assertThatThrownBy(() -> update("UPDATE pos_sales SET print_attempts=0 WHERE id=?", saleId))
                .hasMessageContaining("counts print attempts upward");
        assertThatThrownBy(() -> update("UPDATE pos_sales SET receipt_status=NULL WHERE id=?", saleId))
                .hasMessageContaining("keeps its print status");
        print(cashier, saleId, "PRINTED", null);
        assertThatThrownBy(() -> update(
                        "UPDATE pos_sales SET receipt_status='PENDING',receipt_resolved_at=NULL,receipt_resolved_by=NULL WHERE id=?",
                        saleId))
                .hasMessageContaining("keeps its print status");
        assertThatThrownBy(() -> update("UPDATE pos_sales SET print_attempts=2 WHERE id=?", saleId))
                .hasMessageContaining("counts print attempts upward");
        assertThatThrownBy(() -> update(
                        "UPDATE pos_sales SET receipt_resolved_at=receipt_resolved_at-interval '1 hour' WHERE id=?",
                        saleId))
                .hasMessageContaining("keeps when and by whom");
        assertThatThrownBy(() -> update("UPDATE pos_sales SET total_amount=0 WHERE id=?", saleId))
                .hasMessageContaining("is completed");

        // A sale posted before V103 (no print status) is never recovered by the till and prints copies only.
        String legacy = str(sale(sell(cart(null, line(bottle, "1")), due -> tenders(cash("50")))), "id");
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            update("SET LOCAL session_replication_role = replica");
            update("UPDATE pos_sales SET receipt_status=NULL WHERE id=?", legacy);
        });
        assertThat(till(cashier)).containsEntry("unprinted_receipt", null);
        printCommand(cashier, legacy, "PRINT", null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECEIPT_RESOLVED"))
                .andExpect(jsonPath("$.receipt_status").doesNotExist());
        assertThat(ok(cashier, "/api/pos/sales/" + legacy + "/reprint", new PosCommands.Reprint(null)))
                .containsEntry("copy", true);
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> print(Actor a, String saleId, String action, String reason) throws Exception {
        return json(printCommand(a, saleId, action, reason).andExpect(status().isOk()));
    }

    private ResultActions printCommand(Actor a, String saleId, String action, String reason) throws Exception {
        return command(a, "/api/pos/sales/" + saleId + "/print", new PosCommands.ReceiptPrint(action, reason));
    }

    private Map<String, Object> till(Actor a) throws Exception {
        return get(a, "/api/pos/till?registerId=" + register);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> unprinted(Actor a) throws Exception {
        var receipt = (Map<String, Object>) till(a).get("unprinted_receipt");
        assertThat(receipt).as("unprinted_receipt").isNotNull();
        return receipt;
    }

    private long audits(String action) {
        return count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action=?", t.id(), action);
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
}
