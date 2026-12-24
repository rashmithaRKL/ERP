package lk.dexlanka.erp.catalog;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.sourcing.ItemSupplierSync;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Item master commands: creation, editing and lifecycle, item unit conversions and barcodes. Item master changes are
 * for PLANNER (and ADMIN).
 *
 * <p>Rules: standard-cost changes only affect estimates and future snapshots (posted lot, ledger and order values are
 * never rewritten); an item's SKU, base unit and type are fixed once it has stock movements or document references
 * (also enforced by the {@code item_identity_guard} trigger); inactive items stay visible in history but cannot be used
 * on new documents or BOMs.
 */
@Service
public class ItemService {
    private final Store s;
    private final UnitService units;

    ItemService(Store s, UnitService units) {
        this.s = s;
        this.units = units;
    }

    // ------------------------------------------------------------------ create / edit / lifecycle

    /** {@code POST /api/items} (routed through {@link CatalogService#item}). */
    @Transactional
    public Map<String, Object> create(Actor a, CatalogCommands.Item c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item", c, () -> {
            var unit = units.activeUnit(a, c.uom());
            BigDecimal reorderQty = c.reorderQuantity() == null ? BigDecimal.ZERO : c.reorderQuantity();
            UnitService.precision(unit, c.reorderLevel(), "Safety stock");
            UnitService.precision(unit, reorderQty, "Reorder quantity");
            String sku = c.sku().trim();
            requireNewSku(a, sku, null);
            String category = blankToNull(c.categoryId());
            if (category != null) activeCategory(a, category);
            requirePlanningLevels(c.type(), c.reorderLevel(), reorderQty);
            var retail = retailValues(
                    a,
                    c.type(),
                    unit,
                    c.reorderLevel(),
                    new ItemCommands.Retail(
                            c.brand(),
                            c.primarySupplierId(),
                            c.supplierSku(),
                            c.storageCondition() == null ? "AMBIENT" : c.storageCondition(),
                            c.reorderPoint(),
                            c.soldAtPos() == null ? Boolean.TRUE : c.soldAtPos(),
                            c.purchasable() == null ? !ItemTypes.NOT_PURCHASABLE.contains(c.type()) : c.purchasable()),
                    null);
            String id = id();
            insert(
                    a,
                    id,
                    sku,
                    c.name().trim(),
                    c.type(),
                    c.uom(),
                    c.standardCost(),
                    c.reorderLevel(),
                    c.description(),
                    category,
                    reorderQty,
                    c.leadTimeDays() == null ? 0 : c.leadTimeDays(),
                    null,
                    null,
                    null);
            writeRetail(a, id, retail);
            s.audit(a, "ITEM_CREATED", sku, c.name().trim());
            return Map.of("id", id);
        });
    }

    @Transactional
    public Map<String, Object> edit(Actor a, String id, ItemCommands.EditItem c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "edit-item:" + id, c, () -> {
            var item = item(a, id);
            String sku = c.sku().trim();
            String name = c.name().trim();
            String description = c.description() == null ? "" : c.description().trim();
            String oldSku = str(item, "sku");
            boolean skuChanged = !sku.equals(oldSku);
            boolean unitChanged = !c.uom().equals(item.get("uom"));
            if (skuChanged || unitChanged) {
                boolean moved = moved(a, id);
                boolean used = moved || referenced(a, id);
                require(
                        !skuChanged || !used,
                        "SKU " + oldSku + " is locked because the item already has stock movements or document"
                                + " references");
                require(!unitChanged || !moved, "The base unit cannot change after stock movements exist");
                require(!unitChanged || !used, "The base unit is locked because documents or BOMs already use it");
            }
            if (skuChanged) requireNewSku(a, sku, id);
            var unit = unitChanged ? units.activeUnit(a, c.uom()) : units.unit(a, c.uom());
            if (unitChanged) {
                require(
                        s.list("""
                                        SELECT 1 FROM item_unit_conversions WHERE tenant_id=? AND item_id=?
                                        UNION ALL
                                        SELECT 1 FROM item_barcodes WHERE tenant_id=? AND item_id=? AND unit_code IS NOT NULL
                                        LIMIT 1""", a.tenant(), id, a.tenant(), id).isEmpty(),
                        "Remove this item's unit conversions and unit barcodes before changing its base unit");
                require(
                        s.list("SELECT 1 FROM item_scale_labels WHERE tenant_id=? AND item_id=?", a.tenant(), id)
                                .isEmpty(),
                        "Remove this item's scale label before changing its base unit");
                String kits = kitLinks(a, id);
                require(kits == null, kits + " before changing the base unit");
            }
            UnitService.precision(unit, c.reorderLevel(), "Safety stock");
            UnitService.precision(unit, c.reorderQuantity(), "Reorder quantity");
            requirePlanningLevels(str(item, "type"), c.reorderLevel(), c.reorderQuantity());
            Object point = item.get("reorder_point");
            require(
                    point == null || dec(point).compareTo(c.reorderLevel()) >= 0,
                    "The safety stock cannot be above the reorder point (" + plain(point)
                            + "); lower the reorder point first");
            String category = blankToNull(c.categoryId());
            if (category != null && !category.equals(item.get("category_id"))) activeCategory(a, category);

            var changes = new ArrayList<String>();
            if (skuChanged) changes.add("SKU " + oldSku + " → " + sku);
            if (!name.equals(item.get("name"))) changes.add("name " + item.get("name") + " → " + name);
            if (!description.equals(str(item, "description"))) changes.add("description updated");
            if (!Objects.equals(category, item.get("category_id")))
                changes.add("category " + categoryName(a, item.get("category_id")) + " → " + categoryName(a, category));
            if (unitChanged) changes.add("base unit " + item.get("uom") + " → " + c.uom());
            if (dec(item.get("standard_cost")).compareTo(c.standardCost()) != 0)
                changes.add("standard cost " + plain(item.get("standard_cost")) + " → " + plain(c.standardCost())
                        + " (estimates and new snapshots only; posted values unchanged)");
            if (dec(item.get("reorder_level")).compareTo(c.reorderLevel()) != 0)
                changes.add("safety stock " + plain(item.get("reorder_level")) + " → " + plain(c.reorderLevel()));
            if (dec(item.get("reorder_qty")).compareTo(c.reorderQuantity()) != 0)
                changes.add("reorder quantity " + plain(item.get("reorder_qty")) + " → " + plain(c.reorderQuantity()));
            if (((Number) item.get("lead_time_days")).intValue() != c.leadTimeDays())
                changes.add("lead time " + item.get("lead_time_days") + " → " + c.leadTimeDays() + " days");

            s.db().update(
                            "UPDATE items SET sku=?,name=?,description=?,category_id=?,uom=?,standard_cost=?,reorder_level=?,reorder_qty=?,lead_time_days=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            sku,
                            name,
                            description,
                            category,
                            c.uom(),
                            c.standardCost(),
                            c.reorderLevel(),
                            c.reorderQuantity(),
                            c.leadTimeDays(),
                            a.tenant(),
                            id);
            s.audit(a, "ITEM_UPDATED", sku, changes.isEmpty() ? "Saved without changes" : String.join("; ", changes));
            return Map.of("id", id, "status", changes.isEmpty() ? "UNCHANGED" : "UPDATED", "changes", changes);
        });
    }

    @Transactional
    public Map<String, Object> deactivate(Actor a, String id, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "deactivate-item:" + id, Map.of(), () -> {
            var item = item(a, id);
            require(Boolean.TRUE.equals(item.get("active")), "This item is already inactive");
            s.db().update("UPDATE items SET active=false,updated_at=now() WHERE tenant_id=? AND id=?", a.tenant(), id);
            s.audit(
                    a,
                    "ITEM_DEACTIVATED",
                    str(item, "sku"),
                    "Blocked for new documents and BOMs; stock, open orders and history are unchanged");
            return Map.of("id", id, "active", false);
        });
    }

    @Transactional
    public Map<String, Object> activate(Actor a, String id, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "activate-item:" + id, Map.of(), () -> {
            var item = item(a, id);
            require(!Boolean.TRUE.equals(item.get("active")), "This item is already active");
            s.db().update("UPDATE items SET active=true,updated_at=now() WHERE tenant_id=? AND id=?", a.tenant(), id);
            s.audit(a, "ITEM_REACTIVATED", str(item, "sku"), "Available for new documents and BOMs again");
            return Map.of("id", id, "active", true);
        });
    }

    // ------------------------------------------------------------------ V104 type and retail fields

    /**
     * {@code POST /api/items/{id}/type}: a new type while the item has no stock, documents or postings. A non-stocked
     * type drops the planning levels and a type that is never purchased clears the purchasable flag; both are listed
     * in {@code changes} and the audit event.
     */
    @Transactional
    public Map<String, Object> setType(Actor a, String id, ItemCommands.SetType c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-type:" + id, c, () -> {
            var item = s.one("SELECT * FROM items WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            String sku = str(item, "sku");
            String from = str(item, "type");
            String to = c.type();
            require(!from.equals(to), "SKU " + sku + " is already a " + ItemTypes.label(to) + " item");
            String locked = typeLock(a, item);
            require(locked == null, locked);
            if (!ItemTypes.stocked(to)) {
                var kits = s.list("""
                        SELECT k.sku FROM item_kit_components c JOIN items k ON k.tenant_id=c.tenant_id AND k.id=c.kit_item_id
                        WHERE c.tenant_id=? AND c.component_item_id=? ORDER BY k.sku LIMIT 5""", a.tenant(), id);
                require(
                        kits.isEmpty(),
                        "SKU " + sku + " is a component of kit "
                                + String.join(
                                        ", ",
                                        kits.stream().map(k -> str(k, "sku")).toList())
                                + "; kit components are stocked items, so remove it from the kit first");
            }
            if (ItemTypes.kit(to))
                require(
                        ((Number) units.unit(a, str(item, "uom")).get("decimals")).intValue() == 0,
                        "Kits are sold in whole units: give SKU " + sku + " a count or pack base unit first");

            var changes = new ArrayList<String>();
            changes.add("type " + ItemTypes.label(from) + " → " + ItemTypes.label(to));
            BigDecimal level = dec(item.get("reorder_level"));
            BigDecimal qty = dec(item.get("reorder_qty"));
            Object point = item.get("reorder_point");
            if (!ItemTypes.stocked(to) && (level.signum() != 0 || qty.signum() != 0 || point != null)) {
                changes.add("safety stock, reorder point and reorder quantity cleared (a " + ItemTypes.label(to)
                        + " item holds no stock)");
                level = BigDecimal.ZERO;
                qty = BigDecimal.ZERO;
                point = null;
            }
            boolean purchasable = Boolean.TRUE.equals(item.get("purchasable"));
            if (purchasable && ItemTypes.NOT_PURCHASABLE.contains(to)) {
                changes.add("no longer purchasable (a " + ItemTypes.label(to) + " item is never purchased)");
                purchasable = false;
            }
            s.db().update(
                            "UPDATE items SET type=?,reorder_level=?,reorder_qty=?,reorder_point=?,purchasable=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            to,
                            level,
                            qty,
                            point,
                            purchasable,
                            a.tenant(),
                            id);
            s.audit(
                    a,
                    "ITEM_TYPE_CHANGED",
                    sku,
                    String.join("; ", changes),
                    "ITEM",
                    id,
                    Store.values(
                            "type",
                            from,
                            "reorder_level",
                            plain(item.get("reorder_level")),
                            "reorder_qty",
                            plain(item.get("reorder_qty")),
                            "purchasable",
                            item.get("purchasable")),
                    Store.values(
                            "type",
                            to,
                            "reorder_level",
                            plain(level),
                            "reorder_qty",
                            plain(qty),
                            "purchasable",
                            purchasable));
            return Map.of("id", id, "type", to, "changes", changes);
        });
    }

    /** {@code POST /api/items/{id}/retail}: full replacement of the V104 retail catalogue fields. */
    @Transactional
    public Map<String, Object> setRetail(Actor a, String id, ItemCommands.Retail c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-retail:" + id, c, () -> {
            var item = s.one("SELECT * FROM items WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            var v = retailValues(
                    a, str(item, "type"), units.unit(a, str(item, "uom")), dec(item.get("reorder_level")), c, (String)
                            item.get("primary_supplier_id"));
            var before = Store.values(
                    "brand",
                    item.get("brand"),
                    "primary_supplier",
                    supplierName(a, item.get("primary_supplier_id")),
                    "supplier_sku",
                    item.get("supplier_sku"),
                    "storage_condition",
                    item.get("storage_condition"),
                    "reorder_point",
                    item.get("reorder_point") == null ? null : plain(item.get("reorder_point")),
                    "sold_at_pos",
                    item.get("sold_at_pos"),
                    "purchasable",
                    item.get("purchasable"));
            var after = Store.values(
                    "brand",
                    v.brand(),
                    "primary_supplier",
                    supplierName(a, v.supplierId()),
                    "supplier_sku",
                    v.supplierSku(),
                    "storage_condition",
                    v.storage(),
                    "reorder_point",
                    v.reorderPoint() == null ? null : plain(v.reorderPoint()),
                    "sold_at_pos",
                    v.soldAtPos(),
                    "purchasable",
                    v.purchasable());
            var changes = new ArrayList<String>();
            for (var k : after.keySet())
                if (!Objects.equals(String.valueOf(before.get(k)), String.valueOf(after.get(k))))
                    changes.add(k.replace('_', ' ') + " " + shown(before.get(k)) + " → " + shown(after.get(k)));
            writeRetail(a, id, v);
            s.audit(
                    a,
                    "ITEM_RETAIL_UPDATED",
                    str(item, "sku"),
                    changes.isEmpty() ? "Saved without changes" : String.join("; ", changes),
                    "ITEM",
                    id,
                    before,
                    after);
            return Map.of("id", id, "status", changes.isEmpty() ? "UNCHANGED" : "UPDATED", "changes", changes);
        });
    }

    /** The checked retail fields of one item. */
    record RetailValues(
            String brand,
            String supplierId,
            String supplierSku,
            String storage,
            BigDecimal reorderPoint,
            boolean soldAtPos,
            boolean purchasable) {}

    /**
     * Checks the retail fields for an item of {@code type}: the supplier is an existing SUPPLIER partner (active when
     * newly chosen), the supplier SKU needs it, the reorder point fits the unit and is not below the safety stock,
     * non-stocked types have none, and finished goods, kits and made-to-order items are not purchasable.
     */
    RetailValues retailValues(
            Actor a,
            String type,
            Map<String, Object> unit,
            BigDecimal safetyStock,
            ItemCommands.Retail r,
            String currentSupplier) {
        String supplier = blankToNull(r.primarySupplierId());
        if (supplier != null) {
            var partner =
                    s.one("SELECT name,type,active FROM partners WHERE tenant_id=? AND id=?", a.tenant(), supplier);
            require("SUPPLIER".equals(partner.get("type")), partner.get("name") + " is not a supplier");
            require(
                    supplier.equals(currentSupplier) || Boolean.TRUE.equals(partner.get("active")),
                    "Supplier " + partner.get("name") + " is inactive");
        }
        String supplierSku = blankToNull(r.supplierSku());
        require(supplierSku == null || supplier != null, "Choose the primary supplier for the supplier SKU");
        BigDecimal point = r.reorderPoint();
        if (point != null) {
            require(
                    ItemTypes.stocked(type),
                    "A " + ItemTypes.label(type) + " item holds no stock, so it has no reorder point");
            UnitService.precision(unit, point, "Reorder point");
            require(
                    point.compareTo(safetyStock) >= 0,
                    "The reorder point cannot be below the safety stock (" + plain(safetyStock) + ")");
        }
        boolean purchasable = Boolean.TRUE.equals(r.purchasable());
        require(
                !purchasable || !ItemTypes.NOT_PURCHASABLE.contains(type),
                "A " + ItemTypes.label(type) + " item is never purchased; clear purchasable");
        return new RetailValues(
                blankToNull(r.brand()),
                supplier,
                supplierSku,
                r.storageCondition(),
                point,
                Boolean.TRUE.equals(r.soldAtPos()),
                purchasable);
    }

    /** Writes the retail fields; V111: the primary supplier becomes (or stays) the item's preferred supplier link. */
    void writeRetail(Actor a, String id, RetailValues v) {
        s.db().update(
                        "UPDATE items SET brand=?,primary_supplier_id=?,supplier_sku=?,storage_condition=?,reorder_point=?,sold_at_pos=?,purchasable=?,updated_at=now() WHERE tenant_id=? AND id=?",
                        v.brand(),
                        v.supplierId(),
                        v.supplierSku(),
                        v.storage(),
                        v.reorderPoint(),
                        v.soldAtPos(),
                        v.purchasable(),
                        a.tenant(),
                        id);
        ItemSupplierSync.fromItem(s, a, id, v.supplierId(), v.supplierSku());
    }

    /** Non-stocked types plan no stock: their safety stock and reorder quantity stay zero. */
    static void requirePlanningLevels(String type, BigDecimal safetyStock, BigDecimal reorderQty) {
        require(
                ItemTypes.stocked(type)
                        || ((safetyStock == null || safetyStock.signum() == 0)
                                && (reorderQty == null || reorderQty.signum() == 0)),
                "A " + ItemTypes.label(type) + " item holds no stock: keep its safety stock and reorder quantity at"
                        + " zero");
    }

    /**
     * Why the item's type cannot change now, or null: a variant keeps its family's type; stock movements, open pickup
     * orders, parked sales, a kit's own components and any document or posting fix it.
     */
    String typeLock(Actor a, Map<String, Object> item) {
        String id = str(item, "id");
        String sku = str(item, "sku");
        if (item.get("template_id") != null) return "SKU " + sku + " is a variant and keeps its family's type";
        if (moved(a, id)) return "SKU " + sku + " keeps its type: it already has stock movements";
        String line = "[{\"itemId\":" + s.encode(id) + "}]";
        var pickups = s.list(
                "SELECT number FROM pos_pickup_orders WHERE tenant_id=? AND status='OPEN' AND cart->'lines' @> ?::jsonb ORDER BY number LIMIT 3",
                a.tenant(),
                line);
        if (!pickups.isEmpty())
            return "SKU " + sku + " is on open pickup order "
                    + String.join(
                            ", ", pickups.stream().map(p -> str(p, "number")).toList())
                    + "; collect or cancel it first";
        if (!s.list(
                        "SELECT 1 FROM pos_parked_sales WHERE tenant_id=? AND status IN ('PARKED','RESUMED') AND cart->'lines' @> ?::jsonb LIMIT 1",
                        a.tenant(),
                        line)
                .isEmpty()) return "SKU " + sku + " is in a parked till sale; complete or cancel it first";
        if (!s.list("SELECT 1 FROM item_kit_components WHERE tenant_id=? AND kit_item_id=? LIMIT 1", a.tenant(), id)
                .isEmpty()) return "Remove the components of kit " + sku + " before changing its type";
        if (Boolean.TRUE.equals(s.db().queryForObject("SELECT item_has_history(?,?)", Boolean.class, a.tenant(), id)))
            return "SKU " + sku + " keeps its type: it is already used on documents or postings (orders, receipts,"
                    + " BOMs, sales or stock)";
        return null;
    }

    /** "Remove … from kit …" when the item is a kit with components or a kit component, else null. */
    String kitLinks(Actor a, String id) {
        if (!s.list("SELECT 1 FROM item_kit_components WHERE tenant_id=? AND kit_item_id=? LIMIT 1", a.tenant(), id)
                .isEmpty()) return "Remove the kit's components";
        var kits = s.list("""
                SELECT k.sku FROM item_kit_components c JOIN items k ON k.tenant_id=c.tenant_id AND k.id=c.kit_item_id
                WHERE c.tenant_id=? AND c.component_item_id=? ORDER BY k.sku LIMIT 5""", a.tenant(), id);
        return kits.isEmpty()
                ? null
                : "Remove this item from kit "
                        + String.join(
                                ", ", kits.stream().map(k -> str(k, "sku")).toList());
    }

    private String supplierName(Actor a, Object supplierId) {
        if (supplierId == null) return null;
        var rows = s.list("SELECT name FROM partners WHERE tenant_id=? AND id=?", a.tenant(), supplierId);
        return rows.isEmpty() ? null : str(rows.getFirst(), "name");
    }

    private static String shown(Object value) {
        return value == null ? "none" : String.valueOf(value);
    }

    // ------------------------------------------------------------------ unit conversions

    @Transactional
    public Map<String, Object> setConversion(Actor a, String id, ItemCommands.Conversion c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-conversion:" + id, c, () -> {
            var item = item(a, id);
            String baseCode = str(item, "uom");
            require(!c.unit().equals(baseCode), "The base unit " + baseCode + " needs no conversion");
            var unit = units.unit(a, c.unit());
            var base = units.unit(a, baseCode);
            require(
                    UnitService.standardFactor(unit, base) == null,
                    c.unit() + " converts to " + baseCode + " by a fixed ratio; no item conversion is needed");
            require(
                    ((Number) base.get("decimals")).intValue() > 0
                            || c.factor().stripTrailingZeros().scale() <= 0,
                    "One " + c.unit() + " must hold a whole number of " + baseCode);
            BigDecimal factor = c.factor().stripTrailingZeros();
            var existing = s.list(
                    "SELECT * FROM item_unit_conversions WHERE tenant_id=? AND item_id=? AND unit_code=?",
                    a.tenant(),
                    id,
                    c.unit());
            String usage = usage(c.purchase(), c.sales());
            String conversionId;
            if (existing.isEmpty()) {
                require(Boolean.TRUE.equals(unit.get("active")), "Unit " + c.unit() + " is inactive");
                conversionId = id();
                s.db().update(
                                "INSERT INTO item_unit_conversions(id,tenant_id,item_id,unit_code,factor,purchase,sales) VALUES(?,?,?,?,?,?,?)",
                                conversionId,
                                a.tenant(),
                                id,
                                c.unit(),
                                factor,
                                c.purchase(),
                                c.sales());
                s.audit(
                        a,
                        "ITEM_CONVERSION_SET",
                        str(item, "sku"),
                        "1 " + c.unit() + " = " + factor.toPlainString() + " " + baseCode + " · " + usage);
            } else {
                var old = existing.getFirst();
                conversionId = str(old, "id");
                s.db().update(
                                "UPDATE item_unit_conversions SET factor=?,purchase=?,sales=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                factor,
                                c.purchase(),
                                c.sales(),
                                a.tenant(),
                                conversionId);
                s.audit(
                        a,
                        "ITEM_CONVERSION_SET",
                        str(item, "sku"),
                        "1 " + c.unit() + ": " + plain(old.get("factor")) + " → " + factor.toPlainString() + " "
                                + baseCode + " · " + usage + " (posted base quantities unchanged)");
            }
            return Map.of("id", conversionId, "unit", c.unit(), "factor", factor);
        });
    }

    @Transactional
    public Map<String, Object> removeConversion(Actor a, String id, String unit, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "remove-item-conversion:" + id + ":" + unit, Map.of(), () -> {
            var item = item(a, id);
            var conversion = s.one(
                    "SELECT * FROM item_unit_conversions WHERE tenant_id=? AND item_id=? AND unit_code=?",
                    a.tenant(),
                    id,
                    unit);
            require(
                    s.list(
                                    "SELECT 1 FROM item_barcodes WHERE tenant_id=? AND item_id=? AND unit_code=?",
                                    a.tenant(),
                                    id,
                                    unit)
                            .isEmpty(),
                    "A barcode of this item scans as " + unit + "; remove that barcode first");
            s.db().update(
                            "DELETE FROM item_unit_conversions WHERE tenant_id=? AND id=?",
                            a.tenant(),
                            conversion.get("id"));
            s.audit(
                    a,
                    "ITEM_CONVERSION_REMOVED",
                    str(item, "sku"),
                    "1 " + unit + " = " + plain(conversion.get("factor")) + " " + item.get("uom") + " removed");
            return Map.of("id", conversion.get("id"), "status", "REMOVED");
        });
    }

    // ------------------------------------------------------------------ barcodes

    @Transactional
    public Map<String, Object> addBarcode(Actor a, String id, ItemCommands.Barcode c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-barcode:" + id, c, () -> {
            var item = item(a, id);
            var taken = s.list(
                    "SELECT i.sku FROM item_barcodes b JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.item_id WHERE b.tenant_id=? AND b.barcode=?",
                    a.tenant(),
                    c.barcode());
            require(
                    taken.isEmpty(),
                    "Barcode " + c.barcode() + " is already assigned to SKU "
                            + (taken.isEmpty() ? "" : str(taken.getFirst(), "sku")));
            // V122: a unit's own code (its serial) is scanned at the till before product barcodes are; never both.
            var unitCode = s.list("""
                    SELECT i.sku FROM serial_units u JOIN items i ON i.tenant_id=u.tenant_id AND i.id=u.item_id
                    WHERE u.tenant_id=? AND u.serial_no=upper(?) LIMIT 1""", a.tenant(), c.barcode().strip());
            require(
                    unitCode.isEmpty(),
                    "Barcode " + c.barcode() + " is the own code of a unit of SKU "
                            + (unitCode.isEmpty() ? "" : str(unitCode.getFirst(), "sku"))
                            + "; choose another barcode");
            String unit = blankToNull(c.unit());
            BigDecimal factor = BigDecimal.ONE;
            if (unit != null) factor = units.factor(a, item, units.unit(a, unit), units.unit(a, str(item, "uom")));
            String barcodeId = id();
            s.db().update(
                            "INSERT INTO item_barcodes(id,tenant_id,item_id,barcode,unit_code) VALUES(?,?,?,?,?)",
                            barcodeId,
                            a.tenant(),
                            id,
                            c.barcode(),
                            unit);
            s.audit(
                    a,
                    "ITEM_BARCODE_ADDED",
                    str(item, "sku"),
                    c.barcode() + " = "
                            + (unit == null
                                    ? "1 " + item.get("uom")
                                    : "1 " + unit + " (" + factor.toPlainString() + " " + item.get("uom") + ")"));
            return Map.of("id", barcodeId, "barcode", c.barcode());
        });
    }

    @Transactional
    public Map<String, Object> removeBarcode(Actor a, String id, String barcodeId, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "remove-item-barcode:" + barcodeId, Map.of(), () -> {
            var item = item(a, id);
            var barcode = s.one(
                    "SELECT * FROM item_barcodes WHERE tenant_id=? AND item_id=? AND id=?", a.tenant(), id, barcodeId);
            s.db().update("DELETE FROM item_barcodes WHERE tenant_id=? AND id=?", a.tenant(), barcodeId);
            s.audit(a, "ITEM_BARCODE_REMOVED", str(item, "sku"), str(barcode, "barcode") + " removed");
            return Map.of("id", barcodeId, "status", "REMOVED");
        });
    }

    // ------------------------------------------------------------------ shared helpers (also used by VariantService)

    Map<String, Object> item(Actor a, String id) {
        return s.one("SELECT * FROM items WHERE tenant_id=? AND id=?", a.tenant(), id);
    }

    /** True when stock has moved for the item (the ledger stores base units). */
    boolean moved(Actor a, String id) {
        return !s.list(
                        "SELECT 1 FROM stock_ledger WHERE tenant_id=? AND in_company(stock_ledger.company_id) AND item_id=? LIMIT 1",
                        a.tenant(),
                        id)
                .isEmpty();
    }

    /** True when any stock or document table references the item (see {@code item_is_referenced} in V4). */
    boolean referenced(Actor a, String id) {
        return Boolean.TRUE.equals(
                s.db().queryForObject("SELECT item_is_referenced(?,?)", Boolean.class, a.tenant(), id));
    }

    void requireNewSku(Actor a, String sku, String except) {
        var rows = s.list(
                "SELECT id FROM items WHERE tenant_id=? AND lower(sku)=lower(?) AND id IS DISTINCT FROM ?",
                a.tenant(),
                sku,
                except);
        require(rows.isEmpty(), "SKU " + sku + " already exists");
    }

    Map<String, Object> activeCategory(Actor a, String categoryId) {
        var category = s.one("SELECT * FROM item_categories WHERE tenant_id=? AND id=?", a.tenant(), categoryId);
        require(Boolean.TRUE.equals(category.get("active")), "Category " + category.get("name") + " is inactive");
        return category;
    }

    void insert(
            Actor a,
            String id,
            String sku,
            String name,
            String type,
            String uom,
            BigDecimal standardCost,
            BigDecimal reorderLevel,
            String description,
            String categoryId,
            BigDecimal reorderQty,
            int leadTimeDays,
            String templateId,
            String variantKey,
            String variantLabel) {
        s.db().update(
                        "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level,description,category_id,reorder_qty,lead_time_days,template_id,variant_key,variant_label) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        id,
                        a.tenant(),
                        sku,
                        name,
                        type,
                        uom,
                        standardCost,
                        reorderLevel,
                        description == null ? "" : description.trim(),
                        categoryId,
                        reorderQty,
                        leadTimeDays,
                        templateId,
                        variantKey,
                        variantLabel);
    }

    private String categoryName(Actor a, Object categoryId) {
        if (categoryId == null) return "none";
        var rows = s.list("SELECT name FROM item_categories WHERE tenant_id=? AND id=?", a.tenant(), categoryId);
        return rows.isEmpty() ? "none" : str(rows.getFirst(), "name");
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    static String plain(Object value) {
        return dec(value).stripTrailingZeros().toPlainString();
    }

    private static String usage(boolean purchase, boolean sales) {
        var uses = new ArrayList<String>(List.of());
        if (purchase) uses.add("purchasing");
        if (sales) uses.add("sales");
        return uses.isEmpty() ? "internal use only" : String.join(" and ", uses);
    }
}
