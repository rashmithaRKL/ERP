package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.catalog.ItemQuery;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.catalog.ScaleLabels;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.FieldAccess;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WarehouseScope;
import lk.dexlanka.erp.serials.SerialLines;
import lk.dexlanka.erp.serials.UnitCodeLookup;
import lk.dexlanka.erp.snapshots.DocumentSnapshots;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The POS read model (V84): the till bootstrap, catalog search and barcode scan, keyset-paged sessions, receipts and
 * returns (newest first; {@code before} = the last id of the previous page), printable receipts, setup lists and the
 * sales report with its CSV export. A CASHIER reads only their own sessions and receipts (a receipt of another
 * cashier is found only by its number, for a return). Cost and margin are left out for roles outside the COST field
 * group ({@link FieldAccess}; the JSON advice removes {@code cost_amount} and {@code margin_amount}, the CSV export
 * leaves the columns out).
 */
@Service
@Transactional(readOnly = true)
public class PosQuery {
    static final int EXPORT_LIMIT = 10_000;

    /** V133: whether the till product {@code i} is a prescription medicine (the cashier is reminded to check). */
    static final String PRESCRIPTION =
            "EXISTS (SELECT 1 FROM item_sale_controls sc WHERE sc.tenant_id=i.tenant_id AND sc.item_id=i.id AND sc.prescription_required) AS prescription_required";

    /** Default cash denominations of the count dialog (LKR notes and coins). */
    static final List<Integer> DENOMINATIONS = List.of(5000, 2000, 1000, 500, 100, 50, 20, 10, 5, 2, 1);

    private final Store s;
    private final PosAccess access;
    private final PosPricing pricing;
    private final PosOverrideService overrides;
    private final WarehouseScope scope;
    private final ScaleLabels scaleLabels;
    private final UnitCodeLookup unitCodes;

    PosQuery(
            Store s,
            PosAccess access,
            PosPricing pricing,
            PosOverrideService overrides,
            WarehouseScope scope,
            ScaleLabels scaleLabels,
            UnitCodeLookup unitCodes) {
        this.s = s;
        this.access = access;
        this.pricing = pricing;
        this.overrides = overrides;
        this.scope = scope;
        this.scaleLabels = scaleLabels;
        this.unitCodes = unitCodes;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    private static void limit(int limit) {
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
    }

    private static Map<String, Object> page(List<Map<String, Object>> rows, int limit, Map<String, Object> extra) {
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        if (extra != null) out.putAll(extra);
        return out;
    }

    /** SQL and arguments built together. */
    private static final class Where {
        final StringBuilder sql = new StringBuilder();
        final List<Object> args = new ArrayList<>();

        Where and(String clause, Object... values) {
            sql.append(" AND ").append(clause);
            args.addAll(List.of(values));
            return this;
        }
    }

    /** Registers the actor reaches: cashiers their assigned ones; everyone within their warehouse scope. */
    private Where registerScope(Actor a, String alias) {
        var w = new Where();
        var snapshot = scope.snapshot(a);
        if (snapshot.restricted())
            w.and("COALESCE(" + alias + ".warehouse_id = ANY(?::text[]), true)", snapshot.warehouseIds());
        if (PosAccess.cashier(a))
            w.and(
                    "EXISTS (SELECT 1 FROM pos_register_cashiers rc WHERE rc.tenant_id=" + alias
                            + ".tenant_id AND rc.register_id=" + alias + ".id AND rc.user_id=?)",
                    a.id());
        return w;
    }

    // ------------------------------------------------------------------ till

    /**
     * Everything the till needs: the registers the actor sells on, the chosen register (first by code when none is
     * given), the actor's open session on it, payment methods, quick keys with their prices, parked carts, approvers;
     * V103 the session's latest receipt whose original was not printed yet ({@code unprinted_receipt}).
     */
    public Map<String, Object> till(Actor a, String registerId) {
        a.allow(PosAccess.TILL);
        var w = registerScope(a, "r");
        var registers = s.list(
                "SELECT r.id,r.code,r.name,r.warehouse_id,w.name AS warehouse_name,r.receipt_width,r.prices_include_tax,r.max_discount_pct,"
                        + "r.second_person_override,r.cash_out_limit,r.void_approval_amount,r.no_sale_requires_approval,"
                        + "r.header_text,r.footer_text,r.receipt_prefix,r.receipt_language FROM pos_registers r "
                        + "JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id WHERE r.tenant_id=? AND r.active"
                        + w.sql + " ORDER BY r.code",
                prepend(a.tenant(), w.args));
        var out = new LinkedHashMap<String, Object>();
        out.put("registers", registers);
        out.put("denominations", DENOMINATIONS);
        out.put("pin_set", overrides.hasPin(a));
        // The register of the caller's own open shift among those it reaches, so the till can open there by default.
        var reachable = registers.stream().map(r -> str(r, "id")).toList();
        out.put(
                "own_session_register_id",
                s
                        .list(
                                "SELECT register_id FROM pos_sessions WHERE tenant_id=? AND cashier_id=? AND status='OPEN' ORDER BY opened_at DESC",
                                a.tenant(),
                                a.id())
                        .stream()
                        .map(r -> str(r, "register_id"))
                        .filter(reachable::contains)
                        .findFirst()
                        .orElse(null));
        Map<String, Object> register = null;
        if (!blank(registerId)) register = access.sellingRegister(a, registerId, false);
        else if (!registers.isEmpty()) register = registers.getFirst();
        out.put("register", register);
        if (register == null) {
            out.put("session", null);
            out.put("methods", List.of());
            out.put("quick_keys", List.of());
            out.put("parked", List.of());
            out.put("unprinted_receipt", null);
            out.put("unprinted_receipts", 0);
            return out;
        }
        String rid = str(register, "id");
        var sessions = s.list("""
                SELECT x.id,x.number,x.status,x.business_date::text AS business_date,x.opening_float,x.opened_at,x.cashier_id,
                       u.name AS cashier FROM pos_sessions x JOIN users u ON u.id=x.cashier_id
                WHERE x.tenant_id=? AND x.register_id=? AND x.status='OPEN'""", a.tenant(), rid);
        var session = sessions.isEmpty() ? null : sessions.getFirst();
        out.put("session", session);
        out.put("session_is_mine", session != null && a.id().equals(session.get("cashier_id")));
        out.put(
                "session_stale",
                session != null && PosAccess.businessDate(session).isBefore(Store.today()));
        out.put("register_recovery_pending", access.recoveryPending(a, rid));
        // V103 (MB-10e): the latest receipt of the caller's own open session (an earlier-day one too) whose original
        // was neither printed nor closed, for the till to recover after a reload or on another device.
        Map<String, Object> unprinted = null;
        long unprintedCount = 0;
        if (session != null && a.id().equals(session.get("cashier_id"))) {
            var rows = s.list("""
                    SELECT id,number,total_amount,change_amount,completed_at,print_attempts,
                           COUNT(*) OVER () AS unprinted_count
                    FROM pos_sales WHERE tenant_id=? AND session_id=? AND receipt_status='PENDING' AND status='COMPLETED'
                    ORDER BY receipt_no DESC LIMIT 1""", a.tenant(), session.get("id"));
            if (!rows.isEmpty()) {
                unprinted = new LinkedHashMap<>(rows.getFirst());
                unprintedCount = ((Number) unprinted.remove("unprinted_count")).longValue();
            }
        }
        out.put("unprinted_receipt", unprinted);
        out.put("unprinted_receipts", unprintedCount);
        out.put("methods", s.list("""
                        SELECT m.id,m.code,m.name,m.type,m.reference_required FROM pos_payment_methods m
                        WHERE m.tenant_id=? AND m.active AND m.type<>'COD'
                          AND (NOT EXISTS (SELECT 1 FROM pos_register_methods r WHERE r.tenant_id=m.tenant_id AND r.register_id=?)
                               OR EXISTS (SELECT 1 FROM pos_register_methods r
                                          WHERE r.tenant_id=m.tenant_id AND r.register_id=? AND r.method_id=m.id))
                        ORDER BY m.sort_order,m.code""", a.tenant(), rid, rid));
        LocalDate date = session == null ? Store.today() : LocalDate.parse(str(session, "business_date"));
        var keys = new ArrayList<Map<String, Object>>();
        for (var k : s.list("""
                SELECT k.id,k.register_id,k.category,k.position,k.label,k.item_id,k.unit,k.charge_code,i.sku,
                       i.serial_tracked,i.serial_format,
                       EXISTS (SELECT 1 FROM item_sale_controls sc WHERE sc.tenant_id=i.tenant_id AND sc.item_id=i.id AND sc.prescription_required) AS prescription_required
                FROM pos_quick_keys k LEFT JOIN items i ON i.tenant_id=k.tenant_id AND i.id=k.item_id
                WHERE k.tenant_id=? AND (k.register_id=? OR k.register_id IS NULL)
                  AND (k.item_id IS NULL OR (i.active AND i.sold_at_pos))
                ORDER BY k.category,k.position,(k.register_id IS NULL)""", a.tenant(), rid)) {
            var e = pricing.entry(
                    a, rid, (String) k.get("item_id"), (String) k.get("unit"), (String) k.get("charge_code"), date);
            var row = new LinkedHashMap<String, Object>(k);
            row.put("unit_price", e == null ? null : e.get("price"));
            row.put("open_price", e != null && Boolean.TRUE.equals(e.get("open_price")));
            keys.add(row);
        }
        out.put("quick_keys", keys);
        out.put("parked", s.list("""
                SELECT p.id,p.note,p.line_count,p.total_amount,p.parked_at,u.name AS parked_by_name FROM pos_parked_sales p
                JOIN users u ON u.id=p.parked_by WHERE p.tenant_id=? AND p.register_id=? AND p.status='PARKED'
                ORDER BY p.parked_at,p.id""", a.tenant(), rid));
        return out;
    }

    private static Object[] prepend(Object first, List<Object> rest) {
        var all = new ArrayList<Object>();
        all.add(first);
        all.addAll(rest);
        return all.toArray();
    }

    /**
     * Items and charges priced on the register today, matched by SKU, name or barcode (at most {@code limit}). V104 adds,
     * for items: {@code type}, {@code stocked}, {@code brand}, {@code category} and {@code subcategory} (the same rule as
     * {@code GET /pos/insights/details}: an item in a child category has its parent as category and its own category as
     * subcategory), {@code category_id}, {@code top_category} (the root), {@code storage_condition} and
     * {@code availability}: {@code AVAILABLE}, {@code OUT_OF_STOCK} (a stocked item or kit with nothing to issue in the
     * register's warehouse) or {@code MADE_TO_ORDER} (booked as a cake order). Items not sold at the till are left out;
     * {@code available} follows the sellable stock rule of {@code GET /pos/insights/details}: released and unexpired
     * base units in the register's warehouse, excluding recall holds and reservations. It is null for an item without
     * stock and counts whole kits from sellable components.
     */
    public Map<String, Object> catalog(Actor a, String registerId, String q, int limit) {
        a.allow(PosAccess.TILL);
        limit(limit);
        var register = access.sellingRegister(a, registerId, false);
        LocalDate date = businessDate(a, registerId);
        String like = "%" + (q == null ? "" : q.strip().toLowerCase()) + "%";
        var rows = s.list(
                """
                SELECT DISTINCT ON (e.kind,COALESCE(e.item_id,e.charge_code),COALESCE(e.unit,''))
                       e.kind,e.item_id,e.unit,e.charge_code,COALESCE(i.name,e.name) AS name,i.sku,e.price AS unit_price,
                       e.open_price,e.min_price,e.max_price,t.code AS tax_code,
                       """ + PosCatalogInsights.SELLABLE + """
                         AS available,
                       i.type,CASE WHEN i.id IS NOT NULL THEN item_type_is_stocked(i.type) END AS stocked,
                       i.brand,i.category_id,COALESCE(parent.name,cat.name) AS category,
                       CASE WHEN parent.id IS NOT NULL THEN cat.name END AS subcategory,rc.top_category,
                       i.storage_condition,i.serial_tracked,i.serial_format,
                       EXISTS (SELECT 1 FROM item_sale_controls sc WHERE sc.tenant_id=i.tenant_id AND sc.item_id=i.id AND sc.prescription_required) AS prescription_required,""" + ItemQuery.IMAGE_VERSION + """
                 AS image_version
                FROM pos_price_entries e
                LEFT JOIN items i ON i.tenant_id=e.tenant_id AND i.id=e.item_id
                LEFT JOIN tax_codes t ON t.tenant_id=e.tenant_id AND t.id=e.tax_code_id
                LEFT JOIN item_categories cat ON cat.tenant_id=i.tenant_id AND cat.id=i.category_id
                LEFT JOIN item_categories parent ON parent.tenant_id=cat.tenant_id AND parent.id=cat.parent_id
                """ + ItemQuery.CATEGORY_ROOT + """
                WHERE e.tenant_id=? AND e.active AND e.effective_from<=? AND (e.effective_to IS NULL OR e.effective_to>=?)
                  AND (e.register_id=? OR e.register_id IS NULL) AND (i.id IS NULL OR (i.active AND i.sold_at_pos))
                  AND (e.branch_id IS NULL OR e.branch_id=branch_of_warehouse(e.tenant_id,?))
                  AND (lower(COALESCE(i.name,e.name)) LIKE ? OR lower(COALESCE(i.sku,e.charge_code)) LIKE ?
                       OR EXISTS (SELECT 1 FROM item_barcodes b WHERE b.tenant_id=e.tenant_id AND b.item_id=e.item_id AND b.barcode=?))
                ORDER BY e.kind,COALESCE(e.item_id,e.charge_code),COALESCE(e.unit,''),(e.register_id IS NULL),(e.branch_id IS NULL),e.effective_from DESC
                LIMIT ?""",
                register.get("warehouse_id"),
                date,
                register.get("warehouse_id"),
                date,
                a.tenant(),
                date,
                date,
                registerId,
                register.get("warehouse_id"),
                like,
                like,
                q == null ? "" : q.strip(),
                limit);
        for (var row : rows) if (row.get("item_id") != null) row.put("availability", availability(row));
        return Map.of("items", rows, "business_date", date.toString());
    }

    /** V104 {@code availability} of a catalog row from its type and {@code available}. */
    static String availability(Map<String, Object> row) {
        Object type = row.get("type");
        if (ItemTypes.madeToOrder(type)) return "MADE_TO_ORDER";
        if (!ItemTypes.movesStock(type)) return "AVAILABLE";
        return row.get("available") instanceof Number n && n.doubleValue() > 0 ? "AVAILABLE" : "OUT_OF_STOCK";
    }

    /** A scanned barcode or scale label and the item's applicable price on the register. */
    public Map<String, Object> scan(Actor a, String registerId, String code) {
        a.allow(PosAccess.TILL);
        var register = access.sellingRegister(a, registerId, false);
        String barcode = code == null ? "" : code.strip();
        var rows = s.list("""
                SELECT b.barcode,b.item_id,COALESCE(b.unit_code,i.uom) AS unit,i.sku,i.name,i.active,i.sold_at_pos
                FROM item_barcodes b JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.item_id
                WHERE b.tenant_id=? AND b.barcode=?""", a.tenant(), barcode);
        var out = new LinkedHashMap<String, Object>();
        // V122: a unit's own code (its serial) adds that exact unit; a sold or unsellable unit is a 409 with the
        // reason.
        var unit = rows.isEmpty() ? unitCodes.resolve(a, barcode, str(register, "warehouse_id")) : null;
        if (unit != null) {
            var row = s.one(
                    "SELECT sku,name,uom,active FROM items WHERE tenant_id=? AND id=?", a.tenant(), unit.itemId());
            if (!Boolean.TRUE.equals(row.get("active")))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No item has barcode " + code);
            out.put("barcode", barcode);
            out.put("item_id", unit.itemId());
            out.put("unit", row.get("uom"));
            out.put("sku", row.get("sku"));
            out.put("name", row.get("name"));
            out.put("unit_serial", unit.serial());
        } else if (rows.isEmpty()) {
            var weighed = scaleLabels.resolve(a, barcode);
            if (weighed == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No item has barcode " + code);
            out.put("barcode", barcode);
            out.put("item_id", weighed.itemId());
            out.put("unit", weighed.unit());
            out.put("sku", weighed.sku());
            out.put("name", weighed.name());
            out.put("quantity", weighed.quantity());
        } else {
            out.putAll(rows.getFirst());
            if (!Boolean.TRUE.equals(out.remove("active"))) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No item has barcode " + code);
            }
            out.remove("sold_at_pos");
        }
        // V104: the item's type, and items kept off the till (sold_at_pos false) are refused.
        var item = s.one(
                "SELECT type,sold_at_pos,serial_tracked,serial_format," + ItemQuery.IMAGE_VERSION + " AS image_version,"
                        + PRESCRIPTION + " FROM items i WHERE tenant_id=? AND id=?",
                a.tenant(),
                str(out, "item_id"));
        require(Boolean.TRUE.equals(item.get("sold_at_pos")), "SKU " + out.get("sku") + " is not sold at the till");
        out.put("type", item.get("type"));
        out.put("stocked", ItemTypes.stocked(item.get("type")));
        out.put("serial_tracked", item.get("serial_tracked")); // V112 (MB-6b)
        out.put("serial_format", item.get("serial_format"));
        out.put("image_version", item.get("image_version")); // MB-6g
        out.put("prescription_required", item.get("prescription_required")); // V133
        var e = pricing.entry(a, registerId, str(out, "item_id"), str(out, "unit"), null, businessDate(a, registerId));
        if (e == null)
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "SKU " + out.get("sku") + " has no price in " + out.get("unit") + " on this register");
        out.put("unit_price", e.get("price"));
        out.put("open_price", e.get("open_price"));
        out.put("min_price", e.get("min_price"));
        out.put("max_price", e.get("max_price"));
        return out;
    }

    /** Active customers matching a name: the till's named-customer picker (TILL roles; no supplier is listed). */
    public Map<String, Object> customers(Actor a, String q, int limit) {
        a.allow(PosAccess.TILL);
        limit(limit);
        String like = "%" + (q == null ? "" : q.strip().toLowerCase()) + "%";
        return Map.of(
                "items",
                s.list(
                        "SELECT id,name,email FROM partners WHERE tenant_id=? AND type='CUSTOMER' AND active AND lower(name) LIKE ? ORDER BY name,id LIMIT ?",
                        a.tenant(),
                        like,
                        limit));
    }

    private LocalDate businessDate(Actor a, String registerId) {
        var open = s.list(
                "SELECT business_date FROM pos_sessions WHERE tenant_id=? AND register_id=? AND status='OPEN'",
                a.tenant(),
                registerId);
        return open.isEmpty()
                ? Store.today()
                : LocalDate.parse(String.valueOf(open.getFirst().get("business_date")));
    }

    // ------------------------------------------------------------------ sessions

    public Map<String, Object> sessions(Actor a, String status, String registerId, int limit, String before) {
        a.allow(PosAccess.READERS);
        limit(limit);
        var w = registerScope(a, "r");
        if (PosAccess.cashier(a)) w.and("x.cashier_id=?", a.id());
        if (!blank(registerId)) w.and("x.register_id=?", registerId);
        var today = Store.today();
        var countArgs = new ArrayList<Object>(w.args);
        countArgs.addFirst(a.tenant());
        var counts = s.one(
                "SELECT COUNT(*) FILTER (WHERE x.status='OPEN') AS open,COUNT(*) FILTER (WHERE x.status='REVIEW') AS review,"
                        + "COUNT(*) FILTER (WHERE x.status='CLOSED') AS closed,"
                        + "COUNT(*) FILTER (WHERE x.status='OPEN' AND x.business_date<?) AS stale "
                        + "FROM pos_sessions x JOIN pos_registers r ON r.tenant_id=x.tenant_id AND r.id=x.register_id WHERE x.tenant_id=?"
                        + w.sql,
                prepend(today, countArgs));
        if ("stale".equalsIgnoreCase(status)) w.and("x.status='OPEN' AND x.business_date<?", today);
        else if (!blank(status) && !"all".equalsIgnoreCase(status)) w.and("x.status=?", status.toUpperCase());
        if (!blank(before))
            w.and(
                    "(x.opened_at,x.id) < (SELECT y.opened_at,y.id FROM pos_sessions y WHERE y.tenant_id=x.tenant_id AND y.id=?)",
                    before);
        w.args.add(limit + 1);
        var rows = s.list("""
                SELECT x.id,x.number,x.status,x.business_date::text AS business_date,x.opening_float,x.opened_at,x.closed_at,
                       x.expected_cash,x.counted_cash,x.variance,r.code AS register_code,r.name AS register_name,u.name AS cashier,
                       (SELECT COUNT(*) FROM pos_sales p WHERE p.tenant_id=x.tenant_id AND p.session_id=x.id AND p.status='COMPLETED') AS sales,
                       (SELECT COALESCE(SUM(p.total_amount),0) FROM pos_sales p WHERE p.tenant_id=x.tenant_id AND p.session_id=x.id AND p.status='COMPLETED') AS total_amount,
                       (SELECT COUNT(*) FROM pos_sales p WHERE p.tenant_id=x.tenant_id AND p.session_id=x.id AND p.offline_no IS NOT NULL) AS offline_sales,
                       (SELECT COUNT(*) FROM pos_offline_sales o WHERE o.tenant_id=x.tenant_id AND o.session_id=x.id AND o.review_status='OPEN') AS offline_review,
                       CASE WHEN x.status='OPEN' THEN (SELECT COALESCE(SUM(b.queued),0) FROM pos_offline_blocks b
                            WHERE b.tenant_id=x.tenant_id AND b.register_id=x.register_id AND b.status='ACTIVE') ELSE 0 END AS waiting_sync
                FROM pos_sessions x JOIN pos_registers r ON r.tenant_id=x.tenant_id AND r.id=x.register_id
                JOIN users u ON u.id=x.cashier_id WHERE x.tenant_id=?""" + w.sql + " ORDER BY x.opened_at DESC,x.id DESC LIMIT ?", prepend(a.tenant(), w.args));
        if (PosAccess.cashier(a)) for (var r : rows) if ("OPEN".equals(r.get("status"))) r.remove("expected_cash");
        return page(rows, limit, Map.of("counts", counts));
    }

    /** The cash movements and receipts of one session (the report is {@code PosSessionService.report}). */
    public Map<String, Object> sessionActivity(Actor a, String sessionId) {
        a.allow(PosAccess.READERS);
        access.session(a, sessionId, false);
        var out = new LinkedHashMap<String, Object>();
        out.put("movements", s.list("""
                SELECT m.id,m.number,m.kind,m.amount,m.account,m.reason,m.created_at,u.name AS created_by_name,
                       ap.name AS approved_by_name
                FROM pos_cash_movements m JOIN users u ON u.id=m.created_by
                LEFT JOIN pos_overrides o ON o.tenant_id=m.tenant_id AND o.id=m.override_id
                LEFT JOIN users ap ON ap.tenant_id=o.tenant_id AND ap.id=o.approved_by
                WHERE m.tenant_id=? AND m.session_id=? ORDER BY m.created_at,m.id""", a.tenant(), sessionId));
        out.put("receipts", s.list("""
                SELECT p.id,p.number,p.status,p.customer_name,p.total_amount,p.completed_at FROM pos_sales p
                WHERE p.tenant_id=? AND p.session_id=? ORDER BY p.receipt_no NULLS LAST,p.offline_no""", a.tenant(), sessionId));
        out.put(
                "returns",
                s.list(
                        "SELECT r.id,r.number,r.kind,r.total_amount,r.reason,r.created_at FROM pos_returns r WHERE r.tenant_id=? AND r.session_id=? ORDER BY r.return_no",
                        a.tenant(),
                        sessionId));
        out.put("voids", s.list("""
                SELECT v.kind,v.description,v.quantity,v.amount,v.reason,v.created_at,ap.name AS approved_by_name
                FROM pos_void_events v
                LEFT JOIN pos_overrides o ON o.tenant_id=v.tenant_id AND o.id=v.override_id
                LEFT JOIN users ap ON ap.tenant_id=o.tenant_id AND ap.id=o.approved_by
                WHERE v.tenant_id=? AND v.session_id=? ORDER BY v.created_at,v.id""", a.tenant(), sessionId));
        return out;
    }

    // ------------------------------------------------------------------ receipts

    public Map<String, Object> sales(
            Actor a, String status, String registerId, String q, String from, String to, int limit, String before) {
        a.allow(PosAccess.READERS);
        limit(limit);
        var w = salesWhere(a, status, registerId, q, from, to);
        var counts = s.one(
                "SELECT COUNT(*) AS receipts,COALESCE(SUM(p.total_amount) FILTER (WHERE p.status='COMPLETED'),0) AS total_amount "
                        + "FROM pos_sales p JOIN pos_registers r ON r.tenant_id=p.tenant_id AND r.id=p.register_id WHERE p.tenant_id=?"
                        + w.sql,
                prepend(a.tenant(), w.args));
        if (!blank(before))
            w.and(
                    "(p.completed_at,p.id) < (SELECT y.completed_at,y.id FROM pos_sales y WHERE y.tenant_id=p.tenant_id AND y.id=?)",
                    before);
        w.args.add(limit + 1);
        var rows = s.list(
                SALE_COLUMNS + w.sql + " ORDER BY p.completed_at DESC,p.id DESC LIMIT ?", prepend(a.tenant(), w.args));
        return page(rows, limit, Map.of("counts", counts));
    }

    private static final String SALE_COLUMNS = """
            SELECT p.id,p.number,p.status,p.business_date::text AS business_date,p.customer_id,p.customer_name,p.line_count,
                   p.subtotal,p.discount_total,p.net_amount,p.tax_amount,p.total_amount,p.change_amount,p.cost_amount,
                   p.total_amount-p.tax_amount-p.cost_amount AS margin_amount,p.completed_at,p.print_count,
                   r.code AS register_code,x.number AS session_number,u.name AS cashier,
                   (SELECT string_agg(m.name,', ' ORDER BY t.line_no) FROM pos_sale_tenders t JOIN pos_payment_methods m ON m.tenant_id=t.tenant_id AND m.id=t.method_id
                    WHERE t.tenant_id=p.tenant_id AND t.sale_id=p.id) AS methods
            FROM pos_sales p JOIN pos_registers r ON r.tenant_id=p.tenant_id AND r.id=p.register_id
            JOIN pos_sessions x ON x.tenant_id=p.tenant_id AND x.id=p.session_id
            JOIN users u ON u.id=p.cashier_id WHERE p.tenant_id=?""";

    private Where salesWhere(Actor a, String status, String registerId, String q, String from, String to) {
        var w = registerScope(a, "r");
        if (PosAccess.cashier(a)) w.and("p.cashier_id=?", a.id());
        if (!blank(registerId)) w.and("p.register_id=?", registerId);
        if (!blank(status) && !status.equals("all")) w.and("p.status=?", status.toUpperCase());
        if (!blank(q)) {
            String like = "%" + q.strip().toLowerCase() + "%";
            w.and("(lower(p.number) LIKE ? OR lower(p.customer_name) LIKE ?)", like, like);
        }
        if (!blank(from)) w.and("p.business_date>=?", LocalDate.parse(from));
        if (!blank(to)) w.and("p.business_date<=?", LocalDate.parse(to));
        return w;
    }

    /** One receipt row the actor may read: a cashier their own (404 otherwise). */
    Map<String, Object> sale(Actor a, String saleId) {
        var rows = s.list("SELECT * FROM pos_sales WHERE tenant_id=? AND id=?", a.tenant(), saleId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Receipt not found");
        var sale = rows.getFirst();
        access.register(a, str(sale, "register_id"), false);
        if (PosAccess.cashier(a) && !a.id().equals(sale.get("cashier_id")))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Receipt not found");
        return sale;
    }

    public Map<String, Object> saleDetail(Actor a, String saleId) {
        a.allow(PosAccess.READERS);
        sale(a, saleId);
        return receipt(a, saleId, false);
    }

    /**
     * A receipt found by its number for a return (TILL roles; any cashier's receipt on a register the actor uses):
     * the lines with what is left to return.
     */
    public Map<String, Object> lookup(Actor a, String number) {
        a.allow(PosAccess.TILL);
        var rows = s.list(
                "SELECT id,register_id FROM pos_sales WHERE tenant_id=? AND number=?",
                a.tenant(),
                number == null ? "" : number.strip().toUpperCase());
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No receipt " + number);
        access.register(a, str(rows.getFirst(), "register_id"), false);
        return receipt(a, str(rows.getFirst(), "id"), false);
    }

    /** Printed receipt fields taken from the snapshot once a sale or return has posted (V100). */
    private static final Map<String, String> PRINTED = Map.of(
            "company", "seller_name",
            "register_name", "register_name",
            "header_text", "receipt_header",
            "footer_text", "receipt_footer",
            "customer_name", "party_name");

    /** The printable receipt ({@code copy}: a reprint, printed "COPY"). */
    Map<String, Object> receipt(Actor a, String saleId, boolean copy) {
        String t = a.tenant();
        var sale = s.one("""
                SELECT p.*,p.business_date::text AS business_date,r.code AS register_code,r.name AS register_name,
                       r.receipt_width,r.receipt_language,r.header_text,r.footer_text,x.number AS session_number,
                       u.name AS cashier,
                       tn.name AS company,i.number AS invoice_number,vb.name AS voided_by_name,
                       pickup.number AS pickup_number
                FROM pos_sales p JOIN pos_registers r ON r.tenant_id=p.tenant_id AND r.id=p.register_id
                JOIN pos_sessions x ON x.tenant_id=p.tenant_id AND x.id=p.session_id
                JOIN users u ON u.id=p.cashier_id JOIN tenants tn ON tn.id=p.tenant_id
                LEFT JOIN customer_invoices i ON i.tenant_id=p.tenant_id AND in_company(i.company_id) AND i.id=p.invoice_id
                LEFT JOIN users vb ON vb.id=p.voided_by
                LEFT JOIN pos_pickup_collections pc ON pc.tenant_id=p.tenant_id AND pc.sale_id=p.id
                LEFT JOIN pos_pickup_orders pickup ON pickup.tenant_id=pc.tenant_id AND pickup.id=pc.pickup_id
                WHERE p.tenant_id=? AND p.id=?""", t, saleId);
        var lines = s.list("""
                SELECT l.id,l.line_no,l.kind,l.item_id,l.charge_code,l.description,l.unit,l.quantity,l.list_price,l.unit_price,
                       l.line_discount,l.sale_discount,l.amount,l.net_amount,l.tax_amount,l.gross_amount,c.code AS tax_code,
                       l.cost_amount,l.returned_quantity,l.quantity-l.returned_quantity AS returnable,i.sku,
                       l.factor,l.base_quantity,i.serial_tracked,i.serial_format
                FROM pos_sale_lines l LEFT JOIN tax_codes c ON c.tenant_id=l.tenant_id AND c.id=l.tax_code_id
                LEFT JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                WHERE l.tenant_id=? AND l.sale_id=? ORDER BY l.line_no""", t, saleId);
        SerialLines.addSoldSerials(s, t, lines); // V112 (MB-6b): serials and returnable_serials per line
        var tax = s.list("""
                SELECT l.tax_code_id,COALESCE(c.code,'Untaxed') AS code,SUM(l.net_amount) AS net_amount,SUM(l.tax_amount) AS tax_amount
                FROM pos_sale_lines l LEFT JOIN tax_codes c ON c.tenant_id=l.tenant_id AND c.id=l.tax_code_id
                WHERE l.tenant_id=? AND l.sale_id=? GROUP BY l.tax_code_id,c.code ORDER BY c.code""", t, saleId);
        // The seller, register texts, items and tax codes as they were when the sale completed (V100).
        var snapshot = DocumentSnapshots.find(s, t, DocumentSnapshots.POS_SALE, saleId);
        DocumentSnapshots.overlay(sale, snapshot, PRINTED);
        DocumentSnapshots.overlayLines(lines, snapshot, Map.of("tax_code", "tax_code", "sku", "sku"), List.of());
        DocumentSnapshots.overlayCodes(tax, snapshot, "tax_code_id", "code", null);
        var out = new LinkedHashMap<String, Object>();
        out.put("copy", copy);
        out.put("sale", sale);
        out.put("lines", lines);
        out.put("tenders", s.list("""
                SELECT t.line_no,t.method_id,m.code,
                       CASE WHEN t.line_no=1 AND t.type='STORE_CREDIT' AND pc.advance_applied>0
                         THEN 'Pickup advance' ELSE m.name END AS name,
                       t.type,t.amount,t.tendered,t.reference,t.card_last4,t.approval_code,t.refunded_amount,
                       bt.status AS transfer_status
                FROM pos_sale_tenders t JOIN pos_payment_methods m ON m.tenant_id=t.tenant_id AND m.id=t.method_id
                LEFT JOIN pos_pickup_collections pc ON pc.tenant_id=t.tenant_id AND pc.sale_id=t.sale_id
                LEFT JOIN pos_bank_transfers bt ON bt.tenant_id=t.tenant_id AND bt.tender_id=t.id
                WHERE t.tenant_id=? AND t.sale_id=? ORDER BY t.line_no""", t, saleId));
        out.put("tax", tax);
        out.put(
                "returns",
                s.list(
                        "SELECT id,number,kind,total_amount,created_at FROM pos_returns WHERE tenant_id=? AND sale_id=? ORDER BY return_no",
                        t,
                        saleId));
        out.put("snapshot", DocumentSnapshots.printed(snapshot));
        return out;
    }

    // ------------------------------------------------------------------ returns

    public Map<String, Object> returns(Actor a, String registerId, String q, int limit, String before) {
        a.allow(PosAccess.READERS);
        limit(limit);
        var w = registerScope(a, "g");
        if (PosAccess.cashier(a)) w.and("r.created_by=?", a.id());
        if (!blank(registerId)) w.and("r.register_id=?", registerId);
        if (!blank(q)) {
            String like = "%" + q.strip().toLowerCase() + "%";
            w.and("(lower(r.number) LIKE ? OR lower(COALESCE(p.number,'')) LIKE ?)", like, like);
        }
        if (!blank(before))
            w.and(
                    "(r.created_at,r.id) < (SELECT y.created_at,y.id FROM pos_returns y WHERE y.tenant_id=r.tenant_id AND y.id=?)",
                    before);
        w.args.add(limit + 1);
        var rows = s.list("""
                SELECT r.id,r.number,r.kind,r.business_date::text AS business_date,r.reason,r.net_amount,r.tax_amount,r.total_amount,
                       r.cost_amount,r.created_at,p.number AS sale_number,g.code AS register_code,u.name AS created_by_name,
                       (SELECT string_agg(m.name,', ' ORDER BY f.line_no) FROM pos_refunds f JOIN pos_payment_methods m ON m.tenant_id=f.tenant_id AND m.id=f.method_id
                        WHERE f.tenant_id=r.tenant_id AND f.return_id=r.id) AS methods
                FROM pos_returns r JOIN pos_registers g ON g.tenant_id=r.tenant_id AND g.id=r.register_id
                LEFT JOIN pos_sales p ON p.tenant_id=r.tenant_id AND p.id=r.sale_id
                JOIN users u ON u.id=r.created_by WHERE r.tenant_id=?""" + w.sql + " ORDER BY r.created_at DESC,r.id DESC LIMIT ?", prepend(a.tenant(), w.args));
        return page(rows, limit, null);
    }

    public Map<String, Object> returnDetail(Actor a, String id) {
        a.allow(PosAccess.READERS);
        var r = s.one("SELECT register_id,created_by FROM pos_returns WHERE tenant_id=? AND id=?", a.tenant(), id);
        access.register(a, str(r, "register_id"), false);
        if (PosAccess.cashier(a) && !a.id().equals(r.get("created_by")))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Return not found");
        return returnReceipt(a, id);
    }

    /** The printable return receipt with its lines, refunds and the journal lines (back office). */
    Map<String, Object> returnReceipt(Actor a, String id) {
        String t = a.tenant();
        var ret = s.one("""
                SELECT r.*,r.business_date::text AS business_date,g.code AS register_code,g.name AS register_name,
                       g.receipt_width,g.receipt_language,g.header_text,g.footer_text,p.number AS sale_number,
                       u.name AS created_by_name,
                       tn.name AS company,c.name AS customer_name
                FROM pos_returns r JOIN pos_registers g ON g.tenant_id=r.tenant_id AND g.id=r.register_id
                LEFT JOIN pos_sales p ON p.tenant_id=r.tenant_id AND p.id=r.sale_id JOIN users u ON u.id=r.created_by
                JOIN tenants tn ON tn.id=r.tenant_id LEFT JOIN partners c ON c.tenant_id=r.tenant_id AND c.id=r.customer_id
                WHERE r.tenant_id=? AND r.id=?""", t, id);
        var lines = s.list("""
                SELECT l.id,l.line_no,l.kind,l.description,l.unit,l.quantity,l.amount,l.net_amount,l.tax_amount,l.gross_amount,
                       l.restock,l.cost_amount,c.code AS tax_code
                FROM pos_return_lines l LEFT JOIN tax_codes c ON c.tenant_id=l.tenant_id AND c.id=l.tax_code_id
                WHERE l.tenant_id=? AND l.return_id=? ORDER BY l.line_no""", t, id);
        var snapshot = DocumentSnapshots.find(s, t, DocumentSnapshots.POS_RETURN, id);
        DocumentSnapshots.overlay(ret, snapshot, PRINTED);
        // A return without a customer keeps customer_name null, as before V100.
        if (snapshot != null)
            ret.put("customer_name", snapshot.get("party_id") == null ? null : snapshot.get("party_name"));
        DocumentSnapshots.overlayLines(lines, snapshot, Map.of("tax_code", "tax_code"), List.of());
        var out = new LinkedHashMap<String, Object>();
        out.put("return", ret);
        out.put("lines", lines);
        out.put("refunds", s.list("""
                SELECT f.line_no,m.code,m.name,f.type,f.amount,f.reference,cr.number AS receipt_number
                FROM pos_refunds f JOIN pos_payment_methods m ON m.tenant_id=f.tenant_id AND m.id=f.method_id
                LEFT JOIN customer_receipts cr ON cr.tenant_id=f.tenant_id AND in_company(cr.company_id) AND cr.id=f.receipt_id
                WHERE f.tenant_id=? AND f.return_id=? ORDER BY f.line_no""", t, id));
        out.put("snapshot", DocumentSnapshots.printed(snapshot));
        return out;
    }

    // ------------------------------------------------------------------ setup lists

    public Map<String, Object> registers(Actor a) {
        a.allow(PosAccess.BACK_OFFICE);
        var w = registerScope(a, "r");
        var rows = s.list("""
                SELECT r.id,r.code,r.name,r.warehouse_id,w.name AS warehouse_name,r.receipt_prefix,r.receipt_width,
                       r.receipt_language,r.header_text,
                       r.footer_text,r.prices_include_tax,r.max_discount_pct,r.second_person_override,r.variance_threshold,
                       r.cash_out_limit,r.void_approval_amount,r.no_sale_requires_approval,r.active,r.last_receipt_no,
                       (SELECT x.number FROM pos_sessions x WHERE x.tenant_id=r.tenant_id AND x.register_id=r.id AND x.status='OPEN') AS open_session
                FROM pos_registers r JOIN warehouses w ON w.tenant_id=r.tenant_id AND w.id=r.warehouse_id
                WHERE r.tenant_id=?""" + w.sql + " ORDER BY r.code", prepend(a.tenant(), w.args));
        for (var r : rows) {
            r.put(
                    "cashiers",
                    s.list(
                            "SELECT u.id,u.name,u.role FROM pos_register_cashiers c JOIN users u ON u.id=c.user_id WHERE c.tenant_id=? AND c.register_id=? ORDER BY u.name",
                            a.tenant(),
                            r.get("id")));
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("items", rows);
        out.put(
                "users",
                s.list(
                        "SELECT id,name,role FROM users WHERE tenant_id=? AND active AND role IN ('CASHIER','SALES','ADMIN') ORDER BY name",
                        a.tenant()));
        out.put(
                "warehouses",
                s.list("SELECT id,name,kind FROM warehouses WHERE tenant_id=? AND active ORDER BY name", a.tenant()));
        return out;
    }

    public Map<String, Object> methods(Actor a) {
        a.allow(PosAccess.BACK_OFFICE);
        return Map.of(
                "items",
                s.list("""
                        SELECT m.id,m.code,m.name,m.type,m.account,g.name AS account_name,m.reference_required,m.active,m.sort_order
                        FROM pos_payment_methods m LEFT JOIN gl_accounts g ON g.tenant_id=m.tenant_id AND g.code=m.account
                        WHERE m.tenant_id=? ORDER BY m.sort_order,m.code""", a.tenant()),
                "accounts",
                s.list(
                        "SELECT code,name FROM gl_accounts WHERE tenant_id=? AND type='ASSET' AND postable AND active AND code NOT IN ('POS_CASH','ACCOUNTS_RECEIVABLE') ORDER BY code",
                        a.tenant()));
    }

    public Map<String, Object> prices(Actor a, String q, String registerId, int limit, String before) {
        a.allow(PosAccess.BACK_OFFICE);
        limit(limit);
        var w = new Where();
        if (!blank(registerId)) w.and("e.register_id=?", registerId);
        // V132: another company's branch prices are not this company's business.
        w.and(
                "(e.branch_id IS NULL OR EXISTS (SELECT 1 FROM branches b WHERE b.tenant_id=e.tenant_id AND in_company(b.company_id) AND b.id=e.branch_id))");
        if (!blank(q)) {
            String like = "%" + q.strip().toLowerCase() + "%";
            w.and("(lower(COALESCE(i.name,e.name)) LIKE ? OR lower(COALESCE(i.sku,e.charge_code)) LIKE ?)", like, like);
        }
        if (!blank(before))
            w.and(
                    "(e.created_at,e.id) < (SELECT y.created_at,y.id FROM pos_price_entries y WHERE y.tenant_id=e.tenant_id AND y.id=?)",
                    before);
        w.args.add(limit + 1);
        var rows = s.list(
                """
                SELECT e.id,e.kind,e.item_id,i.sku,COALESCE(i.name,e.name) AS name,e.unit,e.charge_code,e.register_id,
                       r.code AS register_code,e.price AS unit_price,e.open_price,e.min_price,e.max_price,t.code AS tax_code,
                       e.income_account,e.effective_from::text AS effective_from,e.effective_to::text AS effective_to,e.active,
                       (e.active AND e.effective_from<=? AND (e.effective_to IS NULL OR e.effective_to>=?)) AS current,
                       e.branch_id,(SELECT b.name FROM branches b WHERE b.tenant_id=e.tenant_id AND in_company(b.company_id) AND b.id=e.branch_id) AS branch_name
                FROM pos_price_entries e LEFT JOIN items i ON i.tenant_id=e.tenant_id AND i.id=e.item_id
                LEFT JOIN pos_registers r ON r.tenant_id=e.tenant_id AND r.id=e.register_id
                LEFT JOIN tax_codes t ON t.tenant_id=e.tenant_id AND t.id=e.tax_code_id
                WHERE e.tenant_id=?""" + w.sql + " ORDER BY e.created_at DESC,e.id DESC LIMIT ?",
                prepend2(Store.today(), Store.today(), a.tenant(), w.args));
        return page(rows, limit, null);
    }

    private static Object[] prepend2(Object a, Object b, Object c, List<Object> rest) {
        var all = new ArrayList<Object>(List.of(a, b, c));
        all.addAll(rest);
        return all.toArray();
    }

    public Map<String, Object> quickKeys(Actor a, String registerId) {
        a.allow(PosAccess.BACK_OFFICE);
        return Map.of(
                "items",
                s.list("""
                        SELECT k.id,k.register_id,r.code AS register_code,k.category,k.position,k.label,k.item_id,i.sku,k.unit,k.charge_code
                        FROM pos_quick_keys k LEFT JOIN items i ON i.tenant_id=k.tenant_id AND i.id=k.item_id
                        LEFT JOIN pos_registers r ON r.tenant_id=k.tenant_id AND r.id=k.register_id
                        WHERE k.tenant_id=? AND (?::text IS NULL OR k.register_id=? OR k.register_id IS NULL)
                        ORDER BY k.category,k.position""", a.tenant(), blank(registerId) ? null : registerId, blank(registerId) ? null : registerId));
    }

    // ------------------------------------------------------------------ reports

    /**
     * The sales report between two business dates (inclusive): per day and register, per payment method (net of
     * refunds), per cashier, the till sessions with their over/short, overrides used and void events.
     */
    public Map<String, Object> report(Actor a, String from, String to, String registerId) {
        return report(a, from, to, registerId, null);
    }

    /** V132: {@code branchId} narrows the report to the registers at the branch's site (the overview's filter). */
    public Map<String, Object> report(Actor a, String from, String to, String registerId, String branchId) {
        a.allow(PosAccess.BACK_OFFICE);
        LocalDate f = blank(from) ? Store.today().minusDays(6) : LocalDate.parse(from);
        LocalDate t = blank(to) ? Store.today() : LocalDate.parse(to);
        require(!t.isBefore(f), "The end date is before the start date");
        require(f.plusDays(366).isAfter(t), "Choose at most a year");
        var w = registerScope(a, "g");
        if (!blank(registerId)) w.and("g.id=?", registerId);
        if (!blank(branchId))
            w.and(
                    "g.warehouse_id IN (SELECT wh.id FROM branches b JOIN warehouses wh ON wh.tenant_id=b.tenant_id AND wh.factory_id=b.site_id WHERE b.tenant_id=g.tenant_id AND in_company(b.company_id) AND b.id=?)",
                    branchId);
        var out = new LinkedHashMap<String, Object>();
        out.put("from", f.toString());
        out.put("to", t.toString());
        out.put(
                "days",
                s.list(
                        DAYS_SQL + w.sql + " GROUP BY d.business_date,g.code ORDER BY d.business_date DESC,g.code",
                        prepend3(a.tenant(), f, t, a.tenant(), f, t, w.args)));
        out.put(
                "methods",
                s.list(
                        """
                SELECT m.code,m.name,m.type,SUM(d.taken) AS taken,SUM(d.refunded) AS refunded,SUM(d.taken-d.refunded) AS net FROM (
                  SELECT p.tenant_id,p.register_id,t.method_id,t.amount AS taken,0 AS refunded FROM pos_sale_tenders t
                  JOIN pos_sales p ON p.tenant_id=t.tenant_id AND p.id=t.sale_id WHERE p.tenant_id=? AND p.business_date BETWEEN ? AND ?
                  UNION ALL
                  SELECT r.tenant_id,r.register_id,f.method_id,0,f.amount FROM pos_refunds f
                  JOIN pos_returns r ON r.tenant_id=f.tenant_id AND r.id=f.return_id WHERE r.tenant_id=? AND r.business_date BETWEEN ? AND ?) d
                JOIN pos_payment_methods m ON m.tenant_id=d.tenant_id AND m.id=d.method_id
                JOIN pos_registers g ON g.tenant_id=d.tenant_id AND g.id=d.register_id WHERE true""" + w.sql + " GROUP BY m.code,m.name,m.type,m.sort_order ORDER BY m.sort_order,m.code",
                        prepend3(a.tenant(), f, t, a.tenant(), f, t, w.args)));
        out.put("cashiers", s.list("""
                SELECT u.name AS cashier,COUNT(*) FILTER (WHERE p.status='COMPLETED') AS receipts,
                       COALESCE(SUM(p.total_amount) FILTER (WHERE p.status='COMPLETED'),0) AS total_amount,
                       COUNT(*) FILTER (WHERE p.status='VOIDED') AS voided
                FROM pos_sales p JOIN users u ON u.id=p.cashier_id JOIN pos_registers g ON g.tenant_id=p.tenant_id AND g.id=p.register_id
                WHERE p.tenant_id=? AND p.business_date BETWEEN ? AND ?""" + w.sql + " GROUP BY u.name ORDER BY u.name", args(a, f, t, w)));
        out.put(
                "sessions",
                s.list("""
                SELECT x.id,x.number,x.status,x.business_date::text AS business_date,g.code AS register_code,u.name AS cashier,
                       x.opening_float,x.expected_cash,x.counted_cash,x.variance,x.review_note
                FROM pos_sessions x JOIN pos_registers g ON g.tenant_id=x.tenant_id AND g.id=x.register_id JOIN users u ON u.id=x.cashier_id
                WHERE x.tenant_id=? AND x.business_date BETWEEN ? AND ?""" + w.sql + " ORDER BY x.business_date DESC,x.number LIMIT 200", args(a, f, t, w)));
        out.put("overrides", s.list("""
                SELECT o.action,COUNT(*) AS used,COALESCE(SUM(o.amount),0) AS amount FROM pos_overrides o
                JOIN pos_registers g ON g.tenant_id=o.tenant_id AND g.id=o.register_id
                WHERE o.tenant_id=? AND o.status='USED' AND o.used_at::date BETWEEN ? AND ?""" + w.sql + " GROUP BY o.action ORDER BY o.action", args(a, f, t, w)));
        out.put("voids", s.one("""
                SELECT COUNT(*) AS events,COALESCE(SUM(v.amount),0) AS amount FROM pos_void_events v
                JOIN pos_registers g ON g.tenant_id=v.tenant_id AND g.id=v.register_id
                JOIN pos_sessions x ON x.tenant_id=v.tenant_id AND x.id=v.session_id
                WHERE v.tenant_id=? AND x.business_date BETWEEN ? AND ?""" + w.sql, args(a, f, t, w)));
        return out;
    }

    private static final String DAYS_SQL = """
            SELECT d.business_date::text AS business_date,g.code AS register_code,SUM(d.receipts) AS receipts,SUM(d.sales) AS sales_amount,
                   SUM(d.discounts) AS discount_total,SUM(d.tax) AS tax_amount,SUM(d.returns) AS returns_amount,
                   SUM(d.sales-d.returns) AS net_sales,SUM(d.net) AS net_amount,SUM(d.cost) AS cost_amount,
                   SUM(d.net-d.cost) AS margin_amount FROM (
              SELECT p.tenant_id,p.register_id,p.business_date,1 AS receipts,p.total_amount AS sales,p.discount_total AS discounts,
                     p.tax_amount AS tax,0 AS returns,p.net_amount AS net,p.cost_amount AS cost
              FROM pos_sales p WHERE p.tenant_id=? AND p.business_date BETWEEN ? AND ?
              UNION ALL
              SELECT r.tenant_id,r.register_id,r.business_date,0,0,0,-r.tax_amount,r.total_amount,-r.net_amount,-r.cost_amount
              FROM pos_returns r WHERE r.tenant_id=? AND r.business_date BETWEEN ? AND ?) d
            JOIN pos_registers g ON g.tenant_id=d.tenant_id AND g.id=d.register_id WHERE true""";

    private static Object[] args(Actor a, LocalDate f, LocalDate t, Where w) {
        var all = new ArrayList<Object>();
        all.add(a.tenant());
        all.add(f);
        all.add(t);
        all.addAll(w.args);
        return all.toArray();
    }

    private static Object[] prepend3(Object a, Object b, Object c, Object d, Object e, Object f, List<Object> rest) {
        var all = new ArrayList<Object>(List.of(a, b, c, d, e, f));
        all.addAll(rest);
        return all.toArray();
    }

    /** The daily report as CSV; cost and margin only for roles in the COST field group. */
    public String reportCsv(Actor a, String from, String to, String registerId) {
        a.allow(PosAccess.BACK_OFFICE);
        LocalDate f = blank(from) ? Store.today().minusDays(6) : LocalDate.parse(from);
        LocalDate t = blank(to) ? Store.today() : LocalDate.parse(to);
        require(!t.isBefore(f), "The end date is before the start date");
        var w = registerScope(a, "g");
        if (!blank(registerId)) w.and("g.id=?", registerId);
        var rows = s.list(
                DAYS_SQL + w.sql + " GROUP BY d.business_date,g.code ORDER BY d.business_date DESC,g.code",
                prepend3(a.tenant(), f, t, a.tenant(), f, t, w.args));
        boolean cost = FieldAccess.sees(a, FieldAccess.Group.COST);
        var out = new StringBuilder("﻿");
        out.append("Business date,Register,Receipts,Sales,Discounts,Tax,Returns,Net sales");
        if (cost) out.append(",Cost,Margin");
        out.append("\r\n");
        for (var r : rows) {
            out.append(String.join(
                    ",",
                    cell(r.get("business_date")),
                    cell(r.get("register_code")),
                    String.valueOf(r.get("receipts")),
                    number(r.get("sales_amount")),
                    number(r.get("discount_total")),
                    number(r.get("tax_amount")),
                    number(r.get("returns_amount")),
                    number(r.get("net_sales"))));
            if (cost)
                out.append(",").append(number(r.get("cost_amount"))).append(",").append(number(r.get("margin_amount")));
            out.append("\r\n");
        }
        return out.toString();
    }

    /** Receipts as CSV (the receipts tab's filters); cost and margin only for roles in the COST field group. */
    public String salesCsv(Actor a, String status, String registerId, String q, String from, String to) {
        a.allow(PosAccess.READERS);
        var w = salesWhere(a, status, registerId, q, from, to);
        w.args.add(EXPORT_LIMIT);
        var rows = s.list(
                SALE_COLUMNS + w.sql + " ORDER BY p.completed_at DESC,p.id DESC LIMIT ?", prepend(a.tenant(), w.args));
        boolean cost = FieldAccess.sees(a, FieldAccess.Group.COST);
        var out = new StringBuilder("﻿");
        out.append("Receipt,Business date,Register,Session,Cashier,Customer,Status,Payment,Discounts,Net,Tax,Total");
        if (cost) out.append(",Cost,Margin");
        out.append("\r\n");
        for (var r : rows) {
            out.append(String.join(
                    ",",
                    cell(r.get("number")),
                    cell(r.get("business_date")),
                    cell(r.get("register_code")),
                    cell(r.get("session_number")),
                    cell(r.get("cashier")),
                    cell(r.get("customer_name")),
                    cell(r.get("status")),
                    cell(r.get("methods")),
                    number(r.get("discount_total")),
                    number(r.get("net_amount")),
                    number(r.get("tax_amount")),
                    number(r.get("total_amount"))));
            if (cost)
                out.append(",").append(number(r.get("cost_amount"))).append(",").append(number(r.get("margin_amount")));
            out.append("\r\n");
        }
        return out.toString();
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
