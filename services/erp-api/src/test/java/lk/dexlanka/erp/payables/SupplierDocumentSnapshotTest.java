package lk.dexlanka.erp.payables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import lk.dexlanka.erp.snapshots.LegacyWorkspace;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * V100 (MB-27b): supplier invoices (expense and purchase-order) and debit notes keep the supplier and tax codes as they
 * were when they posted; the purchase-order invoice and the supplier-return debit note are posted by procurement and
 * captured by the commit trigger. A supplier that is not tax-registered pays non-recoverable tax, which the tax register
 * does not record: its rate is the code's rate on the document date (RATE_TABLE), which a backfill reads as of V100.
 */
class SupplierDocumentSnapshotTest extends PayablesFixture {
    @Autowired
    PlatformTransactionManager transactions;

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
        String receipt = releasedReceipt(po, "10", "kg");
        poInvoice(po, "SUP-PO-1", today(), null, poLine(receipt, "10", "kg", "100"));
        String poInvoice = str(
                row("SELECT id FROM supplier_invoices WHERE tenant_id=? AND supplier_reference='SUP-PO-1'", t), "id");
        returns.returnToSupplier(
                warehouse, receipt, new ProcurementCommands.SupplierReturn(bd("2"), "Torn bag", "SR-9"), id());
        String returnNote =
                str(row("SELECT id FROM supplier_debit_notes WHERE tenant_id=? AND kind='RETURN'", t), "id");
        String unrecoverable = str(
                expenseInvoice(unregistered, "BY-1", today(), null, expense("Repairs", "UTILITIES", "500", vat)), "id");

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
        assertThat(lines.getFirst()).containsEntry("rate_source", "TAX_REGISTER");
        assertThat(lines.get(1)).containsEntry("rate_source", "TAX_REGISTER");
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
        assertThat(poLine).containsEntry("rate_source", "TAX_REGISTER");

        var returned =
                json(query(finance, "/api/payables/debit-notes/" + returnNote).andExpect(status().isOk()));
        assertThat(map(returned.get("debitNote")))
                .containsEntry("supplier", name)
                .containsEntry("kind", "RETURN");
        assertThat(map(returned.get("snapshot")))
                .containsEntry("document_type", "SUPPLIER_DEBIT_NOTE")
                .containsEntry("party_name", name)
                .containsEntry("tax_id", "409876543-7000");

        var notRecoverable = list(map(json(query(finance, "/api/payables/invoices/" + unrecoverable)
                                        .andExpect(status().isOk()))
                                .get("snapshot"))
                        .get("lines"))
                .getFirst();
        assertThat(notRecoverable).containsEntry("rate_source", "RATE_TABLE");
        assertThat(dec(notRecoverable.get("tax_rate"))).isEqualByComparingTo("18");
    }

    @Test
    void theBackfillKeepsRegisterRatesAndReadsTheRestAsOfTheUpgrade() throws Exception {
        // A code only the unregistered supplier charges: nothing is recorded on it, so its rate may still be
        // back-dated.
        String charged = str(
                taxAdmin.createCode(
                        admin,
                        new lk.dexlanka.erp.tax.TaxCommands.Code(
                                "VATNR",
                                "VAT charged, not recoverable",
                                "PURCHASES",
                                "STANDARD",
                                null,
                                null,
                                List.of(new lk.dexlanka.erp.tax.TaxCommands.Component(
                                        "VAT", false, "2020-01-01", bd("18")))),
                        id()),
                "id");
        String registered = str(
                expenseInvoice(supplier, "EL-1", today(), null, expense("Electricity", "UTILITIES", "1000", vat)),
                "id");
        String unrecoverable = str(
                expenseInvoice(unregistered, "BY-1", today(), null, expense("Repairs", "UTILITIES", "500", charged)),
                "id");
        invoices.debitNote(
                finance,
                registered,
                new PayablesCommands.DebitNote(bd("100"), "Meter misread", "CN-77", today(), null),
                id());
        String po = approvedOrder(supplier, resin, "10", "kg", "100");
        String receipt = releasedReceipt(po, "10", "kg");
        poInvoice(po, "SUP-PO-1", today(), null, poLine(receipt, "10", "kg", "100"));
        returns.returnToSupplier(
                warehouse, receipt, new ProcurementCommands.SupplierReturn(bd("2"), "Torn bag", "SR-9"), id());

        try (var legacy = LegacyWorkspace.copy(s, transactions, testDatabase(), t)) {
            // After posting, that code's rate is changed back to yesterday: 20 % on the documents' date.
            String component = str(
                    legacy.rows("SELECT id FROM tax_components WHERE tenant_id=? AND tax_code_id=?", t, charged)
                            .getFirst(),
                    "id");
            legacy.update(
                    "INSERT INTO tax_rate_versions(id,tenant_id,component_id,effective_from,rate) VALUES(?,?,?,current_date-1,20)",
                    id(),
                    t,
                    component);
            legacy.migrate();

            assertThat(legacy.rows(
                            "SELECT document_type,snapshot_source FROM document_snapshots WHERE tenant_id=? ORDER BY 1",
                            t))
                    .extracting(r -> r.get("document_type") + ":" + r.get("snapshot_source"))
                    .containsExactly(
                            "SUPPLIER_DEBIT_NOTE:BACKFILL",
                            "SUPPLIER_DEBIT_NOTE:BACKFILL",
                            "SUPPLIER_INVOICE:BACKFILL",
                            "SUPPLIER_INVOICE:BACKFILL",
                            "SUPPLIER_INVOICE:BACKFILL");
            assertThat(legacy.rows("""
                            SELECT d.document_id,d.party_name,l.kind,l.tax_rate,l.rate_source
                            FROM document_snapshots d JOIN document_snapshot_lines l ON l.snapshot_id=d.id
                            WHERE d.tenant_id=? ORDER BY d.document_number,l.line_no""", t))
                    .extracting(r -> (r.get("document_id").equals(registered)
                                    ? "registered"
                                    : r.get("document_id").equals(unrecoverable) ? "unrecoverable" : "po")
                            + ":" + r.get("kind") + ":"
                            + dec(r.get("tax_rate")).stripTrailingZeros().toPlainString()
                            + ":" + r.get("rate_source"))
                    .containsExactlyInAnyOrder(
                            "registered:EXPENSE:18:TAX_REGISTER",
                            "unrecoverable:EXPENSE:20:RATE_TABLE",
                            "po:ITEM:18:TAX_REGISTER");
            assertThat(str(
                            legacy.rows(
                                            "SELECT detail FROM audit_events WHERE tenant_id=? AND action='DOCUMENT_SNAPSHOTS_BACKFILLED'",
                                            t)
                                    .getFirst(),
                            "detail"))
                    .contains("2 supplier debit note", "3 supplier invoice");
        }
    }
}
