package lk.dexlanka.erp.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.payables.PayablesCommands;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import lk.dexlanka.erp.receivables.RefundService;
import lk.dexlanka.erp.receivables.SettlementCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** MB-27f. Real posting commands for mixed activity, historical cutoffs and cross-document references. */
class DailyReconciliationTest extends PeriodCloseTestSupport {
    private static final String DAILY = "/api/accounting/reconciliation/daily";
    private static final String DAYS = "/api/accounting/reconciliation/days";

    @Autowired
    RefundService refunds;

    @Autowired
    ReconciliationStateSections stateSections;

    @Autowired
    lk.dexlanka.erp.payables.PayableInvoiceService payableInvoices;

    private static Map<String, Object> line(Map<String, Object> report, String code) {
        return list(report, "sections").stream()
                .flatMap(section -> list(section, "lines").stream())
                .filter(l -> code.equals(l.get("code")))
                .findFirst()
                .orElseThrow();
    }

    /** The flagged lines as {@code CODE scope: source vs ledger} (empty when the report balances). */
    static List<String> flags(Map<String, Object> report) {
        return list(report, "sections").stream()
                .flatMap(section -> list(section, "lines").stream())
                .filter(l -> Boolean.TRUE.equals(l.get("flagged")))
                .map(l -> l.get("code") + " " + l.get("scope") + ": " + l.get("source") + " vs " + l.get("ledger")
                        + " refs " + l.get("references") + " · " + l.get("detail"))
                .toList();
    }

    private static List<Object> flaggedCodes(Map<String, Object> report) {
        return list(report, "sections").stream()
                .flatMap(section -> list(section, "lines").stream())
                .filter(l -> Boolean.TRUE.equals(l.get("flagged")))
                .map(l -> l.get("code"))
                .toList();
    }

    /** Every reference names the document the UI opens; only a stock reference (no document table) may not. */
    private static void assertDocumentIds(Map<String, Object> report) {
        assertThat(list(report, "sections").stream()
                        .flatMap(section -> list(section, "lines").stream())
                        .flatMap(l -> list(l, "references").stream()))
                .allSatisfy(r -> {
                    assertThat(r).containsKey("document_id");
                    if (!"STOCK_REFERENCE".equals(r.get("type")))
                        assertThat(r.get("document_id"))
                                .as("document_id of %s", r)
                                .isNotNull();
                });
    }

    @Test
    void mixedDayAgreesWithPeriodCloseAndOtherTenantsCannotSeeTheFigures() throws Exception {
        delivery("100", "25", "DN-1");
        invoices.post(finance, draftInvoice(today), id());
        customerAdvance(today, "1000");
        purchaseReceipt("10", "12");
        String payment = supplierPayment(today, "250");
        payments.submit(finance, payment, id());
        payments.approve(admin, payment, id());

        // The test fixture books a finished good's opening value to materials inventory: the total agrees, the
        // per-account split does not, until it is reclassified.
        var misclassified = get(finance, DAILY);
        assertThat(flaggedCodes(misclassified)).containsExactly("STOCK_VALUE_ACCOUNT", "STOCK_VALUE_ACCOUNT");
        assertThat(amount(line(misclassified, "STOCK_VALUE"), "difference")).isZero();
        s.journal(admin, "RECLASS", "Finished goods opening value", "FG_INVENTORY", "RAW_INVENTORY", bd("1000"));

        var report = get(finance, DAILY);
        assertThat(flags(report)).isEmpty();
        assertThat(map(report, "summary")).containsEntry("balanced", true);
        assertDocumentIds(report);
        assertThat(amount(line(report, "AR_CONTROL_DAY"), "source"))
                .isEqualByComparingTo(amount(line(report, "AR_CONTROL"), "source"));
        assertThat(list(line(report, "AR_AGEING"), "components")).isNotEmpty();
        assertThat(list(line(report, "AP_AGEING"), "components"))
                .extracting(c -> c.get("label"))
                .contains("Open advances");
        assertThat(line(report, "TAX_ACCOUNT_BALANCE")).containsEntry("flagged", false);
        assertThat(list(line(report, "CASH_ACCOUNT"), "references"))
                .extracting(r -> r.get("type"))
                .contains("CUSTOMER_RECEIPT", "SUPPLIER_PAYMENT");
        assertThat(amount(line(report, "AR_CONTROL"), "source")).isEqualByComparingTo("2090");
        assertThat(amount(line(report, "AP_ADVANCES"), "source")).isEqualByComparingTo("250");
        assertThat(amount(line(report, "CASH_ACCOUNT"), "source")).isEqualByComparingTo("750");
        assertThat(amount(line(report, "TAX_ACCOUNT"), "source")).isEqualByComparingTo("90");
        assertThat(amount(line(report, "STOCK_VALUE"), "source")).isEqualByComparingTo("120");
        assertThat(amount(line(report, "STOCK_LOT_BALANCES"), "source")).isEqualByComparingTo("2");
        assertOk(checklist(finance, today), "AR_RECONCILIATION", "AP_RECONCILIATION", "INVENTORY_RECONCILIATION");

        var other = createUser(createTenant().id(), "FINANCE");
        var isolated = get(other, DAILY + "?tenantId=" + t);
        assertThat(map(isolated, "workspace")).containsEntry("id", other.tenant());
        assertThat(amount(line(isolated, "AR_CONTROL"), "source")).isZero();
        assertThat(amount(line(isolated, "STOCK_LOT_BALANCES"), "source")).isZero();
        assertThat(amount(line(isolated, "OUTGOING_REFERENCES"), "source")).isZero();
    }

    @Test
    void aChequeUsedForBothARefundAndSupplierPaymentIsFlaggedUntilTheReversalDate() throws Exception {
        var yesterday = today.minusDays(1);
        customerAdvance(yesterday, "100");
        String receipt = str(row("SELECT id FROM customer_receipts WHERE tenant_id=?", t), "id");
        var refund = refunds.record(
                finance,
                new SettlementCommands.Refund(receipt, yesterday.toString(), bd("20"), "CHEQUE", "BANK", "ch-10", ""),
                id());
        var payment = payments.create(
                finance,
                new PayablesCommands.Payment(
                        supplier, yesterday.toString(), bd("30"), "CHEQUE", "BANK", "CH-10", "", List.of()),
                id());
        payments.submit(finance, str(payment, "id"), id());
        payments.approve(admin, str(payment, "id"), id());
        refunds.reverse(
                finance, str(refund, "id"), new ReceivablesCommands.Reverse(today.toString(), "Cheque returned"), id());

        var before = get(admin, DAILY + "?date=" + yesterday);
        assertThat(number(map(before, "summary"), "flagged")).isEqualTo(1);
        assertThat(map(before, "coverage")).containsEntry("stock_balances", "NO_HISTORICAL_SNAPSHOT");
        var duplicates = line(before, "OUTGOING_REFERENCES");
        assertThat(duplicates).containsEntry("flagged", true).containsEntry("unit", "COUNT");
        assertThat(amount(duplicates, "difference")).isEqualByComparingTo("1");
        assertThat(list(duplicates, "references"))
                .extracting(r -> r.get("number"))
                .containsExactlyInAnyOrder(refund.get("number"), payment.get("number"));
        assertThat(amount(line(before, "CASH_ACCOUNT"), "source")).isEqualByComparingTo("50");
        assertThat(amount(line(before, "AR_CONTROL"), "source")).isEqualByComparingTo("-80");

        assertDocumentIds(before);
        var after = get(finance, DAILY);
        assertThat(map(after, "summary")).containsEntry("balanced", true);
        assertThat(amount(line(after, "CASH_ACCOUNT"), "source")).isEqualByComparingTo("20");
        assertThat(amount(line(after, "AR_CONTROL"), "source")).isEqualByComparingTo("-100");
    }

    @Test
    void offsettingQuantityErrorsAndAnIndependentValueErrorRemainVisibleByLot() throws Exception {
        String first = openingResin("5", "10");
        String second = openingResin("6", "10");
        String third = openingResin("7", "10");
        update("UPDATE stock_balances SET quantity=quantity+1 WHERE tenant_id=? AND lot_id=?", t, first);
        update("UPDATE stock_balances SET quantity=quantity-1 WHERE tenant_id=? AND lot_id=?", t, second);
        update("UPDATE stock_balances SET value_amount=value_amount+0.000001 WHERE tenant_id=? AND lot_id=?", t, third);
        var report = get(finance, DAILY);
        assertThat(number(map(report, "summary"), "flagged")).isEqualTo(1);
        var lots = line(report, "STOCK_LOT_BALANCES");
        assertThat(amount(lots, "difference")).isEqualByComparingTo("3");
        assertThat(list(lots, "references")).hasSize(3);
    }

    @Test
    void exportKeepsLedgerPrecisionAndCurrencyAndRejectsUnauthorisedReads() throws Exception {
        query(viewer, DAILY).andExpect(status().isForbidden());
        query(salesRep, DAILY + "/export").andExpect(status().isForbidden());
        query(finance, DAILY + "?date=2026-02-30").andExpect(status().isBadRequest());
        query(finance, DAILY + "?date=" + today.plusDays(1)).andExpect(status().isBadRequest());
        update("UPDATE tenants SET currency='USD' WHERE id=?", t);
        s.journal(admin, "DIFF", "Unmatched posting", "RAW_INVENTORY", "OPENING_EQUITY", bd("0.000001"));
        var csv = query(finance, DAILY + "/export")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(csv).contains("Currency,\"USD\"", "0.000001,-0.000001,YES").doesNotContain("Rs. ");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='FINANCIAL_STATEMENT_EXPORTED'",
                        t))
                .isEqualTo(1);
    }

    @Test
    void aManualJournalOnReceivablesBreaksTheControlOnItsDayAndAfterUntilItIsReversed() throws Exception {
        var yesterday = today.minusDays(1);
        stateSections.clear();
        assertThat(json(query(finance, "/api/state?days=7").andExpect(status().isOk()))
                        .get("reconciliation"))
                .isNull();

        String entry = s.journal(
                finance,
                "MJ-TEST",
                "Invoice keyed as a journal",
                yesterday,
                Store.MANUAL,
                null,
                List.of(
                        new Store.JournalLine("ACCOUNTS_RECEIVABLE", bd("500"), BigDecimal.ZERO, null),
                        new Store.JournalLine("SALES_REVENUE", BigDecimal.ZERO, bd("500"), null)));

        var day = get(finance, DAILY + "?date=" + yesterday);
        assertThat(flaggedCodes(day)).containsExactlyInAnyOrder("AR_CONTROL_DAY", "AR_CONTROL", "AR_AGEING");
        for (String code : List.of("AR_CONTROL_DAY", "AR_CONTROL", "AR_AGEING")) {
            assertThat(amount(line(day, code), "difference")).isEqualByComparingTo("-500");
            assertThat(list(line(day, code), "references"))
                    .anySatisfy(r -> assertThat(r)
                            .containsEntry("type", "JOURNAL_ENTRY")
                            .containsEntry("entry_id", entry)
                            .containsEntry("document_id", entry));
        }
        assertThat(line(day, "AR_CONTROL")).extracting(l -> l.get("link")).isNotNull();

        // Today posts nothing on receivables: the day line agrees, the balances still carry the journal.
        var now = get(finance, DAILY);
        assertThat(flaggedCodes(now)).containsExactlyInAnyOrder("AR_CONTROL", "AR_AGEING");

        var range = get(finance, DAYS + "?from=" + yesterday + "&to=" + today);
        assertThat(range).containsEntry("from", yesterday.toString()).containsEntry("to", today.toString());
        assertThat(list(range, "days")).hasSize(2);
        assertThat(list(range, "days").getFirst())
                .containsEntry("date", yesterday.toString())
                .containsEntry("flagged", 3)
                .containsEntry("balanced", false)
                .containsEntry("flagged_sections", List.of("CONTROL"));
        assertThat(list(range, "days").getLast()).containsEntry("flagged", 2);
        assertThat(list(get(finance, DAYS), "days")).hasSize(14);
        query(finance, DAYS + "?from=" + today + "&to=" + yesterday).andExpect(status().isBadRequest());
        query(finance, DAYS + "?from=" + today.minusDays(31) + "&to=" + today).andExpect(status().isBadRequest());
        query(finance, DAYS + "?to=" + today.plusDays(1)).andExpect(status().isBadRequest());
        query(finance, DAYS + "?from=2026-02-30").andExpect(status().isBadRequest());
        query(salesRep, DAYS).andExpect(status().isForbidden());

        // The state key reports yesterday, recomputed once an entry dated on or before it is posted.
        assertThat(map(json(query(finance, "/api/state?days=7").andExpect(status().isOk())), "reconciliation"))
                .containsEntry("date", yesterday.toString())
                .containsEntry("flagged", 3)
                .containsEntry("balanced", false);
        assertThat(map(json(query(admin, "/api/state?days=7").andExpect(status().isOk())), "reconciliation"))
                .containsEntry("flagged", 3);
        assertThat(json(query(salesRep, "/api/state?days=7").andExpect(status().isOk())))
                .doesNotContainKey("reconciliation");
        s.journal(
                finance,
                "MJ-TEST-2",
                "Supplier bill keyed as a journal",
                yesterday,
                Store.MANUAL,
                null,
                List.of(
                        new Store.JournalLine("SALES_REVENUE", bd("100"), BigDecimal.ZERO, null),
                        new Store.JournalLine("ACCOUNTS_PAYABLE", BigDecimal.ZERO, bd("100"), null)));
        assertThat(map(json(query(finance, "/api/state?days=7").andExpect(status().isOk())), "reconciliation"))
                .containsEntry("date", yesterday.toString())
                .containsEntry("flagged", 6)
                .containsEntry("flagged_sections", List.of("CONTROL"));

        // The report never corrects anything: reversing the journal today clears the balances from today on.
        s.journal(
                finance,
                "MJ-TEST-REV",
                "Reversal of the misposted invoice",
                today,
                Store.REVERSAL,
                entry,
                List.of(
                        new Store.JournalLine("SALES_REVENUE", bd("500"), BigDecimal.ZERO, null),
                        new Store.JournalLine("ACCOUNTS_RECEIVABLE", BigDecimal.ZERO, bd("500"), null)));
        var reversed = get(finance, DAILY);
        assertThat(flaggedCodes(reversed)).containsExactlyInAnyOrder("AR_CONTROL_DAY", "AP_CONTROL", "AP_AGEING");
        assertThat(flaggedCodes(get(finance, DAILY + "?date=" + yesterday)))
                .containsExactlyInAnyOrder(
                        "AR_CONTROL_DAY", "AR_CONTROL", "AR_AGEING", "AP_CONTROL_DAY", "AP_CONTROL", "AP_AGEING");
    }

    @Test
    void anInvoiceAndDebitNoteEnteredAfterTheirDatesAreBridgedInThePayablesAgeing() throws Exception {
        update(
                "INSERT INTO gl_accounts(id,tenant_id,code,name,type) VALUES(?,?,'UTILITIES','Electricity and water','EXPENSE')",
                id(),
                t);
        var dated = today.minusDays(3);
        var invoice = payableInvoices.createExpense(
                finance,
                new PayablesCommands.ExpenseInvoice(
                        supplier,
                        "PWR-1103",
                        dated.toString(),
                        null,
                        "Electricity",
                        List.of(new PayablesCommands.ExpenseLine("Electricity", "UTILITIES", bd("400"), null))),
                id());
        payableInvoices.debitNote(
                finance,
                str(invoice, "id"),
                new PayablesCommands.DebitNote(bd("40"), "Meter misread", null, dated.toString(), null),
                id());

        // The ageing has both since their dates; the ledger has them from today, when they were entered.
        var before = get(finance, DAILY + "?date=" + today.minusDays(1));
        assertThat(flags(before)).isEmpty();
        var ageing = line(before, "AP_AGEING");
        assertThat(amount(ageing, "ledger")).isZero();
        assertThat(list(ageing, "components"))
                .anySatisfy(c -> assertThat(String.valueOf(c.get("label"))).startsWith("Dated on one side"));
        var now = get(finance, DAILY);
        assertThat(flags(now)).isEmpty();
        assertThat(list(line(now, "AP_AGEING"), "components"))
                .noneSatisfy(c -> assertThat(String.valueOf(c.get("label"))).startsWith("Dated on one side"));
    }
}
