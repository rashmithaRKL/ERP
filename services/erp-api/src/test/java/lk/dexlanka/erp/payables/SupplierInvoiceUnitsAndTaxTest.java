package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import org.junit.jupiter.api.Test;

/**
 * V27 supplier invoices: lines in the purchase-order unit converted exactly to base units (a fractional factor) with the
 * V6 variance postings unchanged, due dates, input tax recorded and posted (recoverable vs not), duplicates, invoices
 * without a purchase order, and the tax part of supplier returns.
 */
class SupplierInvoiceUnitsAndTaxTest extends PayablesFixture {
    @Test
    void purchaseUnitLinesConvertExactlyAndKeepTheVariancePostings() throws Exception {
        // 4 bags of 22.5 kg at Rs. 225 per bag = 90 kg at Rs. 10 per kg.
        String po = approvedOrder(supplier, resin, "4", "bag", "225");
        String receipt = releasedReceipt(po, "4", "bag");
        assertThat(dec(row("SELECT quantity FROM receipts WHERE tenant_id=? AND id=?", t, receipt)
                        .get("quantity")))
                .isEqualByComparingTo("90");

        // 3 of the 4 bags at the order price: 67.5 kg, no price variance; the bag not billed is a quantity variance.
        var first = json(command(
                        finance,
                        "/api/purchases/orders/" + po + "/invoices",
                        new ProcurementCommands.SupplierInvoice(
                                "RP-100", today(), null, List.of(poLine(receipt, "3", "bag", "225")), null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VARIANCE")));
        var line = row("SELECT * FROM supplier_invoice_lines WHERE tenant_id=? AND invoice_id=?", t, first.get("id"));
        assertThat(dec(line.get("quantity"))).isEqualByComparingTo("67.5");
        assertThat(dec(line.get("unit_price"))).isEqualByComparingTo("10");
        assertThat(dec(line.get("entered_quantity"))).isEqualByComparingTo("3");
        assertThat(line).containsEntry("entered_unit", "bag");
        assertThat(dec(line.get("entered_unit_price"))).isEqualByComparingTo("225");
        assertThat(dec(line.get("factor"))).isEqualByComparingTo("22.5");
        assertThat(dec(line.get("amount"))).isEqualByComparingTo("675");
        assertThat(dec(line.get("price_variance"))).isZero();
        assertThat(dec(line.get("quantity_variance"))).isEqualByComparingTo("-22.5");
        assertThat(dec(line.get("tax_amount"))).isEqualByComparingTo("121.5");
        assertThat(account("GRNI", "RP-100")).isEqualByComparingTo("675");
        assertThat(account("PURCHASE_PRICE_VARIANCE", "RP-100")).isZero();
        assertThat(account("INPUT_TAX", "RP-100")).isEqualByComparingTo("121.5");
        assertThat(account("ACCOUNTS_PAYABLE", "RP-100")).isEqualByComparingTo("-796.5");
        assertThat(dec(row("SELECT invoiced FROM receipts WHERE tenant_id=? AND id=?", t, receipt)
                        .get("invoiced")))
                .isEqualByComparingTo("67.5");
        var header = row("SELECT * FROM supplier_invoices WHERE tenant_id=? AND id=?", t, first.get("id"));
        assertThat(dec(header.get("total_amount"))).isEqualByComparingTo("796.5");
        assertThat(header.get("due_date").toString())
                .isEqualTo(LocalDate.parse(today()).plusDays(30).toString());

        // The last bag above the order price: the residual clearing is released exactly, the difference is a variance.
        var second = poInvoice(po, "RP-101", today(), null, poLine(receipt, "1", "bag", "230"));
        assertThat(second.get("status")).isEqualTo("VARIANCE");
        assertThat(account("GRNI", "RP-101")).isEqualByComparingTo("225");
        assertThat(account("PURCHASE_PRICE_VARIANCE", "RP-101")).isEqualByComparingTo("5");
        assertThat(account("GRNI", null)).isZero();

        // Fractions of a bag are refused (bags are counted whole), so are units the order was not placed in.
        String other = approvedOrder(supplier, resin, "2", "bag", "225");
        String otherReceipt = releasedReceipt(other, "2", "bag");
        assertThatThrownBy(() -> poInvoice(other, "RP-102", today(), null, poLine(otherReceipt, "1.5", "bag", "225")))
                .hasMessageContaining("allows at most 0 decimal places");
        assertThatThrownBy(() -> poInvoice(other, "RP-103", today(), null, poLine(otherReceipt, "1", "g", "1")))
                .hasMessageContaining("or the order's unit bag");
        // Base-unit entry is still accepted: 45 kg at Rs. 10.
        var base = poInvoice(other, "RP-104", today(), null, poLine(otherReceipt, "45", null, "10"));
        assertThat(base.get("status")).isEqualTo("MATCHED");
        assertThat(row(
                        "SELECT entered_unit FROM supplier_invoice_lines WHERE tenant_id=? AND invoice_id=?",
                        t,
                        base.get("id")))
                .containsEntry("entered_unit", null);
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void recoverableTaxIsRecordedAndPostedToInputTaxOtherwiseItIsCost() {
        String po = approvedOrder(supplier, resin, "2", "bag", "225");
        String receipt = releasedReceipt(po, "2", "bag");
        var invoice = poInvoice(po, "REG-1", today(), today(), poLine(receipt, "2", "bag", "225"));
        assertThat(dec(invoice.get("taxAmount"))).isEqualByComparingTo("81");
        assertThat(dec(invoice.get("nonRecoverableTax"))).isZero();
        var taxLines = rows(
                "SELECT * FROM tax_lines WHERE tenant_id=? AND source_type='SUPPLIER_INVOICE' AND source_id=?",
                t,
                invoice.get("id"));
        assertThat(taxLines).hasSize(1);
        assertThat(dec(taxLines.getFirst().get("base"))).isEqualByComparingTo("450");
        assertThat(dec(taxLines.getFirst().get("tax"))).isEqualByComparingTo("81");
        assertThat(taxLines.getFirst())
                .containsEntry("direction", "INPUT")
                .containsEntry("account_code", "INPUT_TAX")
                .containsEntry("partner_id", supplier);
        assertThat(account("INPUT_TAX", "REG-1")).isEqualByComparingTo("81");
        assertThat(account("ACCOUNTS_PAYABLE", "REG-1")).isEqualByComparingTo("-531");

        // A supplier that is not tax-registered: the tax is owed but cannot be claimed, so it is added to the cost.
        String po2 = approvedOrder(unregistered, resin, "2", "bag", "225");
        String receipt2 = releasedReceipt(po2, "2", "bag");
        var cost = poInvoice(po2, "UNR-1", today(), null, poLine(receipt2, "2", "bag", "225"));
        assertThat(dec(cost.get("nonRecoverableTax"))).isEqualByComparingTo("81");
        assertThat(count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=? AND source_id=?", t, cost.get("id")))
                .isZero();
        assertThat(account("INPUT_TAX", "UNR-1")).isZero();
        assertThat(account("PURCHASE_PRICE_VARIANCE", "UNR-1")).isEqualByComparingTo("81");
        assertThat(account("ACCOUNTS_PAYABLE", "UNR-1")).isEqualByComparingTo("-531");
        assertThat(row("SELECT due_date FROM supplier_invoices WHERE tenant_id=? AND id=?", t, cost.get("id"))
                        .get("due_date")
                        .toString())
                .isEqualTo(LocalDate.parse(today()).plusDays(14).toString());
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void duplicateSupplierInvoiceNumbersAreRefusedPerSupplier() {
        expenseInvoice(supplier, "INV-77", today(), null, expense("Water", "UTILITIES", "100", null));
        assertThatThrownBy(() ->
                        expenseInvoice(supplier, "inv-77", today(), null, expense("Water", "UTILITIES", "100", null)))
                .hasMessageContaining("Supplier invoice inv-77 from this supplier is already recorded as");
        String po = approvedOrder(supplier, resin, "1", "bag", "225");
        String receipt = releasedReceipt(po, "1", "bag");
        assertThatThrownBy(() -> poInvoice(po, "INV-77", today(), null, poLine(receipt, "1", "bag", "225")))
                .hasMessageContaining("is already recorded as");
        // Another supplier may use the same number.
        expenseInvoice(unregistered, "INV-77", today(), null, expense("Water", "UTILITIES", "100", ""))
                .get("id");
        assertThat(count("SELECT COUNT(*) FROM supplier_invoices WHERE tenant_id=?", t))
                .isEqualTo(2);
    }

    @Test
    void invoicesWithoutAPurchaseOrderPostToTheExpenseAccountWithTax() throws Exception {
        var result = json(command(
                        finance,
                        "/api/payables/invoices",
                        new PayablesCommands.ExpenseInvoice(
                                supplier,
                                "EB-2026-11",
                                daysAgo(3),
                                null,
                                "November electricity",
                                List.of(
                                        expense("Electricity", "UTILITIES", "1000", vat),
                                        expense("Meter rent", "UTILITIES", "50", null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("POSTED")));
        var inv = row("SELECT * FROM supplier_invoices WHERE tenant_id=? AND id=?", t, result.get("id"));
        assertThat(inv).containsEntry("kind", "EXPENSE").containsEntry("expense_account", "UTILITIES");
        assertThat(inv.get("purchase_order_id")).isNull();
        // Both lines resolve VAT 18 % (line code, then the supplier's default): 1050 net + 189 tax.
        assertThat(dec(inv.get("amount"))).isEqualByComparingTo("1050");
        assertThat(dec(inv.get("tax_amount"))).isEqualByComparingTo("189");
        assertThat(dec(inv.get("total_amount"))).isEqualByComparingTo("1239");
        assertThat(account("UTILITIES", "EB-2026-11")).isEqualByComparingTo("1050");
        assertThat(account("INPUT_TAX", "EB-2026-11")).isEqualByComparingTo("189");
        assertThat(account("ACCOUNTS_PAYABLE", "EB-2026-11")).isEqualByComparingTo("-1239");
        assertThat(rows(
                        "SELECT * FROM supplier_invoice_expense_lines WHERE tenant_id=? AND invoice_id=? ORDER BY line_no",
                        t,
                        inv.get("id")))
                .extracting(r -> dec(r.get("tax_amount")).stripTrailingZeros().toPlainString())
                .containsExactly("180", "9");
        assertThat(inv.get("due_date").toString())
                .isEqualTo(LocalDate.parse(daysAgo(3)).plusDays(30).toString());

        // Not recoverable from an unregistered supplier: the tax is added to the expense.
        var cost = expenseInvoice(unregistered, "BY-1", today(), null, expense("Cleaning", "UTILITIES", "100", vat));
        assertThat(account("UTILITIES", "BY-1")).isEqualByComparingTo("118");
        assertThat(account("INPUT_TAX", "BY-1")).isZero();
        assertThat(dec(cost.get("totalAmount"))).isEqualByComparingTo("118");

        // Only expense accounts, never a due date before the invoice date; the read model shows the document.
        assertThatThrownBy(() -> expenseInvoice(supplier, "X-1", today(), null, expense("Oops", "BANK", "1", null)))
                .hasMessageContaining("Expense account BANK is an asset account");
        assertThatThrownBy(() ->
                        expenseInvoice(supplier, "X-2", today(), daysAgo(1), expense("Late", "UTILITIES", "1", null)))
                .hasMessageContaining("The due date cannot be before the invoice date");
        var detail = json(query(finance, "/api/payables/invoices/" + result.get("id")));
        assertThat((List<?>) detail.get("lines")).hasSize(2);
        assertThat((List<?>) detail.get("taxLines")).hasSize(2);
        @SuppressWarnings("unchecked")
        var invoiceRow = (Map<String, Object>) detail.get("invoice");
        assertThat(invoiceRow).containsEntry("payment_status", "OPEN");
        assertThat(journalImbalance()).isZero();
    }

    @Test
    void supplierReturnsOfInvoicedStockCreditTheirTaxAndSettleTheInvoice() {
        String po = approvedOrder(supplier, resin, "2", "bag", "225");
        String receipt = releasedReceipt(po, "2", "bag");
        var invoice = poInvoice(po, "RET-1", today(), null, poLine(receipt, "2", "bag", "225"));
        // Return 9 kg (Rs. 90 at the order cost): the debit note carries 18 % tax, Rs. 16.20.
        var result = returns.returnToSupplier(
                warehouse, receipt, new ProcurementCommands.SupplierReturn(bd("9"), "Wet bags", "DN-SUP-9"), id());
        assertThat(dec(result.get("payableAmount"))).isEqualByComparingTo("90");
        assertThat(dec(result.get("taxAmount"))).isEqualByComparingTo("16.2");
        var note = row(
                "SELECT * FROM supplier_debit_notes WHERE tenant_id=? AND supplier_return_id=?", t, result.get("id"));
        assertThat(note).containsEntry("kind", "RETURN").containsEntry("supplier_reference", "DN-SUP-9");
        assertThat(dec(note.get("total_amount"))).isEqualByComparingTo("106.2");
        String number = str(note, "number");
        assertThat(account("ACCOUNTS_PAYABLE", number)).isEqualByComparingTo("106.2");
        assertThat(account("INPUT_TAX", number)).isEqualByComparingTo("-16.2");
        assertThat(account("RAW_INVENTORY", number)).isEqualByComparingTo("-90");
        var taxLine = row(
                "SELECT * FROM tax_lines WHERE tenant_id=? AND source_type='SUPPLIER_DEBIT_NOTE' AND source_id=?",
                t,
                note.get("id"));
        assertThat(dec(taxLine.get("tax"))).isEqualByComparingTo("-16.2");
        // The debit note settled that much of the invoice.
        assertThat(open(str(invoice, "id"))).isEqualByComparingTo("424.8");
        assertThat(journalImbalance()).isZero();
    }
}
