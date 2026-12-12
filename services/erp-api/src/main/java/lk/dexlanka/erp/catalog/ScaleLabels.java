package lk.dexlanka.erp.catalog;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Resolves the store-configured EAN-13 weight format and preserves the item base unit. */
@Service
public class ScaleLabels {
    private final Store store;
    private final UnitService units;

    ScaleLabels(Store store, UnitService units) {
        this.store = store;
        this.units = units;
    }

    record Setting(
            @NotNull @Pattern(regexp = "2[0-9]{6}") String prefix,
            @NotNull @Min(0) @Max(5) Integer decimalPlaces) {}

    public record Match(String itemId, String sku, String name, String unit, BigDecimal quantity) {}

    Map<String, Object> setting(Actor actor, String itemId) {
        return store
                .list(
                        "SELECT prefix,unit_code,decimal_places FROM item_scale_labels WHERE tenant_id=? AND item_id=?",
                        actor.tenant(),
                        itemId)
                .stream()
                .findFirst()
                .orElse(null);
    }

    @Transactional
    public Map<String, Object> save(Actor actor, String itemId, Setting setting, String key) {
        actor.allow("PLANNER");
        return store.once(actor, key, "save-scale-label:" + itemId, setting, () -> {
            var item = item(actor, itemId);
            var code = str(item, "uom");
            var unit = units.activeUnit(actor, code);
            require("MASS".equals(unit.get("kind")), "A scale label requires a weight-based item unit");
            require(
                    setting.decimalPlaces() <= ((Number) unit.get("decimals")).intValue(),
                    "The label precision exceeds the item's unit precision");
            require(
                    store.list(
                                    "SELECT 1 FROM item_scale_labels WHERE tenant_id=? AND prefix=? AND item_id<>?",
                                    actor.tenant(),
                                    setting.prefix(),
                                    itemId)
                            .isEmpty(),
                    "This scale-label prefix already belongs to another item");
            store.db().update("""
                    INSERT INTO item_scale_labels(tenant_id,item_id,prefix,unit_code,decimal_places) VALUES(?,?,?,?,?)
                    ON CONFLICT (tenant_id,item_id) DO UPDATE SET prefix=EXCLUDED.prefix,unit_code=EXCLUDED.unit_code,
                        decimal_places=EXCLUDED.decimal_places
                    """, actor.tenant(), itemId, setting.prefix(), code, setting.decimalPlaces());
            store.audit(actor, "ITEM_SCALE_LABEL_SAVED", str(item, "sku"), setting.prefix());
            return Map.of("prefix", setting.prefix(), "unit_code", code, "decimal_places", setting.decimalPlaces());
        });
    }

    @Transactional
    public Map<String, Object> remove(Actor actor, String itemId, String key) {
        actor.allow("PLANNER");
        return store.once(actor, key, "remove-scale-label:" + itemId, Map.of(), () -> {
            var item = item(actor, itemId);
            if (store.db()
                            .update(
                                    "DELETE FROM item_scale_labels WHERE tenant_id=? AND item_id=?",
                                    actor.tenant(),
                                    itemId)
                    > 0) {
                store.audit(actor, "ITEM_SCALE_LABEL_REMOVED", str(item, "sku"), "Scale label removed");
            }
            return Map.of("id", itemId, "status", "REMOVED");
        });
    }

    public Match resolve(Actor actor, String barcode) {
        if (!barcode.matches("2[0-9]{12}")) return null;
        var rows = store.list("""
                SELECT l.item_id,l.unit_code,l.decimal_places,i.sku,i.name,i.active,i.uom,
                       u.kind,u.decimals,u.active AS unit_active
                FROM item_scale_labels l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                JOIN units u ON u.tenant_id=l.tenant_id AND u.code=l.unit_code
                WHERE l.tenant_id=? AND l.prefix=?
                """, actor.tenant(), barcode.substring(0, 7));
        if (rows.isEmpty()) return null;
        var row = rows.getFirst();
        require(validChecksum(barcode), "Invalid scale-label check digit");
        require(Boolean.TRUE.equals(row.get("active")), "The item on this scale label is inactive");
        String unit = str(row, "unit_code");
        int decimals = ((Number) row.get("decimal_places")).intValue();
        require(
                unit.equals(row.get("uom"))
                        && "MASS".equals(row.get("kind"))
                        && Boolean.TRUE.equals(row.get("unit_active"))
                        && decimals <= ((Number) row.get("decimals")).intValue(),
                "The item unit changed. Check its scale-label setup before scanning");
        var quantity = new BigDecimal(barcode.substring(7, 12)).movePointLeft(decimals);
        require(quantity.signum() > 0, "A scale label must contain a positive weight");
        return new Match(str(row, "item_id"), str(row, "sku"), str(row, "name"), unit, quantity);
    }

    private Map<String, Object> item(Actor actor, String id) {
        return store.one("SELECT sku,uom FROM items WHERE tenant_id=? AND id=?", actor.tenant(), id);
    }

    private static boolean validChecksum(String barcode) {
        int sum = 0;
        for (int i = 0; i < 12; i++) sum += (barcode.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        return (10 - sum % 10) % 10 == barcode.charAt(12) - '0';
    }
}
