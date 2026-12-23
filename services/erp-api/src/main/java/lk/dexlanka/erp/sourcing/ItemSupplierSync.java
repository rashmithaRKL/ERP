package lk.dexlanka.erp.sourcing;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.util.Objects;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;

/**
 * Keeps the V104 item fields {@code primary_supplier_id}/{@code supplier_sku} and the V111 preferred supplier link the
 * same supplier when the item form, item create or the product import writes the primary supplier: that supplier's
 * link (created in the base unit when missing) becomes the preferred one and takes the supplier SKU as its code.
 * Clearing the primary supplier of an item with links is refused. The caller holds the item row lock.
 */
public final class ItemSupplierSync {
    private ItemSupplierSync() {}

    public static void fromItem(Store s, Actor a, String itemId, String supplierId, String supplierSku) {
        var links = s.list(
                "SELECT id,supplier_id,preferred,supplier_item_code FROM item_suppliers WHERE tenant_id=? AND item_id=? ORDER BY created_at,id",
                a.tenant(),
                itemId);
        var item = s.one("SELECT sku,uom,lead_time_days FROM items WHERE tenant_id=? AND id=?", a.tenant(), itemId);
        if (supplierId == null) {
            require(
                    links.isEmpty(),
                    "SKU " + item.get("sku") + " has " + links.size() + " supplier link"
                            + (links.size() == 1 ? "" : "s")
                            + "; choose the preferred supplier on its Suppliers & reorder tab, or remove the links"
                            + " there before clearing the primary supplier");
            return;
        }
        var match = links.stream()
                .filter(l -> supplierId.equals(l.get("supplier_id")))
                .findFirst()
                .orElse(null);
        String name =
                str(s.one("SELECT name FROM partners WHERE tenant_id=? AND id=?", a.tenant(), supplierId), "name");
        if (match != null && Boolean.TRUE.equals(match.get("preferred"))) {
            if (!Objects.equals(match.get("supplier_item_code"), supplierSku))
                s.db().update(
                                "UPDATE item_suppliers SET supplier_item_code=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                supplierSku,
                                a.id(),
                                a.tenant(),
                                match.get("id"));
            return;
        }
        s.db().update(
                        "UPDATE item_suppliers SET preferred=false,updated_by=?,updated_at=now() WHERE tenant_id=? AND item_id=? AND preferred",
                        a.id(),
                        a.tenant(),
                        itemId);
        if (match != null) {
            s.db().update(
                            "UPDATE item_suppliers SET preferred=true,supplier_item_code=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            supplierSku,
                            a.id(),
                            a.tenant(),
                            match.get("id"));
            s.audit(
                    a,
                    "ITEM_SUPPLIER_PREFERRED",
                    str(item, "sku"),
                    name + " is now the preferred supplier (primary supplier set on the item)",
                    "ITEM",
                    itemId);
            return;
        }
        String currency = str(s.one("SELECT currency FROM tenants WHERE id=?", a.tenant()), "currency");
        s.db().update(
                        "INSERT INTO item_suppliers(id,tenant_id,item_id,supplier_id,supplier_item_code,purchase_unit,currency,lead_time_days,preferred,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?,true,?,?)",
                        id(),
                        a.tenant(),
                        itemId,
                        supplierId,
                        supplierSku,
                        item.get("uom"),
                        currency != null && currency.matches("[A-Z]{3}") ? currency : "LKR",
                        item.get("lead_time_days"),
                        a.id(),
                        a.id());
        s.audit(
                a,
                "ITEM_SUPPLIER_LINKED",
                str(item, "sku"),
                name + " linked as the preferred supplier (primary supplier set on the item)",
                "ITEM",
                itemId);
    }
}
