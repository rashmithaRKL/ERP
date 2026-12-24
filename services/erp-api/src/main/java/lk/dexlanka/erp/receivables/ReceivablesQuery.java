package lk.dexlanka.erp.receivables;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.receivables.ReceivablesRules.FINANCE;
import static lk.dexlanka.erp.receivables.ReceivablesRules.SALES;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The receivables read model (V26; FINANCE, SALES and ADMIN): keyset-paged invoices, credit notes and receipts with
 * status tabs and filters, their details, the delivered-but-not-invoiced lines a new invoice can pick, and a customer's
 * open items for receipt allocation.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class ReceivablesQuery {
    static final List<String> INVOICE_TABS = List.of("all", "draft", "open", "overdue", "paid", "cancelled");
    static final List<String> CREDIT_TABS = List.of("all", "allowance", "return");
    static final List<String> RECEIPT_TABS = List.of("all", "unallocated", "posted", "reversed");

    private final Store s;
    private final InvoiceService invoices;

    ReceivablesQuery(Store s, InvoiceService invoices) {
        this.s = s;
        this.invoices = invoices;
    }

    // ------------------------------------------------------------------ invoices

    /**
     * One page of invoices, newest first. {@code status}: a tab of {@link #INVOICE_TABS} ({@code open} = posted or
     * partly paid; {@code overdue} = open and past due today; {@code paid} = paid or fully credited). {@code q} matches
     * the number, customer and customer reference; {@code from}/{@code to} the invoice date.
     */
    public Map<String, Object> invoices(
            Actor a, String status, String customerId, String q, String from, String to, int limit, String before) {
        a.allow(FINANCE, SALES);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String tab = tab(status, INVOICE_TABS, "invoice");
        var today = Store.today();
        var where = new StringBuilder("WHERE i.tenant_id=?");
        var args = new ArrayList<Object>(List.of(a.tenant()));
        filters(where, args, customerId, q, "i.customer_id", "i.number", "i.customer_reference");
        var fromDate = ReceivablesRules.optionalDate(from, "from date");
        var toDate = ReceivablesRules.optionalDate(to, "to date");
        if (fromDate != null) {
            where.append(" AND i.invoice_date>=?");
            args.add(fromDate);
        }
        if (toDate != null) {
            where.append(" AND i.invoice_date<=?");
            args.add(toDate);
        }
        var counts = s.one("""
                SELECT COUNT(*) AS all,
                       COUNT(*) FILTER (WHERE i.status='DRAFT') AS draft,
                       COUNT(*) FILTER (WHERE i.status IN ('POSTED','PARTLY_PAID')) AS open,
                       COUNT(*) FILTER (WHERE i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0 AND i.due_date<?) AS overdue,
                       COUNT(*) FILTER (WHERE i.status IN ('PAID','CREDITED')) AS paid,
                       COUNT(*) FILTER (WHERE i.status='CANCELLED') AS cancelled,
                       COALESCE(SUM(i.open_amount) FILTER (WHERE i.status IN ('POSTED','PARTLY_PAID')),0) AS open_amount,
                       COALESCE(SUM(i.open_amount) FILTER (WHERE i.status IN ('POSTED','PARTLY_PAID') AND i.due_date<?),0) AS overdue_amount
                FROM customer_invoices i JOIN partners p ON in_company(i.company_id) AND p.tenant_id=i.tenant_id AND p.id=i.customer_id
                """ + where, concat(List.of(today, today), args));
        switch (tab) {
            case "draft" -> where.append(" AND i.status='DRAFT'");
            case "open" -> where.append(" AND i.status IN ('POSTED','PARTLY_PAID')");
            case "overdue" -> {
                where.append(" AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0 AND i.due_date<?");
                args.add(today);
            }
            case "paid" -> where.append(" AND i.status IN ('PAID','CREDITED')");
            case "cancelled" -> where.append(" AND i.status='CANCELLED'");
            default -> {}
        }
        cursor(where, args, before, "customer_invoices", "i");
        args.add(limit + 1);
        var rows = s.list(
                """
                SELECT i.id,i.number,i.status,i.customer_id,p.name AS customer,i.customer_reference,
                       i.invoice_date::text AS invoice_date,i.due_date::text AS due_date,i.net_amount,i.tax_amount,
                       i.gross_amount,i.credited_amount,i.paid_amount,i.open_amount,i.line_count,i.created_at,i.posted_at,
                       CASE WHEN i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0 AND i.due_date<?
                            THEN ?::date-i.due_date ELSE 0 END AS days_overdue
                FROM customer_invoices i JOIN partners p ON in_company(i.company_id) AND p.tenant_id=i.tenant_id AND p.id=i.customer_id
                """ + where + " ORDER BY i.created_at DESC,i.id DESC LIMIT ?", concat(List.of(today, today), args));
        return page(rows, limit, counts);
    }

    /**
     * One invoice: header, lines, tax per code and component (recorded tax once posted; a live preview while a
     * draft), credit notes, allocations, returns that can still be credited, its journal entry and activity.
     */
    public Map<String, Object> invoice(Actor a, String id) {
        a.allow(FINANCE, SALES);
        String t = a.tenant();
        var today = Store.today();
        var inv = s.one("""
                SELECT i.*,i.invoice_date::text AS invoice_date,i.due_date::text AS due_date,p.name AS customer,
                       p.email AS customer_email,p.billing_address,p.tax_id AS customer_tax_id,p.payment_days,
                       p.credit_limit,p.active AS customer_active,
                       cu.name AS created_by_name,uu.name AS updated_by_name,pu.name AS posted_by_name,
                       xu.name AS cancelled_by_name,
                       CASE WHEN i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0 AND i.due_date<?
                            THEN ?::date-i.due_date ELSE 0 END AS days_overdue
                FROM customer_invoices i
                JOIN partners p ON p.tenant_id=i.tenant_id AND p.id=i.customer_id
                LEFT JOIN users cu ON cu.id=i.created_by
                LEFT JOIN users uu ON uu.id=i.updated_by
                LEFT JOIN users pu ON pu.id=i.posted_by
                LEFT JOIN users xu ON xu.id=i.cancelled_by
                WHERE i.tenant_id=? AND in_company(i.company_id) AND i.id=?""", today, today, t, id);
        var lines = s.list("""
                SELECT l.id,l.line_no,l.kind,l.delivery_id,l.sales_order_id,l.sales_order_line_id,l.item_id,l.description,
                       l.quantity,l.unit,l.factor,l.unit_price,l.discount_pct,l.amount,l.net_amount,l.tax_amount,
                       l.gross_amount,l.tax_code_id,l.applied_tax_code_id,l.income_account,l.delivered_net,
                       d.reference AS delivery_reference,(d.created_at AT TIME ZONE 'Asia/Colombo')::date::text AS delivered_on,
                       so.number AS sales_order_number,sol.line_no AS order_line_no,it.sku,it.name AS product,it.uom,
                       tc.code AS tax_code,tc.name AS tax_code_name,ga.name AS income_account_name,
                       COALESCE((SELECT SUM(c.net_amount) FROM customer_credit_note_lines c
                                 WHERE c.tenant_id=l.tenant_id AND in_company(c.company_id) AND c.invoice_line_id=l.id),0) AS credited_net
                FROM customer_invoice_lines l
                LEFT JOIN deliveries d ON d.tenant_id=l.tenant_id AND in_company(d.company_id) AND d.id=l.delivery_id
                LEFT JOIN sales_orders so ON so.tenant_id=l.tenant_id AND in_company(so.company_id) AND so.id=l.sales_order_id
                LEFT JOIN sales_order_lines sol ON sol.tenant_id=l.tenant_id AND in_company(sol.company_id) AND sol.id=l.sales_order_line_id
                LEFT JOIN items it ON it.tenant_id=l.tenant_id AND it.id=l.item_id
                LEFT JOIN tax_codes tc ON tc.tenant_id=l.tenant_id AND tc.id=l.applied_tax_code_id
                LEFT JOIN gl_accounts ga ON ga.tenant_id=l.tenant_id AND ga.code=l.income_account
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.invoice_id=?
                ORDER BY l.line_no""", t, id);
        // Posted (V100): the customer, items and tax codes as they were when the invoice posted.
        var snapshot = DocumentSnapshots.find(s, t, DocumentSnapshots.CUSTOMER_INVOICE, id);
        DocumentSnapshots.overlay(
                inv,
                snapshot,
                Map.of(
                        "customer", "party_name",
                        "customer_email", "party_email",
                        "billing_address", "billing_address",
                        "customer_tax_id", "tax_id"));
        DocumentSnapshots.overlayLines(
                lines,
                snapshot,
                Map.of(
                        "sku", "sku",
                        "product", "item_name",
                        "tax_code", "tax_code",
                        "tax_code_name", "tax_code_name",
                        "tax_rate", "tax_rate"),
                List.of("tax_rate"));
        var out = new LinkedHashMap<String, Object>();
        out.put("invoice", inv);
        out.put("lines", lines);
        boolean draft = str(inv, "status").equals("DRAFT");
        var taxes = draft ? List.<Map<String, Object>>of() : taxes(a, InvoiceService.SOURCE_TYPE, id);
        DocumentSnapshots.overlayCodes(taxes, snapshot, "tax_code_id", "code", "name");
        out.put("taxes", taxes);
        if (draft && !lines.isEmpty()) out.put("preview", preview(a, inv, lines));
        out.put("creditNotes", s.list("""
                        SELECT c.id,c.number,c.kind,c.credit_date::text AS credit_date,c.reason,c.net_amount,c.tax_amount,
                               c.gross_amount,c.created_at,r.number AS return_number,u.name AS created_by_name
                        FROM customer_credit_notes c
                        LEFT JOIN customer_returns r ON r.tenant_id=c.tenant_id AND in_company(r.company_id) AND r.id=c.return_id
                        LEFT JOIN users u ON u.id=c.created_by
                        WHERE c.tenant_id=? AND in_company(c.company_id) AND c.invoice_id=?
                        ORDER BY c.created_at,c.id""", t, id));
        out.put("allocations", s.list("""
                        SELECT x.id,x.kind,x.amount,x.allocated_on::text AS allocated_on,x.created_at,x.receipt_id,
                               r.number AS receipt_number,r.method,r.status AS receipt_status,r.reference AS receipt_reference
                        FROM customer_receipt_allocations x
                        JOIN customer_receipts r ON r.tenant_id=x.tenant_id AND in_company(r.company_id) AND r.id=x.receipt_id
                        WHERE x.tenant_id=? AND in_company(x.company_id) AND x.invoice_id=?
                        ORDER BY x.allocated_on,x.created_at,x.id""", t, id));
        out.put("returns", draft ? List.of() : s.list("""
                                SELECT r.id,r.number,r.quantity,r.credit_amount,r.reason,r.created_at,
                                       l.id AS invoice_line_id,l.line_no,l.description,it.uom
                                FROM customer_returns r
                                JOIN customer_invoice_lines l ON l.tenant_id=r.tenant_id AND in_company(l.company_id) AND l.delivery_id=r.delivery_id
                                                              AND l.invoice_id=? AND NOT l.cancelled
                                LEFT JOIN items it ON it.tenant_id=l.tenant_id AND it.id=l.item_id
                                WHERE r.tenant_id=? AND in_company(r.company_id) AND NOT (r.id = ANY(l.netted_returns))
                                  AND NOT EXISTS (SELECT 1 FROM customer_credit_notes c
                                                  WHERE c.tenant_id=r.tenant_id AND in_company(c.company_id) AND c.return_id=r.id)
                                ORDER BY r.created_at,r.id""", id, t));
        out.put("journal", entryLines(a, (String) inv.get("entry_id")));
        out.put("activity", s.list("""
                        SELECT e.id,e.tenant_id,e.actor,e.action,e.reference,e.detail,e.created_at FROM audit_events e
                        WHERE e.tenant_id=? AND in_company(e.company_id) AND (e.reference=? OR e.reference IN
                              (SELECT c.number FROM customer_credit_notes c WHERE c.tenant_id=? AND in_company(c.company_id) AND c.invoice_id=?))
                        ORDER BY e.created_at,e.id
                        LIMIT 200""", t, inv.get("number"), t, id));
        out.put("snapshot", snapshot);
        return out;
    }

    /**
     * Delivered quantities not yet on an invoice (a draft or posted one), oldest first: a summary per customer and,
     * for {@code customerId}, the delivery lines a new invoice can pick ({@code invoiceId}: the draft being edited, whose
     * own lines count as available).
     */
    public Map<String, Object> uninvoiced(Actor a, String customerId, String invoiceId, String q) {
        a.allow(FINANCE, SALES);
        String t = a.tenant();
        String like = like(q);
        String customer = ReceivablesRules.blankToNull(customerId);
        String base = """
                FROM deliveries d
                JOIN sales_orders so ON so.tenant_id=d.tenant_id AND in_company(so.company_id) AND so.id=d.sales_order_id
                JOIN partners p ON p.tenant_id=so.tenant_id AND p.id=so.customer_id
                JOIN sales_order_lines sol ON sol.tenant_id=d.tenant_id AND in_company(sol.company_id) AND sol.id=d.sales_order_line_id
                JOIN items i ON i.tenant_id=sol.tenant_id AND i.id=sol.product_id
                LEFT JOIN LATERAL (SELECT COALESCE(SUM(r.credit_amount),0) AS credit FROM customer_returns r
                                   WHERE r.tenant_id=d.tenant_id AND in_company(r.company_id) AND r.delivery_id=d.id) rt ON true
                WHERE d.tenant_id=? AND in_company(d.company_id) AND d.quantity>d.returned
                  AND NOT EXISTS (SELECT 1 FROM customer_invoice_lines l
                                  WHERE l.tenant_id=d.tenant_id AND in_company(l.company_id) AND l.delivery_id=d.id AND NOT l.cancelled
                                    AND l.invoice_id<>?)
                """;
        String other = invoiceId == null ? "" : invoiceId;
        var customers = s.list(
                "SELECT so.customer_id,p.name AS customer,COUNT(*) AS deliveries,SUM(d.revenue_amount-rt.credit) AS delivered_net,"
                        + "MIN((d.created_at AT TIME ZONE 'Asia/Colombo')::date)::text AS oldest "
                        + base
                        + "GROUP BY so.customer_id,p.name ORDER BY p.name,so.customer_id",
                t,
                other);
        List<Map<String, Object>> items = List.of();
        if (customer != null) {
            items = s.list("""
                    SELECT d.id,d.reference,(d.created_at AT TIME ZONE 'Asia/Colombo')::date::text AS delivered_on,
                           d.quantity AS delivered,d.returned,d.quantity-d.returned AS quantity,
                           d.revenue_amount-rt.credit AS delivered_net,so.id AS sales_order_id,so.number AS sales_order_number,
                           so.customer_id,p.name AS customer,so.customer_reference,sol.id AS sales_order_line_id,
                           sol.line_no AS order_line_no,sol.unit,sol.factor,sol.unit_price,sol.discount_pct,i.id AS item_id,
                           i.sku,i.name AS product,i.uom
                    """ + base + """
                              AND so.customer_id=?
                              AND (?::text IS NULL OR d.reference ILIKE ? OR so.number ILIKE ? OR i.sku ILIKE ? OR i.name ILIKE ?)
                            ORDER BY d.created_at,d.id
                            LIMIT 500""", t, other, customer, like, like, like, like, like);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("customers", customers);
        out.put("items", items);
        return out;
    }

    /** A customer's open posted invoices (oldest due first) and receipts with an unallocated advance. */
    public Map<String, Object> openItems(Actor a, String customerId) {
        a.allow(FINANCE, SALES);
        var today = Store.today();
        var customer = s.one("""
                SELECT p.id,p.name,p.payment_days,p.credit_limit,p.active,customer_open_balance(p.tenant_id,p.id) AS open_balance
                FROM partners p WHERE p.tenant_id=? AND p.id=? AND p.type='CUSTOMER'""", a.tenant(), customerId);
        var out = new LinkedHashMap<String, Object>();
        out.put("customer", customer);
        out.put("invoices", s.list("""
                        SELECT i.id,i.number,i.status,i.invoice_date::text AS invoice_date,i.due_date::text AS due_date,
                               i.gross_amount,i.credited_amount,i.paid_amount,i.open_amount,i.customer_reference,
                               CASE WHEN i.due_date<? THEN ?::date-i.due_date ELSE 0 END AS days_overdue
                        FROM customer_invoices i
                        WHERE i.tenant_id=? AND in_company(i.company_id) AND i.customer_id=? AND i.status IN ('POSTED','PARTLY_PAID') AND i.open_amount>0
                        ORDER BY i.due_date,i.invoice_date,i.number""", today, today, a.tenant(), customerId));
        out.put("receipts", s.list("""
                        SELECT r.id,r.number,r.receipt_date::text AS receipt_date,r.amount,r.allocated_amount,
                               r.unallocated_amount,r.method,r.reference,r.settlement_account,r.refunded_amount
                        FROM customer_receipts r
                        WHERE r.tenant_id=? AND in_company(r.company_id) AND r.customer_id=? AND r.status='POSTED' AND r.unallocated_amount>0
                        ORDER BY r.receipt_date,r.number""", a.tenant(), customerId));
        return out;
    }

    // ------------------------------------------------------------------ credit notes

    public Map<String, Object> creditNotes(
            Actor a, String kind, String customerId, String q, int limit, String before) {
        a.allow(FINANCE, SALES);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String tab = tab(kind, CREDIT_TABS, "credit note");
        var where = new StringBuilder("WHERE c.tenant_id=?");
        var args = new ArrayList<Object>(List.of(a.tenant()));
        filters(where, args, customerId, q, "c.customer_id", "c.number", "inv.number");
        var counts = s.one("""
                SELECT COUNT(*) AS all,COUNT(*) FILTER (WHERE c.kind='ALLOWANCE') AS allowance,
                       COUNT(*) FILTER (WHERE c.kind='RETURN') AS return,COALESCE(SUM(c.gross_amount),0) AS gross_amount
                FROM customer_credit_notes c
                JOIN partners p ON in_company(c.company_id) AND p.tenant_id=c.tenant_id AND p.id=c.customer_id
                JOIN customer_invoices inv ON inv.tenant_id=c.tenant_id AND in_company(inv.company_id) AND inv.id=c.invoice_id
                """ + where, args.toArray());
        if (!tab.equals("all")) {
            where.append(" AND c.kind=?");
            args.add(tab.toUpperCase(Locale.ROOT));
        }
        cursor(where, args, before, "customer_credit_notes", "c");
        args.add(limit + 1);
        var rows = s.list("""
                SELECT c.id,c.number,c.kind,c.credit_date::text AS credit_date,c.reason,c.net_amount,c.tax_amount,
                       c.gross_amount,c.created_at,c.invoice_id,inv.number AS invoice_number,c.customer_id,p.name AS customer,
                       r.number AS return_number
                FROM customer_credit_notes c
                JOIN partners p ON in_company(c.company_id) AND p.tenant_id=c.tenant_id AND p.id=c.customer_id
                JOIN customer_invoices inv ON inv.tenant_id=c.tenant_id AND in_company(inv.company_id) AND inv.id=c.invoice_id
                LEFT JOIN customer_returns r ON r.tenant_id=c.tenant_id AND in_company(r.company_id) AND r.id=c.return_id
                """ + where + " ORDER BY c.created_at DESC,c.id DESC LIMIT ?", args.toArray());
        return page(rows, limit, counts);
    }

    public Map<String, Object> creditNote(Actor a, String id) {
        a.allow(FINANCE, SALES);
        String t = a.tenant();
        var c = s.one("""
                SELECT c.*,c.credit_date::text AS credit_date,inv.number AS invoice_number,inv.invoice_date::text AS invoice_date,
                       inv.status AS invoice_status,inv.open_amount AS invoice_open_amount,p.name AS customer,
                       r.number AS return_number,r.quantity AS return_quantity,r.credit_amount AS return_credit,
                       u.name AS created_by_name
                FROM customer_credit_notes c
                JOIN customer_invoices inv ON inv.tenant_id=c.tenant_id AND in_company(inv.company_id) AND inv.id=c.invoice_id
                JOIN partners p ON p.tenant_id=c.tenant_id AND p.id=c.customer_id
                LEFT JOIN customer_returns r ON r.tenant_id=c.tenant_id AND in_company(r.company_id) AND r.id=c.return_id
                LEFT JOIN users u ON u.id=c.created_by
                WHERE c.tenant_id=? AND in_company(c.company_id) AND c.id=?""", t, id);
        var lines = s.list("""
                SELECT n.*,l.line_no AS invoice_line_no,l.description AS invoice_line,tc.code AS tax_code
                FROM customer_credit_note_lines n
                JOIN customer_invoice_lines l ON l.tenant_id=n.tenant_id AND in_company(l.company_id) AND l.id=n.invoice_line_id
                LEFT JOIN tax_codes tc ON tc.tenant_id=n.tenant_id AND tc.id=n.tax_code_id
                WHERE n.tenant_id=? AND in_company(n.company_id) AND n.credit_note_id=?
                ORDER BY n.line_no""", t, id);
        var taxes = taxes(a, CreditNoteService.SOURCE_TYPE, id);
        var snapshot = DocumentSnapshots.find(s, t, DocumentSnapshots.CUSTOMER_CREDIT_NOTE, id);
        DocumentSnapshots.overlay(c, snapshot, Map.of("customer", "party_name"));
        DocumentSnapshots.overlayLines(lines, snapshot, Map.of("tax_code", "tax_code"), List.of());
        DocumentSnapshots.overlayCodes(taxes, snapshot, "tax_code_id", "code", "name");
        var out = new LinkedHashMap<String, Object>();
        out.put("creditNote", c);
        out.put("lines", lines);
        out.put("taxes", taxes);
        out.put("journal", entryLines(a, (String) c.get("entry_id")));
        out.put("snapshot", snapshot);
        return out;
    }

    // ------------------------------------------------------------------ receipts

    public Map<String, Object> receipts(Actor a, String status, String customerId, String q, int limit, String before) {
        a.allow(FINANCE, SALES);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String tab = tab(status, RECEIPT_TABS, "receipt");
        var where = new StringBuilder("WHERE r.tenant_id=?");
        var args = new ArrayList<Object>(List.of(a.tenant()));
        filters(where, args, customerId, q, "r.customer_id", "r.number", "r.reference");
        var counts = s.one("""
                SELECT COUNT(*) AS all,
                       COUNT(*) FILTER (WHERE r.status='POSTED' AND r.unallocated_amount>0) AS unallocated,
                       COUNT(*) FILTER (WHERE r.status='POSTED') AS posted,
                       COUNT(*) FILTER (WHERE r.status='REVERSED') AS reversed,
                       COALESCE(SUM(r.unallocated_amount) FILTER (WHERE r.status='POSTED'),0) AS unallocated_amount
                FROM customer_receipts r JOIN partners p ON in_company(r.company_id) AND p.tenant_id=r.tenant_id AND p.id=r.customer_id
                """ + where, args.toArray());
        switch (tab) {
            case "unallocated" -> where.append(" AND r.status='POSTED' AND r.unallocated_amount>0");
            case "posted" -> where.append(" AND r.status='POSTED'");
            case "reversed" -> where.append(" AND r.status='REVERSED'");
            default -> {}
        }
        cursor(where, args, before, "customer_receipts", "r");
        args.add(limit + 1);
        var rows = s.list("""
                SELECT r.id,r.number,r.status,r.customer_id,p.name AS customer,r.receipt_date::text AS receipt_date,r.amount,
                       r.method,r.settlement_account,r.reference,r.allocated_amount,r.unallocated_amount,
                       r.reversed_on::text AS reversed_on,r.created_at
                FROM customer_receipts r JOIN partners p ON in_company(r.company_id) AND p.tenant_id=r.tenant_id AND p.id=r.customer_id
                """ + where + " ORDER BY r.created_at DESC,r.id DESC LIMIT ?", args.toArray());
        return page(rows, limit, counts);
    }

    public Map<String, Object> receipt(Actor a, String id) {
        a.allow(FINANCE, SALES);
        String t = a.tenant();
        var r = s.one("""
                SELECT r.*,r.receipt_date::text AS receipt_date,r.reversed_on::text AS reversed_on,p.name AS customer,
                       g.name AS settlement_account_name,u.name AS created_by_name,v.name AS reversed_by_name
                FROM customer_receipts r
                JOIN partners p ON p.tenant_id=r.tenant_id AND p.id=r.customer_id
                LEFT JOIN gl_accounts g ON g.tenant_id=r.tenant_id AND g.code=r.settlement_account
                LEFT JOIN users u ON u.id=r.created_by
                LEFT JOIN users v ON v.id=r.reversed_by
                WHERE r.tenant_id=? AND in_company(r.company_id) AND r.id=?""", t, id);
        var snapshot = DocumentSnapshots.find(s, t, DocumentSnapshots.CUSTOMER_RECEIPT, id);
        DocumentSnapshots.overlay(r, snapshot, Map.of("customer", "party_name"));
        var out = new LinkedHashMap<String, Object>();
        out.put("receipt", r);
        out.put("allocations", s.list("""
                        SELECT x.id,x.kind,x.amount,x.allocated_on::text AS allocated_on,x.created_at,x.invoice_id,
                               i.number AS invoice_number,i.due_date::text AS due_date,i.status AS invoice_status,
                               i.open_amount AS invoice_open_amount
                        FROM customer_receipt_allocations x
                        JOIN customer_invoices i ON i.tenant_id=x.tenant_id AND in_company(i.company_id) AND i.id=x.invoice_id
                        WHERE x.tenant_id=? AND in_company(x.company_id) AND x.receipt_id=?
                        ORDER BY x.allocated_on,x.created_at,x.id""", t, id));
        var entries = new ArrayList<Map<String, Object>>();
        entries.addAll(entryLines(a, (String) r.get("entry_id")));
        for (var e : s.list(
                "SELECT DISTINCT x.entry_id FROM customer_receipt_allocations x WHERE x.tenant_id=? AND in_company(x.company_id) AND x.receipt_id=? AND x.kind='ADVANCE' AND x.entry_id IS NOT NULL",
                t,
                id)) entries.addAll(entryLines(a, str(e, "entry_id")));
        entries.addAll(entryLines(a, (String) r.get("reversal_entry_id")));
        out.put("journal", entries);
        out.put(
                "activity",
                s.list(
                        "SELECT e.id,e.tenant_id,e.actor,e.action,e.reference,e.detail,e.created_at FROM audit_events e WHERE e.tenant_id=? AND in_company(e.company_id) AND e.reference=? ORDER BY e.created_at,e.id LIMIT 200",
                        t,
                        r.get("number")));
        out.put("snapshot", snapshot);
        return out;
    }

    // ------------------------------------------------------------------ shared helpers

    /** Recorded tax of a document, per code and component. */
    private List<Map<String, Object>> taxes(Actor a, String type, String id) {
        return s.list("""
                SELECT tl.tax_code_id,tc.code,tc.name,tl.kind,tl.component_seq,co.name AS component,tl.rate,tl.account_code,
                       SUM(tl.base) AS base,SUM(tl.tax) AS tax
                FROM tax_lines tl
                JOIN tax_codes tc ON tc.tenant_id=tl.tenant_id AND tc.id=tl.tax_code_id
                LEFT JOIN tax_components co ON co.tenant_id=tl.tenant_id AND co.id=tl.component_id
                WHERE tl.tenant_id=? AND in_company(tl.company_id) AND tl.source_type=? AND tl.source_id=?
                GROUP BY tl.tax_code_id,tc.code,tc.name,tl.kind,tl.component_seq,co.name,tl.rate,tl.account_code
                ORDER BY tc.code,tl.component_seq""", a.tenant(), type, id);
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

    /** The current figures of a draft (live tax), or the reason it cannot be calculated now. */
    private Map<String, Object> preview(Actor a, Map<String, Object> inv, List<Map<String, Object>> lines) {
        var commands = new ArrayList<ReceivablesCommands.InvoiceLine>();
        for (var r : lines) {
            boolean delivery = str(r, "kind").equals("DELIVERY");
            commands.add(new ReceivablesCommands.InvoiceLine(
                    delivery ? str(r, "delivery_id") : null,
                    str(r, "description"),
                    delivery ? null : dec(r.get("quantity")),
                    delivery ? null : str(r, "unit"),
                    dec(r.get("unit_price")),
                    dec(r.get("discount_pct")),
                    (String) r.get("tax_code_id"),
                    delivery ? null : str(r, "income_account")));
        }
        var c = new ReceivablesCommands.Invoice(
                str(inv, "customer_id"),
                str(inv, "invoice_date"),
                str(inv, "due_date"),
                (String) inv.get("customer_reference"),
                str(inv, "notes"),
                commands);
        try {
            return invoices.describe(invoices.compute(a, c, str(inv, "id")));
        } catch (ResponseStatusException e) {
            var out = new LinkedHashMap<String, Object>();
            out.put("error", e.getReason());
            return out;
        }
    }

    private static String tab(String value, List<String> tabs, String what) {
        String tab = value == null || value.isBlank() ? "all" : value.strip().toLowerCase(Locale.ROOT);
        require(tabs.contains(tab), "Unknown " + what + " status filter");
        return tab;
    }

    /** Customer filter and a free-text search over the customer name and two document columns. */
    private static void filters(
            StringBuilder where, List<Object> args, String customerId, String q, String customer, String... columns) {
        String c = ReceivablesRules.blankToNull(customerId);
        if (c != null) {
            where.append(" AND ").append(customer).append("=?");
            args.add(c);
        }
        String like = like(q);
        if (like != null) {
            where.append(" AND (p.name ILIKE ?");
            args.add(like);
            for (String col : columns) {
                where.append(" OR ").append(col).append(" ILIKE ?");
                args.add(like);
            }
            where.append(")");
        }
    }

    private static void cursor(StringBuilder where, List<Object> args, String before, String table, String alias) {
        String cursor = ReceivablesRules.blankToNull(before);
        if (cursor == null) return;
        where.append(" AND (")
                .append(alias)
                .append(".created_at,")
                .append(alias)
                .append(".id) < (SELECT x.created_at,x.id FROM ")
                .append(table)
                .append(" x WHERE x.tenant_id=")
                .append(alias)
                .append(".tenant_id AND x.id=?)");
        args.add(cursor);
    }

    static String like(String q) {
        if (q == null || q.isBlank()) return null;
        return "%" + q.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static Object[] concat(List<Object> head, List<Object> tail) {
        var out = new ArrayList<Object>(head);
        out.addAll(tail);
        return out.toArray();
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
}
