package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import lk.dexlanka.erp.accounting.AccountingCommands;
import org.junit.jupiter.api.Test;

/**
 * EP-1c: the ledger entries of a goods receipt, a matched supplier invoice and a supplier payment belong to those
 * documents; the manual GL reversal refuses them and names the document.
 */
class DocumentEntryReversalPayablesTest extends PayablesFixture {
    @Test
    void goodsReceiptSupplierInvoiceAndPaymentEntriesNameTheirDocuments() throws Exception {
        String po = approvedOrder(supplier, resin, "100", "kg", "10");
        String receipt = releasedReceipt(po, "100", "kg");
        String poNumber = str(row("SELECT number FROM purchase_orders WHERE id=?", po), "number");
        poInvoice(po, "SUP-INV-EP1C", today(), null, poLine(receipt, "100", "kg", "10"));
        String payment = postedPayment(finance, finance2, payment(supplier, today(), "250"));
        var paid = row("SELECT number,entry_id FROM supplier_payments WHERE id=?", payment);

        var owners = new LinkedHashMap<String, String>();
        owners.put(
                str(
                        row(
                                "SELECT id FROM journal_entries WHERE tenant_id=? AND reference=? AND description='Goods received into quality quarantine'",
                                t,
                                poNumber),
                        "id"),
                "goods receipt on purchase order " + poNumber);
        owners.put(
                str(
                        row(
                                "SELECT id FROM journal_entries WHERE tenant_id=? AND reference='SUP-INV-EP1C' ORDER BY created_at LIMIT 1",
                                t),
                        "id"),
                "supplier invoice SUP-INV-EP1C");
        owners.put(str(paid, "entry_id"), "supplier payment " + paid.get("number"));
        for (var e : owners.entrySet()) {
            assertThat(json(query(finance, "/api/accounting/entries/" + e.getKey())
                            .andExpect(status().isOk())))
                    .containsEntry("source", "SYSTEM")
                    .containsEntry("owner", e.getValue())
                    .containsEntry("can_reverse", false);
            command(
                            admin,
                            "/api/accounting/entries/" + e.getKey() + "/reverse",
                            new AccountingCommands.Reverse(null, "Entered against the wrong supplier"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.owner").value(e.getValue()));
        }
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND source='REVERSAL'", t))
                .isZero();
        assertThat(journalImbalance()).isZero();
    }
}
