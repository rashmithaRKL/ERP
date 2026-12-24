package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.receivables.ReceivablesRules.FINANCE;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.admin.ApprovalPolicyService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The V46 settlement read model (FINANCE and ADMIN only): keyset-paged customer refunds and invoice write-offs with
 * status tabs, filters and CSV exports, their details (with {@code mayApprove} for write-offs awaiting approval), the
 * candidates of a small-balance write-off and the CUSTOMER_WRITE_OFF policy.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class SettlementQuery {
    static final List<String> REFUND_TABS = List.of("all", "posted", "reversed");
    static final List<String> WRITE_OFF_TABS =
            List.of("all", "mine", "draft", "submitted", "posted", "reversed", "cancelled");
    /** Most rows of one CSV export. */
    static final int EXPORT_LIMIT = 10_000;

    private static final String REFUND_COLUMNS = """
            SELECT f.id,f.number,f.status,f.customer_id,p.name AS customer,f.receipt_id,r.number AS receipt_number,
                   f.refund_date::text AS refund_date,f.amount,f.method,f.settlement_account,f.reference,f.notes,
                   f.reversed_on::text AS reversed_on,f.reversal_reason,f.created_at,u.name AS created_by_name
            FROM customer_refunds f
            JOIN partners p ON in_company(f.company_id) AND p.tenant_id=f.tenant_id AND p.id=f.customer_id
            JOIN customer_receipts r ON r.tenant_id=f.tenant_id AND in_company(r.company_id) AND r.id=f.receipt_id
            LEFT JOIN users u ON u.id=f.created_by
            """;

    private static final String WRITE_OFF_COLUMNS = """
            SELECT w.id,w.number,w.status,w.kind,w.batch_id,w.customer_id,p.name AS customer,w.invoice_id,
                   i.number AS invoice_number,i.status AS invoice_status,i.open_amount AS invoice_open_amount,
                   i.due_date::text AS due_date,w.write_off_date::text AS write_off_date,w.amount,w.reason,
                   w.approval_required,w.submitted_at,w.posted_at,w.reversed_on::text AS reversed_on,w.reversal_reason,
                   w.created_at,w.created_by,cu.name AS created_by_name,su.name AS submitted_by_name,
                   au.name AS approved_by_name
            FROM customer_write_offs w
            JOIN partners p ON in_company(w.company_id) AND p.tenant_id=w.tenant_id AND p.id=w.customer_id
            JOIN customer_invoices i ON i.tenant_id=w.tenant_id AND in_company(i.company_id) AND i.id=w.invoice_id
            LEFT JOIN users cu ON cu.id=w.created_by
            LEFT JOIN users su ON su.id=w.submitted_by
            LEFT JOIN users au ON au.id=w.approved_by
            """;

    private final Store s;
    private final ApprovalPolicyService policies;
    private final WriteOffService writeOffs;

    SettlementQuery(Store s, ApprovalPolicyService policies, WriteOffService writeOffs) {
        this.s = s;
        this.policies = policies;
        this.writeOffs = writeOffs;
    }

    // ------------------------------------------------------------------ refunds

    /** One page of refunds, newest first ({@code status}: all, posted, reversed); {@code q} matches number/reference. */
    public Map<String, Object> refunds(
            Actor a, String status, String customerId, String receiptId, String q, int limit, String before) {
        a.allow(FINANCE);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        var where = refundWhere(a, customerId, receiptId, q);
        var counts = s.one("""
                SELECT COUNT(*) AS all,COUNT(*) FILTER (WHERE f.status='POSTED') AS posted,
                       COUNT(*) FILTER (WHERE f.status='REVERSED') AS reversed,
                       COALESCE(SUM(f.amount) FILTER (WHERE f.status='POSTED'),0) AS posted_amount
                FROM customer_refunds f
                JOIN partners p ON in_company(f.company_id) AND p.tenant_id=f.tenant_id AND p.id=f.customer_id
                JOIN customer_receipts r ON r.tenant_id=f.tenant_id AND in_company(r.company_id) AND r.id=f.receipt_id
                """ + where.sql, where.args.toArray());
        refundTab(where, status);
        cursor(where, before, "customer_refunds", "f");
        where.args.add(limit + 1);
        var rows = s.list(
                REFUND_COLUMNS + where.sql + " ORDER BY f.created_at DESC,f.id DESC LIMIT ?", where.args.toArray());
        return page(rows, limit, counts);
    }

    public Map<String, Object> refund(Actor a, String id) {
        a.allow(FINANCE);
        String t = a.tenant();
        var f = s.one("""
                SELECT f.*,f.refund_date::text AS refund_date,f.reversed_on::text AS reversed_on,p.name AS customer,
                       r.number AS receipt_number,r.receipt_date::text AS receipt_date,r.amount AS receipt_amount,
                       r.status AS receipt_status,r.unallocated_amount AS receipt_advance_left,
                       g.name AS settlement_account_name,u.name AS created_by_name,v.name AS reversed_by_name
                FROM customer_refunds f
                JOIN partners p ON p.tenant_id=f.tenant_id AND p.id=f.customer_id
                JOIN customer_receipts r ON r.tenant_id=f.tenant_id AND in_company(r.company_id) AND r.id=f.receipt_id
                LEFT JOIN gl_accounts g ON g.tenant_id=f.tenant_id AND g.code=f.settlement_account
                LEFT JOIN users u ON u.id=f.created_by
                LEFT JOIN users v ON v.id=f.reversed_by
                WHERE f.tenant_id=? AND in_company(f.company_id) AND f.id=?""", t, id);
        var out = new LinkedHashMap<String, Object>();
        out.put("refund", f);
        var journal = new ArrayList<Map<String, Object>>(entryLines(a, str(f, "entry_id")));
        journal.addAll(entryLines(a, (String) f.get("reversal_entry_id")));
        out.put("journal", journal);
        out.put("activity", activity(a, str(f, "number")));
        return out;
    }

    public String refundsCsv(Actor a, String status, String customerId, String receiptId, String q) {
        a.allow(FINANCE);
        var where = refundWhere(a, customerId, receiptId, q);
        refundTab(where, status);
        where.args.add(EXPORT_LIMIT);
        var rows = s.list(
                REFUND_COLUMNS + where.sql + " ORDER BY f.refund_date DESC,f.created_at DESC,f.id DESC LIMIT ?",
                where.args.toArray());
        var out = new StringBuilder("﻿");
        out.append(
                "Refund,Date,Customer,Receipt,Method,Settlement account,Reference,Amount,Status,Reversed on,Reversal reason\r\n");
        for (var r : rows)
            out.append(String.join(
                            ",",
                            cell(r.get("number")),
                            cell(r.get("refund_date")),
                            cell(r.get("customer")),
                            cell(r.get("receipt_number")),
                            cell(r.get("method")),
                            cell(r.get("settlement_account")),
                            cell(r.get("reference")),
                            number(r.get("amount")),
                            cell(r.get("status")),
                            cell(r.get("reversed_on")),
                            cell(r.get("reversal_reason"))))
                    .append("\r\n");
        return out.toString();
    }

    // ------------------------------------------------------------------ write-offs

    /**
     * One page of write-offs, newest first. {@code status}: a tab of {@link #WRITE_OFF_TABS} ({@code mine} = awaiting
     * the viewer's approval). {@code q} matches the number, invoice number, customer and reason.
     */
    public Map<String, Object> writeOffs(
            Actor a, String status, String customerId, String invoiceId, String q, int limit, String before) {
        a.allow(FINANCE);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        boolean approver = approver(a);
        var where = writeOffWhere(a, customerId, invoiceId, q);
        var head = new ArrayList<Object>(List.of(approver, a.id(), a.id(), a.id()));
        head.addAll(where.args);
        var counts = s.one("""
                SELECT COUNT(*) AS all,
                       COUNT(*) FILTER (WHERE w.status='SUBMITTED' AND ? AND w.created_by<>? AND w.updated_by<>?
                                          AND w.submitted_by<>?) AS mine,
                       COUNT(*) FILTER (WHERE w.status='DRAFT') AS draft,
                       COUNT(*) FILTER (WHERE w.status='SUBMITTED') AS submitted,
                       COUNT(*) FILTER (WHERE w.status='POSTED') AS posted,
                       COUNT(*) FILTER (WHERE w.status='REVERSED') AS reversed,
                       COUNT(*) FILTER (WHERE w.status='CANCELLED') AS cancelled,
                       COALESCE(SUM(w.amount) FILTER (WHERE w.status='SUBMITTED'),0) AS submitted_amount,
                       COALESCE(SUM(w.amount) FILTER (WHERE w.status='POSTED'),0) AS posted_amount
                FROM customer_write_offs w
                JOIN partners p ON in_company(w.company_id) AND p.tenant_id=w.tenant_id AND p.id=w.customer_id
                JOIN customer_invoices i ON i.tenant_id=w.tenant_id AND in_company(i.company_id) AND i.id=w.invoice_id
                """ + where.sql, head.toArray());
        writeOffTab(a, where, status, approver);
        cursor(where, before, "customer_write_offs", "w");
        where.args.add(limit + 1);
        var rows = s.list(
                WRITE_OFF_COLUMNS + where.sql + " ORDER BY w.created_at DESC,w.id DESC LIMIT ?", where.args.toArray());
        return page(rows, limit, counts);
    }

    public Map<String, Object> writeOff(Actor a, String id) {
        a.allow(FINANCE);
        String t = a.tenant();
        var w = s.one("""
                SELECT w.*,w.write_off_date::text AS write_off_date,w.reversed_on::text AS reversed_on,p.name AS customer,
                       i.number AS invoice_number,i.status AS invoice_status,i.invoice_date::text AS invoice_date,
                       i.due_date::text AS due_date,i.gross_amount AS invoice_gross_amount,
                       i.tax_amount AS invoice_tax_amount,i.paid_amount AS invoice_paid_amount,
                       i.credited_amount AS invoice_credited_amount,i.written_off_amount AS invoice_written_off_amount,
                       i.open_amount AS invoice_open_amount,
                       cu.name AS created_by_name,uu.name AS updated_by_name,su.name AS submitted_by_name,
                       au.name AS approved_by_name,ru.name AS returned_by_name,xu.name AS cancelled_by_name,
                       vu.name AS reversed_by_name
                FROM customer_write_offs w
                JOIN partners p ON p.tenant_id=w.tenant_id AND p.id=w.customer_id
                JOIN customer_invoices i ON i.tenant_id=w.tenant_id AND in_company(i.company_id) AND i.id=w.invoice_id
                LEFT JOIN users cu ON cu.id=w.created_by
                LEFT JOIN users uu ON uu.id=w.updated_by
                LEFT JOIN users su ON su.id=w.submitted_by
                LEFT JOIN users au ON au.id=w.approved_by
                LEFT JOIN users ru ON ru.id=w.returned_by
                LEFT JOIN users xu ON xu.id=w.cancelled_by
                LEFT JOIN users vu ON vu.id=w.reversed_by
                WHERE w.tenant_id=? AND in_company(w.company_id) AND w.id=?""", t, id);
        var decision = policies.approverDecision(t, WriteOffService.DOCUMENT, str(w, "created_by"));
        boolean mayApprove = str(w, "status").equals("SUBMITTED")
                && decision.mayApprove(a)
                && !a.id().equals(w.get("submitted_by"))
                && !a.id().equals(w.get("updated_by"));
        var out = new LinkedHashMap<String, Object>();
        out.put("writeOff", w);
        out.put("mayApprove", mayApprove);
        out.put("policy", policies.policy(t, WriteOffService.DOCUMENT).toMap());
        var journal = new ArrayList<Map<String, Object>>(entryLines(a, (String) w.get("entry_id")));
        journal.addAll(entryLines(a, (String) w.get("reversal_entry_id")));
        out.put("journal", journal);
        out.put("others", s.list("""
                        SELECT w.id,w.number,w.status,w.amount,w.write_off_date::text AS write_off_date
                        FROM customer_write_offs w
                        WHERE w.tenant_id=? AND in_company(w.company_id) AND w.invoice_id=? AND w.id<>? AND w.status<>'CANCELLED'
                        ORDER BY w.created_at,w.id""", t, w.get("invoice_id"), id));
        out.put("activity", activity(a, str(w, "number")));
        return out;
    }

    public String writeOffsCsv(Actor a, String status, String customerId, String invoiceId, String q) {
        a.allow(FINANCE);
        boolean approver = approver(a);
        var where = writeOffWhere(a, customerId, invoiceId, q);
        writeOffTab(a, where, status, approver);
        where.args.add(EXPORT_LIMIT);
        var rows = s.list(
                WRITE_OFF_COLUMNS + where.sql + " ORDER BY w.write_off_date DESC,w.created_at DESC,w.id DESC LIMIT ?",
                where.args.toArray());
        var out = new StringBuilder("﻿");
        out.append(
                "Write-off,Date,Customer,Invoice,Kind,Amount,Status,Reason,Created by,Approved by,Reversed on,Reversal reason\r\n");
        for (var r : rows)
            out.append(String.join(
                            ",",
                            cell(r.get("number")),
                            cell(r.get("write_off_date")),
                            cell(r.get("customer")),
                            cell(r.get("invoice_number")),
                            cell(r.get("kind")),
                            number(r.get("amount")),
                            cell(r.get("status")),
                            cell(r.get("reason")),
                            cell(r.get("created_by_name")),
                            cell(r.get("approved_by_name")),
                            cell(r.get("reversed_on")),
                            cell(r.get("reversal_reason"))))
                    .append("\r\n");
        return out.toString();
    }

    /**
     * The invoices a small-balance write-off of at most {@code maxAmount} on {@code date} (default today) would settle,
     * oldest due first, each with the amount and whether the policy posts it on submit or sends it for approval.
     */
    public Map<String, Object> smallBalances(Actor a, String maxAmount, String customerId, String date) {
        a.allow(FINANCE);
        BigDecimal max;
        try {
            max = new BigDecimal(maxAmount == null ? "" : maxAmount.strip());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter the largest open amount to write off");
        }
        require(
                max.signum() > 0 && max.compareTo(new BigDecimal(SettlementCommands.SMALL_BALANCE_CEILING)) <= 0,
                "Choose a limit above zero and at most Rs. "
                        + String.format(
                                Locale.ROOT, "%,.2f", new BigDecimal(SettlementCommands.SMALL_BALANCE_CEILING)));
        LocalDate d = ReceivablesRules.optionalDate(date, "write-off date");
        if (d == null) d = Store.today();
        String customer = ReceivablesRules.blankToNull(customerId);
        var rows = writeOffs.candidates(a, max, customer, d);
        boolean more = rows.size() > SettlementCommands.MAX_SMALL_BALANCES;
        var items = new ArrayList<Map<String, Object>>();
        BigDecimal total = BigDecimal.ZERO;
        int approval = 0;
        for (var r : more ? rows.subList(0, SettlementCommands.MAX_SMALL_BALANCES) : rows) {
            BigDecimal amount = dec(r.get("open_amount")).subtract(dec(r.get("pending")));
            boolean required = policies.evaluate(a.tenant(), WriteOffService.DOCUMENT, amount, a.id())
                    .approvalRequired();
            if (required) approval++;
            total = total.add(amount);
            var item = new LinkedHashMap<String, Object>();
            item.put("id", r.get("id"));
            item.put("number", r.get("number"));
            item.put("customer_id", r.get("customer_id"));
            item.put("customer", r.get("customer"));
            item.put("invoice_date", String.valueOf(r.get("invoice_date")));
            item.put("due_date", String.valueOf(r.get("due_date")));
            item.put("status", r.get("status"));
            item.put("gross_amount", r.get("gross_amount"));
            item.put("open_amount", r.get("open_amount"));
            item.put("pending", r.get("pending"));
            item.put("amount", amount);
            item.put("approval_required", required);
            items.add(item);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("maxAmount", max);
        out.put("date", d.toString());
        out.put("items", items);
        out.put("count", items.size());
        out.put("total", total);
        out.put("approvalRequired", approval);
        out.put("more", more);
        out.put("policy", policies.policy(a.tenant(), WriteOffService.DOCUMENT).toMap());
        return out;
    }

    /** The CUSTOMER_WRITE_OFF approval policy (administrators change it through the administration command). */
    public Map<String, Object> policy(Actor a) {
        a.allow(FINANCE);
        return policies.policy(a.tenant(), WriteOffService.DOCUMENT).toMap();
    }

    // ------------------------------------------------------------------ helpers

    /** A growing WHERE clause and its arguments. */
    private static final class Where {
        String sql;
        final List<Object> args = new ArrayList<>();

        Where(String sql) {
            this.sql = sql;
        }

        void and(String clause, Object... values) {
            sql += " AND " + clause;
            args.addAll(List.of(values));
        }
    }

    private Where refundWhere(Actor a, String customerId, String receiptId, String q) {
        var w = new Where("WHERE f.tenant_id=?");
        w.args.add(a.tenant());
        String customer = ReceivablesRules.blankToNull(customerId);
        if (customer != null) w.and("f.customer_id=?", customer);
        String receipt = ReceivablesRules.blankToNull(receiptId);
        if (receipt != null) w.and("f.receipt_id=?", receipt);
        String like = ReceivablesQuery.like(q);
        if (like != null)
            w.and(
                    "(p.name ILIKE ? OR f.number ILIKE ? OR f.reference ILIKE ? OR r.number ILIKE ?)",
                    like,
                    like,
                    like,
                    like);
        return w;
    }

    private static void refundTab(Where where, String status) {
        switch (tab(status, REFUND_TABS, "refund")) {
            case "posted" -> where.and("f.status='POSTED'");
            case "reversed" -> where.and("f.status='REVERSED'");
            default -> {}
        }
    }

    private Where writeOffWhere(Actor a, String customerId, String invoiceId, String q) {
        var w = new Where("WHERE w.tenant_id=?");
        w.args.add(a.tenant());
        String customer = ReceivablesRules.blankToNull(customerId);
        if (customer != null) w.and("w.customer_id=?", customer);
        String invoice = ReceivablesRules.blankToNull(invoiceId);
        if (invoice != null) w.and("w.invoice_id=?", invoice);
        String like = ReceivablesQuery.like(q);
        if (like != null)
            w.and(
                    "(p.name ILIKE ? OR w.number ILIKE ? OR i.number ILIKE ? OR w.reason ILIKE ?)",
                    like,
                    like,
                    like,
                    like);
        return w;
    }

    private static void writeOffTab(Actor a, Where where, String status, boolean approver) {
        switch (tab(status, WRITE_OFF_TABS, "write-off")) {
            case "mine" ->
                where.and(
                        "w.status='SUBMITTED' AND ? AND w.created_by<>? AND w.updated_by<>? AND w.submitted_by<>?",
                        approver,
                        a.id(),
                        a.id(),
                        a.id());
            case "all" -> {}
            default ->
                where.and("w.status=?", tab(status, WRITE_OFF_TABS, "write-off").toUpperCase(Locale.ROOT));
        }
    }

    /** True when the viewer's role may approve write-offs under the current policy (independence checked per row). */
    private boolean approver(Actor a) {
        return policies.approverDecision(a.tenant(), WriteOffService.DOCUMENT, null)
                .roleMayApprove(a);
    }

    private static String tab(String value, List<String> tabs, String what) {
        String tab = value == null || value.isBlank() ? "all" : value.strip().toLowerCase(Locale.ROOT);
        require(tabs.contains(tab), "Unknown " + what + " status filter");
        return tab;
    }

    private static void cursor(Where where, String before, String table, String alias) {
        String cursor = ReceivablesRules.blankToNull(before);
        if (cursor == null) return;
        where.and(
                "(" + alias + ".created_at," + alias + ".id) < (SELECT x.created_at,x.id FROM " + table
                        + " x WHERE x.tenant_id=" + alias + ".tenant_id AND x.id=?)",
                cursor);
    }

    private static Map<String, Object> page(List<Map<String, Object>> rows, int limit, Map<String, Object> counts) {
        var more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        out.put("counts", counts);
        return out;
    }

    private List<Map<String, Object>> activity(Actor a, String reference) {
        return s.list(
                "SELECT e.id,e.tenant_id,e.actor,e.action,e.reference,e.detail,e.created_at FROM audit_events e WHERE e.tenant_id=? AND in_company(e.company_id) AND e.reference=? ORDER BY e.created_at,e.id LIMIT 200",
                a.tenant(),
                reference);
    }

    /** The lines of one posted journal entry with its header (empty when {@code entryId} is null). */
    private List<Map<String, Object>> entryLines(Actor a, String entryId) {
        if (entryId == null) return List.of();
        return s.list("""
                SELECT e.id AS entry_id,e.reference,e.description,e.posting_date::text AS posting_date,l.account,
                       g.name AS account_name,l.debit,l.credit
                FROM journal_entries e
                JOIN journal_lines l ON l.tenant_id=e.tenant_id AND in_company(l.company_id) AND l.entry_id=e.id
                LEFT JOIN gl_accounts g ON g.tenant_id=l.tenant_id AND g.code=l.account
                WHERE e.tenant_id=? AND in_company(e.company_id) AND e.id=?
                ORDER BY l.debit DESC,l.account""", a.tenant(), entryId);
    }

    private static String cell(Object value) {
        String raw = value == null ? "" : value.toString();
        if (!raw.isEmpty() && "=+-@\t\r".indexOf(raw.charAt(0)) >= 0) raw = "'" + raw;
        return "\"" + raw.replace("\"", "\"\"") + "\"";
    }

    private static String number(Object value) {
        return value == null ? "" : dec(value).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
