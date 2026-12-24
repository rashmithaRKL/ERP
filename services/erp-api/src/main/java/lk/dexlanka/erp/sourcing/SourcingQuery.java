package lk.dexlanka.erp.sourcing;

import static lk.dexlanka.erp.platform.Store.require;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** V111 reads: an item's sourcing panel, the stock-level list, compatibility search and reorder suggestions. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class SourcingQuery {
    /** On hand and reserved of released and quarantined lots in the row's warehouse ({@code l} = stock-level row). */
    static final String WAREHOUSE_STOCK = """
            LEFT JOIN LATERAL (
                SELECT COALESCE(SUM(b.quantity),0) AS on_hand,COALESCE(SUM(b.reserved),0) AS reserved
                FROM lots lt JOIN stock_balances b ON b.tenant_id=lt.tenant_id AND in_company(b.company_id) AND b.lot_id=lt.id
                WHERE lt.tenant_id=l.tenant_id AND in_company(lt.company_id) AND lt.item_id=l.item_id AND lt.warehouse_id=l.warehouse_id
                  AND lt.status IN ('RELEASED','QUARANTINE')) st ON true
            """;

    private final Store s;
    private final SourcingRules rules;
    private final ReorderPlanner planner;
    private final LifecycleService lifecycle;

    SourcingQuery(Store s, SourcingRules rules, ReorderPlanner planner, LifecycleService lifecycle) {
        this.s = s;
        this.rules = rules;
        this.planner = planner;
        this.lifecycle = lifecycle;
    }

    public Map<String, Object> detail(Actor a, String itemId) {
        a.allow("PLANNER", "WAREHOUSE");
        String t = a.tenant();
        var item = s.one("""
                SELECT i.id,i.sku,i.name,i.type,i.uom,u.decimals AS unit_decimals,item_type_is_stocked(i.type) AS stocked,
                       i.purchasable,i.active,i.standard_cost,i.lead_time_days,i.lifecycle_status,i.lifecycle_reason,
                       i.lifecycle_replacement_id,r.sku AS lifecycle_replacement_sku,r.name AS lifecycle_replacement_name,
                       i.lifecycle_changed_at,cu.name AS lifecycle_changed_by_name
                FROM items i
                JOIN units u ON u.tenant_id=i.tenant_id AND u.code=i.uom
                LEFT JOIN items r ON r.tenant_id=i.tenant_id AND r.id=i.lifecycle_replacement_id
                LEFT JOIN users cu ON cu.tenant_id=i.tenant_id AND cu.id=i.lifecycle_changed_by
                WHERE i.tenant_id=? AND i.id=?""", t, itemId);
        var out = new LinkedHashMap<String, Object>();
        out.put("item", item);
        out.put("suppliers", s.list("""
                SELECT s.id,s.supplier_id,p.name AS supplier,p.active AS supplier_active,s.supplier_item_code,
                       s.purchase_unit,CASE WHEN s.purchase_unit=i.uom THEN 1 ELSE c.factor END AS purchase_factor,
                       s.pack_size,s.min_order_qty,s.agreed_price,s.currency,s.lead_time_days,s.preferred,s.notes,
                       lp.unit_cost AS last_price,lp.unit AS last_unit,lp.created_at AS last_price_at,
                       lp.number AS last_order_number,s.created_at,s.updated_at
                FROM item_suppliers s
                JOIN partners p ON p.tenant_id=s.tenant_id AND p.id=s.supplier_id
                JOIN items i ON i.tenant_id=s.tenant_id AND i.id=s.item_id
                LEFT JOIN item_unit_conversions c
                  ON c.tenant_id=s.tenant_id AND c.item_id=s.item_id AND c.unit_code=s.purchase_unit
                LEFT JOIN LATERAL (
                    SELECT l.unit_cost,l.unit,po.created_at,po.number
                    FROM purchase_order_lines l
                    JOIN purchase_orders po ON po.tenant_id=l.tenant_id AND in_company(po.company_id) AND po.id=l.purchase_order_id
                    WHERE l.tenant_id=s.tenant_id AND in_company(l.company_id) AND l.item_id=s.item_id AND po.supplier_id=s.supplier_id
                      AND po.status NOT IN ('DRAFT','CANCELLED')
                    ORDER BY po.created_at DESC,po.id DESC,l.line_no LIMIT 1) lp ON true
                WHERE s.tenant_id=? AND s.item_id=?
                ORDER BY s.preferred DESC,p.name,s.id""", t, itemId));
        out.put(
                "stockLevels",
                s.list(
                        "SELECT l.id,l.warehouse_id,w.code AS warehouse_code,w.name AS warehouse,l.min_qty,l.reorder_point,"
                                + "l.max_qty,l.reorder_qty,st.on_hand,st.reserved,st.on_hand-st.reserved AS available,"
                                + "l.updated_at FROM item_stock_levels l"
                                + " JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id "
                                + WAREHOUSE_STOCK + " WHERE l.tenant_id=? AND l.item_id=? ORDER BY w.code,l.id",
                        t,
                        itemId));
        out.put("substitutes", s.list("""
                SELECT x.id,x.substitute_item_id,i.sku,i.name,i.uom,x.priority,x.notes,i.lifecycle_status,i.active,
                       COALESCE((SELECT SUM(b.quantity-b.reserved) FROM lots lt
                                 JOIN stock_balances b ON b.tenant_id=lt.tenant_id AND in_company(b.company_id) AND b.lot_id=lt.id
                                 WHERE lt.tenant_id=x.tenant_id AND in_company(lt.company_id) AND lt.item_id=x.substitute_item_id
                                   AND lt.status='RELEASED'),0) AS available
                FROM item_substitutes x
                JOIN items i ON i.tenant_id=x.tenant_id AND i.id=x.substitute_item_id
                WHERE x.tenant_id=? AND x.item_id=?
                ORDER BY x.priority,i.sku,x.id""", t, itemId));
        out.put("substituteFor", s.list("""
                SELECT x.id,x.item_id,i.sku,i.name,x.priority
                FROM item_substitutes x
                JOIN items i ON i.tenant_id=x.tenant_id AND i.id=x.item_id
                WHERE x.tenant_id=? AND x.substitute_item_id=?
                ORDER BY i.sku,x.id""", t, itemId));
        out.put("compatibility", s.list("""
                SELECT c.id,CASE WHEN c.item_id=? THEN c.compatible_item_id ELSE c.item_id END AS compatible_item_id,
                       o.sku,o.name,c.model,c.notes,c.created_at
                FROM item_compatibility c
                LEFT JOIN items o ON o.tenant_id=c.tenant_id
                 AND o.id=CASE WHEN c.item_id=? THEN c.compatible_item_id ELSE c.item_id END
                WHERE c.tenant_id=? AND (c.item_id=? OR c.compatible_item_id=?)
                ORDER BY c.model IS NOT NULL,o.sku,lower(c.model),c.id""", itemId, itemId, t, itemId, itemId));
        out.put("lifecycleHistory", s.list("""
                SELECT e.id,e.from_status,e.to_status,e.reason,e.replacement_item_id,r.sku AS replacement_sku,
                       u.name AS changed_by_name,e.changed_at
                FROM item_lifecycle_events e
                LEFT JOIN items r ON r.tenant_id=e.tenant_id AND r.id=e.replacement_item_id
                LEFT JOIN users u ON u.tenant_id=e.tenant_id AND u.id=e.changed_by
                WHERE e.tenant_id=? AND e.item_id=?
                ORDER BY e.changed_at DESC,e.id DESC LIMIT 20""", t, itemId));
        out.put("currency", rules.currency(t));
        out.put("openPurchaseLines", lifecycle.openPurchaseLines(a, itemId));
        return out;
    }

    public Map<String, Object> stockLevels(
            Actor a, String warehouseId, String q, boolean belowOnly, int limit, String after) {
        a.allow("PLANNER", "WAREHOUSE");
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        var args = new ArrayList<Object>();
        var where = new StringBuilder("l.tenant_id=?");
        args.add(a.tenant());
        if (warehouseId != null && !warehouseId.isBlank()) {
            where.append(" AND l.warehouse_id=?");
            args.add(warehouseId.strip());
        }
        if (q != null && !q.isBlank()) {
            where.append(" AND (i.sku ILIKE ? OR i.name ILIKE ?)");
            String like = like(q);
            args.add(like);
            args.add(like);
        }
        if (belowOnly) where.append(" AND st.on_hand-st.reserved<=l.reorder_point");
        if (after != null && !after.isBlank()) {
            where.append(" AND (i.sku,w.code,l.id) > (SELECT ci.sku,cw.code,c.id FROM item_stock_levels c"
                    + " JOIN items ci ON ci.tenant_id=c.tenant_id AND ci.id=c.item_id"
                    + " JOIN warehouses cw ON cw.tenant_id=c.tenant_id AND cw.id=c.warehouse_id"
                    + " WHERE c.tenant_id=l.tenant_id AND c.id=?)");
            args.add(after);
        }
        args.add(limit + 1);
        var rows = s.list(
                "SELECT l.id,l.item_id,i.sku,i.name,i.uom,i.lifecycle_status,l.warehouse_id,w.code AS warehouse_code,"
                        + "w.name AS warehouse,l.min_qty,l.reorder_point,l.max_qty,l.reorder_qty,st.on_hand,st.reserved,"
                        + "st.on_hand-st.reserved AS available,(st.on_hand-st.reserved<=l.reorder_point) AS below_reorder_point,"
                        + "l.updated_at FROM item_stock_levels l"
                        + " JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id"
                        + " JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id "
                        + WAREHOUSE_STOCK + " WHERE " + where + " ORDER BY i.sku,w.code,l.id LIMIT ?",
                args.toArray());
        return page(rows, limit);
    }

    public Map<String, Object> compatibilitySearch(Actor a, String q, int limit) {
        a.allow("PLANNER", "WAREHOUSE");
        require(q != null && !q.isBlank() && q.strip().length() <= 80, "Search for 1 to 80 characters");
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String like = like(q);
        return Map.of("items", s.list("""
                SELECT c.id,c.item_id,i.sku,i.name,i.lifecycle_status,c.model,c.compatible_item_id,
                       o.sku AS compatible_sku,o.name AS compatible_name
                FROM item_compatibility c
                JOIN items i ON i.tenant_id=c.tenant_id AND i.id=c.item_id
                LEFT JOIN items o ON o.tenant_id=c.tenant_id AND o.id=c.compatible_item_id
                WHERE c.tenant_id=? AND (c.model ILIKE ? OR o.sku ILIKE ? OR o.name ILIKE ? OR i.sku ILIKE ? OR i.name ILIKE ?)
                ORDER BY i.sku,c.model,o.sku,c.id LIMIT ?""", a.tenant(), like, like, like, like, like, limit));
    }

    public Map<String, Object> suggestions(
            Actor a, String warehouseId, String supplierId, boolean includePhaseOut, int limit) {
        a.allow("PLANNER", "WAREHOUSE");
        require(
                limit >= 1 && limit <= ReorderPlanner.MAX_LIMIT,
                "Choose between 1 and " + ReorderPlanner.MAX_LIMIT + " suggestion lines");
        if (warehouseId != null && !warehouseId.isBlank())
            s.one("SELECT id FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), warehouseId.strip());
        if (supplierId != null && !supplierId.isBlank())
            s.one("SELECT id FROM partners WHERE tenant_id=? AND id=?", a.tenant(), supplierId.strip());
        return planner.plan(
                a.tenant(),
                warehouseId == null || warehouseId.isBlank() ? null : warehouseId.strip(),
                supplierId == null || supplierId.isBlank() ? null : supplierId.strip(),
                includePhaseOut,
                limit);
    }

    private static String like(String q) {
        return "%" + q.strip().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static Map<String, Object> page(List<Map<String, Object>> rows, int limit) {
        var more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var out = new LinkedHashMap<String, Object>();
        out.put("items", items);
        out.put("next", more ? items.getLast().get("id") : "");
        return out;
    }
}
