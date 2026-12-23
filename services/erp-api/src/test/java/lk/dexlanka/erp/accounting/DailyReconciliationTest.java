package lk.dexlanka.erp.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.payables.PayablesCommands;
import lk.dexlanka.erp.receivables.ReceivablesCommands;
import lk.dexlanka.erp.receivables.RefundService;
import lk.dexlanka.erp.receivables.SettlementCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** MB-27f. Real posting commands for mixed activity, historical cutoffs and cross-document references. */
class DailyReconciliationTest extends PeriodCloseTestSupport {
    private static final String DAILY = "/api/accounting/reconciliation/daily";

    @Autowired
    RefundService refunds;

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

    @Test
    void mixedDayAgreesWithPeriodCloseAndOtherTenantsCannotSeeTheFigures() throws Exception {
        delivery("100", "25", "DN-1");
        invoices.post(finance, draftInvoice(today), id());
        customerAdvance(today, "1000");
        purchaseReceipt("10", "12");
        String payment = supplierPayment(today, "250");
        payments.submit(finance, payment, id());
        payments.approve(admin, payment, id());

        var report = get(finance, DAILY);
        assertThat(flags(report)).isEmpty();
        assertThat(map(report, "summary")).containsEntry("balanced", true);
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
}
