package lk.dexlanka.erp.sourcing;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.sourcing.SourcingRules.blankToNull;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V111 supplier links of an item: supplier item code, purchase unit, pack size, minimum order, agreed price and
 * currency, lead time. An item with links has exactly one preferred link (the first one, until another is marked
 * preferred; removing it promotes the oldest remaining link), written through to the V104 item fields
 * {@code primary_supplier_id} and {@code supplier_sku} (and kept from them by {@link ItemSupplierSync}). PLANNER or
 * WAREHOUSE (the purchasing roles; WAREHOUSE already chooses the supplier of the orders it raises), ADMIN.
 */
@Service
public class SupplierLinkService {
    private final Store s;
    private final SourcingRules rules;

    SupplierLinkService(Store s, SourcingRules rules) {
        this.s = s;
        this.rules = rules;
    }

    @Transactional
    public Map<String, Object> add(Actor a, String itemId, SourcingCommands.SupplierLink c, String key) {
        a.allow("PLANNER", "WAREHOUSE");
        return s.once(a, key, "item-supplier-add:" + itemId, c, () -> {
            var item = rules.lockedItem(a, itemId);
            rules.requirePurchasable(item);
            var supplier = rules.activeSupplier(a, c.supplierId());
            require(
                    s.list(
                                    "SELECT 1 FROM item_suppliers WHERE tenant_id=? AND item_id=? AND supplier_id=?",
                                    a.tenant(),
                                    itemId,
                                    c.supplierId())
                            .isEmpty(),
                    supplier.get("name") + " is already a supplier of SKU " + item.get("sku") + "; edit that link");
            var unit = rules.purchaseUnit(a, item, c.purchaseUnit());
            boolean first = s.list("SELECT 1 FROM item_suppliers WHERE tenant_id=? AND item_id=?", a.tenant(), itemId)
                    .isEmpty();
            // An item still naming only its V104 primary supplier keeps it: that link is created first, as preferred.
            Object primary = item.get("primary_supplier_id");
            if (first && primary != null && !primary.equals(c.supplierId())) {
                ItemSupplierSync.fromItem(
                        s, a, itemId, str(item, "primary_supplier_id"), (String) item.get("supplier_sku"));
                first = false;
            }
            boolean preferred = first || Boolean.TRUE.equals(c.preferred());
            if (preferred && !first) demote(a, itemId);
            String id = id();
            s.db().update(
                            "INSERT INTO item_suppliers(id,tenant_id,item_id,supplier_id,supplier_item_code,purchase_unit,pack_size,min_order_qty,agreed_price,currency,lead_time_days,preferred,notes,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            itemId,
                            c.supplierId(),
                            blankToNull(c.supplierItemCode()),
                            unit.code(),
                            c.packSize() == null ? BigDecimal.ONE : c.packSize(),
                            c.minOrderQty() == null ? BigDecimal.ZERO : c.minOrderQty(),
                            c.agreedPrice(),
                            c.currency() == null ? rules.currency(a.tenant()) : c.currency(),
                            c.leadTimeDays() == null
                                    ? ((Number) item.get("lead_time_days")).intValue()
                                    : c.leadTimeDays(),
                            preferred,
                            blankToNull(c.notes()),
                            a.id(),
                            a.id());
            if (preferred) rules.syncPrimarySupplier(a, itemId, null);
            s.audit(
                    a,
                    "ITEM_SUPPLIER_LINKED",
                    str(item, "sku"),
                    supplier.get("name") + " linked" + (preferred ? " as the preferred supplier" : ""),
                    "ITEM",
                    itemId);
            return result(a, itemId, id);
        });
    }

    @Transactional
    public Map<String, Object> update(
            Actor a, String itemId, String linkId, SourcingCommands.SupplierLink c, String key) {
        a.allow("PLANNER", "WAREHOUSE");
        return s.once(a, key, "item-supplier-edit:" + linkId, c, () -> {
            var item = rules.lockedItem(a, itemId);
            var link = link(a, itemId, linkId);
            var supplierName = supplierName(a, link);
            require(
                    c.supplierId().equals(link.get("supplier_id")),
                    "This link is for " + supplierName + "; remove it and link the other supplier instead");
            rules.requirePurchasable(item);
            boolean wasPreferred = Boolean.TRUE.equals(link.get("preferred"));
            require(
                    !(wasPreferred && Boolean.FALSE.equals(c.preferred())),
                    "SKU " + item.get("sku")
                            + " needs one preferred supplier; mark another supplier preferred instead");
            boolean preferred = wasPreferred || Boolean.TRUE.equals(c.preferred());
            var unit = rules.purchaseUnit(a, item, c.purchaseUnit());
            if (preferred && !wasPreferred) demote(a, itemId);
            var before = snapshot(link);
            s.db().update(
                            "UPDATE item_suppliers SET supplier_item_code=?,purchase_unit=?,pack_size=?,min_order_qty=?,agreed_price=?,currency=?,lead_time_days=?,preferred=?,notes=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            blankToNull(c.supplierItemCode()),
                            unit.code(),
                            c.packSize() == null ? BigDecimal.ONE : c.packSize(),
                            c.minOrderQty() == null ? BigDecimal.ZERO : c.minOrderQty(),
                            c.agreedPrice(),
                            c.currency() == null ? rules.currency(a.tenant()) : c.currency(),
                            c.leadTimeDays() == null
                                    ? ((Number) item.get("lead_time_days")).intValue()
                                    : c.leadTimeDays(),
                            preferred,
                            blankToNull(c.notes()),
                            a.id(),
                            a.tenant(),
                            linkId);
            if (preferred) rules.syncPrimarySupplier(a, itemId, null);
            s.audit(
                    a,
                    "ITEM_SUPPLIER_UPDATED",
                    str(item, "sku"),
                    "Supplier link to " + supplierName + " updated",
                    "ITEM",
                    itemId,
                    before,
                    snapshot(link(a, itemId, linkId)));
            return result(a, itemId, linkId);
        });
    }

    @Transactional
    public Map<String, Object> prefer(Actor a, String itemId, String linkId, String key) {
        a.allow("PLANNER", "WAREHOUSE");
        return s.once(a, key, "item-supplier-preferred:" + linkId, Map.of("linkId", linkId), () -> {
            var item = rules.lockedItem(a, itemId);
            var link = link(a, itemId, linkId);
            if (!Boolean.TRUE.equals(link.get("preferred"))) {
                demote(a, itemId);
                s.db().update(
                                "UPDATE item_suppliers SET preferred=true,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                a.id(),
                                a.tenant(),
                                linkId);
                rules.syncPrimarySupplier(a, itemId, null);
                s.audit(
                        a,
                        "ITEM_SUPPLIER_PREFERRED",
                        str(item, "sku"),
                        supplierName(a, link) + " is now the preferred supplier",
                        "ITEM",
                        itemId);
            }
            return result(a, itemId, linkId);
        });
    }

    @Transactional
    public Map<String, Object> remove(Actor a, String itemId, String linkId, String key) {
        a.allow("PLANNER", "WAREHOUSE");
        return s.once(a, key, "item-supplier-remove:" + linkId, Map.of("linkId", linkId), () -> {
            var item = rules.lockedItem(a, itemId);
            var link = link(a, itemId, linkId);
            String supplierName = supplierName(a, link);
            s.db().update("DELETE FROM item_suppliers WHERE tenant_id=? AND id=?", a.tenant(), linkId);
            String promoted = null;
            if (Boolean.TRUE.equals(link.get("preferred"))) {
                var next = s.list(
                        "SELECT id FROM item_suppliers WHERE tenant_id=? AND item_id=? ORDER BY created_at,id LIMIT 1",
                        a.tenant(),
                        itemId);
                if (!next.isEmpty()) {
                    promoted = str(next.getFirst(), "id");
                    s.db().update(
                                    "UPDATE item_suppliers SET preferred=true,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                                    a.id(),
                                    a.tenant(),
                                    promoted);
                }
                rules.syncPrimarySupplier(a, itemId, str(link, "supplier_id"));
            }
            s.audit(
                    a,
                    "ITEM_SUPPLIER_REMOVED",
                    str(item, "sku"),
                    supplierName + " removed as a supplier"
                            + (promoted == null ? "" : "; the oldest remaining link is now preferred"),
                    "ITEM",
                    itemId);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", linkId);
            out.put("removed", true);
            out.put("preferredLinkId", preferredLinkId(a, itemId));
            return out;
        });
    }

    private void demote(Actor a, String itemId) {
        s.db().update(
                        "UPDATE item_suppliers SET preferred=false,updated_by=?,updated_at=now() WHERE tenant_id=? AND item_id=? AND preferred",
                        a.id(),
                        a.tenant(),
                        itemId);
    }

    private Map<String, Object> link(Actor a, String itemId, String linkId) {
        return s.one(
                "SELECT * FROM item_suppliers WHERE tenant_id=? AND item_id=? AND id=?", a.tenant(), itemId, linkId);
    }

    private String supplierName(Actor a, Map<String, Object> link) {
        return str(
                s.one("SELECT name FROM partners WHERE tenant_id=? AND id=?", a.tenant(), link.get("supplier_id")),
                "name");
    }

    private String preferredLinkId(Actor a, String itemId) {
        var rows = s.list(
                "SELECT id FROM item_suppliers WHERE tenant_id=? AND item_id=? AND preferred", a.tenant(), itemId);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }

    private Map<String, Object> result(Actor a, String itemId, String linkId) {
        var link = link(a, itemId, linkId);
        var out = new LinkedHashMap<String, Object>();
        out.put("id", linkId);
        out.put("itemId", itemId);
        out.put("supplierId", link.get("supplier_id"));
        out.put("preferred", link.get("preferred"));
        out.put("preferredLinkId", preferredLinkId(a, itemId));
        return out;
    }

    private static Map<String, Object> snapshot(Map<String, Object> link) {
        return Store.values(
                "supplier_item_code", link.get("supplier_item_code"),
                "purchase_unit", link.get("purchase_unit"),
                "pack_size", link.get("pack_size"),
                "min_order_qty", link.get("min_order_qty"),
                "agreed_price", link.get("agreed_price"),
                "currency", link.get("currency"),
                "lead_time_days", link.get("lead_time_days"),
                "preferred", link.get("preferred"),
                "notes", link.get("notes"));
    }
}
