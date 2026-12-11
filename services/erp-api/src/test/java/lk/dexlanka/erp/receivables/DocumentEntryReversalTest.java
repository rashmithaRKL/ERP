package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import lk.dexlanka.erp.accounting.AccountingCommands;
import org.junit.jupiter.api.Test;

/**
 * EP-1c: the ledger entries of a dispatch, a customer invoice and a customer receipt belong to those documents. The
 * manual GL reversal refuses them and names the document; the document's own reversal still corrects the document and
 * the ledger together.
 */
class DocumentEntryReversalTest extends ReceivablesFixture {
    String reverse(String entry) {
        return "/api/accounting/entries/" + entry + "/reverse";
    }

    @Test
    void dispatchInvoiceAndReceiptEntriesAreReversedThroughTheirDocumentsOnly() throws Exception {
        String delivery = delivered(customer, "10", "100", "DN-EP1C");
        String order = str(
                row(
                        "SELECT so.number FROM deliveries d JOIN sales_orders so ON so.tenant_id=d.tenant_id AND so.id=d.sales_order_id WHERE d.id=?",
                        delivery),
                "number");
        String invoiceId = posted(customer, today, dl(delivery));
        var invoice = invoice(invoiceId);
        var owed = openBalance(customer);
        var receipt = receive(customer, today, "500", null);

        var owners = new LinkedHashMap<String, String>();
        owners.put(
                str(row("SELECT id FROM journal_entries WHERE tenant_id=? AND reference='DN-EP1C' LIMIT 1", t), "id"),
                "dispatch DN-EP1C of sales order " + order);
        owners.put(str(invoice, "entry_id"), "customer invoice " + invoice.get("number"));
        owners.put(str(receipt, "entryId"), "customer receipt " + receipt.get("number"));
        for (var e : owners.entrySet()) {
            assertThat(json(query(finance, "/api/accounting/entries/" + e.getKey())
                            .andExpect(status().isOk())))
                    .containsEntry("owner", e.getValue())
                    .containsEntry("can_reverse", false);
            command(finance, reverse(e.getKey()), new AccountingCommands.Reverse(null, "Wrong amount posted"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.owner").value(e.getValue()))
                    .andExpect(jsonPath("$.detail")
                            .value(org.hamcrest.Matchers.containsString(
                                    "belongs to " + e.getValue() + "; reverse or correct it through that document")));
        }
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND source='REVERSAL'", t))
                .isZero();
        assertThat(openBalance(customer)).isEqualByComparingTo(owed.subtract(bd("500")));

        // The receipt's own reversal still works, keeps the subledger and the ledger in step, and owns its entry.
        command(
                        finance,
                        "/api/receivables/receipts/" + receipt.get("id") + "/reverse",
                        new ReceivablesCommands.Reverse(today.toString(), "Cheque returned unpaid"))
                .andExpect(status().isOk());
        String reversal = str(
                row("SELECT reversal_entry_id FROM customer_receipts WHERE id=?", receipt.get("id")),
                "reversal_entry_id");
        String owner = "customer receipt " + receipt.get("number");
        assertThat(json(query(finance, "/api/accounting/entries/" + reversal).andExpect(status().isOk())))
                .containsEntry("owner", owner)
                .containsEntry("can_reverse", false);
        command(admin, reverse(reversal), new AccountingCommands.Reverse(null, "Undo the bounced cheque"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.owner").value(owner));
        assertThat(openBalance(customer)).isEqualByComparingTo(owed);
        assertThat(journalImbalance()).isZero();
    }
}
