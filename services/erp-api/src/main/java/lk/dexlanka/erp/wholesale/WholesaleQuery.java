package lk.dexlanka.erp.wholesale;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.receivables.StatementQuery;
import lk.dexlanka.erp.sales.CreditControl;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** V132 wholesale reads: price lists, wholesale customers with their credit, standing orders, orders, delivery notes. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class WholesaleQuery {
    static final String[] READERS = {"SALES", "WAREHOUSE", "FINANCE"};

    private final Store s;
    private final CreditControl credit;
    private final StatementQuery statements;

    WholesaleQuery(Store s, CreditControl credit, StatementQuery statements) {
        this.s = s;
        this.credit = credit;
        this.statements = statements;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    /** The page: price lists, wholesale customers, standing orders and the orders of one delivery day. */
    public Map<String, Object> overview(Actor a, String date) {
        a.allow(READERS);
        LocalDate day = blank(date) ? Store.today() : LocalDate.parse(date);
        var out = new LinkedHashMap<String, Object>();
        out.put("date", day.toString());
        out.put("price_lists", priceLists(a));
        out.put("customers", customers(a));
        out.put("standing_orders", standingOrders(a));
        out.put("orders", orders(a, day, null));
        out.put("can", can(a));
        return out;
    }

    private static Map<String, Object> can(Actor a) {
        var can = new LinkedHashMap<String, Object>();
        String r = a.role();
        boolean admin = "ADMIN".equals(r);
        can.put("price_lists", admin || "SALES".equals(r) || "FINANCE".equals(r));
        can.put("customers", admin || "SALES".equals(r) || "FINANCE".equals(r));
        can.put("orders", admin || "SALES".equals(r));
        can.put("override", admin || "FINANCE".equals(r));
        can.put("deliver", admin || "WAREHOUSE".equals(r));
        can.put("invoice", admin || "FINANCE".equals(r));
        return can;
    }

    public List<Map<String, Object>> priceLists(Actor a) {
        a.allow(READERS);
        var lists = s.list(
                "SELECT id,code,name,active,updated_at FROM price_lists WHERE tenant_id=? ORDER BY active DESC,code",
                a.tenant());
        for (var l : lists) l.put("lines", s.list("""
                            SELECT pl.id,pl.item_id,i.sku,i.name,i.uom,pl.min_quantity,pl.unit_price FROM price_list_lines pl
                            JOIN items i ON i.tenant_id=pl.tenant_id AND i.id=pl.item_id
                            WHERE pl.tenant_id=? AND pl.price_list_id=? ORDER BY i.sku,pl.min_quantity""", a.tenant(), l.get("id")));
        return lists;
    }

    /** Wholesale customers with their terms and credit position (limit, exposure, over the limit, on hold). */
    public List<Map<String, Object>> customers(Actor a) {
        a.allow(READERS);
        var rows = s.list("""
                SELECT w.customer_id AS id,p.name,p.email,p.phone,p.payment_days,p.credit_limit,w.price_list_id,
                       l.name AS price_list_name,w.branch_id,b.name AS branch_name,w.delivery_address,w.delivery_notes,w.active
                FROM wholesale_customers w
                JOIN partners p ON p.tenant_id=w.tenant_id AND p.id=w.customer_id
                LEFT JOIN price_lists l ON l.tenant_id=w.tenant_id AND l.id=w.price_list_id
                JOIN branches b ON b.tenant_id=w.tenant_id AND in_company(b.company_id) AND b.id=w.branch_id
                WHERE w.tenant_id=? AND in_company(w.company_id) ORDER BY w.active DESC,p.name""", a.tenant());
        for (var r : rows) r.put("credit", credit.position(a, str(r, "id"), null, BigDecimal.ZERO, false));
        return rows;
    }

    public List<Map<String, Object>> standingOrders(Actor a) {
        a.allow(READERS);
        var rows = s.list("""
                SELECT x.id,x.number,x.customer_id,p.name AS customer_name,x.weekdays,x.start_date::text AS start_date,
                       x.end_date::text AS end_date,x.active,x.notes
                FROM standing_orders x JOIN partners p ON p.tenant_id=x.tenant_id AND p.id=x.customer_id
                WHERE x.tenant_id=? AND in_company(x.company_id) ORDER BY x.active DESC,p.name,x.number""", a.tenant());
        for (var r : rows) {
            Object days = r.get("weekdays");
            try {
                if (days instanceof java.sql.Array array) r.put("weekdays", List.of((Integer[]) array.getArray()));
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
            r.put("lines", s.list("""
                            SELECT l.item_id,i.sku,i.name,i.uom,l.quantity FROM standing_order_lines l
                            JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                            WHERE l.tenant_id=? AND in_company(l.company_id) AND l.standing_order_id=? ORDER BY l.line_no""", a.tenant(), r.get("id")));
        }
        return rows;
    }

    /** The wholesale orders delivering on {@code day} (or of one customer, latest first). */
    public List<Map<String, Object>> orders(Actor a, LocalDate day, String customerId) {
        a.allow(READERS);
        var args = new ArrayList<Object>(List.of(a.tenant()));
        String where = "";
        if (day != null) {
            where += " AND o.delivery_date=?";
            args.add(day);
        }
        if (!blank(customerId)) {
            where += " AND o.customer_id=?";
            args.add(customerId);
        }
        return s.list("""
                SELECT o.id,so.number,o.sales_order_id,o.customer_id,p.name AS customer_name,o.branch_id,b.name AS branch_name,
                       o.delivery_date::text AS delivery_date,o.status,o.total,o.delivery_note,o.delivered_at,o.invoice_id,
                       ci.number AS invoice_number,o.override_reason,o.override_at,x.number AS standing_order_number
                FROM wholesale_orders o
                JOIN sales_orders so ON so.tenant_id=o.tenant_id AND in_company(so.company_id) AND so.id=o.sales_order_id
                JOIN partners p ON p.tenant_id=o.tenant_id AND p.id=o.customer_id
                JOIN branches b ON b.tenant_id=o.tenant_id AND in_company(b.company_id) AND b.id=o.branch_id
                LEFT JOIN customer_invoices ci ON ci.tenant_id=o.tenant_id AND in_company(ci.company_id) AND ci.id=o.invoice_id
                LEFT JOIN standing_orders x ON x.tenant_id=o.tenant_id AND in_company(x.company_id) AND x.id=o.standing_order_id
                WHERE o.tenant_id=? AND in_company(o.company_id)""" + where + " ORDER BY o.delivery_date DESC,p.name,so.number LIMIT 200", args.toArray());
    }

    /** One order with its lines and, once delivered, the delivery note (lots, quantities) for printing. */
    public Map<String, Object> order(Actor a, String id) {
        a.allow(READERS);
        var o = s.one("""
                SELECT o.id,so.number,o.sales_order_id,so.customer_reference,o.customer_id,p.name AS customer_name,p.phone,
                       COALESCE(w.delivery_address,p.shipping_address,p.billing_address) AS delivery_address,w.delivery_notes,
                       p.payment_days,o.branch_id,b.name AS branch_name,b.address AS branch_address,b.phone AS branch_phone,
                       c.name AS company_name,o.delivery_date::text AS delivery_date,o.status,o.total,o.delivery_note,
                       o.delivered_at,u.name AS delivered_by,o.invoice_id,ci.number AS invoice_number,o.override_reason,
                       o.override_at,ou.name AS override_by,o.created_at
                FROM wholesale_orders o
                JOIN sales_orders so ON so.tenant_id=o.tenant_id AND in_company(so.company_id) AND so.id=o.sales_order_id
                JOIN partners p ON p.tenant_id=o.tenant_id AND p.id=o.customer_id
                LEFT JOIN wholesale_customers w ON w.tenant_id=o.tenant_id AND in_company(w.company_id) AND w.customer_id=o.customer_id
                JOIN branches b ON b.tenant_id=o.tenant_id AND in_company(b.company_id) AND b.id=o.branch_id
                JOIN companies c ON c.tenant_id=o.tenant_id AND c.id=o.company_id
                LEFT JOIN users u ON u.tenant_id=o.tenant_id AND u.id=o.delivered_by
                LEFT JOIN users ou ON ou.tenant_id=o.tenant_id AND ou.id=o.override_by
                LEFT JOIN customer_invoices ci ON ci.tenant_id=o.tenant_id AND in_company(ci.company_id) AND ci.id=o.invoice_id
                WHERE o.tenant_id=? AND in_company(o.company_id) AND o.id=?""", a.tenant(), id);
        o.put("lines", s.list("""
                        SELECT l.id,l.line_no,l.product_id AS item_id,i.sku,i.name,i.uom,l.base_quantity AS quantity,
                               l.delivered,l.unit_price,l.line_total
                        FROM sales_order_lines l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.product_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.sales_order_id=? ORDER BY l.line_no""", a.tenant(), o.get("sales_order_id")));
        o.put("deliveries", s.list("""
                        SELECT d.id,d.reference,i.sku,i.name,i.uom,l.number AS lot_number,l.expiry_date::text AS expiry_date,d.quantity
                        FROM deliveries d JOIN lots l ON l.tenant_id=d.tenant_id AND in_company(l.company_id) AND l.id=d.lot_id
                        JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                        WHERE d.tenant_id=? AND in_company(d.company_id) AND d.sales_order_id=? ORDER BY i.sku,d.created_at""", a.tenant(), o.get("sales_order_id")));
        o.put(
                "credit",
                credit.position(
                        a,
                        str(o, "customer_id"),
                        str(o, "sales_order_id"),
                        "HELD".equals(o.get("status")) ? dec(o.get("total")) : BigDecimal.ZERO,
                        false));
        o.put("can", can(a));
        return o;
    }

    /** The customer's receivables statement (the same as the receivables page's). */
    public Map<String, Object> statement(Actor a, String customerId, String from, String to) {
        a.allow("SALES", "FINANCE");
        s.one(
                "SELECT customer_id FROM wholesale_customers w WHERE w.tenant_id=? AND in_company(w.company_id) AND w.customer_id=?",
                a.tenant(),
                customerId);
        return statements.statement(a, customerId, from, to);
    }
}
