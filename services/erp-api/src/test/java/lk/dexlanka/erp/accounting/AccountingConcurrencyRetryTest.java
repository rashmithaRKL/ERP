package lk.dexlanka.erp.accounting;

import static lk.dexlanka.erp.concurrency.Race.statuses;
import static lk.dexlanka.erp.concurrency.Race.times;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import lk.dexlanka.erp.admin.AdminCommands;
import lk.dexlanka.erp.concurrency.Books;
import lk.dexlanka.erp.concurrency.Race;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.ResultActions;

/**
 * MB-27g: manual journal approval, entry reversal and period close sent at once with postings over HTTP. A journal
 * posts one entry whoever approves it and however often the approval is retried, an entry is reversed once, and a
 * posting racing the close of its period either lands before the close or is refused: never inside a closed period.
 */
class AccountingConcurrencyRetryTest extends AccountingTestSupport {
    static final String JOURNALS = "/api/accounting/journals";

    String submitted(LocalDate date, String amount) throws Exception {
        String id = draft(finance, date, dr("CASH", amount), cr("BANK", amount));
        command(finance, JOURNALS + "/" + id + "/submit", null).andExpect(status().isOk());
        return id;
    }

    ResultActions approve(Actor who, String journal, String key) throws Exception {
        return command(who, JOURNALS + "/" + journal + "/approve", null, key);
    }

    String statusOf(String journal) {
        return str(row("SELECT status FROM manual_journals WHERE tenant_id=? AND id=?", t, journal), "status");
    }

    void booksAreClean() {
        Books.assertBalanced(s, t);
        assertThat(Books.repeated(s, "manual_journals", "number", t)).isZero();
        assertThat(Books.repeated(s, "manual_journals", "entry_id", t)).isZero();
        assertThat(Books.repeated(s, "journal_entries", "reverses_entry_id", t)).isZero();
    }

    @Test
    void aJournalApprovedTwiceAtOnceOrRetriedPostsOneEntry() throws Exception {
        String raced = submitted(today, "150");
        var before = Books.of(s, t);
        var replies = Race.together(s, t, () -> approve(finance2, raced, id()), () -> approve(admin, raced, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        var once = Books.of(s, t).since(before).postings();
        assertThat(once.entries()).isEqualTo(1);
        assertThat(statusOf(raced)).isEqualTo("POSTED");

        String retried = submitted(today, "150");
        String key = id();
        before = Books.of(s, t);
        replies = Race.together(s, t, times(3, () -> approve(finance2, retried, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(Books.of(s, t).since(before))
                .isEqualTo(new Books(once.entries(), once.lines(), once.debits(), 0, 1));
        assertThat(balance("CASH")).isEqualByComparingTo("300");

        // The posted entry reversed by two people at once: one reversal.
        String entry = entryOf(retried);
        replies = Race.together(
                s,
                t,
                () -> command(
                        finance,
                        "/api/accounting/entries/" + entry + "/reverse",
                        new AccountingCommands.Reverse(null, "Posted to the wrong account"),
                        id()),
                () -> command(
                        finance2,
                        "/api/accounting/entries/" + entry + "/reverse",
                        new AccountingCommands.Reverse(null, "Posted to the wrong account"),
                        id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND reverses_entry_id=?", t, entry))
                .isEqualTo(1);
        assertThat(balance("CASH")).isEqualByComparingTo("150");
        booksAreClean();
    }

    ResultActions close(LocalDate end) throws Exception {
        return command(admin, "/api/admin/periods/close", new AdminCommands.ClosePeriod(end.toString()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aPostingRacingThePeriodCloseNeverLandsInTheClosedPeriod(boolean closeFirst) throws Exception {
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Walk-in Co','CUSTOMER')", customer, t);

        // Both requests wait on the tenant lock. Their place in the queue determines which one may post.
        LocalDate end = today.minusDays(2);
        var receipt = new ReceivablesCommands.Receipt(
                customer, end.toString(), bd("75"), "BANK_TRANSFER", null, "TT-CLOSE", "", List.of());
        Race.Request recordReceipt = () -> command(finance, "/api/receivables/receipts", receipt);
        Race.Request closePeriod = () -> close(end);
        var before = Books.of(s, t);
        var replies = closeFirst
                ? Race.inOrder(s, t, closePeriod, recordReceipt)
                : Race.inOrder(s, t, recordReceipt, closePeriod);
        assertThat(statuses(replies)).containsExactly(200, closeFirst ? 409 : 200);
        if (closeFirst) {
            assertThat(replies.getLast().get(s, "detail"))
                    .isEqualTo("The financial period covering " + end + " is closed");
        }
        assertThat(count("SELECT COUNT(*) FROM financial_periods WHERE tenant_id=? AND end_date=? AND closed", t, end))
                .isEqualTo(1);
        assertThat(Books.of(s, t).since(before).entries()).isEqualTo(closeFirst ? 0 : 1);
        assertThat(count("SELECT COUNT(*) FROM customer_receipts WHERE tenant_id=?", t))
                .isEqualTo(closeFirst ? 0 : 1);
        assertThat(count(
                        "SELECT COUNT(*) FROM journal_entries e JOIN customer_receipts r ON r.tenant_id=e.tenant_id AND r.entry_id=e.id WHERE r.tenant_id=? AND r.reference='TT-CLOSE' AND e.posting_date=?",
                        t,
                        end))
                .isEqualTo(closeFirst ? 0 : 1);

        var late = new ReceivablesCommands.Receipt(
                customer, end.toString(), bd("75"), "BANK_TRANSFER", null, "TT-LATE", "", List.of());
        command(finance, "/api/receivables/receipts", late)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("The financial period covering " + end + " is closed"));

        // A pending journal blocks the next close only when the close queues ahead of its approval.
        LocalDate next = today.minusDays(1);
        String journal = submitted(next, "40");
        Race.Request approval = () -> approve(finance2, journal, id());
        Race.Request closeNext = () -> close(next);
        replies = closeFirst ? Race.inOrder(s, t, closeNext, approval) : Race.inOrder(s, t, approval, closeNext);
        assertThat(statuses(replies)).containsExactly(closeFirst ? 409 : 200, 200);
        if (closeFirst) assertThat(replies.getFirst().body()).contains("JOURNALS_AWAITING_APPROVAL");
        assertThat(statusOf(journal)).isEqualTo("POSTED");
        assertThat(count("SELECT COUNT(*) FROM financial_periods WHERE tenant_id=? AND end_date=? AND closed", t, next))
                .isEqualTo(closeFirst ? 0 : 1);
        booksAreClean();
    }
}
