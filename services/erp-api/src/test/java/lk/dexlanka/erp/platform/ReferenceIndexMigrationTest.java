package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * MB-27c (V98) upgrade from V97: a database whose posted receipts already repeat a bank transfer reference migrates
 * without changing them; only that one index is left out (with a warning), every other reference index and every
 * TRUNCATE guard is created, and a reference that repeats only across workspaces or after a reversal is no repeat.
 */
class ReferenceIndexMigrationTest extends IntegrationTestBase {
    @Test
    void existingRepeatsLeaveOnlyTheirOwnIndexOutAndNoPostedRowChanges(@TempDir Path folder) throws Exception {
        String schema = "refs_v98_" + id().replace("-", "");
        Files.writeString(folder.resolve("V97_1__legacy_references.sql"), """
                INSERT INTO tenants(id,name) VALUES('t1','Legacy'),('t2','Other');
                INSERT INTO users(id,tenant_id,email,name,password_hash,role)
                    VALUES('u1','t1','u1@example.test','U1','unused','FINANCE'),
                          ('u2','t2','u2@example.test','U2','unused','FINANCE');
                INSERT INTO partners(id,tenant_id,name,type)
                    VALUES('c1','t1','Customer','CUSTOMER'),('c2','t2','Customer','CUSTOMER'),
                          ('s1','t1','Supplier','SUPPLIER');
                INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,
                                              settlement_account,reference,created_by)
                    VALUES('r1','t1','RCT-1','c1','2026-12-01',100,'BANK_TRANSFER','BANK','TT-1','u1'),
                          ('r2','t1','RCT-2','c1','2026-12-02',100,'BANK_TRANSFER','BANK',' tt-1','u1'),
                          ('r3','t2','RCT-1','c2','2026-12-01',100,'BANK_TRANSFER','BANK','TT-1','u2'),
                          ('r4','t1','RCT-3','c1','2026-12-01',100,'CHEQUE','BANK','CHQ 1','u1');
                INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,
                                              settlement_account,reference,created_by,status,reversed_on,reversal_reason)
                    VALUES('r5','t1','RCT-4','c1','2026-12-01',100,'CHEQUE','BANK','CHQ 1','u1',
                           'REVERSED','2026-12-03','Cheque returned');
                INSERT INTO supplier_payments(id,tenant_id,number,supplier_id,payment_date,amount,method,
                                              settlement_account,reference,created_by,updated_by)
                    VALUES('p1','t1','PAY-1','s1','2026-12-01',100,'CHEQUE','BANK','CHQ 900','u1','u1');
                """);
        try {
            Flyway.configure()
                    .dataSource(s.db().getDataSource())
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration", "filesystem:" + folder)
                    .target("98")
                    .load()
                    .migrate();
            String q = schema + ".";
            assertThat(indexes(schema))
                    .doesNotContain("customer_receipts_transfer_reference_once")
                    .containsAll(List.of(
                            "customer_receipts_cheque_once",
                            "customer_refunds_reference_once",
                            "supplier_payments_reference_once",
                            "supplier_refunds_transfer_reference_once",
                            "supplier_refunds_cheque_once",
                            "pos_sale_tenders_bank_reference_once"));
            assertThat(rows("SELECT id,reference,status FROM " + q + "customer_receipts ORDER BY id"))
                    .extracting(r -> r.get("id") + "|" + r.get("reference") + "|" + r.get("status"))
                    .containsExactly(
                            "r1|TT-1|POSTED",
                            "r2| tt-1|POSTED",
                            "r3|TT-1|POSTED",
                            "r4|CHQ 1|POSTED",
                            "r5|CHQ 1|REVERSED");
            assertThat(count("""
                            SELECT COUNT(*) FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid
                            JOIN pg_namespace n ON n.oid=c.relnamespace
                            WHERE n.nspname=? AND t.tgname LIKE '%\\_truncate\\_guard' AND (t.tgtype & 32) <> 0""", schema)).isEqualTo(63);
            // The indexes that were created hold from now on.
            assertThatThrownBy(() -> update("INSERT INTO " + q
                            + "supplier_payments(id,tenant_id,number,supplier_id,payment_date,amount,method,"
                            + "settlement_account,reference,created_by,updated_by)"
                            + " VALUES('p2','t1','PAY-2','s1','2026-12-02',50,'CHEQUE','BANK','chq 900 ','u1','u1')"))
                    .hasMessageContaining("supplier_payments_reference_once");
            assertThatThrownBy(() -> update("TRUNCATE TABLE " + q + "customer_receipts CASCADE"))
                    .hasMessageContaining("Posted history is immutable");
        } finally {
            update("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    private List<Object> indexes(String schema) {
        return rows("SELECT indexname::text AS name FROM pg_indexes WHERE schemaname=?", schema).stream()
                .map(r -> r.get("name"))
                .toList();
    }
}
