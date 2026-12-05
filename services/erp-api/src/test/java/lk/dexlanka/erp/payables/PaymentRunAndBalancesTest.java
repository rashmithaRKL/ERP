package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V27 payment runs (proposal, draft creation in one idempotent command, CSV), supplier ageing on bucket boundaries,
 * open items, statements agreeing with the ledger, the state attention counts and the read permissions per role. V48:
 * statements, ageing and the period-close reconciliation still agree with ACCOUNTS_PAYABLE and SUPPLIER_ADVANCES
 * after refunds received and write-offs (and their reversals).
 */
class PaymentRunAndBalancesTest extends PayablesFixture {
    @Autowired
    SupplierRefundService refunds;

    @Autowired
    SupplierWriteOffService writeOffs;

    @Autowired
    lk.dexlanka.erp.accounting.PeriodCloseQuery checklists;

    @Test
    void statementAgeingAndTheLedgerReconcileAfterRefundsAndWriteOffs() throws Exception {
        String a = str(
                expenseInvoice(supplier, "RW-1", daysAgo(20), daysAgo(5), expense("A", "UTILITIES", "100", null)),
                "id"); // 118
        String b =
                str(expenseInvoice(supplier, "RW-2", daysAgo(4), null, expense("B", "UTILITIES", "200", null)), "id");
        // 118 + 100 of 236 paid, 300 held as an advance.
        String pay =
                postedPayment(finance, finance2, payment(supplier, today(), "518", alloc(a, "118"), alloc(b, "100")));
        // A rounding remainder written off, then a second remainder written off and reversed.
        writeOffs.create(
                finance,
                new SettlementCommands.WriteOff("INVOICE", b, null, bd("36"), null, "Disputed handling charge"),
                id());
        // 100 of the advance refunded, 50 written off, 20 refunded and reversed.
        refunds.record(
                finance,
                new SettlementCommands.Refund(pay, null, today(), bd("100"), "BANK_TRANSFER", null, "R1", null),
                id());
        String lost = str(
                writeOffs.create(
                        finance,
                        new SettlementCommands.WriteOff("ADVANCE", null, pay, bd("50"), null, "Not recoverable"),
                        id()),
                "id");
        String bounced = str(
                refunds.record(
                        finance,
                        new SettlementCommands.Refund(pay, null, today(), bd("20"), "CHEQUE", null, "R2", null),
                        id()),
                "id");
        refunds.reverse(finance, bounced, new PayablesCommands.Reason("Cheque bounced"), id());
        assertThat(open(b)).isEqualByComparingTo("100");

        var statement = json(query(
                finance, "/api/payables/suppliers/" + supplier + "/statement?from=" + daysAgo(30) + "&to=" + today()));
        // 118 + 236 - 218 paid - 36 written off = 100 owed; the advance 300 - 100 - 50 = 150 still held.
        assertThat(dec(statement.get("closing"))).isEqualByComparingTo("100");
        assertThat(dec(statement.get("closing")))
                .isEqualByComparingTo(account("ACCOUNTS_PAYABLE", null).negate());
        assertThat(dec(statement.get("advanceBalance"))).isEqualByComparingTo("150");
        assertThat(dec(statement.get("advanceBalance"))).isEqualByComparingTo(account("SUPPLIER_ADVANCES", null));
        @SuppressWarnings("unchecked")
        var lines = (List<Map<String, Object>>) statement.get("lines");
        assertThat(lines).extracting(l -> l.get("kind")).contains("WRITE_OFF", "REFUND", "REFUND_REVERSAL", "PAYMENT");
        BigDecimal advanceMovement =
                lines.stream().map(l -> dec(l.get("advance"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(advanceMovement).isEqualByComparingTo("150");
        var csv = query(
                        finance,
                        "/api/payables/suppliers/" + supplier + "/statement/export?from=" + daysAgo(30) + "&to="
                                + today())
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(csv).contains("Balance,Advance").contains("\"REFUND\"").contains("\"WRITE_OFF\"");

        var ageing = json(query(finance, "/api/payables/ageing"));
        @SuppressWarnings("unchecked")
        var row = ((List<Map<String, Object>>) ageing.get("items")).getFirst();
        assertThat(dec(row.get("invoices"))).isEqualByComparingTo("100");
        assertThat(dec(row.get("advances"))).isEqualByComparingTo("150");
        assertThat(dec(row.get("balance"))).isEqualByComparingTo("-50");
        var items = json(query(planner, "/api/payables/suppliers/" + supplier + "/open-items"));
        assertThat(dec(items.get("balance"))).isEqualByComparingTo("-50");

        // The period-close reconciliation holds, also after the advance write-off is reversed.
        assertThat(apReconciliation()).isEqualTo("OK");
        writeOffs.reverse(finance, lost, new PayablesCommands.Reason("Recovered after all"), id());
        assertThat(account("SUPPLIER_ADVANCES", null)).isEqualByComparingTo("200");
        assertThat(apReconciliation()).isEqualTo("OK");
        assertThat(journalImbalance()).isZero();
    }

    private Object apReconciliation() {
        @SuppressWarnings("unchecked")
        var checks = (List<Map<String, Object>>)
                checklists.checklist(finance, today()).get("checks");
        return checks.stream()
                .filter(c -> "AP_RECONCILIATION".equals(c.get("code")))
                .findFirst()
                .orElseThrow()
                .get("status");
    }

    @Test
    void aPaymentRunProposesPerSupplierAndCreatesDraftsOnce() throws Exception {
        String due1 = str(
                expenseInvoice(supplier, "R-1", daysAgo(40), daysAgo(10), expense("A", "UTILITIES", "100", null)),
                "id"); // 118
        String due2 = str(
                expenseInvoice(supplier, "R-2", daysAgo(5), today(), expense("B", "UTILITIES", "200", null)),
                "id"); // 236
        String later =
                str(expenseInvoice(supplier, "R-3", today(), null, expense("C", "UTILITIES", "300", null)), "id");
        String other = str(
                expenseInvoice(unregistered, "R-4", daysAgo(20), daysAgo(6), expense("D", "UTILITIES", "50", null)),
                "id"); // 59
        var proposal = json(query(finance, "/api/payables/payment-runs/proposal?dueBy=" + today()));
        @SuppressWarnings("unchecked")
        var suppliers = (List<Map<String, Object>>) proposal.get("suppliers");
        assertThat(suppliers).extracting(s -> s.get("supplierId")).containsExactlyInAnyOrder(supplier, unregistered);
        var registered = suppliers.stream()
                .filter(s -> s.get("supplierId").equals(supplier))
                .findFirst()
                .orElseThrow();
        @SuppressWarnings("unchecked")
        var invoicesDue = (List<Map<String, Object>>) registered.get("invoices");
        assertThat(invoicesDue)
                .extracting(r -> r.get("id"))
                .containsExactly(due1, due2); // oldest due first, R-3 not due
        assertThat(dec(registered.get("total"))).isEqualByComparingTo("354");
        // Filters: one supplier, an amount range.
        var filtered = json(query(
                finance, "/api/payables/payment-runs/proposal?dueBy=" + today() + "&minAmount=100&maxAmount=200"));
        @SuppressWarnings("unchecked")
        var only = (List<Map<String, Object>>) filtered.get("suppliers");
        assertThat(only).hasSize(1);
        assertThat(dec(only.getFirst().get("total"))).isEqualByComparingTo("118");

        // Reviewed: R-2 paid partly (100 of 236). One draft per supplier.
        var run = new PayablesCommands.Run(
                today(),
                today(),
                "BANK_TRANSFER",
                null,
                null,
                null,
                null,
                "Weekly run",
                List.of(
                        new PayablesCommands.RunPayment(
                                supplier, null, List.of(alloc(due1, "118"), alloc(due2, "100"))),
                        new PayablesCommands.RunPayment(unregistered, "BY-REF", List.of(alloc(other, "59")))));
        String key = id();
        var created =
                json(command(finance, "/api/payables/payment-runs", run, key).andExpect(status().isOk()));
        var again =
                json(command(finance, "/api/payables/payment-runs", run, key).andExpect(status().isOk()));
        assertThat(again.get("id")).isEqualTo(created.get("id"));
        assertThat(count("SELECT COUNT(*) FROM supplier_payments WHERE tenant_id=? AND run_id=?", t, created.get("id")))
                .isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM supplier_payments WHERE tenant_id=? AND status='DRAFT'", t))
                .isEqualTo(2);
        assertThat(dec(created.get("total"))).isEqualByComparingTo("277");
        // Invoices already covered by the drafts are not proposed again; the remainder of R-2 is.
        var next = json(query(finance, "/api/payables/payment-runs/proposal?dueBy=" + today()));
        @SuppressWarnings("unchecked")
        var rest = (List<Map<String, Object>>) next.get("suppliers");
        assertThat(rest).hasSize(1);
        assertThat(dec(rest.getFirst().get("total"))).isEqualByComparingTo("136");
        // Invoices not due by the run date are refused.
        assertThatThrownBy(() -> runs.create(
                        finance,
                        new PayablesCommands.Run(
                                today(),
                                today(),
                                "CHEQUE",
                                null,
                                null,
                                null,
                                null,
                                null,
                                List.of(new PayablesCommands.RunPayment(supplier, null, List.of(alloc(later, "10"))))),
                        id()))
                .hasMessageContaining("after the run's due-by date");
        // CSV export: one row per paid invoice.
        var csv = query(finance, "/api/payables/payment-runs/" + created.get("id") + "/export")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(csv.lines().count()).isEqualTo(4);
        assertThat(csv).contains("\"R-1\"").contains("\"BY-REF\"");
        // Each draft is then approved like any payment.
        @SuppressWarnings("unchecked")
        var drafts = (List<Map<String, Object>>) created.get("payments");
        for (var d : drafts) {
            payments.submit(finance, str(d, "id"), id());
            payments.approve(finance2, str(d, "id"), id());
        }
        assertThat(open(due1)).isZero();
        assertThat(open(due2)).isEqualByComparingTo("136");
        assertThat(open(other)).isZero();
        var detail = json(query(planner, "/api/payables/payment-runs/" + created.get("id")));
        assertThat((List<?>) detail.get("payments")).hasSize(2);
    }

    @Test
    void ageingBucketsFollowDaysPastDueOnTheBoundaries() throws Exception {
        LocalDate asOf = LocalDate.parse(today());
        int[] late = {0, 1, 30, 31, 60, 61, 90, 91};
        for (int days : late) {
            String date = asOf.minusDays(days).toString();
            expenseInvoice(supplier, "AG-" + days, date, date, expense("Ageing " + days, "UTILITIES", "100", null));
        }
        // A future-dated invoice is not yet in the as-of view; an earlier as-of date shifts the buckets.
        var ageing = json(query(finance, "/api/payables/ageing?asOf=" + asOf));
        @SuppressWarnings("unchecked")
        var row = ((List<Map<String, Object>>) ageing.get("items")).getFirst();
        assertThat(dec(row.get("current"))).isEqualByComparingTo("118"); // due today
        assertThat(dec(row.get("days_1_30"))).isEqualByComparingTo("236"); // 1 and 30 days
        assertThat(dec(row.get("days_31_60"))).isEqualByComparingTo("236"); // 31 and 60
        assertThat(dec(row.get("days_61_90"))).isEqualByComparingTo("236"); // 61 and 90
        assertThat(dec(row.get("days_over_90"))).isEqualByComparingTo("118"); // 91
        assertThat(dec(row.get("invoices"))).isEqualByComparingTo("944");
        @SuppressWarnings("unchecked")
        var totals = (Map<String, Object>) ageing.get("totals");
        assertThat(dec(totals.get("balance"))).isEqualByComparingTo("944");
        var earlier = json(query(finance, "/api/payables/ageing?asOf=" + asOf.minusDays(1)));
        @SuppressWarnings("unchecked")
        var shifted = ((List<Map<String, Object>>) earlier.get("items")).getFirst();
        assertThat(dec(shifted.get("current"))).isEqualByComparingTo("118"); // due yesterday, as of yesterday
        assertThat(dec(shifted.get("days_1_30"))).isEqualByComparingTo("236"); // 29 and 30 days
        assertThat(dec(shifted.get("invoices"))).isEqualByComparingTo("826"); // today's invoice not yet received
        // A payment with an advance reduces the balance and shows as a credit.
        postedPayment(finance, finance2, payment(supplier, today(), "200"));
        var withAdvance = json(query(finance, "/api/payables/ageing"));
        @SuppressWarnings("unchecked")
        var r2 = ((List<Map<String, Object>>) withAdvance.get("items")).getFirst();
        assertThat(dec(r2.get("advances"))).isEqualByComparingTo("200");
        assertThat(dec(r2.get("balance"))).isEqualByComparingTo("744");
    }

    @Test
    void theStatementClosingBalanceAgreesWithAccountsPayable() throws Exception {
        // Received not yet invoiced is reported separately (GRNI).
        String po = approvedOrder(supplier, resin, "4", "bag", "225");
        String receipt = releasedReceipt(po, "2", "bag");
        releasedReceipt(po, "2", "bag");
        String poInvoice =
                str(poInvoice(po, "ST-1", daysAgo(3), null, poLine(receipt, "2", "bag", "225")), "id"); // 531
        String exp = str(
                expenseInvoice(supplier, "ST-2", daysAgo(2), null, expense("Water", "UTILITIES", "100", null)),
                "id"); // 118
        invoices.debitNote(
                finance,
                poInvoice,
                new PayablesCommands.DebitNote(bd("10"), "Allowance", null, null, null),
                id()); // 11.8
        String pay = postedPayment(finance, finance2, payment(supplier, today(), "600", alloc(poInvoice, "500")));
        payments.applyAdvance(finance, pay, new PayablesCommands.Apply(List.of(alloc(exp, "50"))), id());
        String bounced = postedPayment(finance, finance2, payment(supplier, today(), "30", alloc(exp, "30")));
        payments.reverse(finance, bounced, new PayablesCommands.Reason("Void cheque"), id());
        returns.returnToSupplier(
                warehouse,
                receipt,
                new lk.dexlanka.erp.procurement.ProcurementCommands.SupplierReturn(bd("4.5"), "Torn bag", "SR-9"),
                id());

        var statement = json(query(
                finance, "/api/payables/suppliers/" + supplier + "/statement?from=" + daysAgo(30) + "&to=" + today()));
        BigDecimal closing = dec(statement.get("closing"));
        // The supplier is the tenant's only one: payables in the ledger equal the statement (credit balance).
        assertThat(closing)
                .isEqualByComparingTo(account("ACCOUNTS_PAYABLE", null).negate());
        assertThat(dec(statement.get("opening"))).isZero();
        // 531 + 118 - 11.8 - 500 - 50 - 30 + 30 - 53.1 (return of 4.5 kg at 10 + 18 % tax)
        assertThat(closing).isEqualByComparingTo("34.1");
        assertThat(dec(statement.get("advanceBalance"))).isEqualByComparingTo("50");
        assertThat(dec(statement.get("advanceBalance"))).isEqualByComparingTo(account("SUPPLIER_ADVANCES", null));
        // Opening balance carries what happened before the period.
        var later = json(query(
                finance, "/api/payables/suppliers/" + supplier + "/statement?from=" + daysAgo(2) + "&to=" + today()));
        assertThat(dec(later.get("opening"))).isEqualByComparingTo("531");
        assertThat(dec(later.get("closing"))).isEqualByComparingTo(closing);
        var csv = query(
                        finance,
                        "/api/payables/suppliers/" + supplier + "/statement/export?from=" + daysAgo(30) + "&to="
                                + today())
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(csv)
                .contains("\"Opening balance\"")
                .contains("\"Closing balance\"")
                .contains("34.10");

        var items = json(query(planner, "/api/payables/suppliers/" + supplier + "/open-items"));
        assertThat(dec(items.get("balance"))).isEqualByComparingTo("-15.9"); // 34.1 owed less the 50 advance
        assertThat(dec(items.get("grni"))).isEqualByComparingTo("450"); // 2 bags received, not invoiced
        assertThat((List<?>) items.get("receipts")).hasSize(1);
        var ageing = json(query(warehouse, "/api/payables/ageing"));
        @SuppressWarnings("unchecked")
        var row = ((List<Map<String, Object>>) ageing.get("items")).getFirst();
        assertThat(dec(row.get("grni"))).isEqualByComparingTo("450");
        assertThat(dec(row.get("balance"))).isEqualByComparingTo("-15.9");
    }

    @Test
    void stateCountsAndReadPermissionsPerRole() throws Exception {
        expenseInvoice(supplier, "S-1", daysAgo(40), daysAgo(10), expense("Late", "UTILITIES", "100", null));
        expenseInvoice(
                supplier,
                "S-2",
                today(),
                LocalDate.parse(today()).plusDays(3).toString(),
                expense("Soon", "UTILITIES", "100", null));
        String waiting = draftPayment(finance, payment(supplier, today(), "5"));
        payments.submit(finance, waiting, id());
        @SuppressWarnings("unchecked")
        var mine = (Map<String, Object>)
                json(query(finance2, "/api/state?days=14")).get("payables");
        assertThat(((Number) mine.get("awaiting_my_approval")).intValue()).isEqualTo(1);
        assertThat(((Number) mine.get("overdue")).intValue()).isEqualTo(1);
        assertThat(((Number) mine.get("due_soon")).intValue()).isEqualTo(1);
        assertThat(dec(mine.get("overdue_amount"))).isEqualByComparingTo("118");
        assertThat((List<?>) mine.get("awaiting")).hasSize(1);
        @SuppressWarnings("unchecked")
        var creator =
                (Map<String, Object>) json(query(finance, "/api/state?days=14")).get("payables");
        assertThat(((Number) creator.get("awaiting_my_approval")).intValue()).isZero();
        assertThat(((Number) creator.get("awaiting_approval")).intValue()).isEqualTo(1);
        assertThat(json(query(planner, "/api/state?days=14"))).doesNotContainKey("payables");

        for (var reader : List.of(admin, finance, planner, warehouse))
            for (String path : List.of(
                    "/api/payables/invoices",
                    "/api/payables/payments",
                    "/api/payables/payment-runs",
                    "/api/payables/debit-notes",
                    "/api/payables/ageing",
                    "/api/payables/policy",
                    "/api/payables/accounts",
                    "/api/payables/suppliers/" + supplier + "/open-items"))
                query(reader, path).andExpect(status().isOk());
        for (var outsider : List.of(sales, viewer, qa))
            query(outsider, "/api/payables/invoices").andExpect(status().isForbidden());
        for (var noPost : List.of(planner, warehouse, viewer))
            command(
                            noPost,
                            "/api/payables/invoices",
                            new PayablesCommands.ExpenseInvoice(
                                    supplier, "N-1", today(), null, "", List.of(expense("x", "UTILITIES", "1", null))))
                    .andExpect(status().isForbidden());
        command(planner, "/api/payables/payments", payment(supplier, today(), "1"))
                .andExpect(status().isForbidden());
        command(
                        warehouse,
                        "/api/payables/payment-runs",
                        new PayablesCommands.Run(
                                today(),
                                today(),
                                "CASH",
                                null,
                                null,
                                null,
                                null,
                                null,
                                List.of(new PayablesCommands.RunPayment(supplier, null, List.of(alloc(waiting, "1"))))))
                .andExpect(status().isForbidden());
        command(planner, "/api/payables/payments/" + waiting + "/approve", null).andExpect(status().isForbidden());
        // FINANCE now matches purchase-order invoices too; PLANNER and WAREHOUSE still do not.
        String po = approvedOrder(supplier, resin, "1", "bag", "225");
        String receipt = releasedReceipt(po, "1", "bag");
        var body = new lk.dexlanka.erp.procurement.ProcurementCommands.SupplierInvoice(
                "F-1", today(), null, List.of(poLine(receipt, "1", "bag", "225")), null);
        command(planner, "/api/purchases/orders/" + po + "/invoices", body).andExpect(status().isForbidden());
        command(warehouse, "/api/purchases/orders/" + po + "/invoices", body).andExpect(status().isForbidden());
        command(finance, "/api/purchases/orders/" + po + "/invoices", body).andExpect(status().isOk());
    }
}
