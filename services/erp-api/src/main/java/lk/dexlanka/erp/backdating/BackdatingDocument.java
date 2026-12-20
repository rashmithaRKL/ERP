package lk.dexlanka.erp.backdating;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

/**
 * MB-27h: the postings a backdating approval covers, and the record each one names as its subject (the label the
 * approver reads is resolved from that record, never taken from the client).
 */
public enum BackdatingDocument {
    MANUAL_JOURNAL("manual journal", table("manual_journals", "number")),
    JOURNAL_REVERSAL("journal reversal", table("journal_entries", "reference")),
    CUSTOMER_INVOICE("customer invoice", table("customer_invoices", "number")),
    CUSTOMER_CREDIT_NOTE("credit note", table("customer_invoices", "number")),
    CUSTOMER_RECEIPT("customer receipt", table("partners", "name")),
    RECEIPT_ALLOCATION("receipt allocation", table("customer_receipts", "number")),
    RECEIPT_REVERSAL("receipt reversal", table("customer_receipts", "number")),
    CUSTOMER_REFUND("customer refund", table("customer_receipts", "number")),
    REFUND_REVERSAL("customer refund reversal", table("customer_refunds", "number")),
    CUSTOMER_WRITE_OFF("customer write-off", table("customer_write_offs", "number")),
    CUSTOMER_WRITE_OFF_BATCH("bulk customer write-off", List.of()),
    WRITE_OFF_REVERSAL("customer write-off reversal", table("customer_write_offs", "number")),
    SUPPLIER_PAYMENT("supplier payment", table("supplier_payments", "number")),
    SUPPLIER_WRITE_OFF("supplier write-off", table("supplier_write_offs", "number")),
    SUPPLIER_WRITE_OFF_BATCH("bulk supplier write-off", List.of()),
    SUPPLIER_REFUND(
            "supplier refund",
            List.of(new Subject("supplier_payments", "number"), new Subject("supplier_debit_notes", "number"))),
    POS_SESSION_CLOSE("POS session close", table("pos_sessions", "number"));

    /** {@code DOCUMENT_TYPES} for the {@code @Pattern} of a request body. */
    public static final String PATTERN =
            "MANUAL_JOURNAL|JOURNAL_REVERSAL|CUSTOMER_INVOICE|CUSTOMER_CREDIT_NOTE|CUSTOMER_RECEIPT|RECEIPT_ALLOCATION"
                    + "|RECEIPT_REVERSAL|CUSTOMER_REFUND|REFUND_REVERSAL|CUSTOMER_WRITE_OFF|WRITE_OFF_REVERSAL"
                    + "|SUPPLIER_PAYMENT|SUPPLIER_WRITE_OFF|SUPPLIER_REFUND|POS_SESSION_CLOSE"
                    + "|CUSTOMER_WRITE_OFF_BATCH|SUPPLIER_WRITE_OFF_BATCH";

    boolean batch() {
        return this == CUSTOMER_WRITE_OFF_BATCH || this == SUPPLIER_WRITE_OFF_BATCH;
    }

    private record Subject(String table, String label) {}

    private final String label;
    private final List<Subject> subjects;

    BackdatingDocument(String label, List<Subject> subjects) {
        this.label = label;
        this.subjects = subjects;
    }

    private static List<Subject> table(String table, String label) {
        return List.of(new Subject(table, label));
    }

    /** "customer receipt": the posting in a sentence. */
    public String label() {
        return label;
    }

    /** Requesters must be able to post this kind of document, including for a subjectless request. */
    boolean mayRequest(Actor a) {
        return a.role().equals("ADMIN") || a.role().equals(this == POS_SESSION_CLOSE ? "SALES" : "FINANCE");
    }

    void requireRequester(Actor a) {
        if (!mayRequest(a)) throw new AccessDeniedException("Your role cannot post this kind of document");
    }

    /**
     * The label of {@code subjectId} (a document number, a customer's name) in the workspace, or null when the record
     * is not there (another workspace's id included).
     */
    String subjectLabel(Store s, Actor a, String subjectId, WarehouseScope.Snapshot scope) {
        requireRequester(a);
        if (subjectId == null) return null;
        if (this == POS_SESSION_CLOSE) {
            return Store.str(s.one("""
                SELECT x.number FROM pos_sessions x
                JOIN pos_registers r ON r.tenant_id=x.tenant_id AND r.id=x.register_id
                WHERE x.tenant_id=? AND x.id=? AND COALESCE(r.warehouse_id=ANY(?::text[]), true)
                """, a.tenant(), subjectId, scope.warehouseIds()), "number");
        }
        for (var subject : subjects) {
            var rows = s.list(
                    "SELECT " + subject.label() + " AS label FROM " + subject.table() + " WHERE tenant_id=? AND id=?"
                            + (this == CUSTOMER_RECEIPT ? " AND type='CUSTOMER'" : ""),
                    a.tenant(),
                    subjectId);
            if (!rows.isEmpty()) return String.valueOf(rows.getFirst().get("label"));
        }
        return null;
    }

    /** The label of a subject of this workspace; 404 when there is no such record. */
    String requireSubject(Store s, Actor a, String subjectId, WarehouseScope.Snapshot scope) {
        String label = subjectLabel(s, a, subjectId, scope);
        if (label == null)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Record not found in your organization");
        return label;
    }

    /** The JSON form of the type list (for the web's labels). */
    static List<Map<String, String>> catalogue(Actor a, java.util.Set<String> modules) {
        return java.util.Arrays.stream(values())
                .filter(d -> d.mayRequest(a) && modules.contains(d == POS_SESSION_CLOSE ? "POS" : "FINANCE"))
                .map(d -> Map.of("documentType", d.name(), "label", d.label()))
                .toList();
    }
}
