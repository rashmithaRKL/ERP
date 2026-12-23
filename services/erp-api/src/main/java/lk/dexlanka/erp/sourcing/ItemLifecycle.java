package lk.dexlanka.erp.sourcing;

import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.Map;
import lk.dexlanka.erp.platform.Store;

/**
 * V111 lifecycle checks for the services that write draft lines, confirm and dispatch sales orders and price till
 * carts (the triggers of {@code V111__item_suppliers_reorder.sql} cover every other line). The messages are the
 * triggers' own, so a refusal reads the same whichever path caught it.
 */
public final class ItemLifecycle {
    private ItemLifecycle() {}

    /** Whether {@code status} keeps an item off new purchase-order lines. */
    public static boolean refusesPurchase(Object status) {
        return SourcingRules.DISCONTINUED.equals(status) || SourcingRules.BLOCKED.equals(status);
    }

    /** The refusal for a discontinued or blocked item row ({@code sku}, {@code lifecycle_status}). */
    public static String purchaseRefusal(Map<String, Object> item) {
        return "SKU " + item.get("sku") + " is " + SourcingRules.label(str(item, "lifecycle_status"))
                + "; it cannot be put on new purchase orders";
    }

    /** 409 when the item row (with {@code sku} and {@code lifecycle_status}) is discontinued or blocked. */
    public static void requirePurchasable(Map<String, Object> item) {
        require(!refusesPurchase(item.get("lifecycle_status")), purchaseRefusal(item));
    }

    /** 409 when the item row (with {@code sku} and {@code lifecycle_status}) is blocked. */
    public static void requireSellable(Map<String, Object> item) {
        require(
                !SourcingRules.BLOCKED.equals(item.get("lifecycle_status")),
                "SKU " + item.get("sku") + " is blocked; it cannot be sold");
    }

    /** 409 when the item is blocked or, for a kit, one of its components is. */
    public static void requireSellable(Store s, String tenant, String itemId) {
        var rows = s.list("""
                SELECT i.sku,NULL AS kit FROM items i
                WHERE i.tenant_id=? AND i.id=? AND i.lifecycle_status='BLOCKED'
                UNION ALL
                (SELECT c.sku,k.sku FROM item_kit_components x
                 JOIN items c ON c.tenant_id=x.tenant_id AND c.id=x.component_item_id
                 JOIN items k ON k.tenant_id=x.tenant_id AND k.id=x.kit_item_id
                 WHERE x.tenant_id=? AND x.kit_item_id=? AND c.lifecycle_status='BLOCKED'
                 ORDER BY x.position LIMIT 1)
                LIMIT 1""", tenant, itemId, tenant, itemId);
        if (rows.isEmpty()) return;
        var r = rows.getFirst();
        require(
                false,
                r.get("kit") == null
                        ? "SKU " + r.get("sku") + " is blocked; it cannot be sold"
                        : "SKU " + r.get("sku") + " in kit " + r.get("kit") + " is blocked; the kit cannot be sold");
    }
}
