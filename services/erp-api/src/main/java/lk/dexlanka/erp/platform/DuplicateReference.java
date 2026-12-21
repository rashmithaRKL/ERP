package lk.dexlanka.erp.platform;

import java.sql.SQLException;
import java.util.Map;
import org.postgresql.util.PSQLException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;

/**
 * MB-27c (V98): the tenant-scoped unique indexes on external references (bank transfer references, cheque numbers) and
 * the 409 problem that a violation of one of them becomes. The indexes are the single source of the rule; services do
 * not pre-check, so every write path (receivables, payables, the POS till) answers the same way. The scopes are
 * documented in {@code V98__truncate_guards_unique_references.sql} and {@code docs/database/MODEL.md}.
 */
public final class DuplicateReference {
    /** The {@code code} of the problem body. */
    public static final String CODE = "DUPLICATE_REFERENCE";

    /** SQLSTATE {@code unique_violation}. */
    static final String UNIQUE_VIOLATION = "23505";

    /** Index name → the sentence shown to the user. */
    static final Map<String, String> INDEXES = Map.of(
            "customer_receipts_transfer_reference_once",
            "This bank transfer reference is already recorded on a posted receipt into the same account. Check"
                    + " whether the payment was recorded before; reverse that receipt first if it was wrong.",
            "customer_receipts_cheque_once",
            "This cheque number is already recorded on a posted receipt from the same customer. A returned cheque"
                    + " that is presented again needs the earlier receipt reversed first.",
            "customer_refunds_reference_once",
            "This cheque number or bank reference is already used by a posted customer refund from the same account.",
            "supplier_payments_reference_once",
            "This cheque number or bank reference is already used by another supplier payment from the same account."
                    + " Cancel or reverse that payment first if it was wrong.",
            "supplier_refunds_transfer_reference_once",
            "This bank transfer reference is already recorded on a posted supplier refund into the same account.",
            "supplier_refunds_cheque_once",
            "This cheque number is already recorded on a posted refund from the same supplier.",
            "pos_sale_tenders_bank_reference_once",
            "This bank transfer reference already paid another receipt. Check the transfer, or post-void the earlier"
                    + " sale first.");

    private DuplicateReference() {}

    /** The 409 problem for {@code e}, or null when {@code e} is not a violation of one of the reference indexes. */
    static ProblemDetail problem(Throwable e) {
        String index = index(e);
        if (index == null) return null;
        var problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, INDEXES.get(index));
        problem.setProperty("code", CODE);
        problem.setProperty("field", "reference");
        return problem;
    }

    /**
     * The reference index violated by the first unique violation among {@code e}'s causes (and the SQLExceptions chained
     * to them, as a batch update does), or null. The index is the {@code constraint_name} field that PostgreSQL sends
     * with the error (for a unique index, the index name) and is compared exactly: it does not depend on the server's
     * {@code lc_messages} language, and text the user typed, which PostgreSQL repeats in the error detail, cannot name
     * an index.
     */
    static String index(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            for (Throwable x = t; x != null; x = x instanceof SQLException sql ? sql.getNextException() : null)
                if (x instanceof PSQLException psql) {
                    String index = violatedIndex(psql);
                    if (index != null) return index;
                }
            if (t.getCause() == t) break;
        }
        return null;
    }

    private static String violatedIndex(PSQLException e) {
        var server = e.getServerErrorMessage();
        if (server == null || !UNIQUE_VIOLATION.equals(server.getSQLState())) return null;
        String constraint = server.getConstraint();
        return constraint != null && INDEXES.containsKey(constraint) ? constraint : null;
    }
}
