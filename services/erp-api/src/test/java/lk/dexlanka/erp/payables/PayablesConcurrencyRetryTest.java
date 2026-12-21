package lk.dexlanka.erp.payables;

import static lk.dexlanka.erp.concurrency.Race.statuses;
import static lk.dexlanka.erp.concurrency.Race.times;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import lk.dexlanka.erp.concurrency.Books;
import lk.dexlanka.erp.concurrency.Race;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

/**
 * MB-27g: supplier invoices (without and with a purchase order) and supplier payments sent several times at once over
 * HTTP, with the same and with different {@code Idempotency-Key}s. Each race posts what the command posts once, the
 * losers get 409, no supplier reference or payment reference is stored twice and every journal balances.
 */
class PayablesConcurrencyRetryTest extends PayablesFixture {
    static final String API = "/api/payables";

    PayablesCommands.ExpenseInvoice expenseBody(String reference, String amount) {
        return new PayablesCommands.ExpenseInvoice(
                supplier, reference, today(), null, "", List.of(expense("Electricity", "UTILITIES", amount, null)));
    }

    ResultActions approve(Actor who, String paymentId, String key) throws Exception {
        return command(who, API + "/payments/" + paymentId + "/approve", null, key);
    }

    /** A payment drafted and submitted by {@link #finance}; returns its id. */
    String submitted(PayablesCommands.Payment c) {
        String id = draftPayment(finance, c);
        payments.submit(finance, id, id());
        return id;
    }

    String statusOf(String paymentId) {
        return str(row("SELECT status FROM supplier_payments WHERE tenant_id=? AND id=?", t, paymentId), "status");
    }

    void booksAreClean() {
        Books.assertBalanced(s, t);
        assertThat(Books.repeated(s, "supplier_invoices", "number", t)).isZero();
        assertThat(Books.repeated(s, "supplier_payments", "number", t)).isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM (SELECT supplier_id,lower(supplier_reference) FROM supplier_invoices WHERE tenant_id=? GROUP BY 1,2 HAVING COUNT(*)>1) x",
                        t))
                .isZero();
    }

    @Test
    void anExpenseInvoiceRetriedOrRacedIsPostedOnce() throws Exception {
        var before = Books.of(s, t);
        command(finance, API + "/invoices", expenseBody("EB-CONTROL", "1000")).andExpect(status().isOk());
        var once = Books.of(s, t).since(before).postings();
        assertThat(once.entries()).isPositive();

        // One key sent three times at once: one invoice and its entry; every caller gets the same number.
        String key = id();
        var body = expenseBody("EB-RETRY", "1000");
        before = Books.of(s, t);
        var replies = Race.together(s, t, times(3, () -> command(finance, API + "/invoices", body, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(replies)
                .extracting(r -> r.get(s, "number"))
                .containsOnly(replies.getFirst().get(s, "number"));
        assertThat(Books.of(s, t).since(before))
                .isEqualTo(new Books(once.entries(), once.lines(), once.debits(), 0, 1));

        // Two accountants enter the same supplier bill at once with their own keys: one posts, the other is refused.
        var bill = expenseBody("EB-RACE", "1000");
        before = Books.of(s, t);
        replies = Race.together(
                s,
                t,
                () -> command(finance, API + "/invoices", bill, id()),
                () -> command(finance2, API + "/invoices", bill, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(Books.of(s, t).since(before).postings()).isEqualTo(once);

        // The key replays only the identical request.
        command(finance, API + "/invoices", body, key).andExpect(status().isOk());
        before = Books.of(s, t);
        command(finance, API + "/invoices", expenseBody("EB-RETRY-2", "999"), key)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Idempotency key was already used for a different request"));
        assertThat(Books.of(s, t).since(before)).isEqualTo(new Books(0, 0, BigDecimal.ZERO, 0, 0));
        booksAreClean();
    }

    @Test
    void aPurchaseOrderInvoiceRacedMatchesTheReceiptOnce() throws Exception {
        String po = approvedOrder(supplier, resin, "100", "kg", "50");
        String receipt = releasedReceipt(po, "100", "kg");
        String path = "/api/purchases/orders/" + po + "/invoices";
        var first = new ProcurementCommands.SupplierInvoice(
                "PO-INV-A", today(), null, List.of(poLine(receipt, "100", "kg", "50")), null);
        var second = new ProcurementCommands.SupplierInvoice(
                "PO-INV-B", today(), null, List.of(poLine(receipt, "100", "kg", "50")), null);

        // The same receipt invoiced twice at once under two supplier references: only one invoice can match it.
        var before = Books.of(s, t);
        var replies = Race.together(
                s, t, () -> command(finance, path, first, id()), () -> command(finance2, path, second, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        var once = Books.of(s, t).since(before).postings();
        assertThat(once.entries()).isPositive();
        assertThat(count("SELECT COUNT(*) FROM supplier_invoices WHERE tenant_id=? AND kind<>'EXPENSE'", t))
                .isEqualTo(1);

        // A retry storm with one key on a second order: one invoice, the same postings as the first.
        String po2 = approvedOrder(supplier, resin, "100", "kg", "50");
        String receipt2 = releasedReceipt(po2, "100", "kg");
        var body = new ProcurementCommands.SupplierInvoice(
                "PO-INV-C", today(), null, List.of(poLine(receipt2, "100", "kg", "50")), null);
        String key = id();
        before = Books.of(s, t);
        replies = Race.together(
                s, t, times(3, () -> command(finance, "/api/purchases/orders/" + po2 + "/invoices", body, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(Books.of(s, t).since(before))
                .isEqualTo(new Books(once.entries(), once.lines(), once.debits(), 0, 1));
        assertThat(count("SELECT COUNT(*) FROM supplier_invoices WHERE tenant_id=? AND kind<>'EXPENSE'", t))
                .isEqualTo(2);
        booksAreClean();
    }

    @Test
    void aSupplierPaymentApprovedTwiceAtOncePostsOnce() throws Exception {
        String bill = str(
                expenseInvoice(supplier, "PAY-BILL", today(), null, expense("Power", "UTILITIES", "900", null)), "id");
        String control = submitted(payment(supplier, today(), "300", alloc(bill, "300")));
        var before = Books.of(s, t);
        approve(finance2, control, id()).andExpect(status().isOk());
        var once = Books.of(s, t).since(before).postings();
        assertThat(once.entries()).isEqualTo(1);

        // Two approvers at once, each with their own key: one posts it, the other finds it posted.
        String raced = submitted(payment(supplier, today(), "300", alloc(bill, "300")));
        before = Books.of(s, t);
        var replies = Race.together(s, t, () -> approve(finance2, raced, id()), () -> approve(admin, raced, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(Books.of(s, t).since(before).postings()).isEqualTo(once);
        assertThat(statusOf(raced)).isEqualTo("POSTED");

        // One approver's retry storm with one key: one entry.
        String retried = submitted(payment(supplier, today(), "300", alloc(bill, "300")));
        String key = id();
        before = Books.of(s, t);
        replies = Race.together(s, t, times(3, () -> approve(finance2, retried, key)));
        assertThat(statuses(replies)).containsExactly(200, 200, 200);
        assertThat(Books.of(s, t).since(before))
                .isEqualTo(new Books(once.entries(), once.lines(), once.debits(), 0, 1));
        // Three payments of 300 against 900 plus 18 % VAT.
        assertThat(open(bill)).isEqualByComparingTo("162");
        assertThat(count(
                        "SELECT COUNT(*) FROM journal_entries e JOIN supplier_payments p ON p.tenant_id=e.tenant_id AND p.number=e.reference WHERE e.tenant_id=?",
                        t))
                .isEqualTo(3);
        booksAreClean();
    }

    @Test
    void twoPaymentsPlannedAtOnceNeverOverpayTheInvoice() throws Exception {
        String bill = str(
                expenseInvoice(supplier, "LAST-BILL", today(), null, expense("Power", "UTILITIES", "500", null)), "id");
        String total =
                open(bill).setScale(2, java.math.RoundingMode.UNNECESSARY).toPlainString();

        // Two accountants draft a payment of the whole open amount at once: a draft reserves what it plans to settle,
        // so only one draft is kept.
        var replies = Race.together(
                s,
                t,
                () -> command(finance, API + "/payments", payment(supplier, today(), total, alloc(bill, total)), id()),
                () -> command(
                        finance2, API + "/payments", payment(supplier, today(), total, alloc(bill, total)), id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(count("SELECT COUNT(*) FROM supplier_payments WHERE tenant_id=?", t))
                .isEqualTo(1);
        String kept = str(Race.successes(replies).getFirst().json(s), "id");
        payments.submit(finance, kept, id());
        var before = Books.of(s, t);
        approve(admin, kept, id()).andExpect(status().isOk());
        assertThat(Books.of(s, t).since(before).entries()).isEqualTo(1);
        assertThat(open(bill)).isZero();
        assertThat(account("ACCOUNTS_PAYABLE", null)).isZero();

        // The same transfer reference drafted twice at once (V98 unique reference): one draft, one 409.
        var transfer = new PayablesCommands.Payment(
                supplier, today(), bd("100"), "BANK_TRANSFER", null, "SLIPS-RACE", "", List.of());
        replies = Race.together(
                s,
                t,
                () -> command(finance, API + "/payments", transfer, id()),
                () -> command(finance2, API + "/payments", transfer, id()));
        assertThat(statuses(replies)).containsExactlyInAnyOrder(200, 409);
        assertThat(replies.stream()
                        .filter(r -> !r.ok())
                        .findFirst()
                        .orElseThrow()
                        .get(s, "code"))
                .isEqualTo("DUPLICATE_REFERENCE");
        assertThat(count("SELECT COUNT(*) FROM supplier_payments WHERE tenant_id=? AND reference='SLIPS-RACE'", t))
                .isEqualTo(1);
        booksAreClean();
    }
}
