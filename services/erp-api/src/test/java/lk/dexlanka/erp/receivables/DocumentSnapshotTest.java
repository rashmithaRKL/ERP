package lk.dexlanka.erp.receivables;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import lk.dexlanka.erp.snapshots.LegacyWorkspace;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * V100 (MB-27b): a posted customer invoice, credit note and receipt keep the customer, items and tax codes as they
 * were when they posted (scenario 26); snapshots are immutable, written once per document on retries and concurrent
 * posts, never for drafts, and scoped to the workspace.
 */
class DocumentSnapshotTest extends ReceivablesFixture {
    @Autowired
    PlatformTransactionManager transactions;

    private void customerDetails(String name, String address, String taxId) {
        update(
                "UPDATE partners SET name=?,billing_address=?,tax_id=?,tax_registered=true,email='ap@customer.test',phone='011 234 5678' WHERE tenant_id=? AND id=?",
                name,
                address,
                taxId,
                t,
                customer);
    }

    private long snapshots(String type, String documentId) {
        return count(
                "SELECT COUNT(*) FROM document_snapshots WHERE tenant_id=? AND document_type=? AND document_id=?",
                t,
                type,
                documentId);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> first(Object list) {
        return ((List<Map<String, Object>>) list).getFirst();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @Test
    void reprintsAfterEditingTheCustomerItemAndTaxShowTheDetailsAsPosted() throws Exception {
        customerDetails("Customer Co", "12 Galle Road, Colombo 03", "114567890-7000");
        String delivery = delivered(customer, "10", "100", "DN-S26");
        String inv = draft(finance, customer, today, dl(delivery, "120"));

        // A draft has no snapshot; its lines read live data and carry tax_rate null.
        var draftRead = json(query(finance, "/api/receivables/invoices/" + inv).andExpect(status().isOk()));
        assertThat(draftRead.get("snapshot")).isNull();
        assertThat(first(draftRead.get("lines"))).containsEntry("tax_rate", null);
        assertThat(snapshots(DocumentSnapshots.CUSTOMER_INVOICE, inv)).isZero();

        invoices.post(finance, inv, id());
        String lineId =
                str(row("SELECT id FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=?", t, inv), "id");
        String note = str(
                creditNotes.issue(
                        finance,
                        new ReceivablesCommands.CreditNote(
                                inv,
                                "ALLOWANCE",
                                null,
                                today.toString(),
                                "Price allowance agreed",
                                List.of(new ReceivablesCommands.CreditLine(lineId, bd("100"), null))),
                        id()),
                "id");
        String receipt = str(receive(customer, today, "500", null), "id");

        // Everything the documents printed changes afterwards.
        customerDetails("Renamed Co", "99 New Street, Kandy", "999999999-7000");
        update("UPDATE items SET name='Bottle renamed' WHERE tenant_id=? AND id=?", t, bottle);
        update("UPDATE tax_codes SET name='Changed VAT name' WHERE tenant_id=? AND id=?", t, vat);
        update(
                "INSERT INTO tax_rate_versions(id,tenant_id,component_id,effective_from,rate) SELECT ?,tenant_id,id,?,20 FROM tax_components WHERE tenant_id=? AND tax_code_id=?",
                id(),
                today.plusDays(1),
                t,
                vat);
        update("UPDATE tenants SET name='Renamed workspace' WHERE id=?", t);

        var read = json(query(finance, "/api/receivables/invoices/" + inv).andExpect(status().isOk()));
        assertThat(map(read.get("invoice")))
                .containsEntry("customer", "Customer Co")
                .containsEntry("billing_address", "12 Galle Road, Colombo 03")
                .containsEntry("customer_tax_id", "114567890-7000")
                .containsEntry("customer_email", "ap@customer.test");
        var line = first(read.get("lines"));
        assertThat(line).containsEntry("product", "Bottle").containsEntry("tax_code_name", "VAT18 tax");
        assertThat(dec(line.get("tax_rate"))).isEqualByComparingTo("18");
        assertThat(dec(line.get("unit_price"))).isEqualByComparingTo("120");
        assertThat(first(read.get("taxes"))).containsEntry("name", "VAT18 tax");
        var snapshot = map(read.get("snapshot"));
        assertThat(snapshot)
                .containsEntry("document_type", "CUSTOMER_INVOICE")
                .containsEntry("snapshot_source", "POSTED")
                .containsEntry("party_name", "Customer Co")
                .containsEntry("tax_id", "114567890-7000")
                .containsEntry("tax_registered", true)
                .containsEntry("seller_name", "Receivables fixture")
                .containsEntry("currency", "LKR")
                .containsEntry("party_changed", true)
                .containsEntry("register_code", null);
        var snapshotLine = first(snapshot.get("lines"));
        assertThat(snapshotLine)
                .containsEntry("line_id", line.get("id"))
                .containsEntry("kind", "DELIVERY")
                .containsEntry("sku", "FG-B")
                .containsEntry("item_name", "Bottle")
                .containsEntry("tax_code", "VAT18")
                .containsEntry("tax_kind", "STANDARD");
        assertThat(dec(snapshotLine.get("unit_price"))).isEqualByComparingTo("120");
        assertThat(dec(snapshotLine.get("net_amount"))).isEqualByComparingTo("1200");
        assertThat(dec(snapshotLine.get("tax_amount"))).isEqualByComparingTo("216");
        assertThat(dec(snapshotLine.get("gross_amount"))).isEqualByComparingTo("1416");

        var credit =
                json(query(finance, "/api/receivables/credit-notes/" + note).andExpect(status().isOk()));
        assertThat(map(credit.get("creditNote"))).containsEntry("customer", "Customer Co");
        var creditSnapshot = map(credit.get("snapshot"));
        assertThat(creditSnapshot)
                .containsEntry("document_type", "CUSTOMER_CREDIT_NOTE")
                .containsEntry("party_name", "Customer Co")
                .containsEntry("snapshot_source", "POSTED");
        assertThat(first(creditSnapshot.get("lines")))
                .containsEntry("kind", "ALLOWANCE")
                .containsEntry("item_name", "Bottle")
                .containsEntry("tax_code_name", "VAT18 tax")
                .containsEntry("line_id", first(credit.get("lines")).get("id"));
        assertThat(dec(first(creditSnapshot.get("lines")).get("tax_rate"))).isEqualByComparingTo("18");

        var paid = json(query(finance, "/api/receivables/receipts/" + receipt).andExpect(status().isOk()));
        assertThat(map(paid.get("receipt"))).containsEntry("customer", "Customer Co");
        assertThat(map(paid.get("snapshot")))
                .containsEntry("document_type", "CUSTOMER_RECEIPT")
                .containsEntry("billing_address", "12 Galle Road, Colombo 03")
                .containsEntry("lines", List.of());

        // A document posted after the edits takes the new details; the old ones are untouched.
        String later = posted(customer, today, dl(delivered(customer, "5", "100", "DN-S26-2")));
        var laterRead =
                json(query(finance, "/api/receivables/invoices/" + later).andExpect(status().isOk()));
        assertThat(map(laterRead.get("invoice"))).containsEntry("customer", "Renamed Co");
        assertThat(map(laterRead.get("snapshot")))
                .containsEntry("party_changed", false)
                .containsEntry("seller_name", "Renamed workspace");
        assertThat(first(laterRead.get("lines"))).containsEntry("tax_code_name", "Changed VAT name");
        assertThat(count("SELECT COUNT(*) FROM document_snapshots WHERE tenant_id=?", t))
                .isEqualTo(4);
    }

    @Test
    void snapshotsAreImmutable() {
        String inv = posted(customer, today, dl(delivered(customer, "2", "100", "DN-IMM")));
        String snapshot = TenantContext.call(
                t, () -> DocumentSnapshots.capture(s, finance, DocumentSnapshots.CUSTOMER_INVOICE, inv));
        assertThat(snapshot).isNotNull();

        assertThatThrownBy(() -> update("UPDATE document_snapshots SET party_name='Changed' WHERE id=?", snapshot))
                .hasMessageContaining("Posted history is immutable");
        assertThatThrownBy(() -> update("DELETE FROM document_snapshots WHERE id=?", snapshot))
                .hasMessageContaining("Posted history is immutable");
        assertThatThrownBy(() -> update(
                        "UPDATE document_snapshot_lines SET unit_price=1 WHERE tenant_id=? AND snapshot_id=?",
                        t,
                        snapshot))
                .hasMessageContaining("Posted history is immutable");
        assertThatThrownBy(() ->
                        update("DELETE FROM document_snapshot_lines WHERE tenant_id=? AND snapshot_id=?", t, snapshot))
                .hasMessageContaining("Posted history is immutable");
        // Nothing can be added to a snapshot after the transaction that captured it.
        assertThatThrownBy(() -> update(
                        "INSERT INTO document_snapshot_lines(id,tenant_id,snapshot_id,line_no,line_id,kind,description,net_amount,tax_amount,gross_amount) VALUES(?,?,?,9,'x','CHARGE','Added later',1,0,1)",
                        id(),
                        t,
                        snapshot))
                .hasMessageContaining("Posted history is immutable");
        // The capturing transaction is stamped by the database: a header sent with another transaction id gets its own,
        // and a later transaction still cannot add lines to it.
        String forged = id();
        update(
                "INSERT INTO document_snapshots(id,tenant_id,document_type,document_id,document_number,snapshot_source,party_name,seller_name,currency,captured_at,captured_txid) VALUES(?,?,'CUSTOMER_RECEIPT',?,'X','POSTED','X','X','LKR',now()+interval '1 day',1)",
                forged,
                t,
                id());
        assertThat(((Number) row("SELECT captured_txid FROM document_snapshots WHERE id=?", forged)
                                .get("captured_txid"))
                        .longValue())
                .isNotEqualTo(1L);
        assertThatThrownBy(() -> update(
                        "INSERT INTO document_snapshot_lines(id,tenant_id,snapshot_id,line_no,line_id,kind,description,net_amount,tax_amount,gross_amount) VALUES(?,?,?,1,'x','CHARGE','Added later',1,0,1)",
                        id(),
                        t,
                        forged))
                .hasMessageContaining("Posted history is immutable");
        // MB-1b: the runtime role may not truncate at all; the guards stop the schema owner.
        for (String table : List.of("document_snapshots CASCADE", "document_snapshot_lines")) {
            assertThatThrownBy(() -> update("TRUNCATE " + table)).hasStackTraceContaining("permission denied");
            assertThatThrownBy(() -> asOwnerRolledBack(db -> db.execute("TRUNCATE " + table)))
                    .hasMessageContaining("Posted history is immutable");
        }
        assertThat(count(
                        "SELECT COUNT(*) FROM document_snapshot_lines WHERE tenant_id=? AND snapshot_id=?",
                        t,
                        snapshot))
                .isEqualTo(1);
    }

    @Test
    void theBackfillCapturesInvoicesCreditNotesAndReceiptsWithTheirRegisterRates() {
        String inv = posted(customer, today, dl(delivered(customer, "10", "100", "DN-BF")));
        String lineId =
                str(row("SELECT id FROM customer_invoice_lines WHERE tenant_id=? AND invoice_id=?", t, inv), "id");
        creditNotes.issue(
                finance,
                new ReceivablesCommands.CreditNote(
                        inv,
                        "ALLOWANCE",
                        null,
                        today.toString(),
                        "Price allowance agreed",
                        List.of(new ReceivablesCommands.CreditLine(lineId, bd("100"), null))),
                id());
        receive(customer, today, "500", null);
        draft(finance, customer, today, dl(delivered(customer, "1", "100", "DN-BF2")));

        try (var legacy = LegacyWorkspace.copy(s, transactions, testDatabase(), t)) {
            // The rate table changed underneath: the register rate is the one posted.
            legacy.force(
                    "INSERT INTO tax_rate_versions(id,tenant_id,component_id,effective_from,rate) SELECT ?,tenant_id,id,current_date-1,20 FROM tax_components WHERE tenant_id=? AND tax_code_id=?",
                    id(),
                    t,
                    vat);
            legacy.migrate();
            assertThat(legacy.rows("""
                            SELECT d.document_type,d.snapshot_source,l.tax_rate,l.rate_source FROM document_snapshots d
                            LEFT JOIN document_snapshot_lines l ON l.snapshot_id=d.id WHERE d.tenant_id=? ORDER BY 1""", t))
                    .extracting(r -> r.get("document_type") + ":" + r.get("snapshot_source") + ":"
                            + (r.get("tax_rate") == null
                                    ? "-"
                                    : dec(r.get("tax_rate"))
                                            .stripTrailingZeros()
                                            .toPlainString())
                            + ":" + r.get("rate_source"))
                    .containsExactly(
                            "CUSTOMER_CREDIT_NOTE:BACKFILL:18:TAX_REGISTER",
                            "CUSTOMER_INVOICE:BACKFILL:18:TAX_REGISTER",
                            "CUSTOMER_RECEIPT:BACKFILL:-:null");
        }
    }

    @Test
    void retriesAndConcurrentPostsWriteOneSnapshot() throws Exception {
        String inv = draft(finance, customer, today, dl(delivered(customer, "3", "100", "DN-RETRY")));
        String key = id();
        var first = json(command(finance, "/api/receivables/invoices/" + inv + "/post", Map.of(), key)
                .andExpect(status().isOk()));
        var replay = json(command(finance, "/api/receivables/invoices/" + inv + "/post", Map.of(), key)
                .andExpect(status().isOk()));
        assertThat(replay.get("id")).isEqualTo(first.get("id"));
        assertThat(replay.get("entryId")).isEqualTo(first.get("entryId"));
        String snapshot = str(
                row(
                        "SELECT id FROM document_snapshots WHERE tenant_id=? AND document_type='CUSTOMER_INVOICE' AND document_id=?",
                        t,
                        inv),
                "id");
        // A second capture (the commit trigger, a retry) returns the snapshot already there.
        assertThat(TenantContext.call(
                        t, () -> DocumentSnapshots.capture(s, finance, DocumentSnapshots.CUSTOMER_INVOICE, inv)))
                .isEqualTo(snapshot);
        assertThat(snapshots(DocumentSnapshots.CUSTOMER_INVOICE, inv)).isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM document_snapshot_lines WHERE tenant_id=? AND snapshot_id=?",
                        t,
                        snapshot))
                .isEqualTo(1);

        // Two finance users post the same draft at once: one posts, one is refused, one snapshot and one entry.
        String raced = draft(finance, customer, today, dl(delivered(customer, "4", "100", "DN-RACE")));
        var outcomes = Collections.synchronizedList(new ArrayList<String>());
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        for (var who : List.of(finance, finance2))
            pool.submit(() -> {
                try {
                    start.await();
                    invoices.post(who, raced, id());
                    outcomes.add("posted");
                } catch (Exception e) {
                    outcomes.add("refused");
                }
                return null;
            });
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(60, TimeUnit.SECONDS)).isTrue();
        assertThat(outcomes).containsExactlyInAnyOrder("posted", "refused");
        assertThat(snapshots(DocumentSnapshots.CUSTOMER_INVOICE, raced)).isEqualTo(1);
        String number = str(invoice(raced), "number");
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND reference=?", t, number))
                .isEqualTo(1);
    }

    @Test
    void snapshotsBelongToTheirWorkspace() throws Exception {
        String inv = posted(customer, today, dl(delivered(customer, "2", "100", "DN-TENANT")));
        var stranger = createUser(createTenant("Another workspace").id(), "FINANCE");

        query(stranger, "/api/receivables/invoices/" + inv).andExpect(status().isNotFound());
        assertThat(TenantContext.call(
                        stranger.tenant(),
                        () -> DocumentSnapshots.find(s, stranger.tenant(), DocumentSnapshots.CUSTOMER_INVOICE, inv)))
                .isNull();
        // Capturing under another workspace finds no posted document there and writes nothing.
        assertThat(TenantContext.call(
                        stranger.tenant(),
                        () -> DocumentSnapshots.capture(s, stranger, DocumentSnapshots.CUSTOMER_INVOICE, inv)))
                .isNull();
        assertThat(count(
                        "SELECT COUNT(*) FROM document_snapshots WHERE tenant_id=? AND document_id=?",
                        stranger.tenant(),
                        inv))
                .isZero();
        assertThat(TenantContext.call(t, () -> DocumentSnapshots.find(s, t, DocumentSnapshots.CUSTOMER_INVOICE, inv)))
                .containsEntry("party_name", "Customer Co");
    }
}
