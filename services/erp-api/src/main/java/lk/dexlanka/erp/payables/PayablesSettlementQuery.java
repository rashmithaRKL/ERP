package lk.dexlanka.erp.payables;

import static lk.dexlanka.erp.payables.PayablesRules.OPEN_SQL;
import static lk.dexlanka.erp.payables.PayablesRules.PENDING_SQL;
import static lk.dexlanka.erp.payables.PayablesRules.READERS;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The V48 settlement read model (FINANCE, ADMIN, and PLANNER/WAREHOUSE read-only): keyset-paged supplier refunds
 * received and supplier write-offs with filters, their details and CSV exports, the SUPPLIER_WRITE_OFF policy, and the
 * candidates of a bulk remainder write-off.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class PayablesSettlementQuery {
    private static final String REFUND_COLUMNS = """
            SELECT r.*,s.name AS supplier,p.number AS payment_number,n.number AS debit_note_number,
                   cu.name AS created_by_name,ru.name AS reversed_by_name
            FROM supplier_refunds r
            JOIN partners s ON in_company(r.company_id) AND s.tenant_id=r.tenant_id AND s.id=r.supplier_id
            LEFT JOIN supplier_payments p ON p.tenant_id=r.tenant_id AND in_company(p.company_id) AND p.id=r.payment_id
            LEFT JOIN supplier_debit_notes n ON n.tenant_id=r.tenant_id AND in_company(n.company_id) AND n.id=r.debit_note_id
            LEFT JOIN users cu ON cu.id=r.created_by
            LEFT JOIN users ru ON ru.id=r.reversed_by
            """;

    private static final String WRITE_OFF_COLUMNS = """
            SELECT w.*,s.name AS supplier,si.number AS invoice_number,si.supplier_reference AS invoice_reference,
                   p.number AS payment_number,cu.name AS created_by_name,su.name AS submitted_by_name,
                   au.name AS approved_by_name,ru.name AS reversed_by_name
            FROM supplier_write_offs w
            JOIN partners s ON in_company(w.company_id) AND s.tenant_id=w.tenant_id AND s.id=w.supplier_id
            LEFT JOIN supplier_invoices si ON si.tenant_id=w.tenant_id AND in_company(si.company_id) AND si.id=w.invoice_id
            LEFT JOIN supplier_payments p ON p.tenant_id=w.tenant_id AND in_company(p.company_id) AND p.id=w.payment_id
            LEFT JOIN users cu ON cu.id=w.created_by
            LEFT JOIN users su ON su.id=w.submitted_by
            LEFT JOIN users au ON au.id=w.approved_by
            LEFT JOIN users ru ON ru.id=w.reversed_by
            """;

    private final Store s;
    private final ApprovalPolicyService policies;

    PayablesSettlementQuery(Store s, ApprovalPolicyService policies) {
        this.s = s;
        this.policies = policies;
    }

    // ------------------------------------------------------------------ refunds

    /** Refunds received, newest first. {@code status}: all, POSTED, REVERSED; {@code source}: all, ADVANCE, DEBIT_NOTE. */
    public Map<String, Object> refunds(
            Actor a, String status, String source, String supplierId, String q, int limit, String before) {
        a.allow(READERS);
        limit(limit);
        var rows = s.list(
                refundSql(status, source, true), refundArgs(a, status, source, supplierId, q, before, limit + 1, true));
        var out = pageOf(rows, limit);
        out.put("counts", s.one("""
                SELECT COUNT(*) FILTER (WHERE status='POSTED') AS posted,
                       COUNT(*) FILTER (WHERE status='REVERSED') AS reversed,
                       COALESCE(SUM(amount) FILTER (WHERE status='POSTED'),0) AS posted_amount
                FROM supplier_refunds WHERE tenant_id=? AND in_company(supplier_refunds.company_id)""", a.tenant()));
        return out;
    }

    /** One refund: header, the credit it refunded (with what is open on it now), journal entries and activity. */
    public Map<String, Object> refund(Actor a, String id) {
        a.allow(READERS);
        String t = a.tenant();
        var r = s.one(REFUND_COLUMNS + " WHERE r.tenant_id=? AND r.id=?", t, id);
        var source = r.get("source_type").equals("ADVANCE")
                ? s.one("""
                        SELECT p.id,p.number,p.payment_date AS date,p.amount,p.advance_amount AS credit,p.status,
                               p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                                  WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id),0) AS open_amount
                        FROM supplier_payments p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?""", t, r.get("payment_id"))
                : s.one("""
                        SELECT n.id,n.number,n.note_date AS date,n.total_amount AS amount,n.total_amount AS credit,n.kind AS status,
                               n.total_amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                                  WHERE x.tenant_id=n.tenant_id AND in_company(x.company_id) AND x.debit_note_id=n.id),0) AS open_amount
                        FROM supplier_debit_notes n WHERE n.tenant_id=? AND in_company(n.company_id) AND n.id=?""", t, r.get("debit_note_id"));
        var out = new LinkedHashMap<String, Object>();
        out.put("refund", r);
        out.put("source", source);
        out.put("entries", entries(t, str(r, "number")));
        out.put("activity", activity(t, str(r, "number")));
        return out;
    }

    public String refundsCsv(Actor a, String status, String source, String supplierId, String q) {
        a.allow(READERS);
        var rows = s.list(
                refundSql(status, source, false),
                refundArgs(a, status, source, supplierId, q, null, PayablesQuery.EXPORT_CAP, false));
        var out = new StringBuilder("﻿");
        out.append(
                "Number,Date,Supplier,Refund of,Source document,Method,Settlement account,Reference,Amount,Status,Reversal date,Reversal reason\r\n");
        for (var r : rows)
            out.append(String.join(
                            ",",
                            cell(r.get("number")),
                            cell(r.get("refund_date")),
                            cell(r.get("supplier")),
                            cell(r.get("source_type").equals("ADVANCE") ? "Advance" : "Debit note"),
                            cell(
                                    r.get("source_type").equals("ADVANCE")
                                            ? r.get("payment_number")
                                            : r.get("debit_note_number")),
                            cell(PayablesRules.label(str(r, "method"))),
                            cell(r.get("settlement_account")),
                            cell(r.get("reference")),
                            number(r.get("amount")),
                            cell(r.get("status")),
                            cell(r.get("reversal_date")),
                            cell(r.get("reversal_reason"))))
                    .append("\r\n");
        return out.toString();
    }

    private static String refundSql(String status, String source, boolean paged) {
        return REFUND_COLUMNS + """
                WHERE r.tenant_id=? AND (? = 'ALL' OR r.status=?) AND (? = 'ALL' OR r.source_type=?)
                  AND (?::text IS NULL OR r.supplier_id=?)
                  AND (?::text IS NULL OR r.number ILIKE ? OR r.reference ILIKE ? OR s.name ILIKE ? OR p.number ILIKE ?
                       OR n.number ILIKE ?)
                """ + (paged ? """
                  AND (?::text IS NULL OR (r.created_at,r.id) <
                       (SELECT c.created_at,c.id FROM supplier_refunds c WHERE c.tenant_id=r.tenant_id AND in_company(c.company_id) AND c.id=?))
                """ : "") + " ORDER BY r.created_at DESC,r.id DESC LIMIT ?";
    }

    private Object[] refundArgs(
            Actor a,
            String status,
            String source,
            String supplierId,
            String q,
            String before,
            int limit,
            boolean paged) {
        String st = filter(status, Set.of("ALL", "POSTED", "REVERSED"), "refund status");
        String src = filter(source, Set.of("ALL", "ADVANCE", "DEBIT_NOTE"), "refund source");
        String like = like(q);
        var args = new ArrayList<Object>(List.of(a.tenant(), st, st, src, src));
        args.add(blank(supplierId));
        args.add(blank(supplierId));
        for (int i = 0; i < 6; i++) args.add(like);
        if (paged) {
            args.add(blank(before));
            args.add(blank(before));
        }
        args.add(limit);
        return args.toArray();
    }

    // ------------------------------------------------------------------ write-offs

    /**
     * Write-offs, newest first. {@code status}: all, DRAFT, SUBMITTED, POSTED, REVERSED, CANCELLED, or mine (awaiting
     * the viewer's approval); {@code kind}: all, INVOICE, ADVANCE.
     */
    public Map<String, Object> writeOffs(
            Actor a, String status, String kind, String supplierId, String q, int limit, String before) {
        a.allow(READERS);
        limit(limit);
        boolean approver = mayApproveRole(a);
        var rows = s.list(
                writeOffSql(true), writeOffArgs(a, status, kind, supplierId, q, before, limit + 1, approver, true));
        var out = pageOf(rows, limit);
        out.put("counts", s.one("""
                SELECT COUNT(*) FILTER (WHERE status='DRAFT') AS draft,
                       COUNT(*) FILTER (WHERE status='SUBMITTED') AS submitted,
                       COUNT(*) FILTER (WHERE status='SUBMITTED' AND ? AND created_by<>? AND updated_by<>? AND submitted_by<>?) AS mine,
                       COALESCE(SUM(amount) FILTER (WHERE status='POSTED'),0) AS posted_amount
                FROM supplier_write_offs WHERE tenant_id=? AND in_company(supplier_write_offs.company_id)""", approver, a.id(), a.id(), a.id(), a.tenant()));
        return out;
    }

    /** One write-off: header, what it writes off (with its open amount now), entries, activity and approval rights. */
    public Map<String, Object> writeOff(Actor a, String id) {
        a.allow(READERS);
        String t = a.tenant();
        var w = s.one(WRITE_OFF_COLUMNS + " WHERE w.tenant_id=? AND w.id=?", t, id);
        var target = w.get("kind").equals("INVOICE")
                ? s.one(
                        "SELECT si.id,si.number,si.supplier_reference AS reference,si.invoice_date AS date,si.due_date,si.total_amount AS amount,"
                                + OPEN_SQL
                                + " AS open_amount FROM supplier_invoices si WHERE si.tenant_id=? AND in_company(si.company_id) AND si.id=?",
                        t,
                        w.get("invoice_id"))
                : s.one("""
                        SELECT p.id,p.number,p.reference,p.payment_date AS date,p.amount,p.advance_amount,
                               p.amount-COALESCE((SELECT SUM(x.amount) FROM payable_allocations x
                                  WHERE x.tenant_id=p.tenant_id AND in_company(x.company_id) AND x.payment_id=p.id),0) AS open_amount
                        FROM supplier_payments p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?""", t, w.get("payment_id"));
        var decision = policies.approverDecision(t, ApprovalPolicyService.SUPPLIER_WRITE_OFF, str(w, "created_by"));
        boolean mayApprove = w.get("status").equals("SUBMITTED")
                && decision.mayApprove(a)
                && !a.id().equals(w.get("submitted_by"))
                && !a.id().equals(w.get("updated_by"));
        var out = new LinkedHashMap<String, Object>();
        out.put("writeOff", w);
        out.put("target", target);
        out.put("entries", entries(t, str(w, "number")));
        out.put("activity", activity(t, str(w, "number")));
        out.put("mayApprove", mayApprove);
        out.put("approverRoles", decision.approverRoles());
        return out;
    }

    public String writeOffsCsv(Actor a, String status, String kind, String supplierId, String q) {
        a.allow(READERS);
        var rows = s.list(
                writeOffSql(false),
                writeOffArgs(a, status, kind, supplierId, q, null, PayablesQuery.EXPORT_CAP, mayApproveRole(a), false));
        var out = new StringBuilder("﻿");
        out.append(
                "Number,Date,Supplier,Kind,Document,Supplier reference,Amount,Reason,Status,Created by,Approved by,Reversal date\r\n");
        for (var w : rows)
            out.append(String.join(
                            ",",
                            cell(w.get("number")),
                            cell(w.get("write_off_date")),
                            cell(w.get("supplier")),
                            cell(w.get("kind").equals("INVOICE") ? "Invoice remainder" : "Advance"),
                            cell(w.get("kind").equals("INVOICE") ? w.get("invoice_number") : w.get("payment_number")),
                            cell(w.get("invoice_reference")),
                            number(w.get("amount")),
                            cell(w.get("reason")),
                            cell(w.get("status")),
                            cell(w.get("created_by_name")),
                            cell(w.get("approved_by_name")),
                            cell(w.get("reversal_date"))))
                    .append("\r\n");
        return out.toString();
    }

    private static String writeOffSql(boolean paged) {
        return WRITE_OFF_COLUMNS + """
                WHERE w.tenant_id=? AND (? = 'ALL' OR w.status=? OR (? = 'MINE' AND w.status='SUBMITTED' AND ?
                       AND w.created_by<>? AND w.updated_by<>? AND w.submitted_by<>?))
                  AND (? = 'ALL' OR w.kind=?)
                  AND (?::text IS NULL OR w.supplier_id=?)
                  AND (?::text IS NULL OR w.number ILIKE ? OR w.reason ILIKE ? OR s.name ILIKE ? OR si.number ILIKE ?
                       OR si.supplier_reference ILIKE ? OR p.number ILIKE ?)
                """ + (paged ? """
                  AND (?::text IS NULL OR (w.created_at,w.id) <
                       (SELECT c.created_at,c.id FROM supplier_write_offs c WHERE c.tenant_id=w.tenant_id AND in_company(c.company_id) AND c.id=?))
                """ : "") + " ORDER BY w.created_at DESC,w.id DESC LIMIT ?";
    }

    private Object[] writeOffArgs(
            Actor a,
            String status,
            String kind,
            String supplierId,
            String q,
            String before,
            int limit,
            boolean approver,
            boolean paged) {
        String st = filter(
                status,
                Set.of("ALL", "DRAFT", "SUBMITTED", "POSTED", "REVERSED", "CANCELLED", "MINE"),
                "write-off status");
        String k = filter(kind, Set.of("ALL", "INVOICE", "ADVANCE"), "write-off kind");
        String like = like(q);
        var args = new ArrayList<Object>(List.of(a.tenant(), st, st, st, approver, a.id(), a.id(), a.id(), k, k));
        args.add(blank(supplierId));
        args.add(blank(supplierId));
        for (int i = 0; i < 7; i++) args.add(like);
        if (paged) {
            args.add(blank(before));
            args.add(blank(before));
        }
        args.add(limit);
        return args.toArray();
    }

    /** The SUPPLIER_WRITE_OFF approval policy (the Payables page shows it; administrators change it). */
    public Map<String, Object> policy(Actor a) {
        a.allow(READERS);
        return policies.policy(a.tenant(), ApprovalPolicyService.SUPPLIER_WRITE_OFF)
                .toMap();
    }

    /**
     * Candidates of a bulk remainder write-off: part-paid invoices with an open remainder of at most {@code maxAmount},
     * not planned on a draft or submitted payment and without a write-off in progress, oldest due first.
     */
    public Map<String, Object> remainders(Actor a, BigDecimal maxAmount, String supplierId) {
        a.allow(READERS);
        require(maxAmount != null && maxAmount.signum() > 0, "Enter a limit above zero");
        var rows = s.list(
                """
                SELECT * FROM (
                  SELECT si.id,si.number,si.supplier_id,p.name AS supplier,si.supplier_reference,si.invoice_date,si.due_date,
                         si.total_amount,""" + OPEN_SQL + " AS open_amount,(" + PENDING_SQL + """
                        ) AS pending_amount
                  FROM supplier_invoices si JOIN partners p ON p.tenant_id=si.tenant_id AND p.id=si.supplier_id
                  WHERE si.tenant_id=? AND in_company(si.company_id) AND (?::text IS NULL OR si.supplier_id=?)
                    AND NOT EXISTS (SELECT 1 FROM supplier_write_offs w WHERE w.tenant_id=si.tenant_id AND in_company(w.company_id) AND w.invoice_id=si.id
                                    AND w.status IN ('DRAFT','SUBMITTED'))) x
                WHERE x.open_amount>0 AND x.open_amount<x.total_amount AND x.open_amount<=? AND x.pending_amount=0
                ORDER BY x.due_date,x.number
                LIMIT 200""",
                (Object) null,
                a.tenant(),
                blank(supplierId),
                blank(supplierId),
                maxAmount);
        var policy = policies.policy(a.tenant(), ApprovalPolicyService.SUPPLIER_WRITE_OFF);
        BigDecimal total = rows.stream().map(r -> dec(r.get("open_amount"))).reduce(BigDecimal.ZERO, BigDecimal::add);
        long needApproval = rows.stream()
                .filter(r -> policy.approvalRequired()
                        && (policy.amountThreshold() == null
                                || dec(r.get("open_amount")).compareTo(policy.amountThreshold()) > 0))
                .count();
        var out = new LinkedHashMap<String, Object>();
        out.put("maxAmount", maxAmount);
        out.put("items", rows);
        out.put("total", total);
        out.put("needApproval", needApproval);
        return out;
    }

    // ------------------------------------------------------------------ helpers

    boolean mayApproveRole(Actor a) {
        return policies.approverDecision(a.tenant(), ApprovalPolicyService.SUPPLIER_WRITE_OFF, null)
                .roleMayApprove(a);
    }

    private List<Map<String, Object>> entries(String t, String reference) {
        return s.list("""
                SELECT e.id,e.reference,e.description,e.posting_date,e.created_at,
                       (SELECT COALESCE(SUM(l.debit),0) FROM journal_lines l WHERE l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id) AS amount,
                       (SELECT string_agg(l.account || CASE WHEN l.debit>0 THEN ' Dr ' || round(l.debit,2) ELSE ' Cr ' || round(l.credit,2) END, ' · ' ORDER BY l.debit DESC,l.account)
                        FROM journal_lines l WHERE l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id) AS lines
                FROM journal_entries e WHERE e.tenant_id=? AND in_company(e.company_id) AND e.reference=? ORDER BY e.created_at,e.id""", t, reference);
    }

    private List<Map<String, Object>> activity(String t, String reference) {
        return s.list(
                "SELECT id,tenant_id,actor,action,reference,detail,created_at FROM audit_events WHERE tenant_id=? AND in_company(audit_events.company_id) AND reference=? ORDER BY created_at,id LIMIT 100",
                t,
                reference);
    }

    private static String filter(String value, Set<String> allowed, String what) {
        String v = value == null || value.isBlank() ? "ALL" : value.strip().toUpperCase(Locale.ROOT);
        require(allowed.contains(v), "Unknown " + what + " filter");
        return v;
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

    private static String cell(Object value) {
        return PayablesQuery.cell(value);
    }

    private static String number(Object value) {
        if (value == null) return "";
        return new BigDecimal(value.toString())
                .setScale(2, RoundingMode.HALF_UP)
                .toPlainString();
    }
}
