package lk.dexlanka.erp.branches;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.FieldAccess;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V132 reads of {@code /api/branches/**}: the branches of the session company (a user limited to some sites sees only
 * the branches at them), one branch with its tills, warehouses and price overrides, stock by branch, the daily branch
 * orders, the transfers (with what a dispatch note prints), what the branches ordered from a central bakery for a
 * day, the journal dimensions, and sales, margin and waste by branch for the owner.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class BranchQuery {
    /** Who reads the branch pages (ADMIN always). */
    static final String[] READERS = {"SALES", "PLANNER", "WAREHOUSE", "FINANCE"};

    private final Store s;
    private final BranchDirectory directory;
    private final WarehouseScope scope;

    BranchQuery(Store s, BranchDirectory directory, WarehouseScope scope) {
        this.s = s;
        this.directory = directory;
        this.scope = scope;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    /** The branches the actor may see: all of the session company's, or those at the sites a scoped user reaches. */
    public List<Map<String, Object>> visible(Actor a) {
        var all = directory.list(a.tenant());
        var snapshot = scope.snapshot(a);
        if (!snapshot.restricted()) return all;
        var out = new ArrayList<Map<String, Object>>();
        for (var b : all)
            if (directory.warehouses(a.tenant(), b).stream().anyMatch(snapshot.ids()::contains)) out.add(b);
        return out;
    }

    private Map<String, Object> visible(Actor a, String id) {
        for (var b : visible(a)) if (b.get("id").equals(id)) return b;
        throw new org.springframework.web.server.ResponseStatusException(
                org.springframework.http.HttpStatus.NOT_FOUND, "Record not found in your organization");
    }

    // ------------------------------------------------------------------ branches

    /** {@code GET /api/branches}: the branches with their stock warehouse, tills and supplier; departments, cost centres. */
    public Map<String, Object> branches(Actor a) {
        a.allow(READERS);
        var list = new ArrayList<Map<String, Object>>();
        for (var b : visible(a)) {
            var row = new LinkedHashMap<String, Object>(b);
            String stock = directory.stockWarehouse(a.tenant(), b);
            row.put("stock_warehouse_id", stock);
            row.put(
                    "stock_warehouse_name",
                    stock == null
                            ? null
                            : s.one("SELECT name FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), stock)
                                    .get("name"));
            row.put(
                    "site_name",
                    s.one("SELECT name FROM factories WHERE tenant_id=? AND id=?", a.tenant(), b.get("site_id"))
                            .get("name"));
            row.put("registers", s.list("""
                            SELECT r.id,r.code,r.name,r.receipt_prefix,r.active FROM pos_registers r
                            JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id
                            WHERE r.tenant_id=? AND w.factory_id=? ORDER BY r.code""", a.tenant(), b.get("site_id")));
            var supplier = b.get("supplied_by") == null ? null : directory.byId(a.tenant(), str(b, "supplied_by"));
            row.put("supplied_by_name", supplier == null ? null : supplier.get("name"));
            list.add(row);
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("branches", list);
        // One branch: the pages hide branch pickers and the business overview's branch filter (simple mode).
        out.put("simple", directory.count(a.tenant()) < 2);
        out.put("kinds", BranchService.kinds());
        out.put("departments", s.list("""
                        SELECT d.id,d.code,d.name,d.branch_id,d.active FROM departments d
                        WHERE d.tenant_id=? AND in_company(d.company_id) ORDER BY d.code""", a.tenant()));
        out.put("cost_centres", s.list("""
                        SELECT c.id,c.code,c.name,c.branch_id,c.department_id,c.active FROM cost_centres c
                        WHERE c.tenant_id=? AND in_company(c.company_id) ORDER BY c.code""", a.tenant()));
        return out;
    }

    /** {@code GET /api/branches/{id}}: the branch, its warehouses, tills and price overrides in force. */
    public Map<String, Object> branch(Actor a, String id) {
        a.allow(READERS);
        var b = new LinkedHashMap<String, Object>(visible(a, id));
        b.put("stock_warehouse_id", directory.stockWarehouse(a.tenant(), b));
        b.put(
                "warehouses",
                s.list(
                        "SELECT id,code,name,kind,active FROM warehouses WHERE tenant_id=? AND factory_id=? ORDER BY id",
                        a.tenant(),
                        b.get("site_id")));
        b.put("registers", s.list("""
                        SELECT r.id,r.code,r.name,r.receipt_prefix,r.warehouse_id,r.active FROM pos_registers r
                        JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id
                        WHERE r.tenant_id=? AND w.factory_id=? ORDER BY r.code""", a.tenant(), b.get("site_id")));
        b.put("prices", prices(a, id));
        return b;
    }

    /** The branch's price overrides in force today and later. */
    public List<Map<String, Object>> prices(Actor a, String id) {
        return s.list("""
                SELECT e.id,e.item_id,i.sku,i.name,e.unit,e.price,e.effective_from::text AS effective_from,
                       e.effective_to::text AS effective_to,
                       (SELECT g.price FROM pos_price_entries g WHERE g.tenant_id=e.tenant_id AND g.kind='ITEM' AND g.active
                          AND g.item_id=e.item_id AND g.unit=e.unit AND g.register_id IS NULL AND g.branch_id IS NULL
                          AND g.effective_from<=CURRENT_DATE AND (g.effective_to IS NULL OR g.effective_to>=CURRENT_DATE)
                        ORDER BY g.effective_from DESC,g.created_at DESC LIMIT 1) AS workspace_price
                FROM pos_price_entries e JOIN items i ON i.tenant_id=e.tenant_id AND i.id=e.item_id
                WHERE e.tenant_id=? AND e.branch_id=? AND e.active AND (e.effective_to IS NULL OR e.effective_to>=?)
                ORDER BY i.sku,e.effective_from""", a.tenant(), id, Store.today());
    }

    // ------------------------------------------------------------------ stock by branch

    /**
     * {@code GET /api/branches/stock}: on hand per product and branch (every warehouse at the branch's site, in transit
     * shown apart), with the nearest expiry; {@code branchId} narrows to one branch.
     */
    public Map<String, Object> stock(Actor a, String branchId) {
        a.allow(READERS);
        var branches = blank(branchId) ? visible(a) : List.of(visible(a, branchId));
        var rows = new ArrayList<Map<String, Object>>();
        for (var b : branches) {
            for (var r : s.list(
                    """
                    SELECT l.item_id,i.sku,i.name,i.uom,
                           SUM(CASE WHEN l.warehouse_id IS DISTINCT FROM ? THEN st.quantity ELSE 0 END) AS on_hand,
                           SUM(CASE WHEN l.warehouse_id = ? THEN st.quantity ELSE 0 END) AS in_transit,
                           SUM(st.value_amount) AS stock_value,
                           MIN(l.expiry_date) FILTER (WHERE l.expiry_date IS NOT NULL)::text AS next_expiry
                    FROM lots l
                    JOIN stock_balances st ON st.tenant_id=l.tenant_id AND in_company(st.company_id) AND st.lot_id=l.id
                    JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id
                    JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND w.factory_id=? AND st.quantity>0
                    GROUP BY l.item_id,i.sku,i.name,i.uom ORDER BY i.sku""", b.get("transit_warehouse_id"), b.get("transit_warehouse_id"), a.tenant(), b.get("site_id"))) {
                var row = new LinkedHashMap<String, Object>(r);
                row.put("branch_id", b.get("id"));
                row.put("branch_name", b.get("name"));
                rows.add(row);
            }
        }
        return Map.of("rows", rows);
    }

    // ------------------------------------------------------------------ branch orders

    /** {@code GET /api/branches/orders}: the daily branch orders, newest delivery day first. */
    public Map<String, Object> orders(Actor a, String status, String branchId, String date, Integer limit) {
        a.allow(READERS);
        var ids = visible(a).stream().map(b -> str(b, "id")).toList();
        var args = new ArrayList<Object>();
        String sql = """
                SELECT o.id,o.number,o.branch_id,b.name AS branch_name,o.supplier_branch_id,sb.name AS supplier_name,
                       o.delivery_date::text AS delivery_date,o.status,o.notes,o.created_at,o.submitted_at,
                       (SELECT COUNT(*) FROM branch_order_lines l WHERE l.tenant_id=o.tenant_id AND in_company(l.company_id) AND l.order_id=o.id) AS lines,
                       (SELECT t.id FROM branch_transfers t WHERE t.tenant_id=o.tenant_id AND in_company(t.company_id) AND t.branch_order_id=o.id AND t.status<>'CANCELLED' LIMIT 1) AS transfer_id
                FROM branch_orders o
                JOIN branches b ON b.tenant_id=o.tenant_id AND in_company(b.company_id) AND b.id=o.branch_id
                JOIN branches sb ON sb.tenant_id=o.tenant_id AND in_company(sb.company_id) AND sb.id=o.supplier_branch_id
                WHERE o.tenant_id=? AND in_company(o.company_id) AND (o.branch_id=ANY(?::text[]) OR o.supplier_branch_id=ANY(?::text[]))""";
        var array = new org.springframework.jdbc.support.SqlArrayValue("text", ids.toArray(String[]::new));
        args.add(a.tenant());
        args.add(array);
        args.add(array);
        if (!blank(status) && !status.equals("all")) {
            if (status.equals("open")) sql += " AND o.status IN ('DRAFT','SUBMITTED','DISPATCHED')";
            else {
                sql += " AND o.status=?";
                args.add(status.toUpperCase());
            }
        }
        if (!blank(branchId)) {
            sql += " AND (o.branch_id=? OR o.supplier_branch_id=?)";
            args.add(branchId);
            args.add(branchId);
        }
        if (!blank(date)) {
            sql += " AND o.delivery_date=?";
            args.add(LocalDate.parse(date));
        }
        sql += " ORDER BY o.delivery_date DESC,b.name LIMIT ?";
        args.add(limit == null ? 100 : Math.max(1, Math.min(limit, 500)));
        return Map.of("orders", s.list(sql, args.toArray()));
    }

    /** {@code GET /api/branches/orders/{id}}: one order with its lines and what the branch has of each. */
    public Map<String, Object> order(Actor a, String id) {
        a.allow(READERS);
        var o = new LinkedHashMap<String, Object>(s.one("""
                SELECT o.*,o.delivery_date::text AS delivery_date,b.name AS branch_name,sb.name AS supplier_name,
                       (SELECT name FROM users u WHERE u.id=o.created_by) AS created_by_name,
                       (SELECT name FROM users u WHERE u.id=o.submitted_by) AS submitted_by_name
                FROM branch_orders o
                JOIN branches b ON b.tenant_id=o.tenant_id AND in_company(b.company_id) AND b.id=o.branch_id
                JOIN branches sb ON sb.tenant_id=o.tenant_id AND in_company(sb.company_id) AND sb.id=o.supplier_branch_id
                WHERE o.tenant_id=? AND in_company(o.company_id) AND o.id=?""", a.tenant(), id));
        var ids = visible(a).stream().map(b -> str(b, "id")).toList();
        if (!ids.contains(str(o, "branch_id")) && !ids.contains(str(o, "supplier_branch_id")))
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "Record not found in your organization");
        o.put("lines", s.list("""
                        SELECT l.id,l.line_no,l.item_id,i.sku,i.name,i.uom,l.quantity FROM branch_order_lines l
                        JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.order_id=? ORDER BY l.line_no""", a.tenant(), id));
        var transfer = s.list(
                "SELECT t.id,t.number,t.status FROM branch_transfers t WHERE t.tenant_id=? AND in_company(t.company_id) AND t.branch_order_id=? AND t.status<>'CANCELLED'",
                a.tenant(),
                id);
        o.put("transfer", transfer.isEmpty() ? null : transfer.getFirst());
        String status = str(o, "status");
        var can = new LinkedHashMap<String, Object>();
        boolean orders = Set.of("ADMIN", "SALES", "PLANNER").contains(a.role());
        boolean moves = Set.of("ADMIN", "SALES", "PLANNER", "WAREHOUSE").contains(a.role());
        can.put("edit", orders && Set.of("DRAFT", "SUBMITTED").contains(status));
        can.put("submit", orders && status.equals("DRAFT"));
        can.put("cancel", orders && Set.of("DRAFT", "SUBMITTED").contains(status));
        can.put("fill", moves && status.equals("SUBMITTED") && transfer.isEmpty());
        o.put("can", can);
        return o;
    }

    /**
     * {@code GET /api/branches/demand?date=&branchId=}: what the branches a central bakery supplies ordered for the
     * day (submitted orders), per product and branch, with the totals the bake plan counts.
     */
    public Map<String, Object> demand(Actor a, String date, String branchId) {
        a.allow(READERS);
        LocalDate day = blank(date) ? Store.today().plusDays(1) : LocalDate.parse(date);
        var centrals = visible(a).stream()
                .filter(b -> blank(branchId)
                        ? "CENTRAL".equals(b.get("kind"))
                        : b.get("id").equals(branchId))
                .toList();
        var out = new ArrayList<Map<String, Object>>();
        for (var c : centrals) {
            var row = new LinkedHashMap<String, Object>();
            row.put("branch_id", c.get("id"));
            row.put("branch_name", c.get("name"));
            row.put("stock_warehouse_id", directory.stockWarehouse(a.tenant(), c));
            row.put("orders", s.list("""
                            SELECT o.id,o.number,o.status,b.name AS branch_name FROM branch_orders o
                            JOIN branches b ON b.tenant_id=o.tenant_id AND in_company(b.company_id) AND b.id=o.branch_id
                            WHERE o.tenant_id=? AND in_company(o.company_id) AND o.supplier_branch_id=? AND o.delivery_date=?
                              AND o.status<>'CANCELLED' ORDER BY b.name""", a.tenant(), c.get("id"), day));
            row.put("lines", s.list("""
                            SELECT l.item_id,i.sku,i.name,i.uom,b.name AS branch_name,o.status,SUM(l.quantity) AS quantity
                            FROM branch_orders o
                            JOIN branch_order_lines l ON l.tenant_id=o.tenant_id AND in_company(l.company_id) AND l.order_id=o.id
                            JOIN branches b ON b.tenant_id=o.tenant_id AND in_company(b.company_id) AND b.id=o.branch_id
                            JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                            WHERE o.tenant_id=? AND in_company(o.company_id) AND o.supplier_branch_id=? AND o.delivery_date=?
                              AND o.status<>'CANCELLED'
                            GROUP BY l.item_id,i.sku,i.name,i.uom,b.name,o.status ORDER BY i.sku,b.name""", a.tenant(), c.get("id"), day));
            out.add(row);
        }
        return Map.of("date", day.toString(), "centrals", out);
    }

    // ------------------------------------------------------------------ transfers

    /** {@code GET /api/branches/transfers}: transfers newest first; {@code status=open} = draft and in transit. */
    public Map<String, Object> transfers(Actor a, String status, String branchId, Integer limit) {
        a.allow(READERS);
        var ids = visible(a).stream().map(b -> str(b, "id")).toList();
        var array = new org.springframework.jdbc.support.SqlArrayValue("text", ids.toArray(String[]::new));
        var args = new ArrayList<Object>(List.of(a.tenant(), array, array));
        String sql = """
                SELECT t.id,t.number,t.status,t.from_branch_id,fb.name AS from_branch_name,t.to_branch_id,tb.name AS to_branch_name,
                       t.branch_order_id,o.number AS branch_order_number,o.delivery_date::text AS delivery_date,
                       t.dispatched_value,t.received_value,t.loss_value,t.created_at,t.dispatched_at,t.received_at
                FROM branch_transfers t
                JOIN branches fb ON fb.tenant_id=t.tenant_id AND in_company(fb.company_id) AND fb.id=t.from_branch_id
                JOIN branches tb ON tb.tenant_id=t.tenant_id AND in_company(tb.company_id) AND tb.id=t.to_branch_id
                LEFT JOIN branch_orders o ON o.tenant_id=t.tenant_id AND in_company(o.company_id) AND o.id=t.branch_order_id
                WHERE t.tenant_id=? AND in_company(t.company_id) AND (t.from_branch_id=ANY(?::text[]) OR t.to_branch_id=ANY(?::text[]))""";
        if (!blank(status) && !status.equals("all")) {
            if (status.equals("open")) sql += " AND t.status IN ('DRAFT','DISPATCHED')";
            else {
                sql += " AND t.status=?";
                args.add(status.toUpperCase());
            }
        }
        if (!blank(branchId)) {
            sql += " AND (t.from_branch_id=? OR t.to_branch_id=?)";
            args.add(branchId);
            args.add(branchId);
        }
        sql += " ORDER BY t.created_at DESC,t.id LIMIT ?";
        args.add(limit == null ? 100 : Math.max(1, Math.min(limit, 500)));
        return Map.of("transfers", s.list(sql, args.toArray()));
    }

    /**
     * {@code GET /api/branches/transfers/{id}}: the transfer, its lines (asked, sent, received, short, damaged with the
     * reason) and lots, and what its dispatch note prints: the company, both branches with their addresses, who
     * dispatched it and when.
     */
    public Map<String, Object> transfer(Actor a, String id) {
        a.allow(READERS);
        var t = new LinkedHashMap<String, Object>(s.one("""
                SELECT t.*,fb.name AS from_branch_name,fb.address AS from_address,fb.phone AS from_phone,
                       tb.name AS to_branch_name,tb.address AS to_address,tb.phone AS to_phone,
                       o.number AS branch_order_number,o.delivery_date::text AS delivery_date,c.name AS company_name,
                       (SELECT name FROM users u WHERE u.id=t.created_by) AS created_by_name,
                       (SELECT name FROM users u WHERE u.id=t.dispatched_by) AS dispatched_by_name,
                       (SELECT name FROM users u WHERE u.id=t.received_by) AS received_by_name
                FROM branch_transfers t
                JOIN branches fb ON fb.tenant_id=t.tenant_id AND in_company(fb.company_id) AND fb.id=t.from_branch_id
                JOIN branches tb ON tb.tenant_id=t.tenant_id AND in_company(tb.company_id) AND tb.id=t.to_branch_id
                JOIN companies c ON c.tenant_id=t.tenant_id AND c.id=t.company_id
                LEFT JOIN branch_orders o ON o.tenant_id=t.tenant_id AND in_company(o.company_id) AND o.id=t.branch_order_id
                WHERE t.tenant_id=? AND in_company(t.company_id) AND t.id=?""", a.tenant(), id));
        var ids = visible(a).stream().map(b -> str(b, "id")).toList();
        if (!ids.contains(str(t, "from_branch_id")) && !ids.contains(str(t, "to_branch_id")))
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "Record not found in your organization");
        t.put("lines", s.list("""
                        SELECT l.id,l.line_no,l.item_id,i.sku,i.name,i.uom,l.quantity,l.dispatched_quantity,l.received_quantity,
                               l.short_quantity,l.damaged_quantity,l.reason,l.dispatched_value,l.loss_value
                        FROM branch_transfer_lines l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.transfer_id=? ORDER BY l.line_no""", a.tenant(), id));
        t.put("lots", s.list("""
                        SELECT x.line_id,sl.number AS source_lot,tl.number AS transit_lot,dl.number AS received_lot,
                               x.quantity,x.received_quantity,sl.expiry_date::text AS expiry_date
                        FROM branch_transfer_lots x
                        JOIN lots sl ON sl.tenant_id=x.tenant_id AND in_company(sl.company_id) AND sl.id=x.source_lot_id
                        JOIN lots tl ON tl.tenant_id=x.tenant_id AND in_company(tl.company_id) AND tl.id=x.transit_lot_id
                        LEFT JOIN lots dl ON dl.tenant_id=x.tenant_id AND in_company(dl.company_id) AND dl.id=x.destination_lot_id
                        WHERE x.tenant_id=? AND in_company(x.company_id) AND x.line_id IN (
                          SELECT l.id FROM branch_transfer_lines l WHERE l.tenant_id=x.tenant_id AND in_company(l.company_id) AND l.transfer_id=?)
                        ORDER BY x.line_id,sl.expiry_date NULLS LAST""", a.tenant(), id));
        String status = str(t, "status");
        boolean moves = Set.of("ADMIN", "SALES", "PLANNER", "WAREHOUSE").contains(a.role());
        var can = new LinkedHashMap<String, Object>();
        can.put("dispatch", moves && status.equals("DRAFT"));
        can.put("receive", moves && status.equals("DISPATCHED"));
        can.put("cancel", moves && status.equals("DRAFT"));
        t.put("can", can);
        return t;
    }

    // ------------------------------------------------------------------ owner views

    /**
     * {@code GET /api/branches/performance?from=&to=&branchId=}: per branch (and in total) the till's net sales,
     * wholesale deliveries, cost of sales and margin (cost roles only), waste at cost and transfer losses, between two
     * business dates (default the last seven days).
     */
    public Map<String, Object> performance(Actor a, String from, String to, String branchId) {
        a.allow(READERS);
        LocalDate f = blank(from) ? Store.today().minusDays(6) : LocalDate.parse(from);
        LocalDate t = blank(to) ? Store.today() : LocalDate.parse(to);
        require(!t.isBefore(f), "The end date is before the start date");
        require(f.plusDays(366).isAfter(t), "Choose at most a year");
        boolean cost = FieldAccess.sees(a, FieldAccess.Group.COST);
        var branches = blank(branchId) ? visible(a) : List.of(visible(a, branchId));
        var rows = new ArrayList<Map<String, Object>>();
        var total = new LinkedHashMap<String, BigDecimal>();
        for (var b : branches) {
            Object site = b.get("site_id");
            var till = s.one("""
                    SELECT COALESCE(SUM(d.receipts),0) AS receipts,COALESCE(SUM(d.net),0) AS net,COALESCE(SUM(d.cost),0) AS cost FROM (
                      SELECT p.register_id,1 AS receipts,p.net_amount AS net,p.cost_amount AS cost
                      FROM pos_sales p WHERE p.tenant_id=? AND p.business_date BETWEEN ? AND ?
                      UNION ALL
                      SELECT r.register_id,0,-r.net_amount,-r.cost_amount FROM pos_returns r WHERE r.tenant_id=? AND r.business_date BETWEEN ? AND ?) d
                    JOIN pos_registers g ON g.tenant_id=? AND g.id=d.register_id
                    JOIN warehouses w ON w.tenant_id=g.tenant_id AND w.id=g.warehouse_id
                    WHERE w.factory_id=?""", a.tenant(), f, t, a.tenant(), f, t, a.tenant(), site);
            var wholesale = s.one("""
                    SELECT COALESCE(SUM(d.revenue_amount),0) AS revenue,COALESCE(SUM(d.cost_amount),0) AS cost
                    FROM deliveries d
                    JOIN lots l ON l.tenant_id=d.tenant_id AND in_company(l.company_id) AND l.id=d.lot_id
                    JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id
                    WHERE d.tenant_id=? AND in_company(d.company_id) AND w.factory_id=?
                      AND (d.created_at AT TIME ZONE 'Asia/Colombo')::date BETWEEN ? AND ?""", a.tenant(), site, f, t);
            var waste = s.one("""
                    SELECT COALESCE(SUM(x.waste_value),0) AS value,COALESCE(SUM(x.waste_quantity),0) AS units
                    FROM waste_records x JOIN warehouses w ON w.tenant_id=x.tenant_id AND w.id=x.warehouse_id
                    WHERE x.tenant_id=? AND in_company(x.company_id) AND w.factory_id=? AND x.business_date BETWEEN ? AND ?""", a.tenant(), site, f, t);
            var losses = s.one("""
                    SELECT COALESCE(SUM(x.loss_value),0) AS value FROM branch_transfers x
                    WHERE x.tenant_id=? AND in_company(x.company_id) AND x.to_branch_id=? AND x.status='RECEIVED'
                      AND (x.received_at AT TIME ZONE 'Asia/Colombo')::date BETWEEN ? AND ?""", a.tenant(), b.get("id"), f, t);
            BigDecimal net = dec(till.get("net")).add(dec(wholesale.get("revenue")));
            BigDecimal cogs = dec(till.get("cost")).add(dec(wholesale.get("cost")));
            var row = new LinkedHashMap<String, Object>();
            row.put("branch_id", b.get("id"));
            row.put("code", b.get("code"));
            row.put("name", b.get("name"));
            row.put("kind", b.get("kind"));
            row.put("receipts", till.get("receipts"));
            row.put("till_sales", round(dec(till.get("net"))));
            row.put("wholesale_sales", round(dec(wholesale.get("revenue"))));
            row.put("net_sales", round(net));
            if (cost) {
                row.put("branch_cogs", round(cogs));
                row.put("branch_margin", round(net.subtract(cogs)));
                row.put(
                        "branch_margin_pct",
                        net.signum() == 0
                                ? null
                                : net.subtract(cogs)
                                        .multiply(BigDecimal.valueOf(100))
                                        .divide(net, 1, RoundingMode.HALF_UP));
            }
            row.put("waste_value", round(dec(waste.get("value"))));
            row.put("waste_units", waste.get("units"));
            row.put("loss_value", round(dec(losses.get("value"))));
            rows.add(row);
            total.merge("net_sales", net, BigDecimal::add);
            total.merge("till_sales", dec(till.get("net")), BigDecimal::add);
            total.merge("wholesale_sales", dec(wholesale.get("revenue")), BigDecimal::add);
            total.merge("branch_cogs", cogs, BigDecimal::add);
            total.merge("waste_value", dec(waste.get("value")), BigDecimal::add);
            total.merge("loss_value", dec(losses.get("value")), BigDecimal::add);
        }
        var totals = new LinkedHashMap<String, Object>();
        totals.put("net_sales", round(total.getOrDefault("net_sales", BigDecimal.ZERO)));
        totals.put("till_sales", round(total.getOrDefault("till_sales", BigDecimal.ZERO)));
        totals.put("wholesale_sales", round(total.getOrDefault("wholesale_sales", BigDecimal.ZERO)));
        if (cost) {
            BigDecimal cogs = total.getOrDefault("branch_cogs", BigDecimal.ZERO);
            BigDecimal net = total.getOrDefault("net_sales", BigDecimal.ZERO);
            totals.put("branch_cogs", round(cogs));
            totals.put("branch_margin", round(net.subtract(cogs)));
        }
        totals.put("waste_value", round(total.getOrDefault("waste_value", BigDecimal.ZERO)));
        totals.put("loss_value", round(total.getOrDefault("loss_value", BigDecimal.ZERO)));
        var out = new LinkedHashMap<String, Object>();
        out.put("from", f.toString());
        out.put("to", t.toString());
        out.put("branches", rows);
        out.put("totals", totals);
        return out;
    }

    /**
     * {@code GET /api/branches/dimensions?from=&to=}: posted journal lines that carry a branch, department or cost
     * centre, summed per account and dimension (finance and administrators).
     */
    public Map<String, Object> dimensions(Actor a, String from, String to) {
        a.allow("FINANCE");
        LocalDate f = blank(from) ? Store.today().withDayOfMonth(1) : LocalDate.parse(from);
        LocalDate t = blank(to) ? Store.today() : LocalDate.parse(to);
        require(!t.isBefore(f), "The end date is before the start date");
        return Map.of("from", f.toString(), "to", t.toString(), "rows", s.list("""
                        SELECT l.account,g.name AS account_name,l.branch_id,b.name AS branch_name,l.department_id,
                               d.name AS department_name,l.cost_centre_id,c.name AS cost_centre_name,
                               SUM(l.debit) AS debit,SUM(l.credit) AS credit
                        FROM journal_lines l
                        JOIN journal_entries e ON e.tenant_id=l.tenant_id AND in_company(e.company_id) AND e.id=l.entry_id
                        LEFT JOIN gl_accounts g ON g.tenant_id=l.tenant_id AND g.code=l.account
                        LEFT JOIN branches b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.id=l.branch_id
                        LEFT JOIN departments d ON d.tenant_id=l.tenant_id AND in_company(d.company_id) AND d.id=l.department_id
                        LEFT JOIN cost_centres c ON c.tenant_id=l.tenant_id AND in_company(c.company_id) AND c.id=l.cost_centre_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND e.posting_date BETWEEN ? AND ?
                          AND (l.branch_id IS NOT NULL OR l.department_id IS NOT NULL OR l.cost_centre_id IS NOT NULL)
                        GROUP BY l.account,g.name,l.branch_id,b.name,l.department_id,d.name,l.cost_centre_id,c.name
                        ORDER BY l.account,b.name NULLS FIRST,d.name NULLS FIRST,c.name NULLS FIRST""", a.tenant(), f, t));
    }

    private static BigDecimal round(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }
}
