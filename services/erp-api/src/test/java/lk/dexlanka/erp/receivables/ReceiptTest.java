package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

/**
 * Cash receipts (V26): partial and multiple allocations, oldest-due-first default, the unallocated remainder held as an
 * advance and applied later with a journal, reversal (a bounced cheque) reopening the invoices, and the settlement
 * account and allocation rules.
 */
class ReceiptTest extends ReceivablesFixture {

    /** Two posted charge invoices of {@link #customer}: older (due in 5 days) 118 and newer (due in 30 days) 236. */
    String[] twoInvoices() {
        String older = draft(finance, customer, today.minusDays(25), charge("Older service", "1", "100", null));
        invoices.post(finance, older, id());
        String newer = posted(customer, today, charge("Newer service", "2", "100", null));
        return new String[] {older, newer};
    }

    @Test
    void partialAndMultipleAllocationsWithTheRestHeldAsAnAdvance() throws Exception {
        var inv = twoInvoices();
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("354");

        var r = json(command(
                        finance,
                        "/api/receivables/receipts",
                        new ReceivablesCommands.Receipt(
                                customer,
                                today.toString(),
                                bd("300"),
                                "CHEQUE",
                                "BANK",
                                "CHQ 1001",
                                "",
                                List.of(alloc(inv[0], "118"), alloc(inv[1], "100"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unallocated_amount").value(82.0)));
        String number = str(r, "number");
        assertThat(number).startsWith("RCT-");
        assertThat(statusOf(inv[0])).isEqualTo("PAID");
        assertThat(statusOf(inv[1])).isEqualTo("PARTLY_PAID");
        assertThat(open(inv[1])).isEqualByComparingTo("136");
        assertThat(movement("BANK", number)).isEqualByComparingTo("300");
        assertThat(movement("ACCOUNTS_RECEIVABLE", number)).isEqualByComparingTo("-218");
        assertThat(movement("CUSTOMER_ADVANCES", number)).isEqualByComparingTo("-82");
        assertThat(journalImbalance()).isZero();
        // The customer owes the open invoice less the advance.
        assertThat(openBalance(customer)).isEqualByComparingTo("54");

        // The advance is applied later with its own entry.
        var applied = json(command(
                        finance,
                        "/api/receivables/receipts/" + r.get("id") + "/allocate",
                        new ReceivablesCommands.Apply(today.toString(), List.of(alloc(inv[1], "82"))))
                .andExpect(status().isOk()));
        assertThat(dec(applied.get("unallocated_amount"))).isZero();
        assertThat(open(inv[1])).isEqualByComparingTo("54");
        assertThat(balance("CUSTOMER_ADVANCES")).isZero();
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("54");
        assertThat(rows(
                        "SELECT kind FROM customer_receipt_allocations WHERE tenant_id=? AND receipt_id=? ORDER BY created_at,kind",
                        t,
                        r.get("id")))
                .extracting(x -> x.get("kind"))
                .containsExactlyInAnyOrder("RECEIPT", "RECEIPT", "ADVANCE");
        // Nothing is left to apply.
        command(
                        finance,
                        "/api/receivables/receipts/" + r.get("id") + "/allocate",
                        new ReceivablesCommands.Apply(today.toString(), null))
                .andExpect(status().isConflict());
        var detail =
                json(query(finance, "/api/receivables/receipts/" + r.get("id")).andExpect(status().isOk()));
        assertThat((List<?>) detail.get("allocations")).hasSize(3);
        assertThat((List<?>) detail.get("journal")).hasSize(5);
    }

    @Test
    void withoutAllocationsTheOldestDueInvoiceIsPaidFirst() {
        var inv = twoInvoices();
        receive(customer, today, "200", null);
        assertThat(statusOf(inv[0])).isEqualTo("PAID");
        assertThat(open(inv[1])).isEqualByComparingTo("154");
        // An empty list keeps everything as an advance; it is applied oldest first later.
        var advance = receive(customer, today, "500", List.of());
        assertThat(dec(advance.get("unallocated_amount"))).isEqualByComparingTo("500");
        assertThat(balance("CUSTOMER_ADVANCES")).isEqualByComparingTo("-500");
        var applied = receipts.allocate(
                finance, str(advance, "id"), new ReceivablesCommands.Apply(today.toString(), null), id());
        assertThat(dec(applied.get("allocated"))).isEqualByComparingTo("154");
        assertThat(statusOf(inv[1])).isEqualTo("PAID");
        assertThat(balance("CUSTOMER_ADVANCES")).isEqualByComparingTo("-346");
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isZero();
        assertThat(openBalance(customer)).isEqualByComparingTo("-346");
        // A later invoice takes the advance.
        String later = posted(customer, today, charge("Later service", "1", "300", null));
        receipts.allocate(finance, str(advance, "id"), new ReceivablesCommands.Apply(today.toString(), null), id());
        assertThat(open(later)).isEqualByComparingTo("8");
        assertThat(balance("CUSTOMER_ADVANCES")).isZero();
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void reversingAReceiptReopensItsInvoicesAndReturnsTheAdvance() throws Exception {
        var inv = twoInvoices();
        var r = receive(customer, today, "400", null);
        assertThat(statusOf(inv[0])).isEqualTo("PAID");
        assertThat(statusOf(inv[1])).isEqualTo("PAID");
        assertThat(balance("CUSTOMER_ADVANCES")).isEqualByComparingTo("-46");
        command(
                        finance,
                        "/api/receivables/receipts/" + r.get("id") + "/reverse",
                        Map.of("date", today.toString(), "reason", "x"))
                .andExpect(status().isBadRequest());
        var reversed = json(command(
                        finance,
                        "/api/receivables/receipts/" + r.get("id") + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Cheque returned unpaid by the bank"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVERSED")));
        assertThat((List<?>) reversed.get("reopened")).hasSize(2);
        assertThat(statusOf(inv[0])).isEqualTo("POSTED");
        assertThat(statusOf(inv[1])).isEqualTo("POSTED");
        assertThat(open(inv[0])).isEqualByComparingTo("118");
        assertThat(balance("BANK")).isZero();
        assertThat(balance("CUSTOMER_ADVANCES")).isZero();
        assertThat(balance("ACCOUNTS_RECEIVABLE")).isEqualByComparingTo("354");
        assertThat(openBalance(customer)).isEqualByComparingTo("354");
        assertThat(journalImbalance()).isZero();
        var receipt = row("SELECT * FROM customer_receipts WHERE tenant_id=? AND id=?", t, r.get("id"));
        assertThat(dec(receipt.get("unallocated_amount"))).isZero();
        assertThat(dec(decimal(
                        "SELECT SUM(amount) FROM customer_receipt_allocations WHERE tenant_id=? AND receipt_id=?",
                        t,
                        r.get("id"))))
                .isZero();
        // Reversed receipts are final.
        command(
                        finance,
                        "/api/receivables/receipts/" + r.get("id") + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Twice is not possible"))
                .andExpect(status().isConflict());
        command(
                        finance,
                        "/api/receivables/receipts/" + r.get("id") + "/allocate",
                        new ReceivablesCommands.Apply(today.toString(), null))
                .andExpect(status().isConflict());
        assertThatThrownBy(() ->
                        update("UPDATE customer_receipts SET notes='x' WHERE tenant_id=? AND id=?", t, r.get("id")))
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> update("DELETE FROM customer_receipt_allocations WHERE tenant_id=?", t))
                .hasMessageContaining("immutable");
        // The reopened invoices can be paid again.
        receive(customer, today, "354", null);
        assertThat(statusOf(inv[1])).isEqualTo("PAID");
    }

    @Test
    void allocationAndSettlementRules() throws Exception {
        var inv = twoInvoices();
        String foreign = posted(other, today, charge("Other customer's service", "1", "100", null));
        // More than an invoice's open amount, more than the receipt, another customer's invoice, the same twice.
        command(finance, "/api/receivables/receipts", receipt("200", List.of(alloc(inv[0], "118.01"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("open amount")));
        command(finance, "/api/receivables/receipts", receipt("100", List.of(alloc(inv[0], "60"), alloc(inv[1], "60"))))
                .andExpect(status().isConflict());
        command(finance, "/api/receivables/receipts", receipt("100", List.of(alloc(foreign, "10"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("another customer")));
        command(finance, "/api/receivables/receipts", receipt("100", List.of(alloc(inv[0], "10"), alloc(inv[0], "10"))))
                .andExpect(status().isConflict());
        // Settlement accounts are postable ASSET accounts other than receivables.
        command(finance, "/api/receivables/receipts", receipt("10", "SALES_REVENUE"))
                .andExpect(status().isConflict());
        command(finance, "/api/receivables/receipts", receipt("10", "ACCOUNTS_RECEIVABLE"))
                .andExpect(status().isConflict());
        command(finance, "/api/receivables/receipts", receipt("10", "ASSETS")).andExpect(status().isConflict());
        String cash = str(
                json(command(finance, "/api/receivables/receipts", receipt("10", "CASH"))
                        .andExpect(status().isOk())),
                "number");
        assertThat(movement("CASH", cash)).isEqualByComparingTo("10");
        // Dates: not in the future, an invoice dated after the receipt cannot be paid by it, closed periods refuse.
        command(
                        finance,
                        "/api/receivables/receipts",
                        new ReceivablesCommands.Receipt(
                                customer, today.plusDays(1).toString(), bd("10"), "CASH", null, null, null, List.of()))
                .andExpect(status().isConflict());
        command(
                        finance,
                        "/api/receivables/receipts",
                        new ReceivablesCommands.Receipt(
                                customer,
                                today.minusDays(1).toString(),
                                bd("10"),
                                "CASH",
                                null,
                                null,
                                null,
                                List.of(alloc(inv[1], "10"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("dated after")));
        closePeriodThrough(today.minusDays(2));
        command(
                        finance,
                        "/api/receivables/receipts",
                        new ReceivablesCommands.Receipt(
                                customer, today.minusDays(3).toString(), bd("10"), "CASH", null, null, null, List.of()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("is closed")));
        // Unknown method and malformed amounts are 400.
        command(
                        finance,
                        "/api/receivables/receipts",
                        new ReceivablesCommands.Receipt(
                                customer, today.toString(), bd("10.001"), "CASH", null, null, null, null))
                .andExpect(status().isBadRequest());
        command(
                        finance,
                        "/api/receivables/receipts",
                        new ReceivablesCommands.Receipt(
                                customer, today.toString(), bd("10"), "BARTER", null, null, null, null))
                .andExpect(status().isBadRequest());
        // Idempotent retry.
        String key = id();
        var first = receipt("25", List.of());
        command(finance, "/api/receivables/receipts", first, key).andExpect(status().isOk());
        command(finance, "/api/receivables/receipts", first, key).andExpect(status().isOk());
        command(finance, "/api/receivables/receipts", receipt("26", List.of()), key)
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM customer_receipts WHERE tenant_id=? AND amount=25", t))
                .isEqualTo(1);
        assertThat(journalImbalance()).isZero();
    }

    ReceivablesCommands.Receipt receipt(String amount, List<ReceivablesCommands.Allocation> allocations) {
        return new ReceivablesCommands.Receipt(
                customer,
                today.toString(),
                bd(amount),
                "BANK_TRANSFER",
                null,
                "REF-" + id().substring(0, 8),
                "",
                allocations);
    }

    ReceivablesCommands.Receipt receipt(String amount, String account) {
        return new ReceivablesCommands.Receipt(
                customer, today.toString(), bd(amount), "CASH", account, null, null, List.of());
    }
}
