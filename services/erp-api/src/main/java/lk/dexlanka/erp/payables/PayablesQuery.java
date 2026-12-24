package lk.dexlanka.erp.payables;

import static lk.dexlanka.erp.payables.PayablesRules.OPEN_SQL;
import static lk.dexlanka.erp.payables.PayablesRules.PENDING_SQL;
import static lk.dexlanka.erp.payables.PayablesRules.READERS;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The payables read model (V27; FINANCE, ADMIN, and PLANNER/WAREHOUSE read-only): keyset-paged supplier invoices,
 * debit notes, payments and payment runs with their details, open invoices for allocation, the payment-run proposal and
 * export, supplier balances with ageing as of a date, open items and statements (opening balance, lines, closing
 * balance; CSV). Balances owed are positive; the statement follows ACCOUNTS_PAYABLE (advances are shown separately).
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class PayablesQuery {
    static final int EXPORT_CAP = 5000;

    private static final String INVOICE_SELECT = """
            SELECT si.id,si.number,si.kind,si.supplier_id,si.supplier_reference,si.invoice_date,si.due_date,si.posting_date,
                   si.amount,si.tax_amount,si.non_recoverable_tax,si.total_amount,si.price_variance,si.status,si.notes,
                   si.expense_account,si.purchase_order_id,si.created_at,po.number AS purchase_order,p.name AS supplier,
                   u.name AS created_by_name,
                   """ + OPEN_SQL + """
             AS open_amount""";

    private static final String INVOICE_FROM = """

            FROM supplier_invoices si
            JOIN partners p ON in_company(si.company_id) AND p.tenant_id=si.tenant_id AND p.id=si.supplier_id
            LEFT JOIN purchase_orders po ON po.tenant_id=si.tenant_id AND in_company(po.company_id) AND po.id=si.purchase_order_id
            LEFT JOIN users u ON u.id=si.created_by
            """;

    private static final String INVOICE_COLUMNS = INVOICE_SELECT + INVOICE_FROM;

    private static final String PAYMENT_COLUMNS = """
            SELECT p.*,s.name AS supplier,r.number AS run_number,cu.name AS created_by_name,su.name AS submitted_by_name,
                   au.name AS approved_by_name,ru.name AS reversed_by_name,
                   (SELECT COALESCE(SUM(l.amount),0) FROM supplier_payment_lines l WHERE l.tenant_id=p.tenant_id AND in_company(l.company_id) AND l.payment_id=p.id) AS planned_amount,
                   (SELECT COUNT(*) FROM supplier_payment_lines l WHERE l.tenant_id=p.tenant_id AND in_company(l.company_id) AND l.payment_id=p.id) AS line_count,
                   CASE WHEN p.status='POSTED' THEN p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                        WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id),0) ELSE 0 END AS advance_open
            FROM supplier_payments p
            JOIN partners s ON in_company(p.company_id) AND s.tenant_id=p.tenant_id AND s.id=p.supplier_id
            LEFT JOIN payment_runs r ON r.tenant_id=p.tenant_id AND in_company(r.company_id) AND r.id=p.run_id
            LEFT JOIN users cu ON cu.id=p.created_by
            LEFT JOIN users su ON su.id=p.submitted_by
            LEFT JOIN users au ON au.id=p.approved_by
            LEFT JOIN users ru ON ru.id=p.reversed_by
            """;

    private static final String NOTE_COLUMNS = """
            SELECT n.*,p.name AS supplier,si.number AS invoice_number,si.supplier_reference AS invoice_reference,
                   u.name AS created_by_name,
                   n.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                       WHERE x.tenant_id=n.tenant_id AND in_company(x.company_id) AND x.debit_note_id=n.id),0) AS open_amount
            FROM supplier_debit_notes n
            JOIN partners p ON in_company(n.company_id) AND p.tenant_id=n.tenant_id AND p.id=n.supplier_id
            LEFT JOIN supplier_invoices si ON si.tenant_id=n.tenant_id AND in_company(si.company_id) AND si.id=n.invoice_id
            LEFT JOIN users u ON u.id=n.created_by
            """;

    private final Store s;
    private final ApprovalPolicyService policies;

    PayablesQuery(Store s, ApprovalPolicyService policies) {
        this.s = s;
        this.policies = policies;
    }

    // ------------------------------------------------------------------ invoices

    /** Supplier invoices, newest first. {@code status}: all, open, due (open, due in the next 7 days), overdue, paid. */
    public Map<String, Object> invoices(Actor a, String status, String supplierId, String q, int limit, String before) {
        a.allow(READERS);
        limit(limit);
        String filter = status == null || status.isBlank() ? "all" : status.toLowerCase(Locale.ROOT);
        require(Set.of("all", "open", "due", "overdue", "paid").contains(filter), "Unknown invoice status filter");
        LocalDate today = Store.today();
        String like = like(q);
        String cursor = blank(before);
        var rows = s.list(
                "SELECT * FROM (" + INVOICE_COLUMNS + """
                        WHERE si.tenant_id=?
                          AND (?::text IS NULL OR si.supplier_id=?)
                          AND (?::text IS NULL OR si.number ILIKE ? OR si.supplier_reference ILIKE ? OR p.name ILIKE ?
                               OR po.number ILIKE ?)
                          AND (?::text IS NULL OR (si.created_at,si.id) <
                               (SELECT c.created_at,c.id FROM supplier_invoices c WHERE c.tenant_id=si.tenant_id AND in_company(c.company_id) AND c.id=?))
                        ) x
                        WHERE (? = 'all'
                               OR (? = 'open' AND x.open_amount>0)
                               OR (? = 'due' AND x.open_amount>0 AND x.due_date BETWEEN ? AND ?)
                               OR (? = 'overdue' AND x.open_amount>0 AND x.due_date<?)
                               OR (? = 'paid' AND x.open_amount<=0))
                        ORDER BY x.created_at DESC,x.id DESC
                        LIMIT ?""",
                a.tenant(),
                blank(supplierId),
                blank(supplierId),
                like,
                like,
                like,
                like,
                like,
                cursor,
                cursor,
                filter,
                filter,
                filter,
                today,
                today.plusDays(7),
                filter,
                today,
                filter,
                limit + 1);
        rows.forEach(r -> decorate(r, today));
        var out = pageOf(rows, limit);
        out.put("counts", invoiceCounts(a, today));
        return out;
    }

    private Map<String, Object> invoiceCounts(Actor a, LocalDate today) {
        return s.one(
                "SELECT COUNT(*) FILTER (WHERE x.open_amount>0) AS open,"
                        + "COUNT(*) FILTER (WHERE x.open_amount>0 AND x.due_date BETWEEN ? AND ?) AS due,"
                        + "COUNT(*) FILTER (WHERE x.open_amount>0 AND x.due_date<?) AS overdue,"
                        + "COALESCE(SUM(x.open_amount) FILTER (WHERE x.open_amount>0),0) AS open_amount,"
                        + "COALESCE(SUM(x.open_amount) FILTER (WHERE x.open_amount>0 AND x.due_date<?),0) AS overdue_amount"
                        + " FROM (SELECT si.due_date," + OPEN_SQL
                        + " AS open_amount FROM supplier_invoices si WHERE si.tenant_id=? AND in_company(si.company_id)) x",
                today,
                today.plusDays(7),
                today,
                today,
                a.tenant());
    }

    /** One invoice: header, lines, tax lines, debit notes, settlements, journal entries and activity. */
    public Map<String, Object> invoice(Actor a, String id) {
        a.allow(READERS);
        String t = a.tenant();
        var invoice = s.one(INVOICE_COLUMNS + " WHERE si.tenant_id=? AND si.id=?", t, id);
        decorate(invoice, Store.today());
        var lines = invoice.get("kind").equals("EXPENSE") ? s.list("""
                        SELECT l.*,g.name AS account_name,c.code AS tax_code FROM supplier_invoice_expense_lines l
                        JOIN gl_accounts g ON g.tenant_id=l.tenant_id AND g.code=l.account
                        LEFT JOIN tax_codes c ON c.tenant_id=l.tenant_id AND c.id=l.tax_code_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.invoice_id=? ORDER BY l.line_no""", t, id) : s.list("""
                        SELECT l.*,r.number AS receipt,lt.number AS lot,i.name AS item,i.sku,i.uom,c.code AS tax_code
                        FROM supplier_invoice_lines l
                        JOIN receipts r ON r.tenant_id=l.tenant_id AND in_company(r.company_id) AND r.id=l.receipt_id
                        JOIN lots lt ON lt.tenant_id=r.tenant_id AND in_company(lt.company_id) AND lt.id=r.lot_id
                        JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                        LEFT JOIN tax_codes c ON c.tenant_id=l.tenant_id AND c.id=l.tax_code_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.invoice_id=? ORDER BY l.line_no""", t, id);
        var taxLines = s.list("""
                SELECT l.line_no,l.kind,l.rate,l.base,l.tax,l.account_code,c.code,c.name AS code_name,m.name AS component
                FROM tax_lines l
                JOIN tax_codes c ON c.tenant_id=l.tenant_id AND c.id=l.tax_code_id
                LEFT JOIN tax_components m ON m.tenant_id=l.tenant_id AND m.id=l.component_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.source_type='SUPPLIER_INVOICE' AND l.source_id=?
                ORDER BY l.line_no,l.component_seq""", t, id);
        var notes = s.list(NOTE_COLUMNS + " WHERE n.tenant_id=? AND n.invoice_id=? ORDER BY n.created_at,n.id", t, id);
        var settlements = s.list("""
                SELECT x.id,x.source_type,x.amount,x.allocation_date,x.created_at,x.reverses_allocation_id,
                       p.number AS payment_number,p.id AS payment_id,p.status AS payment_status,n.number AS note_number,
                       n.id AS note_id,w.number AS write_off_number,w.id AS write_off_id
                FROM payable_allocations x
                LEFT JOIN supplier_payments p ON p.tenant_id=x.tenant_id AND in_company(p.company_id) AND p.id=x.payment_id
                LEFT JOIN supplier_debit_notes n ON n.tenant_id=x.tenant_id AND in_company(n.company_id) AND n.id=x.debit_note_id
                LEFT JOIN supplier_write_offs w ON w.tenant_id=x.tenant_id AND in_company(w.company_id) AND w.id=x.write_off_id
                WHERE x.tenant_id=? AND in_company(x.company_id) AND x.invoice_id=?
                ORDER BY x.created_at,x.id""", t, id);
        var pending = s.list("""
                SELECT p.id,p.number,p.status,l.amount FROM supplier_payment_lines l
                JOIN supplier_payments p ON p.tenant_id=l.tenant_id AND in_company(p.company_id) AND p.id=l.payment_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.invoice_id=? AND p.status IN ('DRAFT','SUBMITTED')
                ORDER BY p.created_at""", t, id);
        var entries = s.list("""
                SELECT e.id,e.reference,e.description,e.posting_date,e.created_at,
                       (SELECT COALESCE(SUM(l.debit),0) FROM journal_lines l WHERE l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id) AS amount,
                       (SELECT string_agg(l.account || CASE WHEN l.debit>0 THEN ' Dr ' || round(l.debit,2) ELSE ' Cr ' || round(l.credit,2) END, ' · ' ORDER BY l.debit DESC,l.account)
                        FROM journal_lines l WHERE l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id) AS lines
                FROM journal_entries e
                WHERE e.tenant_id=? AND in_company(e.company_id) AND (e.reference=? OR e.reference IN
                      (SELECT n.number FROM supplier_debit_notes n WHERE n.tenant_id=? AND in_company(n.company_id) AND n.invoice_id=?)
                      OR e.reference IN (SELECT w.number FROM supplier_write_offs w WHERE w.tenant_id=? AND in_company(w.company_id) AND w.invoice_id=?))
                  AND e.created_at >= ?::timestamptz - interval '1 minute'
                ORDER BY e.created_at,e.id
                LIMIT 50""", t, invoice.get("supplier_reference"), t, id, t, id, invoice.get("created_at"));
        var activity = s.list(
                "SELECT id,tenant_id,actor,action,reference,detail,created_at FROM audit_events WHERE tenant_id=? AND in_company(audit_events.company_id) AND (reference=? OR reference IN (SELECT number FROM supplier_debit_notes WHERE tenant_id=? AND in_company(supplier_debit_notes.company_id) AND invoice_id=?) OR reference IN (SELECT number FROM supplier_write_offs WHERE tenant_id=? AND in_company(supplier_write_offs.company_id) AND invoice_id=?)) ORDER BY created_at,id LIMIT 100",
                t,
                invoice.get("number"),
                t,
                id,
                t,
                id);
        var writeOffs = s.list("""
                SELECT w.id,w.number,w.kind,w.status,w.amount,w.write_off_date,w.reason,w.created_at
                FROM supplier_write_offs w WHERE w.tenant_id=? AND in_company(w.company_id) AND w.invoice_id=? ORDER BY w.created_at,w.id""", t, id);
        var snapshot = DocumentSnapshots.find(s, t, DocumentSnapshots.SUPPLIER_INVOICE, id);
        DocumentSnapshots.overlay(invoice, snapshot, Map.of("supplier", "party_name"));
        DocumentSnapshots.overlayLines(
                lines,
                snapshot,
                invoice.get("kind").equals("EXPENSE")
                        ? Map.of("tax_code", "tax_code")
                        : Map.of("item", "item_name", "sku", "sku", "tax_code", "tax_code"),
                List.of());
        DocumentSnapshots.overlayLines(
                taxLines, snapshot, Map.of("code", "tax_code", "code_name", "tax_code_name"), List.of());
        var out = new LinkedHashMap<String, Object>();
        out.put("invoice", invoice);
        out.put("lines", lines);
        out.put("taxLines", taxLines);
        out.put("debitNotes", notes);
        out.put("settlements", settlements);
        out.put("pendingPayments", pending);
        out.put("writeOffs", writeOffs);
        out.put("entries", entries);
        out.put("activity", activity);
        out.put("snapshot", snapshot);
        return out;
    }

    /** One debit note with its snapshot (V100): the supplier as it was when the note posted. */
    public Map<String, Object> debitNote(Actor a, String id) {
        a.allow(READERS);
        var note = s.one(NOTE_COLUMNS + " WHERE n.tenant_id=? AND n.id=?", a.tenant(), id);
        var snapshot = DocumentSnapshots.find(s, a.tenant(), DocumentSnapshots.SUPPLIER_DEBIT_NOTE, id);
        DocumentSnapshots.overlay(note, snapshot, Map.of("supplier", "party_name"));
        var out = new LinkedHashMap<String, Object>();
        out.put("debitNote", note);
        out.put("snapshot", snapshot);
        return out;
    }

    /** Open invoices of a supplier, oldest due first, with what other draft/submitted payments already plan. */
    public Map<String, Object> openInvoices(Actor a, String supplierId, String paymentId) {
        a.allow(READERS);
        var rows = s.list(
                "SELECT * FROM (" + INVOICE_SELECT + ",(" + PENDING_SQL + ") AS pending_amount_x" + INVOICE_FROM + """
                         WHERE si.tenant_id=? AND si.supplier_id=?) y
                        WHERE y.open_amount>0
                        ORDER BY y.due_date,y.invoice_date,y.created_at,y.id
                        LIMIT 200""",
                blank(paymentId),
                a.tenant(),
                supplierId);
        LocalDate today = Store.today();
        for (var r : rows) {
            decorate(r, today);
            BigDecimal pending = dec(r.remove("pending_amount_x"));
            r.put("pending_amount", pending);
            r.put("available", dec(r.get("open_amount")).subtract(pending).max(BigDecimal.ZERO));
        }
        return Map.of("items", rows);
    }

    // ------------------------------------------------------------------ debit notes

    public Map<String, Object> debitNotes(Actor a, String supplierId, String q, int limit, String before) {
        a.allow(READERS);
        limit(limit);
        String like = like(q);
        String cursor = blank(before);
        var rows = s.list(
                NOTE_COLUMNS + """
                        WHERE n.tenant_id=? AND (?::text IS NULL OR n.supplier_id=?)
                          AND (?::text IS NULL OR n.number ILIKE ? OR n.supplier_reference ILIKE ? OR p.name ILIKE ?
                               OR si.number ILIKE ? OR n.reason ILIKE ?)
                          AND (?::text IS NULL OR (n.created_at,n.id) <
                               (SELECT c.created_at,c.id FROM supplier_debit_notes c WHERE c.tenant_id=n.tenant_id AND in_company(c.company_id) AND c.id=?))
                        ORDER BY n.created_at DESC,n.id DESC
                        LIMIT ?""",
                a.tenant(),
                blank(supplierId),
                blank(supplierId),
                like,
                like,
                like,
                like,
                like,
                like,
                cursor,
                cursor,
                limit + 1);
        return pageOf(rows, limit);
    }

    // ------------------------------------------------------------------ payments

    /** Payments, newest first. {@code status}: all, DRAFT, SUBMITTED, POSTED, REVERSED, CANCELLED, or mine (awaiting the viewer). */
    public Map<String, Object> payments(Actor a, String status, String supplierId, String q, int limit, String before) {
        a.allow(READERS);
        limit(limit);
        String filter = status == null || status.isBlank() ? "ALL" : status.toUpperCase(Locale.ROOT);
        require(
                Set.of("ALL", "DRAFT", "SUBMITTED", "POSTED", "REVERSED", "CANCELLED", "MINE")
                        .contains(filter),
                "Unknown payment status filter");
        boolean approver = mayApproveRole(a);
        String like = like(q);
        String cursor = blank(before);
        var rows = s.list(
                PAYMENT_COLUMNS + """
                        WHERE p.tenant_id=? AND (?::text IS NULL OR p.supplier_id=?)
                          AND (? = 'ALL' OR p.status=? OR (? = 'MINE' AND p.status='SUBMITTED' AND ?
                               AND p.created_by<>? AND p.updated_by<>? AND p.submitted_by<>?))
                          AND (?::text IS NULL OR p.number ILIKE ? OR p.reference ILIKE ? OR s.name ILIKE ?
                               OR r.number ILIKE ?)
                          AND (?::text IS NULL OR (p.created_at,p.id) <
                               (SELECT c.created_at,c.id FROM supplier_payments c WHERE c.tenant_id=p.tenant_id AND in_company(c.company_id) AND c.id=?))
                        ORDER BY p.created_at DESC,p.id DESC
                        LIMIT ?""",
                a.tenant(),
                blank(supplierId),
                blank(supplierId),
                filter,
                filter,
                filter,
                approver,
                a.id(),
                a.id(),
                a.id(),
                like,
                like,
                like,
                like,
                like,
                cursor,
                cursor,
                limit + 1);
        var out = pageOf(rows, limit);
        out.put("counts", s.one("""
                SELECT COUNT(*) FILTER (WHERE status='DRAFT') AS draft,
                       COUNT(*) FILTER (WHERE status='SUBMITTED') AS submitted,
                       COUNT(*) FILTER (WHERE status='SUBMITTED' AND ? AND created_by<>? AND updated_by<>? AND submitted_by<>?) AS mine
                FROM supplier_payments WHERE tenant_id=? AND in_company(supplier_payments.company_id)""", approver, a.id(), a.id(), a.id(), a.tenant()));
        return out;
    }

    /** One payment: header, planned lines, allocations, journal entries, approval rights of the viewer, activity. */
    public Map<String, Object> payment(Actor a, String id) {
        a.allow(READERS);
        String t = a.tenant();
        var p = s.one(PAYMENT_COLUMNS + " WHERE p.tenant_id=? AND p.id=?", t, id);
        var lines = s.list(
                "SELECT l.id,l.line_no,l.invoice_id,l.amount,si.number,si.supplier_reference,si.invoice_date,si.due_date,si.total_amount,"
                        + OPEN_SQL + """
                         AS open_amount
                        FROM supplier_payment_lines l
                        JOIN supplier_invoices si ON si.tenant_id=l.tenant_id AND in_company(si.company_id) AND si.id=l.invoice_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.payment_id=? ORDER BY l.line_no""",
                t,
                id);
        var allocations = s.list("""
                SELECT x.id,x.source_type,x.invoice_id,x.amount,x.allocation_date,x.created_at,x.reverses_allocation_id,
                       si.number,si.supplier_reference
                FROM payable_allocations x
                JOIN supplier_invoices si ON si.tenant_id=x.tenant_id AND in_company(si.company_id) AND si.id=x.invoice_id
                WHERE x.tenant_id=? AND in_company(x.company_id) AND x.payment_id=? ORDER BY x.created_at,x.id""", t, id);
        var entries = s.list("""
                SELECT e.id,e.reference,e.description,e.posting_date,e.created_at,
                       (SELECT COALESCE(SUM(l.debit),0) FROM journal_lines l WHERE l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id) AS amount,
                       (SELECT string_agg(l.account || CASE WHEN l.debit>0 THEN ' Dr ' || round(l.debit,2) ELSE ' Cr ' || round(l.credit,2) END, ' · ' ORDER BY l.debit DESC,l.account)
                        FROM journal_lines l WHERE l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id) AS lines
                FROM journal_entries e WHERE e.tenant_id=? AND in_company(e.company_id) AND e.reference=? ORDER BY e.created_at,e.id""", t, p.get("number"));
        var activity = s.list(
                "SELECT id,tenant_id,actor,action,reference,detail,created_at FROM audit_events WHERE tenant_id=? AND in_company(audit_events.company_id) AND reference=? ORDER BY created_at,id LIMIT 100",
                t,
                p.get("number"));
        var refunds = s.list("""
                SELECT r.id,r.number,r.status,r.amount,r.refund_date,r.method,r.reference,r.created_at
                FROM supplier_refunds r WHERE r.tenant_id=? AND in_company(r.company_id) AND r.payment_id=? ORDER BY r.created_at,r.id""", t, id);
        var writeOffs = s.list("""
                SELECT w.id,w.number,w.status,w.amount,w.write_off_date,w.reason,w.created_at
                FROM supplier_write_offs w WHERE w.tenant_id=? AND in_company(w.company_id) AND w.payment_id=? ORDER BY w.created_at,w.id""", t, id);
        var decision = policies.approverDecision(t, ApprovalPolicyService.SUPPLIER_PAYMENT, str(p, "created_by"));
        boolean mayApprove = p.get("status").equals("SUBMITTED")
                && decision.mayApprove(a)
                && !a.id().equals(p.get("submitted_by"))
                && !a.id().equals(p.get("updated_by"));
        var out = new LinkedHashMap<String, Object>();
        out.put("payment", p);
        out.put("lines", lines);
        out.put("allocations", allocations);
        out.put("refunds", refunds);
        out.put("writeOffs", writeOffs);
        out.put("entries", entries);
        out.put("activity", activity);
        out.put("mayApprove", mayApprove);
        out.put("approverRoles", decision.approverRoles());
        return out;
    }

    // ------------------------------------------------------------------ payment runs

    public Map<String, Object> runs(Actor a, int limit, String before) {
        a.allow(READERS);
        limit(limit);
        String cursor = blank(before);
        var rows = s.list("""
                SELECT r.*,u.name AS created_by_name,g.name AS settlement_account_name,p.name AS supplier,
                       (SELECT COUNT(*) FROM supplier_payments x WHERE x.tenant_id=r.tenant_id AND in_company(x.company_id) AND x.run_id=r.id AND x.status='POSTED') AS posted,
                       (SELECT COUNT(*) FROM supplier_payments x WHERE x.tenant_id=r.tenant_id AND in_company(x.company_id) AND x.run_id=r.id AND x.status IN ('DRAFT','SUBMITTED')) AS pending
                FROM payment_runs r
                LEFT JOIN users u ON u.id=r.created_by
                LEFT JOIN gl_accounts g ON g.tenant_id=r.tenant_id AND g.code=r.settlement_account
                LEFT JOIN partners p ON p.tenant_id=r.tenant_id AND p.id=r.supplier_id
                WHERE r.tenant_id=? AND in_company(r.company_id)
                  AND (?::text IS NULL OR (r.created_at,r.id) <
                       (SELECT c.created_at,c.id FROM payment_runs c WHERE c.tenant_id=r.tenant_id AND in_company(c.company_id) AND c.id=?))
                ORDER BY r.created_at DESC,r.id DESC
                LIMIT ?""", a.tenant(), cursor, cursor, limit + 1);
        return pageOf(rows, limit);
    }

    public Map<String, Object> run(Actor a, String id) {
        a.allow(READERS);
        var run = s.one("""
                SELECT r.*,u.name AS created_by_name,g.name AS settlement_account_name,p.name AS supplier
                FROM payment_runs r
                LEFT JOIN users u ON u.id=r.created_by
                LEFT JOIN gl_accounts g ON g.tenant_id=r.tenant_id AND g.code=r.settlement_account
                LEFT JOIN partners p ON p.tenant_id=r.tenant_id AND p.id=r.supplier_id
                WHERE r.tenant_id=? AND in_company(r.company_id) AND r.id=?""", a.tenant(), id);
        var payments = s.list(
                PAYMENT_COLUMNS + " WHERE p.tenant_id=? AND p.run_id=? ORDER BY s.name,p.number", a.tenant(), id);
        var lines = s.list("""
                SELECT l.payment_id,l.amount,si.number,si.supplier_reference,si.due_date
                FROM supplier_payment_lines l
                JOIN supplier_payments p ON p.tenant_id=l.tenant_id AND in_company(p.company_id) AND p.id=l.payment_id
                JOIN supplier_invoices si ON si.tenant_id=l.tenant_id AND in_company(si.company_id) AND si.id=l.invoice_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND p.run_id=? ORDER BY l.payment_id,l.line_no""", a.tenant(), id);
        return Map.of("run", run, "payments", payments, "lines", lines);
    }

    /** The run as CSV: one row per paid invoice (bank upload formats are out of scope). */
    public String runCsv(Actor a, String id) {
        var run = run(a, id);
        @SuppressWarnings("unchecked")
        var runRow = (Map<String, Object>) run.get("run");
        var out = new StringBuilder("﻿");
        out.append("Run,Payment,Status,Supplier,Payment date,Method,Settlement account,Reference,Invoice,"
                + "Supplier invoice,Due date,Amount\r\n");
        var rows = s.list("""
                SELECT p.number,p.status,s.name AS supplier,p.payment_date,p.method,p.settlement_account,p.reference,
                       si.number AS invoice,si.supplier_reference,si.due_date,l.amount
                FROM supplier_payments p
                JOIN partners s ON s.tenant_id=p.tenant_id AND s.id=p.supplier_id
                JOIN supplier_payment_lines l ON l.tenant_id=p.tenant_id AND in_company(l.company_id) AND l.payment_id=p.id
                JOIN supplier_invoices si ON si.tenant_id=l.tenant_id AND in_company(si.company_id) AND si.id=l.invoice_id
                WHERE p.tenant_id=? AND in_company(p.company_id) AND p.run_id=?
                ORDER BY s.name,p.number,l.line_no
                LIMIT ?""", a.tenant(), id, EXPORT_CAP);
        for (var r : rows)
            out.append(String.join(
                            ",",
                            cell(runRow.get("number")),
                            cell(r.get("number")),
                            cell(r.get("status")),
                            cell(r.get("supplier")),
                            cell(r.get("payment_date")),
                            cell(r.get("method")),
                            cell(r.get("settlement_account")),
                            cell(r.get("reference")),
                            cell(r.get("invoice")),
                            cell(r.get("supplier_reference")),
                            cell(r.get("due_date")),
                            number(r.get("amount"))))
                    .append("\r\n");
        return out.toString();
    }

    /**
     * Open invoices due by {@code dueBy} that no draft or submitted payment already covers, grouped per supplier
     * (oldest due first), optionally for one supplier and within an amount range (on each invoice's amount to pay).
     */
    public Map<String, Object> proposal(
            Actor a, String dueBy, String supplierId, BigDecimal minAmount, BigDecimal maxAmount) {
        a.allow(READERS);
        LocalDate due = PayablesRules.date(dueBy, "due-by date");
        var rows = s.list(
                "SELECT * FROM (" + INVOICE_SELECT + ",(" + OPEN_SQL + "-" + PENDING_SQL + ") AS available"
                        + INVOICE_FROM
                        + """
                         WHERE si.tenant_id=? AND si.due_date<=? AND (?::text IS NULL OR si.supplier_id=?)) y
                        WHERE y.available>0 AND (?::numeric IS NULL OR y.available>=?) AND (?::numeric IS NULL OR y.available<=?)
                        ORDER BY y.supplier,y.supplier_id,y.due_date,y.invoice_date,y.id
                        LIMIT 1000""",
                (Object) null,
                a.tenant(),
                due,
                blank(supplierId),
                blank(supplierId),
                minAmount,
                minAmount,
                maxAmount,
                maxAmount);
        LocalDate today = Store.today();
        var suppliers = new LinkedHashMap<String, Map<String, Object>>();
        BigDecimal total = BigDecimal.ZERO;
        for (var r : rows) {
            decorate(r, today);
            var group = suppliers.computeIfAbsent(str(r, "supplier_id"), k -> {
                var g = new LinkedHashMap<String, Object>();
                g.put("supplierId", k);
                g.put("supplier", r.get("supplier"));
                g.put("total", BigDecimal.ZERO);
                g.put("invoices", new ArrayList<Map<String, Object>>());
                return g;
            });
            @SuppressWarnings("unchecked")
            var list = (List<Map<String, Object>>) group.get("invoices");
            list.add(r);
            group.put("total", dec(group.get("total")).add(dec(r.get("available"))));
            total = total.add(dec(r.get("available")));
        }
        return Map.of("dueBy", due.toString(), "suppliers", List.copyOf(suppliers.values()), "total", total);
    }

    // ------------------------------------------------------------------ balances, ageing, statements

    /**
     * Per supplier as of {@code asOf} (default today): open invoices in ageing buckets by days past due (current, 1–30,
     * 31–60, 61–90, over 90), open debit notes and advances (credits not yet applied), the net balance and goods
     * received not yet invoiced (GRNI, shown separately); with totals. Suppliers with nothing open are left out.
     */
    public Map<String, Object> ageing(Actor a, String asOf) {
        a.allow(READERS);
        LocalDate date = asOf == null || asOf.isBlank() ? Store.today() : PayablesRules.date(asOf, "as-of date");
        var rows = s.list(
                """
                WITH inv AS (
                  SELECT si.supplier_id,si.due_date,
                         si.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                            WHERE x.tenant_id=si.tenant_id AND in_company(x.company_id) AND x.invoice_id=si.id AND x.allocation_date<=?),0) AS open
                  FROM supplier_invoices si WHERE si.tenant_id=? AND in_company(si.company_id) AND si.invoice_date<=?),
                buckets AS (
                  SELECT supplier_id,
                         SUM(open) FILTER (WHERE ?::date-due_date<=0) AS current,
                         SUM(open) FILTER (WHERE ?::date-due_date BETWEEN 1 AND 30) AS d30,
                         SUM(open) FILTER (WHERE ?::date-due_date BETWEEN 31 AND 60) AS d60,
                         SUM(open) FILTER (WHERE ?::date-due_date BETWEEN 61 AND 90) AS d90,
                         SUM(open) FILTER (WHERE ?::date-due_date>90) AS over90,
                         SUM(open) AS invoices,
                         COUNT(*) FILTER (WHERE open>0) AS open_count,
                         MIN(due_date) FILTER (WHERE open>0) AS oldest_due
                  FROM inv WHERE open>0 GROUP BY supplier_id),
                notes AS (
                  SELECT n.supplier_id,SUM(n.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                            WHERE x.tenant_id=n.tenant_id AND in_company(x.company_id) AND x.debit_note_id=n.id AND x.allocation_date<=?),0)) AS open
                  FROM supplier_debit_notes n WHERE n.tenant_id=? AND in_company(n.company_id) AND n.note_date<=? GROUP BY n.supplier_id),
                advances AS (
                  SELECT p.supplier_id,SUM(p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                            WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id AND x.allocation_date<=?),0)) AS open
                  FROM supplier_payments p
                  WHERE p.tenant_id=? AND in_company(p.company_id) AND p.payment_date<=? AND (p.status='POSTED' OR (p.status='REVERSED' AND p.reversal_date>?))
                  GROUP BY p.supplier_id),
                grni AS (
                  SELECT po.supplier_id,SUM(r.value_amount
                            -COALESCE((SELECT SUM(l.matched_amount) FROM supplier_invoice_lines l
                                       JOIN supplier_invoices si ON si.tenant_id=l.tenant_id AND in_company(si.company_id) AND si.id=l.invoice_id
                                       WHERE l.tenant_id=r.tenant_id AND in_company(l.company_id) AND l.receipt_id=r.id AND si.invoice_date<=?),0)
                            -COALESCE((SELECT SUM(sr.clearing_amount) FROM supplier_returns sr
                                       WHERE sr.tenant_id=r.tenant_id AND in_company(sr.company_id) AND sr.receipt_id=r.id),0)) AS open
                  FROM receipts r
                  JOIN purchase_orders po ON po.tenant_id=r.tenant_id AND in_company(po.company_id) AND po.id=r.purchase_order_id
                  JOIN lots lt ON lt.tenant_id=r.tenant_id AND in_company(lt.company_id) AND lt.id=r.lot_id
                  WHERE r.tenant_id=? AND in_company(r.company_id) AND lt.status<>'REJECTED' AND (r.created_at AT TIME ZONE 'Asia/Colombo')::date<=?
                  GROUP BY po.supplier_id)
                SELECT p.id AS supplier_id,p.name AS supplier,p.payment_days,p.active,
                       COALESCE(b.current,0) AS current,COALESCE(b.d30,0) AS days_1_30,COALESCE(b.d60,0) AS days_31_60,
                       COALESCE(b.d90,0) AS days_61_90,COALESCE(b.over90,0) AS days_over_90,
                       COALESCE(b.invoices,0) AS invoices,COALESCE(b.open_count,0) AS open_count,b.oldest_due,
                       COALESCE(n.open,0) AS debit_notes,COALESCE(v.open,0) AS advances,
                       COALESCE(b.invoices,0)-COALESCE(n.open,0)-COALESCE(v.open,0) AS balance,
                       GREATEST(COALESCE(g.open,0),0) AS grni
                FROM partners p
                LEFT JOIN buckets b ON b.supplier_id=p.id
                LEFT JOIN notes n ON n.supplier_id=p.id
                LEFT JOIN advances v ON v.supplier_id=p.id
                LEFT JOIN grni g ON g.supplier_id=p.id
                WHERE p.tenant_id=? AND p.type='SUPPLIER'
                  AND (COALESCE(b.invoices,0)<>0 OR COALESCE(n.open,0)<>0 OR COALESCE(v.open,0)<>0 OR COALESCE(g.open,0)>0.000001)
                ORDER BY COALESCE(b.invoices,0)-COALESCE(n.open,0)-COALESCE(v.open,0) DESC,p.name""",
                date,
                a.tenant(),
                date,
                date,
                date,
                date,
                date,
                date,
                date,
                a.tenant(),
                date,
                date,
                a.tenant(),
                date,
                date,
                date,
                a.tenant(),
                date,
                a.tenant());
        var totals = new LinkedHashMap<String, Object>();
        for (String k : List.of(
                "current",
                "days_1_30",
                "days_31_60",
                "days_61_90",
                "days_over_90",
                "invoices",
                "debit_notes",
                "advances",
                "balance",
                "grni")) totals.put(k, rows.stream().map(r -> dec(r.get(k))).reduce(BigDecimal.ZERO, BigDecimal::add));
        return Map.of("asOf", date.toString(), "items", rows, "totals", totals);
    }

    /** A supplier's open items as of a date: invoices, debit notes, advances and receipts not yet invoiced. */
    public Map<String, Object> openItems(Actor a, String supplierId, String asOf) {
        a.allow(READERS);
        LocalDate date = asOf == null || asOf.isBlank() ? Store.today() : PayablesRules.date(asOf, "as-of date");
        String t = a.tenant();
        var supplier = s.one(
                "SELECT id,name,payment_days,email,active,tax_registered FROM partners WHERE tenant_id=? AND id=? AND type='SUPPLIER'",
                t,
                supplierId);
        var invoices = s.list("""
                SELECT * FROM (
                  SELECT si.id,si.number,si.kind,si.supplier_reference,si.invoice_date,si.due_date,si.total_amount,
                         si.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                            WHERE x.tenant_id=si.tenant_id AND in_company(x.company_id) AND x.invoice_id=si.id AND x.allocation_date<=?),0) AS open_amount,
                         ?::date-si.due_date AS days_past_due
                  FROM supplier_invoices si WHERE si.tenant_id=? AND in_company(si.company_id) AND si.supplier_id=? AND si.invoice_date<=?) x
                WHERE x.open_amount>0 ORDER BY x.due_date,x.id""", date, date, t, supplierId, date);
        var notes = s.list("""
                SELECT * FROM (
                  SELECT n.id,n.number,n.kind,n.note_date,n.reason,n.total_amount,
                         n.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                            WHERE x.tenant_id=n.tenant_id AND in_company(x.company_id) AND x.debit_note_id=n.id AND x.allocation_date<=?),0) AS open_amount
                  FROM supplier_debit_notes n WHERE n.tenant_id=? AND in_company(n.company_id) AND n.supplier_id=? AND n.note_date<=?) x
                WHERE x.open_amount>0 ORDER BY x.note_date,x.id""", date, t, supplierId, date);
        var advances = s.list("""
                SELECT * FROM (
                  SELECT p.id,p.number,p.payment_date,p.amount,p.reference,
                         p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                            WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id AND x.allocation_date<=?),0) AS open_amount
                  FROM supplier_payments p
                  WHERE p.tenant_id=? AND in_company(p.company_id) AND p.supplier_id=? AND p.payment_date<=?
                    AND (p.status='POSTED' OR (p.status='REVERSED' AND p.reversal_date>?))) x
                WHERE x.open_amount>0 ORDER BY x.payment_date,x.id""", date, t, supplierId, date, date);
        var receipts = s.list("""
                SELECT * FROM (
                  SELECT r.id,r.number,po.number AS purchase_order,i.sku,i.name AS item,lt.number AS lot,
                         (r.created_at AT TIME ZONE 'Asia/Colombo')::date AS received_on,
                         r.quantity-r.invoiced-(r.returned-r.credited) AS quantity,i.uom,
                         r.value_amount
                           -COALESCE((SELECT SUM(l.matched_amount) FROM supplier_invoice_lines l
                                      WHERE l.tenant_id=r.tenant_id AND in_company(l.company_id) AND l.receipt_id=r.id),0)
                           -COALESCE((SELECT SUM(sr.clearing_amount) FROM supplier_returns sr
                                      WHERE sr.tenant_id=r.tenant_id AND in_company(sr.company_id) AND sr.receipt_id=r.id),0) AS open_value,
                         lt.status AS lot_status
                  FROM receipts r
                  JOIN purchase_orders po ON po.tenant_id=r.tenant_id AND in_company(po.company_id) AND po.id=r.purchase_order_id
                  JOIN purchase_order_lines pl ON pl.tenant_id=r.tenant_id AND in_company(pl.company_id) AND pl.id=r.purchase_order_line_id
                  JOIN items i ON i.tenant_id=pl.tenant_id AND i.id=pl.item_id
                  JOIN lots lt ON lt.tenant_id=r.tenant_id AND in_company(lt.company_id) AND lt.id=r.lot_id
                  WHERE r.tenant_id=? AND in_company(r.company_id) AND po.supplier_id=? AND lt.status<>'REJECTED') x
                WHERE x.open_value>0.000001 ORDER BY x.received_on,x.number LIMIT 200""", t, supplierId);
        BigDecimal owed = sum(invoices, "open_amount");
        BigDecimal credits = sum(notes, "open_amount").add(sum(advances, "open_amount"));
        var out = new LinkedHashMap<String, Object>();
        out.put("asOf", date.toString());
        out.put("supplier", supplier);
        out.put("invoices", invoices);
        out.put("debitNotes", notes);
        out.put("advances", advances);
        out.put("receipts", receipts);
        out.put("owed", owed);
        out.put("credits", credits);
        out.put("balance", owed.subtract(credits));
        out.put("grni", sum(receipts, "open_value"));
        return out;
    }

    /**
     * A supplier's statement for {@code from}–{@code to} (document dates): the opening balance owed, every line that
     * moved ACCOUNTS_PAYABLE for the supplier (invoices credit; debit notes, payments' settled part, advances applied
     * debit; payment reversals credit) with a running balance, and the closing balance. Advances still held are
     * reported beside it ({@code advanceBalance}); they are in SUPPLIER_ADVANCES, not in payables. V48: invoice
     * write-offs debit, refunds of a debit note's rest credit (the supplier's debit balance is paid back), and their
     * reversals the opposite; every line also carries its movement of the advances held ({@code advance}: payments'
     * advances, advances applied, refunded or written off), so advance refunds and write-offs appear too.
     */
    public Map<String, Object> statement(Actor a, String supplierId, String from, String to) {
        a.allow(READERS);
        LocalDate start = PayablesRules.date(from, "from date");
        LocalDate end = PayablesRules.date(to, "to date");
        require(!end.isBefore(start), "The statement period ends before it starts");
        String t = a.tenant();
        var supplier = s.one(
                "SELECT id,name,payment_days,email FROM partners WHERE tenant_id=? AND id=? AND type='SUPPLIER'",
                t,
                supplierId);
        String movements = """
                SELECT si.invoice_date AS date,'INVOICE' AS kind,si.number AS document,si.supplier_reference AS reference,
                       CASE WHEN si.kind='EXPENSE' THEN 'Supplier invoice' ELSE 'Supplier invoice (purchase order)' END AS description,
                       0::numeric AS debit,si.total_amount AS credit,0::numeric AS advance,si.created_at AS at,si.id
                FROM supplier_invoices si WHERE si.tenant_id=? AND in_company(si.company_id) AND si.supplier_id=?
                UNION ALL
                SELECT n.note_date,'DEBIT_NOTE',n.number,n.supplier_reference,
                       CASE WHEN n.kind='RETURN' THEN 'Debit note: goods returned' ELSE 'Debit note: ' || n.reason END,
                       n.total_amount,0,0,n.created_at,n.id
                FROM supplier_debit_notes n WHERE n.tenant_id=? AND in_company(n.company_id) AND n.supplier_id=?
                UNION ALL
                SELECT p.payment_date,'PAYMENT',p.number,p.reference,
                       'Payment' || CASE WHEN p.advance_amount>0 THEN ' (' || to_char(p.advance_amount,'FM999,999,999,990.00') || ' held as an advance)' ELSE '' END,
                       p.applied_amount,0,p.advance_amount,p.posted_at,p.id
                FROM supplier_payments p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.supplier_id=? AND p.status IN ('POSTED','REVERSED')
                UNION ALL
                SELECT x.allocation_date,'ADVANCE_APPLIED',p.number,p.reference,'Advance applied to ' || si.number,
                       x.amount,0,-x.amount,x.created_at,x.id
                FROM payable_allocations x
                JOIN supplier_payments p ON p.tenant_id=x.tenant_id AND in_company(p.company_id) AND p.id=x.payment_id
                JOIN supplier_invoices si ON si.tenant_id=x.tenant_id AND in_company(si.company_id) AND si.id=x.invoice_id
                WHERE x.tenant_id=? AND in_company(x.company_id) AND x.supplier_id=? AND x.source_type='ADVANCE' AND x.amount>0
                UNION ALL
                SELECT p.reversal_date,'PAYMENT_REVERSAL',p.number,p.reference,'Payment reversed: ' || p.reversal_reason,
                       0,p.reversal_ap_amount,-p.reversal_advance_amount,p.reversed_at,p.id
                FROM supplier_payments p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.supplier_id=? AND p.status='REVERSED'
                UNION ALL
                SELECT r.refund_date,'REFUND',r.number,r.reference,
                       'Refund received of ' || CASE WHEN r.source_type='ADVANCE' THEN 'advance ' || p.number
                                                     ELSE 'debit note ' || n.number END,
                       0,CASE WHEN r.source_type='DEBIT_NOTE' THEN r.amount ELSE 0 END,
                       CASE WHEN r.source_type='ADVANCE' THEN -r.amount ELSE 0 END,r.created_at,r.id
                FROM supplier_refunds r
                LEFT JOIN supplier_payments p ON p.tenant_id=r.tenant_id AND in_company(p.company_id) AND p.id=r.payment_id
                LEFT JOIN supplier_debit_notes n ON n.tenant_id=r.tenant_id AND in_company(n.company_id) AND n.id=r.debit_note_id
                WHERE r.tenant_id=? AND in_company(r.company_id) AND r.supplier_id=?
                UNION ALL
                SELECT r.reversal_date,'REFUND_REVERSAL',r.number,r.reference,'Refund reversed: ' || r.reversal_reason,
                       CASE WHEN r.source_type='DEBIT_NOTE' THEN r.amount ELSE 0 END,0,
                       CASE WHEN r.source_type='ADVANCE' THEN r.amount ELSE 0 END,r.reversed_at,r.id
                FROM supplier_refunds r WHERE r.tenant_id=? AND in_company(r.company_id) AND r.supplier_id=? AND r.status='REVERSED'
                UNION ALL
                SELECT w.write_off_date,'WRITE_OFF',w.number,COALESCE(si.supplier_reference,p.number),
                       CASE WHEN w.kind='INVOICE' THEN 'Written off: remainder of ' || si.number || ' · ' || w.reason
                            ELSE 'Written off: advance of ' || p.number || ' · ' || w.reason END,
                       CASE WHEN w.kind='INVOICE' THEN w.amount ELSE 0 END,0,
                       CASE WHEN w.kind='ADVANCE' THEN -w.amount ELSE 0 END,w.posted_at,w.id
                FROM supplier_write_offs w
                LEFT JOIN supplier_invoices si ON si.tenant_id=w.tenant_id AND in_company(si.company_id) AND si.id=w.invoice_id
                LEFT JOIN supplier_payments p ON p.tenant_id=w.tenant_id AND in_company(p.company_id) AND p.id=w.payment_id
                WHERE w.tenant_id=? AND in_company(w.company_id) AND w.supplier_id=? AND w.status IN ('POSTED','REVERSED')
                UNION ALL
                SELECT w.reversal_date,'WRITE_OFF_REVERSAL',w.number,'','Write-off reversed: ' || w.reversal_reason,
                       0,CASE WHEN w.kind='INVOICE' THEN w.amount ELSE 0 END,
                       CASE WHEN w.kind='ADVANCE' THEN w.amount ELSE 0 END,w.reversed_at,w.id
                FROM supplier_write_offs w WHERE w.tenant_id=? AND in_company(w.company_id) AND w.supplier_id=? AND w.status='REVERSED'
                """;
        Object[] args = {
            t,
            supplierId,
            t,
            supplierId,
            t,
            supplierId,
            t,
            supplierId,
            t,
            supplierId,
            t,
            supplierId,
            t,
            supplierId,
            t,
            supplierId,
            t,
            supplierId
        };
        var opening = dec(s.one(
                        "SELECT COALESCE(SUM(credit-debit),0) AS b FROM (" + movements + ") m WHERE m.date<?",
                        concat(args, start))
                .get("b"));
        var lines = s.list(
                "SELECT * FROM (" + movements
                        + ") m WHERE m.date BETWEEN ? AND ? AND (m.debit<>0 OR m.credit<>0 OR m.advance<>0)"
                        + " ORDER BY m.date,m.at,m.id",
                concat(args, start, end));
        BigDecimal running = opening;
        BigDecimal debits = BigDecimal.ZERO;
        BigDecimal credits = BigDecimal.ZERO;
        for (var l : lines) {
            debits = debits.add(dec(l.get("debit")));
            credits = credits.add(dec(l.get("credit")));
            running = running.add(dec(l.get("credit"))).subtract(dec(l.get("debit")));
            l.put("balance", running);
        }
        BigDecimal advances = dec(s.one("""
                        SELECT COALESCE(SUM(p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                            WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id AND x.allocation_date<=?),0)),0) AS b
                        FROM supplier_payments p
                        WHERE p.tenant_id=? AND in_company(p.company_id) AND p.supplier_id=? AND p.payment_date<=?
                          AND (p.status='POSTED' OR (p.status='REVERSED' AND p.reversal_date>?))""", end, t, supplierId, end, end).get("b"));
        var out = new LinkedHashMap<String, Object>();
        out.put("supplier", supplier);
        out.put("from", start.toString());
        out.put("to", end.toString());
        out.put("opening", opening);
        out.put("lines", lines);
        out.put("debits", debits);
        out.put("credits", credits);
        out.put("closing", running);
        out.put("advanceBalance", advances);
        out.put("company", s.one("SELECT name,currency FROM tenants WHERE id=?", t));
        return out;
    }

    public String statementCsv(Actor a, String supplierId, String from, String to) {
        var st = statement(a, supplierId, from, to);
        @SuppressWarnings("unchecked")
        var supplier = (Map<String, Object>) st.get("supplier");
        @SuppressWarnings("unchecked")
        var lines = (List<Map<String, Object>>) st.get("lines");
        var out = new StringBuilder("﻿");
        out.append("Supplier,").append(cell(supplier.get("name"))).append("\r\n");
        out.append("Period,").append(cell(from + " to " + to)).append("\r\n");
        out.append("Date,Type,Document,Reference,Description,Debit,Credit,Balance,Advance\r\n");
        out.append(String.join(
                        ",",
                        cell(from),
                        cell("OPENING"),
                        "",
                        "",
                        cell("Opening balance"),
                        "",
                        "",
                        number(st.get("opening"))))
                .append("\r\n");
        for (var l : lines)
            out.append(String.join(
                            ",",
                            cell(l.get("date")),
                            cell(l.get("kind")),
                            cell(l.get("document")),
                            cell(l.get("reference")),
                            cell(l.get("description")),
                            number(l.get("debit")),
                            number(l.get("credit")),
                            number(l.get("balance")),
                            number(l.get("advance"))))
                    .append("\r\n");
        out.append(String.join(
                        ",",
                        cell(to),
                        cell("CLOSING"),
                        "",
                        "",
                        cell("Closing balance"),
                        number(st.get("debits")),
                        number(st.get("credits")),
                        number(st.get("closing"))))
                .append("\r\n");
        return out.toString();
    }

    // ------------------------------------------------------------------ lookups

    /** The SUPPLIER_PAYMENT approval policy (FINANCE and ADMIN; the Payables page shows it). */
    public Map<String, Object> policy(Actor a) {
        a.allow(READERS);
        return policies.policy(a.tenant(), ApprovalPolicyService.SUPPLIER_PAYMENT)
                .toMap();
    }

    /** Accounts for the payables forms: settlement (active postable ASSET) and expense accounts. */
    public Map<String, Object> accounts(Actor a) {
        a.allow(READERS);
        var settlement = s.list(
                "SELECT code,name FROM gl_accounts WHERE tenant_id=? AND type='ASSET' AND postable AND active AND code NOT IN ('SUPPLIER_ADVANCES','INPUT_TAX','ACCOUNTS_RECEIVABLE','RAW_INVENTORY','WIP','REWORK_WIP','FG_INVENTORY') ORDER BY code<>'BANK',code<>'CASH',name",
                a.tenant());
        var expense = s.list(
                "SELECT code,name FROM gl_accounts WHERE tenant_id=? AND type='EXPENSE' AND postable AND active ORDER BY name",
                a.tenant());
        return Map.of("settlement", settlement, "expense", expense);
    }

    /** Purchase orders with quality-released receipts still to invoice (the match dialog's starting point). */
    public Map<String, Object> invoiceableOrders(Actor a) {
        a.allow(READERS);
        var rows = s.list("""
                SELECT po.id,po.number,po.status,p.name AS supplier,po.supplier_id,
                       COUNT(r.id) AS receipts,SUM((r.quantity-r.invoiced-(r.returned-r.credited))*r.unit_cost) AS open_value,
                       MIN(r.created_at) AS oldest
                FROM purchase_orders po
                JOIN partners p ON p.tenant_id=po.tenant_id AND p.id=po.supplier_id
                JOIN receipts r ON r.tenant_id=po.tenant_id AND in_company(r.company_id) AND r.purchase_order_id=po.id
                JOIN lots lt ON lt.tenant_id=r.tenant_id AND in_company(lt.company_id) AND lt.id=r.lot_id
                WHERE po.tenant_id=? AND in_company(po.company_id) AND lt.status='RELEASED' AND r.quantity-r.invoiced-(r.returned-r.credited)>0
                  AND po.status IN ('APPROVED','PARTIAL','RECEIVED','CLOSED')
                GROUP BY po.id,po.number,po.status,p.name,po.supplier_id
                ORDER BY MIN(r.created_at),po.number
                LIMIT 200""", a.tenant());
        return Map.of("items", rows);
    }

    // ------------------------------------------------------------------ helpers

    boolean mayApproveRole(Actor a) {
        return policies.approverDecision(a.tenant(), ApprovalPolicyService.SUPPLIER_PAYMENT, null)
                .roleMayApprove(a);
    }

    /** Adds payment status (OPEN, PARTIAL, PAID) and days past due to an invoice row. */
    private static void decorate(Map<String, Object> r, LocalDate today) {
        BigDecimal open = dec(r.get("open_amount"));
        BigDecimal total = dec(r.get("total_amount"));
        r.put("payment_status", open.signum() <= 0 ? "PAID" : open.compareTo(total) < 0 ? "PARTIAL" : "OPEN");
        LocalDate due = PayablesRules.toDate(r.get("due_date"));
        long late = java.time.temporal.ChronoUnit.DAYS.between(due, today);
        r.put("days_past_due", open.signum() > 0 ? Math.max(0, late) : 0);
        r.put("overdue", open.signum() > 0 && late > 0);
    }

    private static BigDecimal sum(List<Map<String, Object>> rows, String key) {
        return rows.stream().map(r -> dec(r.get(key))).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static Object[] concat(Object[] args, Object... more) {
        var out = new Object[args.length + more.length];
        System.arraycopy(args, 0, out, 0, args.length);
        System.arraycopy(more, 0, out, args.length, more.length);
        return out;
    }

    private static void limit(int limit) {
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String like(String q) {
        return q == null || q.isBlank()
                ? null
                : "%" + q.strip().replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static LinkedHashMap<String, Object> pageOf(List<Map<String, Object>> rows, int limit) {
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        return out;
    }

    static String cell(Object value) {
        String raw = value == null ? "" : value.toString();
        if (!raw.isEmpty() && "=+-@\t\r".indexOf(raw.charAt(0)) >= 0) raw = "'" + raw;
        return "\"" + raw.replace("\"", "\"\"") + "\"";
    }

    private static String number(Object value) {
        if (value == null) return "";
        return new BigDecimal(value.toString())
                .setScale(2, RoundingMode.HALF_UP)
                .toPlainString();
    }
}
