package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * MB-27c (V98) upgrade from V97: a database whose posted receipts and supplier payments already repeat a reference
 * migrates without changing any row, still gets every unique reference index (the repeats are grandfathered by id), the
 * index refuses a new repeat, and each grandfathered row is recorded in the workspace's audit trail.
 */
@ExtendWith(OutputCaptureExtension.class)
class ReferenceIndexMigrationTest extends IntegrationTestBase {
    private static final List<String> INDEXES = List.of(
            "customer_receipts_transfer_reference_once",
            "customer_receipts_cheque_once",
            "customer_refunds_reference_once",
            "supplier_payments_reference_once",
            "supplier_refunds_transfer_reference_once",
            "supplier_refunds_cheque_once",
            "pos_sale_tenders_bank_reference_once");

    private static final String RECEIPT =
            "INSERT INTO %scustomer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,"
                    + "settlement_account,reference,created_by) VALUES(?,?,?,?,'2026-12-05',10,?,'BANK',?,?)";

    @Test
    void existingRepeatsAreGrandfatheredByIdRecordedInTheAuditTrailAndNewRepeatsRefused(@TempDir Path folder)
            throws Exception {
        String schema = "refs_v98_" + id().replace("-", "");
        String q = schema + ".";
        Files.writeString(folder.resolve("V97_1__legacy_references.sql"), """
                INSERT INTO tenants(id,name) VALUES('t1','Legacy'),('t2','Other');
                INSERT INTO users(id,tenant_id,email,name,password_hash,role)
                    VALUES('u1','t1','u1@example.test','U1','unused','FINANCE'),
                          ('u2','t2','u2@example.test','U2','unused','FINANCE');
                INSERT INTO partners(id,tenant_id,name,type)
                    VALUES('c1','t1','Customer','CUSTOMER'),('c2','t2','Customer','CUSTOMER'),
                          ('s1','t1','Supplier','SUPPLIER');
                -- One transfer reference three times in t1: r2 is the earliest row, so r1 and r3 repeat it (their ids
                -- sort before and after r2, so the earliest row is chosen by creation time, not by id).
                INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,
                                              settlement_account,reference,created_by,created_at)
                    VALUES('r1','t1','RCT-1','c1','2026-12-03',100,'BANK_TRANSFER','BANK','TT-1','u1','2026-12-03 10:00+00'),
                          ('r2','t1','RCT-2','c1','2026-12-01',100,'BANK_TRANSFER','BANK',' tt-1','u1','2026-12-01 10:00+00'),
                          ('r3','t1','RCT-3','c1','2026-12-02',100,'BANK_TRANSFER','BANK','Tt-1 ','u1','2026-12-02 10:00+00');
                -- The same reference in another workspace, a cheque, a reversed cheque and a distinct transfer repeat nothing.
                INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,
                                              settlement_account,reference,created_by)
                    VALUES('r4','t2','RCT-1','c2','2026-12-01',100,'BANK_TRANSFER','BANK','TT-1','u2'),
                          ('r5','t1','RCT-4','c1','2026-12-01',100,'CHEQUE','BANK','CHQ 1','u1'),
                          ('r6','t1','RCT-5','c1','2026-12-01',100,'BANK_TRANSFER','BANK','TT-2','u1');
                INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,
                                              settlement_account,reference,created_by,status,reversed_on,reversal_reason)
                    VALUES('r7','t1','RCT-6','c1','2026-12-01',100,'CHEQUE','BANK','CHQ 1','u1',
                           'REVERSED','2026-12-03','Cheque returned');
                -- A cheque we wrote twice from the same account (two drafts).
                INSERT INTO supplier_payments(id,tenant_id,number,supplier_id,payment_date,amount,method,
                                              settlement_account,reference,created_by,updated_by,created_at)
                    VALUES('p1','t1','PAY-1','s1','2026-12-01',100,'CHEQUE','BANK','CHQ 900','u1','u1','2026-12-01 10:00+00'),
                          ('p2','t1','PAY-2','s1','2026-12-02',100,'CHEQUE','BANK',' chq 900','u1','u1','2026-12-02 10:00+00');
                """);
        try {
            var upToV97 = Flyway.configure()
                    .dataSource(scratchSchema(schema))
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration")
                    .target("97")
                    .load();
            upToV97.migrate();
            assertThat(indexes(schema)).doesNotContainAnyElementsOf(INDEXES);

            // The legacy rows go in after V97 and before V98, then V98 is applied to that data.
            Flyway.configure()
                    .dataSource(scratchSchema(schema))
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration", "filesystem:" + folder)
                    .target("98")
                    .load()
                    .migrate();

            // Every index exists, none is skipped.
            assertThat(indexes(schema)).containsAll(INDEXES);

            // No row was changed.
            assertThat(rows("SELECT id,reference,status FROM " + q + "customer_receipts ORDER BY id"))
                    .extracting(r -> r.get("id") + "|" + r.get("reference") + "|" + r.get("status"))
                    .containsExactly(
                            "r1|TT-1|POSTED",
                            "r2| tt-1|POSTED",
                            "r3|Tt-1 |POSTED",
                            "r4|TT-1|POSTED",
                            "r5|CHQ 1|POSTED",
                            "r6|TT-2|POSTED",
                            "r7|CHQ 1|REVERSED");
            assertThat(count("SELECT COUNT(*) FROM " + q + "supplier_payments")).isEqualTo(2);

            // The earliest row of a repeated key stays in the index, the later ones are excluded by id.
            String transfer = predicate(schema, "customer_receipts_transfer_reference_once");
            assertThat(transfer).contains("<> ALL").contains("{r1,r3}");
            String cheque = predicate(schema, "supplier_payments_reference_once");
            assertThat(cheque).contains("{p2}");
            // A cheque and its reversed copy are no repeat: that index has nothing to exclude.
            assertThat(predicate(schema, "customer_receipts_cheque_once")).doesNotContain("<> ALL");

            // Each grandfathered row is recorded in the audit trail of its own workspace, one row per index.
            var audit = rows("""
                    SELECT tenant_id,actor,reference,detail,actor_id FROM %saudit_events
                    WHERE action='REFERENCE_DUPLICATES_GRANDFATHERED' ORDER BY reference""".formatted(q));
            assertThat(audit).hasSize(2);
            assertThat(audit)
                    .extracting(r -> r.get("tenant_id") + "|" + r.get("reference") + "|" + r.get("actor"))
                    .containsExactly(
                            "t1|customer_receipts_transfer_reference_once|System",
                            "t1|supplier_payments_reference_once|System");
            assertThat(audit.get(0).get("actor_id")).isNull();
            assertThat(str(audit.get(0), "detail"))
                    .contains("customer_receipts", "2 existing row(s)", "r1 (repeats r2)", "r3 (repeats r2)")
                    .doesNotContain("r4");
            assertThat(str(audit.get(1), "detail")).contains("supplier_payments", "p2 (repeats p1)");

            // The indexes hold from now on: a new repeat of a kept row, or of a grandfathered one, is refused...
            assertThatThrownBy(() ->
                            update(RECEIPT.formatted(q), id(), "t1", "RCT-7", "c1", "BANK_TRANSFER", "tt-1 ", "u1"))
                    .hasMessageContaining("customer_receipts_transfer_reference_once");
            assertThatThrownBy(() ->
                            update(RECEIPT.formatted(q), id(), "t1", "RCT-8", "c1", "BANK_TRANSFER", "TT-2", "u1"))
                    .hasMessageContaining("customer_receipts_transfer_reference_once");
            assertThatThrownBy(() -> update("INSERT INTO " + q
                            + "supplier_payments(id,tenant_id,number,supplier_id,payment_date,amount,method,"
                            + "settlement_account,reference,created_by,updated_by)"
                            + " VALUES('p3','t1','PAY-3','s1','2026-12-03',50,'CHEQUE','BANK','chq 900 ','u1','u1')"))
                    .hasMessageContaining("supplier_payments_reference_once");
            // ...while a different reference, and the same reference in another workspace, are accepted.
            update(RECEIPT.formatted(q), id(), "t1", "RCT-9", "c1", "BANK_TRANSFER", "TT-3", "u1");
            update(RECEIPT.formatted(q), id(), "t2", "RCT-2", "c2", "BANK_TRANSFER", "TT-2", "u2");

            // The TRUNCATE guards of this migration are in place: 61 posted tables plus the 24 history tables.
            assertThat(count("""
                            SELECT COUNT(*) FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid
                            JOIN pg_namespace n ON n.oid=c.relnamespace
                            WHERE n.nspname=? AND t.tgname LIKE '%\\_truncate\\_guard' AND (t.tgtype & 32) <> 0""", schema)).isEqualTo(87);
            // MB-1b: the runtime role holds no TRUNCATE privilege; the guards stop the schema owner.
            for (String table : List.of("customer_receipts CASCADE", "platform_audit_events")) {
                assertThatThrownBy(() -> update("TRUNCATE TABLE " + q + table))
                        .hasStackTraceContaining("permission denied");
                assertThatThrownBy(() -> owner().execute("TRUNCATE TABLE " + q + table))
                        .hasMessageContaining("Posted history is immutable");
            }

            // The startup check sees the grandfathered indexes as present, and a dropped one as missing.
            var check = new ReferenceIndexCheck(s);
            assertThat(check.missing(schema)).isEmpty();
            owner().execute("DROP INDEX " + q + "supplier_refunds_cheque_once");
            assertThat(check.missing(schema)).containsExactly("supplier_refunds_cheque_once");
        } finally {
            dropScratchSchema(schema);
        }
    }

    @Test
    void aDatabaseWithoutRepeatsGetsEveryIndexAndNoAuditRow() {
        assertThat(new ReferenceIndexCheck(s).missing("public")).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE action='REFERENCE_DUPLICATES_GRANDFATHERED'"))
                .isZero();
        for (String index : INDEXES)
            assertThat(predicate("public", index)).as(index).doesNotContain("<> ALL");
    }

    @Test
    void theStartupCheckLogsAnErrorForEachMissingIndexAndNothingWhenAllArePresent(CapturedOutput output) {
        String schema = "refs_check_" + id().replace("-", "");
        try {
            Flyway.configure()
                    .dataSource(scratchSchema(schema))
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration")
                    .target("98")
                    .load()
                    .migrate();
            var check = new ReferenceIndexCheck(s);
            assertThat(check.report(schema)).isZero();
            assertThat(check.report("public")).isZero();
            assertThat(output.getAll()).doesNotContain("Unique reference index");

            owner().execute("DROP INDEX " + schema + ".supplier_refunds_cheque_once");
            owner().execute("DROP INDEX " + schema + ".pos_sale_tenders_bank_reference_once");
            assertThat(check.report(schema)).isEqualTo(2);
            assertThat(output.getAll())
                    .contains("ERROR")
                    .contains("Unique reference index pos_sale_tenders_bank_reference_once is missing or invalid in"
                            + " schema " + schema)
                    .contains("Unique reference index supplier_refunds_cheque_once is missing or invalid in schema "
                            + schema);

            // The runner itself (current schema, here public) stays silent when every index is there.
            int errors = output.getAll().split("Unique reference index", -1).length;
            check.run(null);
            assertThat(output.getAll().split("Unique reference index", -1).length)
                    .isEqualTo(errors);
        } finally {
            dropScratchSchema(schema);
        }
    }

    private String predicate(String schema, String index) {
        return str(row("""
                SELECT pg_get_expr(i.indpred,i.indrelid) AS predicate
                FROM pg_index i JOIN pg_class c ON c.oid=i.indexrelid JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname=? AND c.relname=?""", schema, index), "predicate");
    }

    private List<Object> indexes(String schema) {
        return rows("SELECT indexname::text AS name FROM pg_indexes WHERE schemaname=?", schema).stream()
                .map(r -> r.get("name"))
                .toList();
    }
}
