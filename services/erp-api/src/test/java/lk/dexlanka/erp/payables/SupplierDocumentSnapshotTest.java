package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * V100 (MB-27b): supplier invoices (expense and purchase-order) and debit notes keep the supplier and tax codes as they
 * were when they posted; the purchase-order invoice is posted by procurement and captured by the commit trigger.
 */
class SupplierDocumentSnapshotTest extends PayablesFixture {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object value) {
        return (List<Map<String, Object>>) value;
    }

    @Test
    void supplierDocumentsReadAsPostedAfterTheSupplierAndTaxCodeChange() throws Exception {
        update(
                "UPDATE partners SET billing_address='5 Harbour Road, Colombo 15',tax_id='409876543-7000' WHERE tenant_id=? AND id=?",
                t,
                supplier);
        String name = str(row("SELECT name FROM partners WHERE tenant_id=? AND id=?", t, supplier), "name");
        String expense = str(
                expenseInvoice(
                        supplier,
                        "ELEC-2026-12",
                        today(),
                        null,
                        expense("Electricity", "UTILITIES", "1000", vat),
                        expense("Water", "UTILITIES", "200", null)),
                "id");
        String note = str(
                invoices.debitNote(
                        finance,
                        expense,
                        new PayablesCommands.DebitNote(bd("100"), "Meter misread", "CN-77", today(), null),
                        id()),
                "id");
        String po = approvedOrder(supplier, resin, "10", "kg", "100");
        poInvoice(po, "SUP-PO-1", today(), null, poLine(releasedReceipt(po, "10", "kg"), "10", "kg", "100"));
        String poInvoice = str(
                row("SELECT id FROM supplier_invoices WHERE tenant_id=? AND supplier_reference='SUP-PO-1'", t), "id");

        update(
                "UPDATE partners SET name='Renamed supplier',billing_address='Elsewhere',tax_id='000' WHERE tenant_id=? AND id=?",
                t,
                supplier);
        update("UPDATE tax_codes SET name='Renamed code' WHERE tenant_id=? AND id=?", t, vat);
        update("UPDATE items SET name='Renamed resin' WHERE tenant_id=? AND id=?", t, resin);

        var read = json(query(finance, "/api/payables/invoices/" + expense).andExpect(status().isOk()));
        assertThat(map(read.get("invoice"))).containsEntry("supplier", name);
        var snapshot = map(read.get("snapshot"));
        assertThat(snapshot)
                .containsEntry("document_type", "SUPPLIER_INVOICE")
                .containsEntry("snapshot_source", "POSTED")
                .containsEntry("party_type", "SUPPLIER")
                .containsEntry("party_name", name)
                .containsEntry("billing_address", "5 Harbour Road, Colombo 15")
                .containsEntry("tax_id", "409876543-7000")
                .containsEntry("party_changed", true);
        var lines = list(snapshot.get("lines"));
        assertThat(lines)
                .extracting(l -> l.get("line_no") + ":" + l.get("kind") + ":" + l.get("description"))
                .containsExactly("1:EXPENSE:Electricity", "2:EXPENSE:Water");
        assertThat(lines.getFirst()).containsEntry("tax_code", "VAT18").containsEntry("tax_code_name", "VAT 18 %");
        assertThat(lines.getFirst())
                .containsEntry("line_id", list(read.get("lines")).getFirst().get("id"));
        assertThat(dec(lines.getFirst().get("tax_rate"))).isEqualByComparingTo("18");
        assertThat(list(read.get("lines")).getFirst()).containsEntry("tax_code", "VAT18");
        assertThat(list(read.get("taxLines")).getFirst()).containsEntry("code_name", "VAT 18 %");

        var debit = json(query(finance, "/api/payables/debit-notes/" + note).andExpect(status().isOk()));
        assertThat(map(debit.get("debitNote"))).containsEntry("supplier", name);
        assertThat(map(debit.get("snapshot")))
                .containsEntry("document_type", "SUPPLIER_DEBIT_NOTE")
                .containsEntry("party_name", name)
                .containsEntry("lines", List.of());
        query(viewer, "/api/payables/debit-notes/" + note).andExpect(status().isForbidden());

        var po1 = json(query(finance, "/api/payables/invoices/" + poInvoice).andExpect(status().isOk()));
        assertThat(map(po1.get("invoice"))).containsEntry("supplier", name);
        var poLine = list(map(po1.get("snapshot")).get("lines")).getFirst();
        assertThat(poLine)
                .containsEntry("kind", "ITEM")
                .containsEntry("item_name", "PET resin")
                .containsEntry("unit", "kg")
                .containsEntry("line_id", list(po1.get("lines")).getFirst().get("id"));
        assertThat(dec(poLine.get("unit_price"))).isEqualByComparingTo("100");
        assertThat(list(po1.get("lines")).getFirst()).containsEntry("item", "PET resin");
    }
}
