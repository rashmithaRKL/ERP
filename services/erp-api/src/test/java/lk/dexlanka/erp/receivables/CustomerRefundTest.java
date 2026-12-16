package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

/**
 * V46 customer refunds: paid from one receipt's unapplied advance (never more than is left, never before the receipt,
 * never in the future or a closed period), posted Dr CUSTOMER_ADVANCES / Cr the settlement account, reversed (a bounced
 * transfer) with the advance restored, the receipt's own reversal refused while a refund stands, idempotent retries,
 * and the customer balance, statement and ledger still agreeing.
 */
class CustomerRefundTest extends ReceivablesFixture {
    static final String REFUNDS = "/api/receivables/refunds";

    SettlementCommands.Refund refund(String receiptId, LocalDate date, String amount) {
        return new SettlementCommands.Refund(
                receiptId,
                date.toString(),
                bd(amount),
                "BANK_TRANSFER",
                null,
                "RF-" + id().substring(0, 8),
                "Customer asked for it back");
    }

    /** A posted 1,180.00 invoice paid by a 2,000.00 receipt two days ago: 820.00 is left as an advance. */
    String receiptWithAdvance() {
        posted(customer, today.minusDays(3), charge("Mould trial", "1", "1000", null));
        return str(receive(customer, today.minusDays(2), "2000", null), "id");
    }

    BigDecimal advance(String receiptId) {
        return decimal("SELECT unallocated_amount FROM customer_receipts WHERE tenant_id=? AND id=?", t, receiptId);
    }

    @Test
    void refundPaysBackTheAdvanceAndItsReversalRestoresIt() throws Exception {
        String rct = receiptWithAdvance();
        assertThat(advance(rct)).isEqualByComparingTo("820");
        assertThat(openBalance(customer)).isEqualByComparingTo("-820");

        // Limits: never more than the advance, never before the receipt, never in the future.
        command(finance, REFUNDS, refund(rct, today, "820.01"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("more than the advance left")));
        command(finance, REFUNDS, refund(rct, today.minusDays(3), "100"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("before its receipt")));
        command(finance, REFUNDS, refund(rct, today.plusDays(1), "100")).andExpect(status().isConflict());
        // Refunds go out of a bank, cash or other asset account, never receivables or an income account.
        for (String account : List.of("ACCOUNTS_RECEIVABLE", "SALES_REVENUE", "ASSETS"))
            command(
                            finance,
                            REFUNDS,
                            new SettlementCommands.Refund(rct, today.toString(), bd("10"), "CASH", account, null, null))
                    .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM customer_refunds WHERE tenant_id=?", t))
                .isZero();

        // The refund: Dr CUSTOMER_ADVANCES / Cr BANK (the receipt's own settlement account) on the refund date.
        String key = id();
        var body = refund(rct, today.minusDays(1), "500");
        var posted = json(command(finance, REFUNDS, body, key).andExpect(status().isOk()));
        String number = str(posted, "number");
        assertThat(number).startsWith("RFD-");
        assertThat(posted.get("status")).isEqualTo("POSTED");
        assertThat(movement("CUSTOMER_ADVANCES", number)).isEqualByComparingTo("500");
        assertThat(movement("BANK", number)).isEqualByComparingTo("-500");
        assertThat(movement("ACCOUNTS_RECEIVABLE", number)).isZero();
        assertThat(String.valueOf(
                        row("SELECT posting_date FROM journal_entries WHERE tenant_id=? AND reference=?", t, number)
                                .get("posting_date")))
                .isEqualTo(today.minusDays(1).toString());
        assertThat(advance(rct)).isEqualByComparingTo("320");
        assertThat(openBalance(customer)).isEqualByComparingTo("-320");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='CUSTOMER_REFUND_POSTED' AND reference=?",
                        t,
                        number))
                .isEqualTo(1);
        // Idempotent: the same key and body replay the result; the key with another body is refused.
        var replay = json(command(finance, REFUNDS, body, key).andExpect(status().isOk()));
        assertThat(replay.get("id")).isEqualTo(posted.get("id"));
        command(finance, REFUNDS, refund(rct, today.minusDays(1), "1"), key).andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM customer_refunds WHERE tenant_id=?", t))
                .isEqualTo(1);

        // What is left can be refunded, then nothing more.
        command(finance, REFUNDS, refund(rct, today, "320.01")).andExpect(status().isConflict());
        String second =
                str(json(command(finance, REFUNDS, refund(rct, today, "320")).andExpect(status().isOk())), "id");
        command(finance, REFUNDS, refund(rct, today, "1"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("no advance left")));
        // Nor can the advance be applied to an invoice any more.
        posted(customer, today, charge("Later service", "1", "10", null));
        command(
                        finance,
                        "/api/receivables/receipts/" + rct + "/allocate",
                        new ReceivablesCommands.Apply(today.toString(), null))
                .andExpect(status().isConflict());

        // The receipt cannot be reversed while a refund stands.
        command(
                        finance,
                        "/api/receivables/receipts/" + rct + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Cheque bounced"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("reverse the refunds first")));

        // Reversal: not before the refund; restores the advance with the opposite entry.
        String reverse = REFUNDS + "/" + posted.get("id") + "/reverse";
        command(
                        finance,
                        reverse,
                        new ReceivablesCommands.Reverse(today.minusDays(2).toString(), "Transfer bounced"))
                .andExpect(status().isConflict());
        var reversed =
                json(command(finance, reverse, new ReceivablesCommands.Reverse(today.toString(), "Transfer bounced"))
                        .andExpect(status().isOk()));
        assertThat(reversed.get("status")).isEqualTo("REVERSED");
        assertThat(movement("CUSTOMER_ADVANCES", number)).isZero();
        assertThat(movement("BANK", number)).isZero();
        assertThat(advance(rct)).isEqualByComparingTo("500");
        command(finance, reverse, new ReceivablesCommands.Reverse(today.toString(), "Bounced twice"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("already reversed")));
        // Reversed refunds are frozen; refunds are never deleted.
        assertThatThrownBy(() ->
                        update("UPDATE customer_refunds SET notes='x' WHERE tenant_id=? AND id=?", t, posted.get("id")))
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> update("DELETE FROM customer_refunds WHERE tenant_id=? AND id=?", t, second))
                .hasMessageContaining("cannot be deleted");

        // The second refund reversed too, the receipt can be reversed again.
        command(
                        finance,
                        REFUNDS + "/" + second + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Recalled by the bank"))
                .andExpect(status().isOk());
        command(
                        finance,
                        "/api/receivables/receipts/" + rct + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Cheque bounced"))
                .andExpect(status().isOk());

        // Ledger and subledger agree; the journal balances.
        assertThat(balance("ACCOUNTS_RECEIVABLE").add(balance("CUSTOMER_ADVANCES")))
                .isEqualByComparingTo(openBalance(customer));
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void refundsAppearInTheStatementAndAgeingWhichStillReconcileWithTheLedger() throws Exception {
        String rct = receiptWithAdvance();
        var refunded = json(command(finance, REFUNDS, refund(rct, today.minusDays(1), "300"))
                .andExpect(status().isOk()));
        String bounced = str(
                json(command(finance, REFUNDS, refund(rct, today.minusDays(1), "100"))
                        .andExpect(status().isOk())),
                "id");
        command(
                        finance,
                        REFUNDS + "/" + bounced + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Beneficiary account closed"))
                .andExpect(status().isOk());

        var st = json(query(
                        finance,
                        "/api/receivables/customers/" + customer + "/statement?from=" + today.minusDays(5) + "&to="
                                + today)
                .andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        var lines = (List<Map<String, Object>>) st.get("lines");
        assertThat(lines)
                .extracting(l -> l.get("type"))
                .containsExactly("INVOICE", "RECEIPT", "REFUND", "REFUND", "REFUND_REVERSAL");
        assertThat(lines)
                .filteredOn(l -> "REFUND".equals(l.get("type")))
                .extracting(l -> dec(l.get("debit")).intValue())
                .containsExactly(300, 100);
        // 1,180 invoiced - 2,000 received + 300 + 100 refunded - 100 reversed = -520.
        assertThat(dec(st.get("closing"))).isEqualByComparingTo("-520");
        @SuppressWarnings("unchecked")
        var rec = (Map<String, Object>) st.get("reconciliation");
        assertThat(balance("ACCOUNTS_RECEIVABLE", today).add(balance("CUSTOMER_ADVANCES", today)))
                .isEqualByComparingTo(dec(rec.get("ledger_balance")));
        assertThat(openBalance(customer)).isEqualByComparingTo(dec(rec.get("ledger_balance")));
        // Yesterday (both refunds out, the bounce not yet back) the statement and the ledger agree as well.
        var yesterday = json(query(
                        finance,
                        "/api/receivables/customers/" + customer + "/statement?from=" + today.minusDays(5) + "&to="
                                + today.minusDays(1))
                .andExpect(status().isOk()));
        assertThat(dec(yesterday.get("closing"))).isEqualByComparingTo("-420");
        assertThat(balance("ACCOUNTS_RECEIVABLE", today.minusDays(1))
                        .add(balance("CUSTOMER_ADVANCES", today.minusDays(1))))
                .isEqualByComparingTo("-420");
        // Ageing: the unapplied advance as of each date.
        @SuppressWarnings("unchecked")
        var ageing = (Map<String, Object>) st.get("ageing");
        assertThat(dec(ageing.get("unapplied"))).isEqualByComparingTo("520");
        assertThat(dec(ageing.get("balance"))).isEqualByComparingTo("-520");
        @SuppressWarnings("unchecked")
        var before = (Map<String, Object>) yesterday.get("ageing");
        assertThat(dec(before.get("unapplied"))).isEqualByComparingTo("420");

        // The read model: list, filters, detail, CSV.
        var page = json(query(finance, REFUNDS + "?status=posted").andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        var items = (List<Map<String, Object>>) page.get("items");
        assertThat(items).extracting(r -> r.get("id")).containsExactly(refunded.get("id"));
        @SuppressWarnings("unchecked")
        var counts = (Map<String, Object>) page.get("counts");
        assertThat(counts.get("all")).isEqualTo(2);
        assertThat(counts.get("reversed")).isEqualTo(1);
        assertThat((List<?>) json(query(finance, REFUNDS + "?receiptId=" + rct + "&limit=1"))
                        .get("items"))
                .hasSize(1);
        var detail = json(query(finance, REFUNDS + "/" + bounced).andExpect(status().isOk()));
        assertThat((List<?>) detail.get("journal")).hasSize(4);
        assertThat((List<?>) detail.get("activity")).hasSize(2);
        query(finance, REFUNDS + "/export")
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(Matchers.containsString(str(refunded, "number"))));
        query(finance, REFUNDS + "?status=nonsense").andExpect(status().isConflict());
    }

    @Test
    void closedPeriodsAndOtherTenantsAreRefused() throws Exception {
        String rct = receiptWithAdvance();
        String refunded = str(
                json(command(finance, REFUNDS, refund(rct, today.minusDays(2), "100"))
                        .andExpect(status().isOk())),
                "id");
        closePeriodThrough(today.minusDays(1));
        command(finance, REFUNDS, refund(rct, today.minusDays(1), "100"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("is closed")));
        command(
                        finance,
                        REFUNDS + "/" + refunded + "/reverse",
                        new ReceivablesCommands.Reverse(today.minusDays(1).toString(), "Transfer bounced"))
                .andExpect(status().isConflict());
        command(finance, REFUNDS, refund(rct, today, "100")).andExpect(status().isOk());

        // Another tenant's finance user sees nothing and changes nothing.
        var stranger = createUser(createTenant("Other refunds").id(), "FINANCE");
        query(stranger, REFUNDS + "/" + refunded).andExpect(status().isNotFound());
        command(
                        stranger,
                        REFUNDS + "/" + refunded + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Not my refund"))
                .andExpect(status().isNotFound());
        command(stranger, REFUNDS, refund(rct, today, "1")).andExpect(status().isNotFound());
        assertThat((List<?>) json(query(stranger, REFUNDS)).get("items")).isEmpty();
    }

    /** MB-27c (V98): our transfer reference or cheque number is paid out once per account and method. */
    @Test
    void aRefundReferenceIsPaidOutOncePerAccountAndMethod() throws Exception {
        String rct = receiptWithAdvance();
        command(
                        finance,
                        REFUNDS,
                        new SettlementCommands.Refund(
                                rct, today.toString(), bd("100"), "BANK_TRANSFER", null, "OUT-77", "First"))
                .andExpect(status().isOk());
        command(
                        finance,
                        REFUNDS,
                        new SettlementCommands.Refund(
                                rct, today.toString(), bd("50"), "BANK_TRANSFER", null, " out-77", "Again"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_REFERENCE"));
        command(
                        finance,
                        REFUNDS,
                        new SettlementCommands.Refund(
                                rct, today.toString(), bd("50"), "CHEQUE", null, "OUT-77", "Cheque"))
                .andExpect(status().isOk());
        command(
                        finance,
                        REFUNDS,
                        new SettlementCommands.Refund(
                                rct, today.toString(), bd("50"), "CASH", "CASH", "OUT-77", "Cash"))
                .andExpect(status().isOk());
        assertThat(advance(rct)).isEqualByComparingTo("620");
        assertThat(journalImbalance()).isZero();
    }
}
