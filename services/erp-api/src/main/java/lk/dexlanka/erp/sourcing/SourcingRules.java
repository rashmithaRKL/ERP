package lk.dexlanka.erp.sourcing;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.Map;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/** Shared lookups and checks of the V111 sourcing commands (all tenant-scoped; a missing row is 404). */
@Component
class SourcingRules {
    static final String ACTIVE = "ACTIVE";
    static final String PHASE_OUT = "PHASE_OUT";
    static final String DISCONTINUED = "DISCONTINUED";
    static final String BLOCKED = "BLOCKED";

    private final Store s;

    SourcingRules(Store s) {
        this.s = s;
    }

    Map<String, Object> item(Actor a, String itemId) {
        return s.one("SELECT * FROM items WHERE tenant_id=? AND id=?", a.tenant(), itemId);
    }

    Map<String, Object> lockedItem(Actor a, String itemId) {
        return s.one("SELECT * FROM items WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), itemId);
    }

    /** 409 unless the item is bought: not a finished good, kit or made-to-order item, and flagged purchasable. */
    void requirePurchasable(Map<String, Object> item) {
        String sku = str(item, "sku");
        require(
                !ItemTypes.NOT_PURCHASABLE.contains(str(item, "type")),
                "SKU " + sku + " is a " + ItemTypes.label(item.get("type"))
                        + " item; finished goods, kits and made-to-order items are made, not bought");
        require(
                Boolean.TRUE.equals(item.get("purchasable")),
                "SKU " + sku + " is marked as not purchasable; change that on the item before linking suppliers");
    }

    /** An active supplier partner of the tenant (404 for another tenant's, 409 for a customer or inactive one). */
    Map<String, Object> activeSupplier(Actor a, String supplierId) {
        var p = s.one("SELECT * FROM partners WHERE tenant_id=? AND id=?", a.tenant(), supplierId);
        require("SUPPLIER".equals(p.get("type")), p.get("name") + " is a customer; choose a supplier");
        require(
                Boolean.TRUE.equals(p.get("active")),
                "Supplier " + p.get("name") + " is inactive; reactivate the supplier or choose another one");
        return p;
    }

    /**
     * The purchase unit and its factor (base units per purchase unit): the item's base unit (factor 1, the default) or
     * a unit conversion of the item flagged for purchase.
     */
    Unit purchaseUnit(Actor a, Map<String, Object> item, String requested) {
        String base = str(item, "uom");
        if (requested == null || requested.isBlank() || requested.strip().equals(base))
            return new Unit(base, BigDecimal.ONE);
        String code = requested.strip();
        var rows = s.list(
                "SELECT factor,purchase FROM item_unit_conversions WHERE tenant_id=? AND item_id=? AND unit_code=?",
                a.tenant(),
                item.get("id"),
                code);
        require(
                !rows.isEmpty(),
                "Unit " + code + " is not a unit of SKU " + item.get("sku") + "; add a unit conversion first");
        require(
                Boolean.TRUE.equals(rows.getFirst().get("purchase")),
                "SKU " + item.get("sku") + " is not purchased in " + code + "; allow purchasing on that unit first");
        return new Unit(code, new BigDecimal(rows.getFirst().get("factor").toString()));
    }

    /** Number of decimals the item's base unit allows. */
    int decimals(Actor a, Map<String, Object> item) {
        return ((Number) s.one("SELECT decimals FROM units WHERE tenant_id=? AND code=?", a.tenant(), item.get("uom"))
                        .get("decimals"))
                .intValue();
    }

    String currency(String tenant) {
        String c = str(s.one("SELECT currency FROM tenants WHERE id=?", tenant), "currency");
        return c.matches("[A-Z]{3}") ? c : "LKR";
    }

    /**
     * Writes the preferred link through to the V104 item fields {@code primary_supplier_id} and {@code supplier_sku};
     * with no link left, clears them when they still name {@code removedSupplier}.
     */
    void syncPrimarySupplier(Actor a, String itemId, String removedSupplier) {
        var preferred = s.list(
                "SELECT supplier_id,supplier_item_code FROM item_suppliers WHERE tenant_id=? AND item_id=? AND preferred",
                a.tenant(),
                itemId);
        if (!preferred.isEmpty()) {
            s.db().update(
                            "UPDATE items SET primary_supplier_id=?,supplier_sku=?,updated_at=now() WHERE tenant_id=? AND id=?"
                                    + " AND (primary_supplier_id IS DISTINCT FROM ? OR supplier_sku IS DISTINCT FROM ?)",
                            preferred.getFirst().get("supplier_id"),
                            preferred.getFirst().get("supplier_item_code"),
                            a.tenant(),
                            itemId,
                            preferred.getFirst().get("supplier_id"),
                            preferred.getFirst().get("supplier_item_code"));
        } else if (removedSupplier != null) {
            s.db().update(
                            "UPDATE items SET primary_supplier_id=NULL,supplier_sku=NULL,updated_at=now() WHERE tenant_id=? AND id=? AND primary_supplier_id=?",
                            a.tenant(),
                            itemId,
                            removedSupplier);
        }
    }

    static String label(String status) {
        return switch (status) {
            case PHASE_OUT -> "being phased out";
            case DISCONTINUED -> "discontinued";
            case BLOCKED -> "blocked";
            default -> "active";
        };
    }

    static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }

    record Unit(String code, BigDecimal factor) {}
}
