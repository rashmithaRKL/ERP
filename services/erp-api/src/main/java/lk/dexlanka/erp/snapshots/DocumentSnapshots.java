package lk.dexlanka.erp.snapshots;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;

/**
 * V100 (MB-27b): the party, seller, price and tax details of a posted commercial document as it posted. Static helpers
 * over the caller's {@link Store}, like {@code receivables.PosReceivables}.
 *
 * <p>{@link #capture} runs inside the posting command's transaction (the database function {@code
 * capture_document_snapshot} is the one definition; a deferred trigger on every document table calls it again at
 * commit and finds it). {@link #find} is what reads and print views show for a posted document instead of the live
 * partner, item, tax-code and register rows; {@link #overlay} and {@link #overlayLines} put its values into the
 * fields a screen already prints.
 */
public final class DocumentSnapshots {
    public static final String CUSTOMER_INVOICE = "CUSTOMER_INVOICE";
    public static final String CUSTOMER_CREDIT_NOTE = "CUSTOMER_CREDIT_NOTE";
    public static final String CUSTOMER_RECEIPT = "CUSTOMER_RECEIPT";
    public static final String SUPPLIER_INVOICE = "SUPPLIER_INVOICE";
    public static final String SUPPLIER_DEBIT_NOTE = "SUPPLIER_DEBIT_NOTE";
    public static final String POS_SALE = "POS_SALE";
    public static final String POS_RETURN = "POS_RETURN";

    private DocumentSnapshots() {}

    /**
     * Captures the snapshot of a posted document and returns its id; a retry or a second post returns the snapshot
     * already there. Null for a document that is not posted (a draft invoice).
     */
    public static String capture(Store s, Actor a, String type, String documentId) {
        return s.db().queryForObject(
                        "SELECT capture_document_snapshot(?,?,?,'POSTED')", String.class, a.tenant(), type, documentId);
    }

    /**
     * The snapshot with its {@code lines} and {@code party_changed} (the partner's current name, billing address or tax
     * ID differs from it), or null when the document has none (a draft).
     */
    public static Map<String, Object> find(Store s, String tenant, String type, String documentId) {
        var rows = s.list("""
                SELECT d.id,d.document_type,d.document_id,d.document_number,d.snapshot_source,d.captured_at,
                       d.party_id,d.party_type,d.party_name,d.party_email,d.party_phone,d.billing_address,d.tax_id,
                       d.tax_registered,d.tax_exemption_reference,d.seller_name,d.seller_tax_regime,d.currency,
                       d.prices_include_tax,d.register_code,d.register_name,d.receipt_header,d.receipt_footer,
                       (p.id IS NOT NULL AND (p.name,COALESCE(p.billing_address,''),COALESCE(p.tax_id,''))
                           IS DISTINCT FROM (d.party_name,COALESCE(d.billing_address,''),COALESCE(d.tax_id,'')))
                           AS party_changed
                FROM document_snapshots d
                LEFT JOIN partners p ON p.tenant_id=d.tenant_id AND p.id=d.party_id
                WHERE d.tenant_id=? AND d.document_type=? AND d.document_id=?""", tenant, type, documentId);
        if (rows.isEmpty()) return null;
        var out = new LinkedHashMap<String, Object>(rows.getFirst());
        Object id = out.remove("id");
        out.put("lines", s.list("""
                        SELECT line_no,line_id,kind,item_id,sku,item_name,description,quantity,unit,unit_price,
                               discount_pct,discount_amount,net_amount,tax_code_id,tax_code,tax_code_name,tax_kind,
                               tax_rate,rate_source,tax_amount,gross_amount
                        FROM document_snapshot_lines WHERE tenant_id=? AND snapshot_id=? ORDER BY line_no""", tenant, id));
        return out;
    }

    /** The party's contact and tax details, which a till receipt does not print. */
    private static final List<String> CONTACT =
            List.of("party_email", "party_phone", "billing_address", "tax_id", "tax_exemption_reference");

    /**
     * The snapshot as a POS receipt prints it: the contact and tax details are null (the keys stay), so till roles
     * cannot read a customer's contact data by stepping through receipt numbers. The full snapshot is on the
     * on-account invoice for FINANCE and ADMIN.
     */
    public static Map<String, Object> printed(Map<String, Object> snapshot) {
        if (snapshot == null) return null;
        var out = new LinkedHashMap<String, Object>(snapshot);
        for (String key : CONTACT) out.put(key, null);
        return out;
    }

    /** Puts the snapshot's values into {@code row}: {@code fields} maps the row's key to the snapshot's key. */
    public static void overlay(Map<String, Object> row, Map<String, Object> snapshot, Map<String, String> fields) {
        if (row == null || snapshot == null) return;
        fields.forEach((target, source) -> row.put(target, snapshot.get(source)));
    }

    /**
     * Puts each snapshot line's values into the document line with the same {@code line_no}: {@code fields} maps the
     * row's key to the snapshot line's key. Without a snapshot (a draft) the target keys are set to null only when
     * {@code nullWithout} lists them (new fields that must exist on every row).
     */
    public static void overlayLines(
            List<Map<String, Object>> rows,
            Map<String, Object> snapshot,
            Map<String, String> fields,
            List<String> nullWithout) {
        var byNo = linesByNo(snapshot);
        for (var row : rows) {
            var line = byNo.get(lineNo(row.get("line_no")));
            if (line != null) fields.forEach((target, source) -> row.put(target, line.get(source)));
            else for (var key : nullWithout) row.putIfAbsent(key, null);
        }
    }

    /** The tax code and name of each tax code id as the snapshot's lines recorded them. */
    public static Map<String, Map<String, Object>> codes(Map<String, Object> snapshot) {
        var out = new HashMap<String, Map<String, Object>>();
        for (var line : lines(snapshot))
            if (line.get("tax_code_id") != null)
                out.putIfAbsent(line.get("tax_code_id").toString(), line);
        return out;
    }

    /** Puts the snapshot's tax code and name into tax summary rows keyed by {@code idKey}. */
    public static void overlayCodes(
            List<Map<String, Object>> rows,
            Map<String, Object> snapshot,
            String idKey,
            String codeKey,
            String nameKey) {
        if (snapshot == null) return;
        var codes = codes(snapshot);
        for (var row : rows) {
            var line = row.get(idKey) == null ? null : codes.get(row.get(idKey).toString());
            if (line == null) continue;
            if (codeKey != null) row.put(codeKey, line.get("tax_code"));
            if (nameKey != null) row.put(nameKey, line.get("tax_code_name"));
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> lines(Map<String, Object> snapshot) {
        if (snapshot == null || !(snapshot.get("lines") instanceof List<?> l)) return List.of();
        return (List<Map<String, Object>>) l;
    }

    private static Map<Integer, Map<String, Object>> linesByNo(Map<String, Object> snapshot) {
        var out = new HashMap<Integer, Map<String, Object>>();
        for (var line : lines(snapshot)) out.put(lineNo(line.get("line_no")), line);
        return out;
    }

    private static Integer lineNo(Object v) {
        return v instanceof Number n ? n.intValue() : null;
    }
}
