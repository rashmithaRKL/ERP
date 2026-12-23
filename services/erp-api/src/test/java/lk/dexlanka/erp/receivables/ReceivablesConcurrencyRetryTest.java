package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.concurrency.Race.statuses;
import static lk.dexlanka.erp.concurrency.Race.successes;
import static lk.dexlanka.erp.concurrency.Race.times;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import lk.dexlanka.erp.concurrency.Books;
import lk.dexlanka.erp.concurrency.Race;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/**
 * MB-27g (section 15, scenarios 22 and 31): concurrent customer invoice, receipt and credit note requests over HTTP
 * with the same and with different {@code Idempotency-Key}s. Each race posts exactly what the same command posts
 * once (compared with a control document posted alone), stores no repeated document number or reference, leaves every
 * journal balanced and answers the losers 409.
 */
class ReceivablesConcurrencyRetryTest extends ReceivablesFixture {
    static final String API = "/api/receivables";

    ResultActions postInvoice(Actor who, String invoiceId, String key) throws Exception {
        return command(who, API + "/invoices/" + invoiceId + "/post", null, key);
    }

    ReceivablesCommands.Receipt receiptBody(String amount, String reference, List<ReceivablesCommands.Allocation> to) {
        return new ReceivablesCommands.Receipt(
                customer, today.toString(), bd(amount), "BANK_TRANSFER", null, reference, "", to);
    }

    String draftOfFourBottles(String delivery) {
        return draft(finance, customer, today, dl(delivered(customer, "4", "100", delivery)));
    }

    long entriesFor(String reference) {
        return count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND reference=?", t, reference);
    }

    void booksAreClean() {
        Books.assertBalanced(s, t);
        assertThat(Books.repeated(s, "customer_invoices", "number", t)).isZero();
        assertThat(Books.repeated(s, "customer_receipts", "number", t)).isZero();
        assertThat(Books.repeated(s, "customer_credit_notes", "number", t)).isZero();
    }

    @Test
    void partialDeliveriesOfOneOrderAreEachInvoicedOnce() throws Exception {
        String so = order(customer, line(bottle, "10", "100"));
        String first = deliver(so, 1, "4", "DN-22-A");
        assertThat(row("SELECT status FROM sales_orders WHERE tenant_id=? AND id=?", t, so))
                .containsEntry("status", "PARTIAL");

        // Two clerks try to invoice the first shipment before the rest of the order has left the warehouse.
        var draftBody = body(customer, today, dl(first));
        var before = Books.of(s, t);
        var replies = Race.together(
                s,
                t,
                () -> command(finance, API + "/invoices", draftBody),
                () -> command(finance2, API + "/invoices", draftBody));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        var winner = successes(replies).getFirst().json(s);
        var refused = replies.stream().filter(r -> !r.ok()).findFirst().orElseThrow();
        assertThat(refused.get(s, "detail"))
                .isEqualTo("Line 1: delivery DN-22-A is already on invoice " + str(winner, "number"));
        assertThat(Books.of(s, t).since(before).entries()).isZero();
        String firstInvoice = str(winner, "id");
        postInvoice(finance, firstInvoice, id()).andExpect(status().isOk());
        assertThat(open(firstInvoice)).isEqualByComparingTo("472");
        assertThat(balance(ReceivablesRules.AR)).isEqualByComparingTo("472");

        String second = deliver(so, 1, "6", "DN-22-B");
        assertThat(row("SELECT status FROM sales_orders WHERE tenant_id=? AND id=?", t, so))
                .containsEntry("status", "DELIVERED");
        String secondInvoice = draft(finance, customer, today, dl(second));
        String key = id();
        before = Books.of(s, t);
        replies = Race.together(s, t, times(3, () -> postInvoice(finance, secondInvoice, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(Books.of(s, t).since(before).entries()).isEqualTo(1);
        assertThat(open(secondInvoice)).isEqualByComparingTo("708");
        assertThat(count("SELECT COUNT(*) FROM customer_invoices WHERE tenant_id=? AND status='POSTED'", t))
                .isEqualTo(2);
        assertThat(rows(
                        "SELECT delivery_id FROM customer_invoice_lines WHERE tenant_id=? AND sales_order_id=? AND NOT cancelled",
                        t,
                        so))
                .extracting(r -> str(r, "delivery_id"))
                .containsExactlyInAnyOrder(first, second);
        // Dispatch recognizes revenue. The two invoices add only the 18% output tax.
        assertThat(balance("SALES_REVENUE")).isEqualByComparingTo("-1000");
        assertThat(balance("OUTPUT_TAX")).isEqualByComparingTo("-180");
        assertThat(balance(ReceivablesRules.AR)).isEqualByComparingTo("1180");
        assertThat(openBalance(customer)).isEqualByComparingTo("1180");
        booksAreClean();
    }

    @Test
    void anInvoicePostRetriedOrRacedPostsOneJournal() throws Exception {
        String control = draftOfFourBottles("DN-CONTROL");
        String retried = draftOfFourBottles("DN-RETRY");
        String raced = draftOfFourBottles("DN-RACE");

        var before = Books.of(s, t);
        postInvoice(finance, control, id()).andExpect(status().isOk());
        var once = Books.of(s, t).since(before).postings();
        assertThat(once.entries()).isPositive();

        // A retry storm with one key: every caller gets the posted invoice, one journal is written.
        String key = id();
        before = Books.of(s, t);
        var replies = Race.together(s, t, times(3, () -> postInvoice(finance, retried, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(replies)
                .extracting(r -> String.valueOf(r.get(s, "status")))
                .containsOnly(String.valueOf(replies.getFirst().get(s, "status")));
        assertThat(Books.of(s, t).since(before))
                .isEqualTo(new Books(once.entries(), once.lines(), once.debits(), 0, 1));
        assertThat(statusOf(retried)).isEqualTo("POSTED");
        String number = str(invoice(retried), "number");
        assertThat(entriesFor(number)).isEqualTo(entriesFor(str(invoice(control), "number")));
        assertThat(count(
                        "SELECT COUNT(*) FROM document_snapshots WHERE tenant_id=? AND document_type=? AND document_id=?",
                        t,
                        DocumentSnapshots.CUSTOMER_INVOICE,
                        retried))
                .isEqualTo(1);

        // Two accountants post the same draft at once with their own keys: one posts, the other is refused.
        before = Books.of(s, t);
        replies =
                Race.together(s, t, () -> postInvoice(finance, raced, id()), () -> postInvoice(finance2, raced, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(Books.of(s, t).since(before).postings()).isEqualTo(once);

        // Late retries: the same key replays, a new key is refused, and the key cannot be reused for another invoice.
        postInvoice(finance, retried, key).andExpect(status().isOk());
        postInvoice(finance, retried, id()).andExpect(status().isConflict());
        String other = draftOfFourBottles("DN-OTHER");
        before = Books.of(s, t);
        postInvoice(finance, other, key).andExpect(status().isConflict());
        assertThat(statusOf(other)).isEqualTo("DRAFT");
        assertThat(Books.of(s, t).since(before)).isEqualTo(new Books(0, 0, BigDecimal.ZERO, 0, 0));
        booksAreClean();
    }

    @Test
    void aReceiptRetriedOrRacedIsRecordedOnce() throws Exception {
        var before = Books.of(s, t);
        command(finance, API + "/receipts", receiptBody("250", "TT-CONTROL", List.of()))
                .andExpect(status().isOk());
        var once = Books.of(s, t).since(before).postings();

        // One key sent three times at once: one receipt, one entry, every caller gets its number.
        String key = id();
        var body = receiptBody("250", "TT-RETRY", List.of());
        before = Books.of(s, t);
        var replies = Race.together(s, t, times(3, () -> command(finance, API + "/receipts", body, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(replies)
                .extracting(r -> r.get(s, "number"))
                .containsOnly(replies.getFirst().get(s, "number"));
        assertThat(Books.of(s, t).since(before))
                .isEqualTo(new Books(once.entries(), once.lines(), once.debits(), 0, 1));
        assertThat(count("SELECT COUNT(*) FROM customer_receipts WHERE tenant_id=? AND reference='TT-RETRY'", t))
                .isEqualTo(1);

        // The same bank transfer keyed twice by two users at once (V98 unique reference): one receipt, one 409.
        before = Books.of(s, t);
        var transfer = receiptBody("250", "TT-RACE", List.of());
        replies = Race.together(
                s,
                t,
                () -> command(finance, API + "/receipts", transfer, id()),
                () -> command(finance2, API + "/receipts", transfer, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(replies.stream()
                        .filter(r -> !r.ok())
                        .findFirst()
                        .orElseThrow()
                        .get(s, "code"))
                .isEqualTo("DUPLICATE_REFERENCE");
        assertThat(Books.of(s, t).since(before).postings()).isEqualTo(once);

        // The key replays only the identical request: another amount under the same key is refused.
        command(finance, API + "/receipts", body, key).andExpect(status().isOk());
        before = Books.of(s, t);
        command(finance, API + "/receipts", receiptBody("251", "TT-RETRY-2", List.of()), key)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Idempotency key was already used for a different request"));
        assertThat(Books.of(s, t).since(before)).isEqualTo(new Books(0, 0, BigDecimal.ZERO, 0, 0));
        booksAreClean();
    }

    @Test
    void twoUsersAllocatingTheSameInvoiceAtOnceSettleItOnce() throws Exception {
        String inv = posted(customer, today, dl(delivered(customer, "5", "100", "DN-31")));
        String total = open(inv).setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString();

        // Scenario 31, explicit allocations: both name the whole invoice; one receipt posts, the other is refused.
        var before = Books.of(s, t);
        var replies = Race.together(
                s,
                t,
                () -> command(finance, API + "/receipts", receiptBody(total, "TT-31-A", List.of(alloc(inv, total)))),
                () -> command(finance2, API + "/receipts", receiptBody(total, "TT-31-B", List.of(alloc(inv, total)))));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(open(inv)).isZero();
        assertThat(statusOf(inv)).isEqualTo("PAID");
        assertThat(count("SELECT COUNT(*) FROM customer_receipts WHERE tenant_id=?", t))
                .isEqualTo(1);
        assertThat(Books.of(s, t).since(before).entries()).isEqualTo(1);
        assertThat(movement(
                        ReceivablesRules.AR, str(successes(replies).getFirst().json(s), "number")))
                .isEqualByComparingTo(bd(total).negate());

        // Oldest-first allocation: both post, the later one finds nothing open and is held as an advance.
        String second = posted(customer, today, dl(delivered(customer, "5", "100", "DN-31B")));
        replies = Race.together(
                s,
                t,
                () -> command(finance, API + "/receipts", receiptBody(total, "TT-31-C", null)),
                () -> command(finance2, API + "/receipts", receiptBody(total, "TT-31-D", null)));
        assertThat(statuses(replies)).containsExactly(200, 200);
        assertThat(open(second)).isZero();
        assertThat(replies)
                .extracting(r -> dec(r.get(s, "allocated_amount")).stripTrailingZeros())
                .containsExactlyInAnyOrder(bd(total).stripTrailingZeros(), BigDecimal.ZERO);
        assertThat(balance(ReceivablesRules.ADVANCES))
                .isEqualByComparingTo(bd(total).negate());
        assertThat(decimal(
                        "SELECT COALESCE(SUM(amount),0) FROM customer_receipt_allocations WHERE tenant_id=? AND invoice_id=?",
                        t,
                        second))
                .isEqualByComparingTo(total);
        assertThat(openBalance(customer)).isEqualByComparingTo(bd(total).negate());
        booksAreClean();
    }

    @Test
    void racedCreditNotesNeverCreditMoreThanTheLine() throws Exception {
        String inv = posted(customer, today, dl(delivered(customer, "4", "100", "DN-CN")));
        String lineId = str(
                row("SELECT id FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=? AND line_no=1", t, inv),
                "id");
        var all = new ReceivablesCommands.CreditNote(
                inv,
                "ALLOWANCE",
                null,
                today.toString(),
                "Damaged in transit",
                List.of(new ReceivablesCommands.CreditLine(lineId, bd("400"), null)));
        var half = new ReceivablesCommands.CreditNote(
                inv,
                "ALLOWANCE",
                null,
                today.toString(),
                "Late delivery",
                List.of(new ReceivablesCommands.CreditLine(lineId, bd("200"), null)));

        // Half the line, keyed once and sent three times at once: one credit note.
        String key = id();
        var before = Books.of(s, t);
        var replies = Race.together(s, t, times(3, () -> command(finance, API + "/credit-notes", half, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        var once = Books.of(s, t).since(before);
        assertThat(once.idempotencyKeys()).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM customer_credit_notes WHERE tenant_id=?", t))
                .isEqualTo(1);

        // Two users credit the whole line at once with their own keys: only half is left, so both are refused;
        // two halves at once: one fits, the other is refused.
        replies = Race.together(
                s,
                t,
                () -> command(finance, API + "/credit-notes", all, id()),
                () -> command(finance2, API + "/credit-notes", all, id()));
        assertThat(statuses(replies)).containsExactly(409, 409);
        before = Books.of(s, t);
        replies = Race.together(
                s,
                t,
                () -> command(finance, API + "/credit-notes", half, id()),
                () -> command(finance2, API + "/credit-notes", half, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(Books.of(s, t).since(before).postings()).isEqualTo(once.postings());
        assertThat(decimal(
                        "SELECT COALESCE(SUM(l.net_amount),0) FROM customer_credit_note_lines l WHERE l.tenant_id=? AND l.invoice_line_id=?",
                        t,
                        lineId))
                .isEqualByComparingTo("400");
        assertThat(count("SELECT COUNT(*) FROM customer_credit_notes WHERE tenant_id=?", t))
                .isEqualTo(2);
        booksAreClean();
    }
}
