package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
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
    void onlyAUniqueViolationNamingAReferenceIndexIsMapped() {
        assertThat(DuplicateReference.problem(new DuplicateKeyException(
                        "x",
                        new SQLException(
                                "ERROR: duplicate key value violates unique constraint \"supplier_payments_reference_once\"",
                                "23505"))))
                .isNotNull();
        // A different SQLSTATE that happens to quote the name, or a longer name containing it, is not a repeat.
        assertThat(DuplicateReference.problem(new DataIntegrityViolationException(
                        "x", new SQLException("check \"supplier_payments_reference_once\"", "23514"))))
                .isNull();
        assertThat(DuplicateReference.problem(new DuplicateKeyException(
                        "x", new SQLException("unique \"old_supplier_payments_reference_once\"", "23505"))))
                .isNull();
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
