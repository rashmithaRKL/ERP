package lk.dexlanka.erp.catalog;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V104 kits (bundles and hampers): a {@code KIT} item's component list. A component is an active stocked item with a
 * quantity in its own base unit per one base unit of the kit; kits are sold in whole units, so a kit never contains a
 * kit (components are stocked types) and the list can never loop. The till issues the components through the usual
 * FEFO path when a kit is sold and puts them back when it is returned ({@code pos.PosSaleService},
 * {@code pos.PosReturnService}); the list is item setup, so changing it never touches posted receipts.
 */
@Service
public class KitService {
    private final Store s;
    private final UnitService units;

    KitService(Store s, UnitService units) {
        this.s = s;
        this.units = units;
    }

    /** {@code POST /api/items/{id}/kit}: replaces the kit's component list (PLANNER, ADMIN). */
    @Transactional
    public Map<String, Object> set(Actor a, String id, ItemCommands.Kit c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-kit:" + id, c, () -> {
            var kit = s.one("SELECT * FROM items WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
            String sku = str(kit, "sku");
            require(
                    ItemTypes.kit(kit.get("type")),
                    "SKU " + sku + " is a " + ItemTypes.label(kit.get("type")) + " item; only kits have components");
            if (!c.components().isEmpty())
                require(
                        ((Number) units.unit(a, str(kit, "uom")).get("decimals")).intValue() == 0,
                        "Kits are sold in whole units: give kit " + sku + " a count or pack base unit");
            var seen = new HashSet<String>();
            var lines = new ArrayList<String>();
            for (var line : c.components()) {
                require(!line.itemId().equals(id), "A kit cannot contain itself");
                require(seen.add(line.itemId()), "Enter each component once");
                var part = s.one(
                        "SELECT id,sku,name,type,uom,active FROM items WHERE tenant_id=? AND id=?",
                        a.tenant(),
                        line.itemId());
                require(
                        ItemTypes.stocked(part.get("type")),
                        "SKU " + part.get("sku") + " is a " + ItemTypes.label(part.get("type"))
                                + " item; kit components are stocked items");
                require(Boolean.TRUE.equals(part.get("active")), "SKU " + part.get("sku") + " is inactive");
                UnitService.precision(
                        units.unit(a, str(part, "uom")), line.quantity(), "Quantity of " + part.get("sku"));
                lines.add(ItemService.plain(line.quantity()) + " " + part.get("uom") + " " + part.get("sku"));
            }
            String before = summary(components(a, id));
            s.db().update("DELETE FROM item_kit_components WHERE tenant_id=? AND kit_item_id=?", a.tenant(), id);
            int position = 0;
            for (var line : c.components())
                s.db().update(
                                "INSERT INTO item_kit_components(id,tenant_id,kit_item_id,component_item_id,position,quantity,created_by) VALUES(?,?,?,?,?,?,?)",
                                id(),
                                a.tenant(),
                                id,
                                line.itemId(),
                                ++position,
                                line.quantity(),
                                a.id());
            String after = lines.isEmpty() ? "none" : String.join(", ", lines);
            s.db().update("UPDATE items SET updated_at=now() WHERE tenant_id=? AND id=?", a.tenant(), id);
            s.audit(
                    a,
                    "ITEM_KIT_UPDATED",
                    sku,
                    before.equals(after) ? "Saved without changes" : "Components " + before + " → " + after,
                    "ITEM",
                    id,
                    Store.values("components", before),
                    Store.values("components", after));
            return Map.of("id", id, "components", components(a, id));
        });
    }

    /**
     * The kit's components in order: {@code component_item_id}, {@code sku}, {@code name}, {@code type}, {@code uom},
     * {@code active}, {@code standard_cost}, {@code quantity} (component base units per kit base unit).
     */
    public List<Map<String, Object>> components(Actor a, String kitId) {
        return s.list("""
                SELECT c.component_item_id,i.sku,i.name,i.type,i.uom,i.active,i.standard_cost,c.quantity,c.position
                FROM item_kit_components c JOIN items i ON i.tenant_id=c.tenant_id AND i.id=c.component_item_id
                WHERE c.tenant_id=? AND c.kit_item_id=? ORDER BY c.position""", a.tenant(), kitId);
    }

    private static String summary(List<Map<String, Object>> components) {
        if (components.isEmpty()) return "none";
        var parts = new ArrayList<String>();
        for (var c : components)
            parts.add(ItemService.plain(dec(c.get("quantity"))) + " " + c.get("uom") + " " + c.get("sku"));
        return String.join(", ", parts);
    }
}
