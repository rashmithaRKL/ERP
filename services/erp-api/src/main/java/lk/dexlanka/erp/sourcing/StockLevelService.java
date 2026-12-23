package lk.dexlanka.erp.sourcing;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V111 stock levels of a stocked item in one warehouse, in base units: minimum (safety stock), reorder point (defaults
 * to the minimum), maximum (order up to) and reorder quantity; a maximum or a reorder quantity is required. PLANNER or
 * WAREHOUSE (the inventory roles), ADMIN.
 */
@Service
public class StockLevelService {
    private final Store s;
    private final SourcingRules rules;

    StockLevelService(Store s, SourcingRules rules) {
        this.s = s;
        this.rules = rules;
    }

    @Transactional
    public Map<String, Object> set(Actor a, String itemId, SourcingCommands.StockLevel c, String key) {
        a.allow("PLANNER", "WAREHOUSE");
        return s.once(a, key, "item-stock-level:" + itemId, c, () -> {
            var item = rules.lockedItem(a, itemId);
            String sku = str(item, "sku");
            require(
                    ItemTypes.stocked(item.get("type")),
                    "SKU " + sku + " is a " + ItemTypes.label(item.get("type"))
                            + " item; only stocked items have stock levels");
            var warehouse = s.one("SELECT * FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), c.warehouseId());
            require(
                    Boolean.TRUE.equals(warehouse.get("active")),
                    "Warehouse " + warehouse.get("code") + " is inactive; choose an active warehouse");
            BigDecimal min = c.minQty();
            BigDecimal point = c.reorderPoint() == null ? min : c.reorderPoint();
            int decimals = rules.decimals(a, item);
            for (var q : new BigDecimal[] {min, point, c.maxQty(), c.reorderQty()})
                require(
                        q == null || q.stripTrailingZeros().scale() <= decimals,
                        "Enter the levels of SKU " + sku + " in " + item.get("uom") + " with at most " + decimals
                                + " decimals");
            require(point.compareTo(min) >= 0, "The reorder point cannot be below the minimum");
            require(
                    c.maxQty() == null || (c.maxQty().signum() > 0 && c.maxQty().compareTo(point) >= 0),
                    "The maximum must be above zero and not below the reorder point");
            require(c.reorderQty() == null || c.reorderQty().signum() > 0, "The reorder quantity must be above zero");
            require(c.maxQty() != null || c.reorderQty() != null, "Give a maximum (order up to) or a reorder quantity");
            var existing = s.list(
                    "SELECT * FROM item_stock_levels WHERE tenant_id=? AND item_id=? AND warehouse_id=?",
                    a.tenant(),
                    itemId,
                    c.warehouseId());
            String id;
            Map<String, Object> before = null;
            if (existing.isEmpty()) {
                id = id();
                s.db().update(
                                "INSERT INTO item_stock_levels(id,tenant_id,item_id,warehouse_id,min_qty,reorder_point,max_qty,reorder_qty,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?,?,?)",
                                id,
                                a.tenant(),
                                itemId,
                                c.warehouseId(),
                                min,
                                point,
                                c.maxQty(),
                                c.reorderQty(),
                                a.id(),
                                a.id());
            } else {
                var row = existing.getFirst();
                id = str(row, "id");
                before = snapshot(warehouse.get("code"), row);
                s.db().update(
                                "UPDATE item_stock_levels SET min_qty=?,reorder_point=?,max_qty=?,reorder_qty=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                min,
                                point,
                                c.maxQty(),
                                c.reorderQty(),
                                a.id(),
                                a.tenant(),
                                id);
            }
            s.audit(
                    a,
                    "ITEM_STOCK_LEVEL_SET",
                    sku,
                    "Stock levels in " + warehouse.get("code") + ": min " + plain(min) + ", reorder at " + plain(point)
                            + (c.maxQty() == null ? "" : ", max " + plain(c.maxQty()))
                            + (c.reorderQty() == null ? "" : ", reorder " + plain(c.reorderQty())) + " "
                            + item.get("uom"),
                    "ITEM",
                    itemId,
                    before,
                    Store.values(
                            "warehouse",
                            warehouse.get("code"),
                            "min_qty",
                            min,
                            "reorder_point",
                            point,
                            "max_qty",
                            c.maxQty(),
                            "reorder_qty",
                            c.reorderQty()));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", id);
            out.put("itemId", itemId);
            out.put("warehouseId", c.warehouseId());
            out.put("created", existing.isEmpty());
            return out;
        });
    }

    @Transactional
    public Map<String, Object> remove(Actor a, String itemId, String warehouseId, String key) {
        a.allow("PLANNER", "WAREHOUSE");
        return s.once(
                a,
                key,
                "item-stock-level-remove:" + itemId + ":" + warehouseId,
                Map.of("itemId", itemId, "warehouseId", warehouseId),
                () -> {
                    var item = rules.lockedItem(a, itemId);
                    var row = s.one(
                            "SELECT l.*,w.code AS warehouse_code FROM item_stock_levels l JOIN warehouses w ON w.tenant_id=l.tenant_id AND w.id=l.warehouse_id WHERE l.tenant_id=? AND l.item_id=? AND l.warehouse_id=?",
                            a.tenant(),
                            itemId,
                            warehouseId);
                    s.db().update(
                                    "DELETE FROM item_stock_levels WHERE tenant_id=? AND id=?",
                                    a.tenant(),
                                    row.get("id"));
                    s.audit(
                            a,
                            "ITEM_STOCK_LEVEL_REMOVED",
                            str(item, "sku"),
                            "Stock levels in " + row.get("warehouse_code") + " removed",
                            "ITEM",
                            itemId,
                            snapshot(row.get("warehouse_code"), row),
                            null);
                    var out = new LinkedHashMap<String, Object>();
                    out.put("id", row.get("id"));
                    out.put("removed", true);
                    return out;
                });
    }

    private static Map<String, Object> snapshot(Object warehouseCode, Map<String, Object> row) {
        return Store.values(
                "warehouse",
                warehouseCode,
                "min_qty",
                row.get("min_qty"),
                "reorder_point",
                row.get("reorder_point"),
                "max_qty",
                row.get("max_qty"),
                "reorder_qty",
                row.get("reorder_qty"));
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }
}
