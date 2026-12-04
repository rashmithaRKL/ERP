package lk.dexlanka.erp.dunning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/**
 * V47 dunning runs: level selection on the boundary days and minimum amounts, the default levels and the levels editor,
 * exclusions (block, dispute), an idempotent issue with append-only history, the per-invoice level advance and the
 * re-evaluation after payments and reversals.
 */
class DunningRunTest extends DunningFixture {

    @Test
    void newTenantsStartWithTheDefaultLevels() throws Exception {
        var levels = list(json(query(salesRep, "/api/dunning/levels").andExpect(status().isOk())), "items");
        assertThat(levels)
                .extracting(l -> l.get("name") + ":" + l.get("days_overdue") + ":" + l.get("place_hold"))
                .containsExactly("Friendly reminder:7:false", "Second notice:21:false", "Final notice:45:true");
        assertThat(levels)
                .allSatisfy(l -> assertThat(DunningRules.unknownPlaceholders(String.valueOf(l.get("body"))))
                        .isEmpty());
    }

    @Test
    void levelSelectionOnBoundaryDaysAndMinimumAmounts() {
        testLevels();
        var byDays = new HashMap<Integer, String>();
        for (int days : new int[] {6, 7, 20, 21, 44, 45}) {
            String c = customer("Customer " + days);
            byDays.put(days, c);
            overdue(c, days, "5000"); // 5,900.00 with VAT: above every minimum
        }
        // Minimum amounts: 118.00 meets the 100 minimum of Reminder, 99 + VAT (116.82) at 21 days is below Second's
        // 1,000 but Reminder is new, 1,180.00 at 45 days is below Final's 5,000 so Second is proposed.
        String exact = customer("Exactly the minimum");
        overdue(exact, 8, "84.75"); // 100.005 -> 100.01 with VAT: just above 100
        String small = customer("Below every minimum");
        overdue(small, 30, "50"); // 59.00
        String mid = customer("Below Final");
        overdue(mid, 50, "1000"); // 1,180.00

        var proposed = proposed(today);
        var levelOf = new HashMap<String, Integer>();
        for (var p : proposed) levelOf.put(String.valueOf(p.get("customer_id")), number(p.get("level_no")));
        assertThat(levelOf).doesNotContainKey(byDays.get(6));
        assertThat(levelOf.get(byDays.get(7))).isEqualTo(1);
        assertThat(levelOf.get(byDays.get(20))).isEqualTo(1);
        assertThat(levelOf.get(byDays.get(21))).isEqualTo(2);
        assertThat(levelOf.get(byDays.get(44))).isEqualTo(2);
        assertThat(levelOf.get(byDays.get(45))).isEqualTo(3);
        assertThat(levelOf.get(exact)).isEqualTo(1);
        assertThat(levelOf.get(mid)).isEqualTo(2);
        assertThat(levelOf).doesNotContainKey(small);
        assertThat(heldBack(small)).containsEntry("reason", "BELOW_MINIMUM");
        // The 6-day invoice is not a candidate at all (not even held back).
        assertThat(heldBack(byDays.get(6))).isNull();

        // A minimum equal to the amount is enough: raise Reminder's minimum to exactly 59.00.
        dunning.saveLevels(
                finance,
                new DunningCommands.Levels(List.of(
                        level("Reminder", 7, "59", false),
                        level("Second", 21, "1000", false),
                        level("Final", 45, "5000", true))),
                id());
        assertThat(proposal(small)).containsEntry("level_no", 1);
        // As of an earlier date the overdue days are counted to that date: the 45-day invoice was 21 days overdue.
        var earlier = proposed(today.minusDays(24)).stream()
                .filter(p -> byDays.get(45).equals(p.get("customer_id")))
                .findFirst()
                .orElseThrow();
        assertThat(earlier).containsEntry("level_no", 2);
        assertThatThrownBy(() -> query.preview(finance, today.plusDays(1).toString()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("future");
    }

    @Test
    void theLevelsEditorValidatesAndKeepsHistoryLinked() throws Exception {
        var before = list(query.levels(finance), "items");
        String keptId = String.valueOf(before.getFirst().get("id"));
        // Days must increase with the level number, names must differ, placeholders must be known.
        var unordered = new DunningCommands.Levels(List.of(level("A", 10, "0", false), level("B", 10, "0", false)));
        command(finance, "/api/dunning/levels", unordered)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("more days overdue")));
        var unknown = new DunningCommands.Levels(List.of(new DunningCommands.Level(
                null, "A", 5, bd("0"), "Hello {{customer}}", "Pay {{total}} plus {{interest}}", false)));
        command(finance, "/api/dunning/levels", unknown)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("{{interest}}")));
        command(salesRep, "/api/dunning/levels", new DunningCommands.Levels(List.of(level("A", 5, "0", false))))
                .andExpect(status().isForbidden());

        // Keep the first level (renamed, now level 2) and add a new first level; the others are deactivated.
        var kept =
                new DunningCommands.Level(keptId, "Polite reminder", 14, bd("250"), "Subject", "{{invoices}}", false);
        command(
                        finance,
                        "/api/dunning/levels",
                        new DunningCommands.Levels(List.of(level("Courtesy", 3, "0", false), kept)))
                .andExpect(status().isOk());
        var after = list(query.levels(finance), "items");
        assertThat(after)
                .extracting(l -> l.get("level_no") + ":" + l.get("name") + ":" + l.get("days_overdue"))
                .containsExactly("1:Courtesy:3", "2:Polite reminder:14");
        assertThat(after.get(1)).containsEntry("id", keptId);
        assertThat(count("SELECT COUNT(*) FROM dunning_levels WHERE tenant_id=? AND NOT active", t))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='DUNNING_LEVELS_UPDATED'", t))
                .isEqualTo(1);
        assertThatThrownBy(() -> update("DELETE FROM dunning_levels WHERE tenant_id=?", t))
                .hasMessageContaining("deactivate it instead");
    }

    @Test
    void blockedCustomersAndDisputedInvoicesAreLeftOut() throws Exception {
        testLevels();
        String blocked = customer("Blocked customer");
        overdue(blocked, 30, "5000");
        String disputed = customer("Disputed customer");
        String disputedInvoice = overdue(disputed, 30, "5000");
        String other = overdue(disputed, 10, "5000");

        var block = json(command(
                        finance,
                        "/api/dunning/blocks",
                        new DunningCommands.Block(blocked, "Payment plan agreed by phone", today.toString()))
                .andExpect(status().isOk()));
        command(finance, "/api/dunning/blocks", new DunningCommands.Block(blocked, "Second block", today.toString()))
                .andExpect(status().isConflict());
        command(
                        finance,
                        "/api/dunning/blocks",
                        new DunningCommands.Block(
                                blocked, "Past block", today.minusDays(1).toString()))
                .andExpect(status().isConflict());
        command(finance, "/api/dunning/disputes", new DunningCommands.Dispute(disputedInvoice, "Wrong price charged"))
                .andExpect(status().isOk());
        command(finance, "/api/dunning/disputes", new DunningCommands.Dispute(disputedInvoice, "Again in dispute"))
                .andExpect(status().isConflict());

        assertThat(proposal(blocked)).isNull();
        assertThat(heldBack(blocked)).containsEntry("reason", "BLOCKED");
        // The disputed invoice is listed apart; the customer is proposed only for the other one (Reminder, 10 days).
        var preview = query.preview(finance, today.toString());
        assertThat(list(preview, "disputed"))
                .extracting(d -> d.get("invoice_id"))
                .containsExactly(disputedInvoice);
        var p = proposal(disputed);
        assertThat(p).containsEntry("level_no", 1);
        assertThat(list(p, "invoices")).extracting(i -> i.get("invoice_id")).containsExactly(other);
        // Issuing to a blocked customer is refused; nothing is written.
        assertThatThrownBy(() -> issue(finance, today, blocked))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("not due for a dunning letter");
        assertThat(count("SELECT COUNT(*) FROM dunning_runs WHERE tenant_id=?", t))
                .isZero();

        // Ending the block and resolving the dispute bring both back in the next preview.
        command(
                        finance,
                        "/api/dunning/blocks/" + block.get("id") + "/end",
                        new DunningCommands.Reason("Plan cancelled by the customer"))
                .andExpect(status().isOk());
        String dispute = String.valueOf(
                row("SELECT id FROM dunning_disputes WHERE tenant_id=?", t).get("id"));
        command(
                        finance,
                        "/api/dunning/disputes/" + dispute + "/resolve",
                        new DunningCommands.Reason("Price confirmed with the customer"))
                .andExpect(status().isOk());
        command(finance, "/api/dunning/disputes/" + dispute + "/resolve", new DunningCommands.Reason("Twice over"))
                .andExpect(status().isConflict());
        assertThat(proposal(blocked)).containsEntry("level_no", 2);
        assertThat(list(proposal(disputed), "invoices")).hasSize(2);
        assertThat(list(json(query(salesRep, "/api/dunning/blocks?status=all")), "items"))
                .singleElement()
                .satisfies(b -> assertThat(b).containsEntry("active", false));
        assertThat(list(json(query(salesRep, "/api/dunning/disputes")), "items"))
                .isEmpty();
        assertThat(rows(
                        "SELECT action FROM audit_events WHERE tenant_id=? AND action LIKE 'DUNNING_%' ORDER BY created_at",
                        t))
                .extracting(r -> r.get("action"))
                .contains(
                        "DUNNING_BLOCK_ADDED",
                        "DUNNING_BLOCK_ENDED",
                        "DUNNING_DISPUTE_OPENED",
                        "DUNNING_DISPUTE_RESOLVED");
        // Closed rows are frozen; nothing is ever deleted.
        assertThatThrownBy(() -> update("UPDATE dunning_blocks SET reason='changed later' WHERE tenant_id=?", t))
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> update("DELETE FROM dunning_disputes WHERE tenant_id=?", t))
                .hasMessageContaining("cannot be deleted");
    }

    @Test
    void issuingIsIdempotentAppendOnlyAndAdvancesTheInvoiceLevel() throws Exception {
        testLevels();
        String c = customer("Advancing customer");
        String invoice = overdue(c, 50, "5000");
        var body = new DunningCommands.Issue(today.minusDays(20).toString(), List.of(c), "First run");
        // 30 days overdue as of the earlier date: Second.
        var first =
                json(command(finance, "/api/dunning/runs", body, "issue-key-1").andExpect(status().isOk()));
        assertThat(first).containsEntry("letter_count", 1).containsEntry("holds_placed", 0);
        var replay =
                json(command(finance, "/api/dunning/runs", body, "issue-key-1").andExpect(status().isOk()));
        assertThat(replay.get("id")).isEqualTo(first.get("id"));
        command(
                        finance,
                        "/api/dunning/runs",
                        new DunningCommands.Issue(today.toString(), List.of(c), "First run"),
                        "issue-key-1")
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM dunning_runs WHERE tenant_id=?", t))
                .isEqualTo(1);
        assertThat(number(
                        row("SELECT level_no FROM dunning_letter_lines WHERE tenant_id=? AND invoice_id=?", t, invoice)
                                .get("level_no")))
                .isEqualTo(2);
        // Nothing new as of that date: issuing again is refused.
        command(
                        finance,
                        "/api/dunning/runs",
                        new DunningCommands.Issue(today.minusDays(20).toString(), List.of(c), null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("refresh the preview")));

        // Today it is 50 days overdue: Final is new for the invoice (previous level 2).
        var p = proposal(c);
        assertThat(p).containsEntry("level_no", 3).containsEntry("previous_level_no", 2);
        issue(finance, today, c);
        assertThat(rows(
                        "SELECT level_no FROM dunning_letter_lines WHERE tenant_id=? AND invoice_id=? ORDER BY level_no",
                        t,
                        invoice))
                .extracting(r -> number(r.get("level_no")))
                .containsExactly(2, 3);
        assertThat(heldBack(c)).containsEntry("reason", "UP_TO_DATE");

        // The history is append-only.
        assertThatThrownBy(() -> update("UPDATE dunning_letters SET total_amount=1 WHERE tenant_id=?", t))
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> update("DELETE FROM dunning_letter_lines WHERE tenant_id=?", t))
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> update("DELETE FROM dunning_runs WHERE tenant_id=?", t))
                .hasMessageContaining("immutable");
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='DUNNING_RUN_ISSUED'", t))
                .isEqualTo(2);
        // Runs list (keyset) newest first.
        var page = json(query(salesRep, "/api/dunning/runs?limit=1").andExpect(status().isOk()));
        assertThat(list(page, "items"))
                .singleElement()
                .satisfies(r -> assertThat(r.get("as_of")).isEqualTo(today.toString()));
        var second = json(query(salesRep, "/api/dunning/runs?limit=1&before=" + page.get("next")));
        assertThat(list(second, "items"))
                .singleElement()
                .satisfies(r -> assertThat(r.get("id")).isEqualTo(first.get("id")));
        assertThat(second.get("next")).isEqualTo("");
    }

    @Test
    void paymentsAndReversalsAreReEvaluatedByTheNextRunWithoutRewritingHistory() throws Exception {
        testLevels();
        String c = customer("Paying customer");
        String old = overdue(c, 25, "5000"); // 5,900.00, Second
        String recent = overdue(c, 10, "1000"); // 1,180.00, Reminder
        var p = proposal(c);
        assertThat(p).containsEntry("level_no", 2);
        assertThat(list(p, "invoices"))
                .extracting(i -> i.get("invoice_id") + ":" + i.get("new_level_no"))
                .containsExactly(old + ":2", recent + ":1");
        var run = issue(finance, today, c);
        String letter =
                String.valueOf(row("SELECT id FROM dunning_letters WHERE tenant_id=? AND run_id=?", t, run.get("id"))
                        .get("id"));
        assertThat(decimal("SELECT total_amount FROM dunning_letters WHERE tenant_id=? AND id=?", t, letter))
                .isEqualByComparingTo("7080");

        // A full payment of the old invoice and a part payment of the recent one: the letter keeps its amounts.
        String receipt = pay(c, old, "5900.00");
        pay(c, recent, "180.00");
        assertThat(decimal("SELECT total_amount FROM dunning_letters WHERE tenant_id=? AND id=?", t, letter))
                .isEqualByComparingTo("7080");
        assertThat(decimal(
                        "SELECT SUM(open_amount) FROM dunning_letter_lines WHERE tenant_id=? AND letter_id=?",
                        t,
                        letter))
                .isEqualByComparingTo("7080");
        // The remaining invoice was already sent Reminder: nothing new.
        assertThat(proposal(c)).isNull();
        var upToDate = heldBack(c);
        assertThat(upToDate).containsEntry("reason", "UP_TO_DATE");
        assertThat(dec(upToDate.get("amount"))).isEqualByComparingTo("1000");
        // A new overdue invoice is new for Reminder: the letter lists both open invoices at their current amounts.
        String fresh = overdue(c, 8, "200");
        var next = proposal(c);
        assertThat(next).containsEntry("level_no", 1);
        assertThat(list(next, "invoices")).extracting(i -> i.get("invoice_id")).containsExactly(recent, fresh);
        assertThat(new java.math.BigDecimal(String.valueOf(next.get("total")))).isEqualByComparingTo("1236.00");

        // Reversing the payment reopens the old invoice; it was already sent Second, so the proposal stays Reminder.
        receipts.reverse(
                finance, receipt, new ReceivablesCommands.Reverse(today.toString(), "Cheque returned unpaid"), id());
        var afterReversal = proposal(c);
        assertThat(afterReversal).containsEntry("level_no", 1);
        assertThat(list(afterReversal, "invoices"))
                .extracting(i -> i.get("invoice_id") + ":" + i.get("sent_level_no") + ":" + i.get("new_level_no"))
                .containsExactly(old + ":2:2", recent + ":1:1", fresh + ":0:1");
        assertThat(count("SELECT COUNT(*) FROM dunning_letters WHERE tenant_id=?", t))
                .isEqualTo(1);
    }

    @Test
    void customerHistoryListsLettersLevelsAndDisputes() throws Exception {
        testLevels();
        String c = customer("History customer");
        String invoice = overdue(c, 22, "5000");
        issue(finance, today, c);
        command(finance, "/api/dunning/disputes", new DunningCommands.Dispute(invoice, "Damaged on arrival"))
                .andExpect(status().isOk());
        var history = json(query(salesRep, "/api/dunning/customers/" + c).andExpect(status().isOk()));
        assertThat(list(history, "letters"))
                .singleElement()
                .satisfies(l -> assertThat(l).containsEntry("level_no", 2));
        assertThat(list(history, "invoices"))
                .singleElement()
                .satisfies(i ->
                        assertThat(i).containsEntry("level_no", 2).containsEntry("dispute_note", "Damaged on arrival"));
        assertThat(history.get("hold")).isNull();
        assertThat(history.get("block")).isNull();
        Map<String, Object> customer = cast(history.get("customer"));
        assertThat(customer).containsEntry("name", "History customer");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> cast(Object value) {
        return (Map<String, Object>) value;
    }
}
