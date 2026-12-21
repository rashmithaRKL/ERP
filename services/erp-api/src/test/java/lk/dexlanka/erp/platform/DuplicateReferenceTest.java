package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;
import org.postgresql.util.ServerErrorMessage;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;

/**
 * MB-27c (V98): every index {@link DuplicateReference} maps is a partial unique index of the schema, a real violation
 * of one becomes the 409 DUPLICATE_REFERENCE problem, and every other constraint violation keeps the general 409 body.
 */
class DuplicateReferenceTest extends IntegrationTestBase {
    @Test
    void everyMappedIndexIsAPartialUniqueIndexOnATrimmedUpperCasedReference() {
        assertThat(DuplicateReference.INDEXES).hasSize(7);
        for (String name : DuplicateReference.INDEXES.keySet()) {
            var index = row("""
                    SELECT i.indisunique,pg_get_indexdef(i.indexrelid) AS definition,
                           pg_get_expr(i.indpred,i.indrelid) AS predicate
                    FROM pg_index i
                    JOIN pg_class c ON c.oid=i.indexrelid
                    JOIN pg_namespace n ON n.oid=c.relnamespace
                    WHERE n.nspname=current_schema() AND c.relname=?""", name);
            assertThat(index.get("indisunique")).as(name).isEqualTo(true);
            assertThat(str(index, "definition"))
                    .as(name)
                    .contains("(tenant_id, ")
                    .contains("upper(btrim(reference))");
            assertThat(str(index, "predicate")).as(name).contains("btrim(reference) <> ''::text");
        }
    }

    @Test
    void aRealViolationOfAReferenceIndexBecomesTheDuplicateReferenceProblem() {
        var tenant = createTenant();
        var finance = createUser(tenant.id(), "FINANCE");
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Customer','CUSTOMER')", customer, tenant.id());
        String insert = """
                INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,settlement_account,
                    reference,created_by)
                VALUES(?,?,?,?,CURRENT_DATE,10,'BANK_TRANSFER','BANK',?,?)""";
        update(insert, id(), tenant.id(), "RCT-T-1", customer, "TT-1", finance.id());

        var thrown = catchViolation(() -> update(insert, id(), tenant.id(), "RCT-T-2", customer, "tt-1", finance.id()));
        assertThat(DuplicateReference.index(thrown)).isEqualTo("customer_receipts_transfer_reference_once");
        var response = new ApiErrors().conflict(thrown);
        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        var problem = (ProblemDetail) response.getBody();
        assertThat(problem.getDetail()).contains("bank transfer reference").doesNotContain("customer_receipts");
        assertThat(problem.getProperties())
                .containsEntry("code", DuplicateReference.CODE)
                .containsEntry("field", "reference");

        // Another unique key (the document number) keeps the general answer.
        var number = catchViolation(() -> update(insert, id(), tenant.id(), "RCT-T-1", customer, "TT-2", finance.id()));
        assertThat(DuplicateReference.index(number)).isNull();
        assertThat(new ApiErrors().conflict(number).getBody()).isInstanceOf(Map.class);
    }

    @Test
    void onlyAUniqueViolationOfAReferenceIndexIsMappedByItsConstraintName() {
        // The constraint field decides, in any message language and however the exception is wrapped.
        var german = pg(
                "23505",
                "supplier_payments_reference_once",
                "FEHLER: doppelter Schl\u00fcsselwert verletzt Unique-Constraint");
        assertThat(DuplicateReference.index(german)).isEqualTo("supplier_payments_reference_once");
        assertThat(DuplicateReference.problem(new DuplicateKeyException("x", german)))
                .isNotNull()
                .satisfies(p -> assertThat(p.getProperties()).containsEntry("code", DuplicateReference.CODE));
        assertThat(DuplicateReference.index(new RuntimeException("outer", new RuntimeException("inner", german))))
                .isEqualTo("supplier_payments_reference_once");
        var batch = new BatchUpdateException("Batch entry 0 failed", new int[0]);
        batch.setNextException(german);
        assertThat(DuplicateReference.index(new DuplicateKeyException("x", batch)))
                .isEqualTo("supplier_payments_reference_once");

        // A different SQLSTATE that carries the name, or a longer name containing it, is not a repeat.
        assertThat(DuplicateReference.problem(new DataIntegrityViolationException(
                        "x", pg("23514", "supplier_payments_reference_once", "check constraint"))))
                .isNull();
        assertThat(DuplicateReference.problem(
                        new DuplicateKeyException("x", pg("23505", "old_supplier_payments_reference_once", "unique"))))
                .isNull();
        // Another unique key whose message or detail quotes a reference index name (text a user typed) is not a repeat.
        var typed = pg(
                "23505",
                "customer_receipts_tenant_id_number_key",
                "duplicate key value violates unique constraint \"supplier_payments_reference_once\"",
                "Key (tenant_id, number)=(t, \"supplier_payments_reference_once\") already exists.");
        assertThat(DuplicateReference.index(typed)).isNull();
        assertThat(DuplicateReference.problem(new DuplicateKeyException("x", typed)))
                .isNull();
        // No server message (a driver-side failure), a plain SQLException and an exception without causes.
        assertThat(DuplicateReference.index(new PSQLException("closed", PSQLState.CONNECTION_FAILURE)))
                .isNull();
        assertThat(DuplicateReference.index(new SQLException(
                        "duplicate key value violates unique constraint \"supplier_payments_reference_once\"",
                        "23505")))
                .isNull();
        assertThat(DuplicateReference.index(new IllegalStateException("none"))).isNull();
    }

    /** A server error as pgjdbc builds it: one letter and a NUL-terminated value per field. */
    private static PSQLException pg(String state, String constraint, String message) {
        return pg(state, constraint, message, null);
    }

    private static PSQLException pg(String state, String constraint, String message, String detail) {
        String fields = "SERROR\0VERROR\0C" + state + "\0M" + message + "\0"
                + (detail == null ? "" : "D" + detail + "\0")
                + "n" + constraint + "\0";
        return new PSQLException(new ServerErrorMessage(fields));
    }

    private static DataIntegrityViolationException catchViolation(Runnable statement) {
        var holder = new DataIntegrityViolationException[1];
        assertThatThrownBy(() -> {
                    try {
                        statement.run();
                    } catch (DataIntegrityViolationException e) {
                        holder[0] = e;
                        throw e;
                    }
                })
                .isInstanceOf(DuplicateKeyException.class);
        return holder[0];
    }
}
