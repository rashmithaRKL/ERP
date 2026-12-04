package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.accounting.PeriodCloseQuery;
import lk.dexlanka.erp.sales.SalesCommands;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Ageing buckets on their boundary days and as of an earlier date, and the customer statement: opening and closing
 * balances, running balance, the reconciliation to ACCOUNTS_RECEIVABLE less CUSTOMER_ADVANCES of the ledger, and the CSV
 * export; with V46 refunds and write-offs the statement, the ageing and the period-close reconciliation still agree with
 * the ledger.
 */
class StatementAndAgeingTest extends ReceivablesFixture {
    @Autowired
    PeriodCloseQuery checklists;

    /** A posted 118.00 charge invoice dated and due on {@code due}. */
    String dueOn(LocalDate due) {
        String id = str(
                invoices.create(
                        finance,
                        new ReceivablesCommands.Invoice(
                                customer,
                                due.toString(),
                                due.toString(),
                                null,
                                "",
                                List.of(charge("Service " + due, "1", "100", null))),
                        id()),
                "id");
        invoices.post(finance, id, id());
        return id;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> ageingRow(LocalDate asOf) throws Exception {
        var page =
                json(query(finance, "/api/receivables/customers?asOf=" + asOf).andExpect(status().isOk()));
        var items = (List<Map<String, Object>>) page.get("items");
        return items.stream()
                .filter(r -> customer.equals(r.get("customer_id")))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void ageingBucketsOnTheirBoundaryDays() throws Exception {
        for (int days : new int[] {0, 1, 30, 31, 60, 61, 90, 91}) dueOn(today.minusDays(days));
        String oldest = str(
                row("SELECT id FROM customer_invoices WHERE tenant_id=? AND due_date=?", t, today.minusDays(91)), "id");
        receive(customer, today, "168", List.of(alloc(oldest, "118")));

        var now = ageingRow(today);
        assertThat(dec(now.get("not_due"))).isEqualByComparingTo("118");
        assertThat(dec(now.get("days_1_30"))).isEqualByComparingTo("236");
        assertThat(dec(now.get("days_31_60"))).isEqualByComparingTo("236");
        assertThat(dec(now.get("days_61_90"))).isEqualByComparingTo("236");
        assertThat(dec(now.get("days_over_90"))).isZero();
        assertThat(dec(now.get("overdue"))).isEqualByComparingTo("708");
        assertThat(dec(now.get("unapplied"))).isEqualByComparingTo("50");
        assertThat(dec(now.get("balance"))).isEqualByComparingTo("776");
        assertThat(dec(now.get("balance"))).isEqualByComparingTo(openBalance(customer));

        // Yesterday the payment had not arrived: the oldest invoice was open, 90 days past due (61-90, with the one
        // due 90 days ago at 89); today's invoice did not exist and the one due yesterday was due that day.
        var yesterday = ageingRow(today.minusDays(1));
        assertThat(dec(yesterday.get("not_due"))).isEqualByComparingTo("118");
        assertThat(dec(yesterday.get("days_1_30"))).isEqualByComparingTo("236");
        assertThat(dec(yesterday.get("days_31_60"))).isEqualByComparingTo("236");
        assertThat(dec(yesterday.get("days_61_90"))).isEqualByComparingTo("236");
        assertThat(dec(yesterday.get("days_over_90"))).isZero();
        assertThat(dec(yesterday.get("unapplied"))).isZero();
        assertThat(dec(yesterday.get("balance"))).isEqualByComparingTo("826");

        // 31 days ago only the invoices dated by then exist: due 31 (not due), 60 and 61 (1-30), 90 and 91 (31-60).
        var earlier = ageingRow(today.minusDays(31));
        assertThat(dec(earlier.get("not_due"))).isEqualByComparingTo("118");
        assertThat(dec(earlier.get("days_1_30"))).isEqualByComparingTo("236");
        assertThat(dec(earlier.get("days_31_60"))).isEqualByComparingTo("236");
        assertThat(dec(earlier.get("days_61_90"))).isZero();
        assertThat(dec(earlier.get("balance"))).isEqualByComparingTo("590");

        // Totals cover every customer; an unpaid invoice of another customer more than 90 days past due.
        String foreign = str(
                invoices.create(
                        finance,
                        new ReceivablesCommands.Invoice(
                                other,
                                today.minusDays(100).toString(),
                                today.minusDays(100).toString(),
                                null,
                                "",
                                List.of(charge("Old service", "1", "50", null))),
                        id()),
                "id");
        invoices.post(finance, foreign, id());
        var page = json(query(finance, "/api/receivables/customers").andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        var totals = (Map<String, Object>) page.get("totals");
        assertThat(dec(totals.get("days_over_90"))).isEqualByComparingTo("59");
        assertThat(dec(totals.get("balance"))).isEqualByComparingTo("835");
        assertThat(totals.get("customers")).isEqualTo(2);
        // Search, paging and the all-customers switch.
        var paged = json(query(finance, "/api/receivables/customers?limit=1"));
        assertThat((List<?>) paged.get("items")).hasSize(1);
        var second = json(query(finance, "/api/receivables/customers?limit=1&before=" + paged.get("next")));
        assertThat((List<?>) second.get("items")).hasSize(1);
        assertThat(second.get("next")).isEqualTo("");
        assertThat((List<?>) json(query(finance, "/api/receivables/customers?q=other"))
                        .get("items"))
                .hasSize(1);
    }

    @Test
    void statementBalancesAgreeWithTheLedger() throws Exception {
        // An older charge invoice, then today's deliveries: invoiced, uninvoiced and invoiced-then-returned.
        String older = str(
                invoices.create(
                        finance,
                        new ReceivablesCommands.Invoice(
                                customer,
                                today.minusDays(10).toString(),
                                null,
                                "PO-OLD",
                                "",
                                List.of(charge("Mould trial", "1", "100", null))),
                        id()),
                "id");
        invoices.post(finance, older, id());
        receive(customer, today.minusDays(5), "200", null);
        String a = delivered(customer, "10", "100", "DN-A");
        delivered(customer, "5", "100", "DN-B");
        String c = delivered(customer, "10", "100", "DN-C");
        String y = posted(customer, today, dl(a));
        posted(customer, today, dl(c));
        returns.customerReturn(salesRep, c, new SalesCommands.Return(bd("2"), "Damaged pallets"), id());
        creditNotes.issue(
                finance,
                new ReceivablesCommands.CreditNote(
                        y,
                        "ALLOWANCE",
                        null,
                        today.toString(),
                        "Late delivery discount",
                        List.of(new ReceivablesCommands.CreditLine(
                                str(
                                        row(
                                                "SELECT id FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=?",
                                                t,
                                                y),
                                        "id"),
                                bd("50"),
                                null))),
                id());
        var bounced = receive(customer, today, "100", List.of());
        receipts.reverse(
                finance, str(bounced, "id"), new ReceivablesCommands.Reverse(today.toString(), "Cheque bounced"), id());

        var st = json(query(
                        salesRep,
                        "/api/receivables/customers/" + customer + "/statement?from=" + today.minusDays(7) + "&to="
                                + today)
                .andExpect(status().isOk()));
        assertThat(dec(st.get("opening"))).isEqualByComparingTo("118");
        @SuppressWarnings("unchecked")
        var lines = (List<Map<String, Object>>) st.get("lines");
        assertThat(lines)
                .extracting(l -> l.get("type"))
                .containsExactly("RECEIPT", "INVOICE", "INVOICE", "CREDIT_NOTE", "RECEIPT", "RECEIPT_REVERSAL");
        assertThat(dec(st.get("closing"))).isEqualByComparingTo("2219");
        assertThat(dec(lines.getLast().get("balance"))).isEqualByComparingTo("2219");
        @SuppressWarnings("unchecked")
        var rec = (Map<String, Object>) st.get("reconciliation");
        assertThat(dec(rec.get("uninvoiced"))).isEqualByComparingTo("500");
        assertThat(dec(rec.get("returns_awaiting_credit"))).isEqualByComparingTo("-200");
        assertThat(dec(rec.get("ledger_balance"))).isEqualByComparingTo("2519");

        // The ledger: receivables less customer advances, at the closing and the opening date.
        assertThat(balance("ACCOUNTS_RECEIVABLE", today).add(balance("CUSTOMER_ADVANCES", today)))
                .isEqualByComparingTo(dec(rec.get("ledger_balance")));
        assertThat(balance("ACCOUNTS_RECEIVABLE", today.minusDays(8))
                        .add(balance("CUSTOMER_ADVANCES", today.minusDays(8))))
                .isEqualByComparingTo(dec(st.get("opening")));
        assertThat(openBalance(customer)).isEqualByComparingTo("2519");
        // The statement closing equals the ageing balance at the same date.
        @SuppressWarnings("unchecked")
        var ageing = (Map<String, Object>) st.get("ageing");
        assertThat(dec(ageing.get("balance"))).isEqualByComparingTo("2219");
        assertThat(dec(ageing.get("uninvoiced"))).isEqualByComparingTo("500");

        // CSV export with the same figures.
        query(
                        finance,
                        "/api/receivables/customers/" + customer + "/statement/export?from=" + today.minusDays(7)
                                + "&to=" + today)
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", Matchers.containsString("customer-statement-")))
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andExpect(content().string(Matchers.containsString("Opening balance")))
                .andExpect(content().string(Matchers.containsString(",2219.00\r\n")));
        // Statement period rules.
        query(
                        finance,
                        "/api/receivables/customers/" + customer + "/statement?from=" + today + "&to="
                                + today.minusDays(1))
                .andExpect(status().isConflict());
        query(finance, "/api/receivables/customers/" + customer + "/statement?to=not-a-date")
                .andExpect(status().isBadRequest());
    }

    @Test
    @SuppressWarnings("unchecked")
    void refundsAndWriteOffsKeepTheStatementTheAgeingAndThePeriodCloseInStep() throws Exception {
        String older = dueOn(today.minusDays(20));
        String recent = dueOn(today.minusDays(5));
        String rct = str(receive(customer, today.minusDays(4), "300", List.of(alloc(older, "118"))), "id");
        command(
                        finance,
                        "/api/receivables/refunds",
                        new SettlementCommands.Refund(
                                rct, today.minusDays(2).toString(), bd("50"), "BANK_TRANSFER", null, "RF-9", null))
                .andExpect(status().isOk());
        String wo = str(
                json(command(
                                finance,
                                "/api/receivables/write-offs",
                                new SettlementCommands.WriteOff(
                                        recent, today.minusDays(1).toString(), bd("18"), "Disputed freight charge"))
                        .andExpect(status().isOk())),
                "id");
        command(finance, "/api/receivables/write-offs/" + wo + "/submit", null)
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status")
                        .value("POSTED"));

        var st = json(query(
                        finance,
                        "/api/receivables/customers/" + customer + "/statement?from=" + today.minusDays(7) + "&to="
                                + today)
                .andExpect(status().isOk()));
        assertThat(dec(st.get("opening"))).isEqualByComparingTo("118");
        var lines = (List<Map<String, Object>>) st.get("lines");
        assertThat(lines)
                .extracting(l -> l.get("type") + ":"
                        + dec(l.get("balance")).stripTrailingZeros().toPlainString())
                .containsExactly("INVOICE:236", "RECEIPT:-64", "REFUND:-14", "WRITE_OFF:-32");
        assertThat(dec(st.get("closing"))).isEqualByComparingTo("-32");
        var rec = (Map<String, Object>) st.get("reconciliation");
        assertThat(balance("ACCOUNTS_RECEIVABLE", today).add(balance("CUSTOMER_ADVANCES", today)))
                .isEqualByComparingTo(dec(rec.get("ledger_balance")))
                .isEqualByComparingTo(openBalance(customer));
        var ageing = (Map<String, Object>) st.get("ageing");
        assertThat(dec(ageing.get("days_1_30"))).isEqualByComparingTo("100");
        assertThat(dec(ageing.get("unapplied"))).isEqualByComparingTo("132");
        assertThat(dec(ageing.get("balance"))).isEqualByComparingTo("-32");

        // As of earlier dates the ageing list matches the ledger: before both, after the refund only.
        for (var asOf : List.of(today.minusDays(3), today.minusDays(2), today.minusDays(1), today)) {
            var row = ageingRow(asOf);
            assertThat(dec(row.get("balance")))
                    .as("ageing balance at " + asOf)
                    .isEqualByComparingTo(balance("ACCOUNTS_RECEIVABLE", asOf).add(balance("CUSTOMER_ADVANCES", asOf)));
        }
        assertThat(dec(ageingRow(today.minusDays(3)).get("unapplied"))).isEqualByComparingTo("182");
        assertThat(dec(ageingRow(today.minusDays(2)).get("days_1_30"))).isEqualByComparingTo("118");

        // The period-close receivables reconciliation stays OK today and at the earlier dates.
        for (var end : List.of(today, today.minusDays(2))) {
            var checks = (List<Map<String, Object>>)
                    checklists.checklist(finance, end.toString()).get("checks");
            assertThat(checks)
                    .filteredOn(c -> "AR_RECONCILIATION".equals(c.get("code")))
                    .singleElement()
                    .satisfies(c -> assertThat(c.get("status"))
                            .as(String.valueOf(c.get("detail")))
                            .isEqualTo("OK"));
        }
        query(finance, "/api/receivables/customers/" + customer + "/statement/export?from=" + today.minusDays(7))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("REFUND")))
                .andExpect(content().string(Matchers.containsString("WRITE_OFF")));
    }
}
