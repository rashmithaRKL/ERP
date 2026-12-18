package lk.dexlanka.erp.snapshots;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V100 upgrade: a private schema is migrated with a fixture migration (V99_9) holding documents posted before V100 (a
 * customer invoice with a discounted, taxed line and its tax register row, a draft invoice, a receipt and an expense
 * supplier invoice), then V100 runs. Posted documents are backfilled once from the details current at migration time
 * and flagged BACKFILL, with the rate from the tax register; the draft is left alone; one audit event per workspace
 * counts them; the snapshots are immutable and later postings are captured as POSTED.
 */
class DocumentSnapshotMigrationTest extends IntegrationTestBase {
    private static final String LEGACY = """
            INSERT INTO tenants(id,name) VALUES('t1','Legacy works');
            INSERT INTO users(id,tenant_id,email,name,password_hash,role)
                VALUES('u1','t1','accounts-%1$s@example.test','Accountant','x','FINANCE');
            INSERT INTO partners(id,tenant_id,name,type,billing_address,tax_id) VALUES
                ('c1','t1','Old Customer','CUSTOMER','1 Old Road','111111111-7000'),
                ('s1','t1','Old Supplier','SUPPLIER','2 Mill Lane','222222222-7000');
            INSERT INTO gl_accounts(id,tenant_id,code,name,type) VALUES('g1','t1','UTILITIES','Utilities','EXPENSE');
            INSERT INTO tax_codes(id,tenant_id,code,name,applies_to,kind) VALUES('vat','t1','VAT18','VAT 18','BOTH','STANDARD');
            INSERT INTO tax_components(id,tenant_id,tax_code_id,seq,name) VALUES('vc','t1','vat',1,'VAT');
            INSERT INTO tax_rate_versions(id,tenant_id,component_id,effective_from,rate) VALUES('rv','t1','vc','2020-01-01',18);
            INSERT INTO customer_invoices(id,tenant_id,number,customer_id,invoice_date,due_date,created_by,updated_by) VALUES
                ('i1','t1','INV-000001','c1','2026-11-01','2026-12-01','u1','u1'),
                ('i2','t1','INV-000002','c1','2026-11-02','2026-12-02','u1','u1');
            INSERT INTO customer_invoice_lines(id,tenant_id,invoice_id,line_no,kind,description,quantity,unit,unit_price,
                    discount_pct,amount,net_amount,tax_amount,gross_amount,tax_code_id,applied_tax_code_id,income_account)
                VALUES('l1','t1','i1',1,'CHARGE','Design service',2,'ea',500,10,900,900,162,1062,'vat','vat','SALES_REVENUE');
            UPDATE customer_invoices SET status='POSTED',posted_by='u1',posted_at=now(),line_count=1,net_amount=900,
                    tax_amount=162,gross_amount=1062,charges_net=900 WHERE id='i1';
            INSERT INTO tax_lines(id,tenant_id,source_type,source_id,source_number,line_no,tax_code_id,kind,component_id,
                    component_seq,rate_version_id,rate,account_code,base,tax,direction,posting_date,document_date,
                    partner_id,created_by)
                VALUES('tl1','t1','CUSTOMER_INVOICE','i1','INV-000001',1,'vat','STANDARD','vc',1,'rv',18,'OUTPUT_TAX',
                       900,162,'OUTPUT','2026-11-01','2026-11-01','c1','u1');
            INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,settlement_account,created_by)
                VALUES('r1','t1','RCT-000001','c1','2026-11-05',100,'CASH','BANK','u1');
            INSERT INTO supplier_invoices(id,tenant_id,number,kind,supplier_id,supplier_reference,invoice_date,due_date,
                    amount,matched_amount,price_variance,status,created_by,expense_account)
                VALUES('si1','t1','SINV-000001','EXPENSE','s1','EL-1','2026-11-03','2026-12-03',300,300,0,'POSTED','u1','UTILITIES');
            INSERT INTO supplier_invoice_expense_lines(id,tenant_id,invoice_id,line_no,description,account,amount)
                VALUES('e1','t1','si1',1,'Electricity','UTILITIES',300);
            """;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void postedDocumentsAreBackfilledOnceAndFlagged() throws Exception {
        String schema = "snap_v100_" + id().replace("-", "");
        var folder = Files.createTempDirectory("dexlanka-v100-migration-");
        try {
            Files.writeString(folder.resolve("V99_9__legacy_documents.sql"), LEGACY.formatted(schema));
            Flyway.configure()
                    .dataSource(s.db().getDataSource())
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration", "filesystem:" + folder)
                    .target("100")
                    .load()
                    .migrate();
            String q = schema + ".";

            assertThat(rows("SELECT document_type,document_id,document_number,snapshot_source FROM " + q
                            + "document_snapshots ORDER BY document_type,document_id"))
                    .extracting(r -> r.get("document_type") + ":" + r.get("document_id") + ":"
                            + r.get("document_number") + ":" + r.get("snapshot_source"))
                    .containsExactly(
                            "CUSTOMER_INVOICE:i1:INV-000001:BACKFILL",
                            "CUSTOMER_RECEIPT:r1:RCT-000001:BACKFILL",
                            "SUPPLIER_INVOICE:si1:SINV-000001:BACKFILL");
            assertThat(row(
                            "SELECT party_id,party_type,party_name,billing_address,tax_id,seller_name,currency,captured_by"
                                    + " FROM " + q + "document_snapshots WHERE document_id='i1'"))
                    .containsEntry("party_id", "c1")
                    .containsEntry("party_type", "CUSTOMER")
                    .containsEntry("party_name", "Old Customer")
                    .containsEntry("billing_address", "1 Old Road")
                    .containsEntry("tax_id", "111111111-7000")
                    .containsEntry("seller_name", "Legacy works")
                    .containsEntry("currency", "LKR")
                    .containsEntry("captured_by", "u1");
            var line = row("SELECT l.* FROM " + q + "document_snapshot_lines l JOIN " + q
                    + "document_snapshots d ON d.id=l.snapshot_id WHERE d.document_id='i1'");
            assertThat(line)
                    .containsEntry("line_no", 1)
                    .containsEntry("line_id", "l1")
                    .containsEntry("kind", "CHARGE")
                    .containsEntry("tax_code", "VAT18")
                    .containsEntry("tax_code_name", "VAT 18")
                    .containsEntry("tax_kind", "STANDARD");
            assertThat(dec(line.get("unit_price"))).isEqualByComparingTo("500");
            assertThat(dec(line.get("discount_pct"))).isEqualByComparingTo("10");
            assertThat(dec(line.get("discount_amount"))).isEqualByComparingTo("100");
            assertThat(dec(line.get("tax_rate"))).isEqualByComparingTo("18");
            assertThat(dec(line.get("gross_amount"))).isEqualByComparingTo("1062");
            assertThat(rows("SELECT l.line_id,l.kind,l.description,l.tax_rate FROM " + q
                            + "document_snapshot_lines l JOIN " + q
                            + "document_snapshots d ON d.id=l.snapshot_id WHERE d.document_id='si1'"))
                    .extracting(r -> r.get("line_id") + ":" + r.get("kind") + ":" + r.get("description") + ":"
                            + r.get("tax_rate"))
                    .containsExactly("e1:EXPENSE:Electricity:null");
            assertThat(count("SELECT COUNT(*) FROM " + q + "document_snapshot_lines l JOIN " + q
                            + "document_snapshots d ON d.id=l.snapshot_id WHERE d.document_id='r1'"))
                    .isZero();

            var audit = rows("SELECT tenant_id,actor,reference,detail,entity_type FROM " + q
                    + "audit_events WHERE action='DOCUMENT_SNAPSHOTS_BACKFILLED'");
            assertThat(audit).hasSize(1);
            assertThat(audit.getFirst())
                    .containsEntry("tenant_id", "t1")
                    .containsEntry("actor", "System")
                    .containsEntry("reference", "V100")
                    .containsEntry("entity_type", "DOCUMENT_SNAPSHOT");
            assertThat(str(audit.getFirst(), "detail"))
                    .contains("1 customer invoice", "1 customer receipt", "1 supplier invoice");

            assertThatThrownBy(() ->
                            update("UPDATE " + q + "document_snapshots SET party_name='x' WHERE document_id='i1'"))
                    .hasMessageContaining("Posted history is immutable");

            // Inside the schema: a second capture finds the backfilled snapshot, and posting the draft is captured
            // as POSTED at commit by the trigger.
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                update("SET LOCAL search_path TO " + schema);
                String backfilled = str(row("SELECT id FROM document_snapshots WHERE document_id='i1'"), "id");
                assertThat(str(
                                row("SELECT capture_document_snapshot('t1','CUSTOMER_INVOICE','i1','POSTED') AS id"),
                                "id"))
                        .isEqualTo(backfilled);
                update("UPDATE customer_invoices SET status='POSTED',posted_by='u1',posted_at=now() WHERE id='i2'");
            });
            assertThat(row("SELECT snapshot_source,captured_by FROM " + q
                            + "document_snapshots WHERE document_id='i2'"))
                    .containsEntry("snapshot_source", "POSTED")
                    .containsEntry("captured_by", "u1");
            assertThat(count("SELECT COUNT(*) FROM " + q + "document_snapshots"))
                    .isEqualTo(4);
        } finally {
            update("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            try (var files = Files.list(folder)) {
                for (var file : files.toList()) Files.deleteIfExists(file);
            }
            Files.deleteIfExists(folder);
        }
    }
}
