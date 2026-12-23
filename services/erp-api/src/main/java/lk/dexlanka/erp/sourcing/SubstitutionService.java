package lk.dexlanka.erp.sourcing;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;
import static lk.dexlanka.erp.sourcing.SourcingRules.blankToNull;

import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V111 one-way substitutions (a substitute may replace the item, with a priority; the reverse needs its own entry) and
 * compatibility (another item, stored once per pair, or a free-text model). Item master data: PLANNER, ADMIN.
 */
@Service
public class SubstitutionService {
    private final Store s;
    private final SourcingRules rules;

    SubstitutionService(Store s, SourcingRules rules) {
        this.s = s;
        this.rules = rules;
    }

    @Transactional
    public Map<String, Object> addSubstitute(Actor a, String itemId, SourcingCommands.Substitute c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-substitute-add:" + itemId, c, () -> {
            var item = rules.lockedItem(a, itemId);
            require(!c.substituteItemId().equals(itemId), "An item cannot substitute itself");
            var substitute = rules.item(a, c.substituteItemId());
            requireUsable(substitute, "a substitute");
            require(
                    s.list(
                                    "SELECT 1 FROM item_substitutes WHERE tenant_id=? AND item_id=? AND substitute_item_id=?",
                                    a.tenant(),
                                    itemId,
                                    c.substituteItemId())
                            .isEmpty(),
                    "SKU " + substitute.get("sku") + " is already a substitute for SKU " + item.get("sku"));
            String id = id();
            s.db().update(
                            "INSERT INTO item_substitutes(id,tenant_id,item_id,substitute_item_id,priority,notes,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            itemId,
                            c.substituteItemId(),
                            c.priority() == null ? 1 : c.priority(),
                            blankToNull(c.notes()),
                            a.id(),
                            a.id());
            s.audit(
                    a,
                    "ITEM_SUBSTITUTE_ADDED",
                    str(item, "sku"),
                    "SKU " + substitute.get("sku") + " may substitute it (priority "
                            + (c.priority() == null ? 1 : c.priority()) + ")",
                    "ITEM",
                    itemId);
            return Map.of("id", id);
        });
    }

    @Transactional
    public Map<String, Object> updateSubstitute(
            Actor a, String itemId, String entryId, SourcingCommands.Substitute c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-substitute-edit:" + entryId, c, () -> {
            var item = rules.lockedItem(a, itemId);
            var entry = substitute(a, itemId, entryId);
            require(
                    c.substituteItemId().equals(entry.get("substitute_item_id")),
                    "This entry is for another substitute; remove it and add the new substitute instead");
            int priority = c.priority() == null ? 1 : c.priority();
            s.db().update(
                            "UPDATE item_substitutes SET priority=?,notes=?,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            priority,
                            blankToNull(c.notes()),
                            a.id(),
                            a.tenant(),
                            entryId);
            s.audit(
                    a,
                    "ITEM_SUBSTITUTE_UPDATED",
                    str(item, "sku"),
                    "Substitute SKU " + entry.get("sku") + " updated",
                    "ITEM",
                    itemId,
                    Store.values("priority", entry.get("priority"), "notes", entry.get("notes")),
                    Store.values("priority", priority, "notes", blankToNull(c.notes())));
            return Map.of("id", entryId);
        });
    }

    @Transactional
    public Map<String, Object> removeSubstitute(Actor a, String itemId, String entryId, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-substitute-remove:" + entryId, Map.of("entryId", entryId), () -> {
            var item = rules.lockedItem(a, itemId);
            var entry = substitute(a, itemId, entryId);
            s.db().update("DELETE FROM item_substitutes WHERE tenant_id=? AND id=?", a.tenant(), entryId);
            s.audit(
                    a,
                    "ITEM_SUBSTITUTE_REMOVED",
                    str(item, "sku"),
                    "SKU " + entry.get("sku") + " no longer substitutes it",
                    "ITEM",
                    itemId);
            return removed(entryId);
        });
    }

    @Transactional
    public Map<String, Object> addCompatibility(Actor a, String itemId, SourcingCommands.Compatibility c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-compatibility-add:" + itemId, c, () -> {
            var item = rules.lockedItem(a, itemId);
            String other = blankToNull(c.compatibleItemId());
            String model = blankToNull(c.model());
            require((other == null) != (model == null), "Name either a compatible item or a model, not both");
            String detail;
            if (other != null) {
                require(!other.equals(itemId), "An item is always compatible with itself");
                var compatible = rules.item(a, other);
                require(
                        s.list(
                                        "SELECT 1 FROM item_compatibility WHERE tenant_id=? AND ((item_id=? AND compatible_item_id=?) OR (item_id=? AND compatible_item_id=?))",
                                        a.tenant(),
                                        itemId,
                                        other,
                                        other,
                                        itemId)
                                .isEmpty(),
                        "SKU " + item.get("sku") + " is already compatible with SKU " + compatible.get("sku"));
                detail = "Compatible with SKU " + compatible.get("sku");
            } else {
                require(
                        s.list(
                                        "SELECT 1 FROM item_compatibility WHERE tenant_id=? AND item_id=? AND lower(btrim(model))=lower(?)",
                                        a.tenant(),
                                        itemId,
                                        model)
                                .isEmpty(),
                        "SKU " + item.get("sku") + " is already compatible with " + model);
                detail = "Compatible with model " + model;
            }
            String id = id();
            s.db().update(
                            "INSERT INTO item_compatibility(id,tenant_id,item_id,compatible_item_id,model,notes,created_by) VALUES(?,?,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            itemId,
                            other,
                            model,
                            blankToNull(c.notes()),
                            a.id());
            s.audit(a, "ITEM_COMPATIBILITY_ADDED", str(item, "sku"), detail, "ITEM", itemId);
            return Map.of("id", id);
        });
    }

    @Transactional
    public Map<String, Object> removeCompatibility(Actor a, String itemId, String entryId, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-compatibility-remove:" + entryId, Map.of("entryId", entryId), () -> {
            var item = rules.lockedItem(a, itemId);
            var entry = s.one("""
                    SELECT c.*,o.sku AS other_sku FROM item_compatibility c
                    LEFT JOIN items o ON o.tenant_id=c.tenant_id
                     AND o.id=CASE WHEN c.item_id=? THEN c.compatible_item_id ELSE c.item_id END
                    WHERE c.tenant_id=? AND c.id=? AND (c.item_id=? OR c.compatible_item_id=?)""", itemId, a.tenant(), entryId, itemId, itemId);
            s.db().update("DELETE FROM item_compatibility WHERE tenant_id=? AND id=?", a.tenant(), entryId);
            s.audit(
                    a,
                    "ITEM_COMPATIBILITY_REMOVED",
                    str(item, "sku"),
                    entry.get("model") != null
                            ? "No longer listed as compatible with model " + entry.get("model")
                            : "No longer listed as compatible with SKU " + entry.get("other_sku"),
                    "ITEM",
                    itemId);
            return removed(entryId);
        });
    }

    /** An active item that is neither discontinued nor blocked. */
    private static void requireUsable(Map<String, Object> item, String role) {
        String sku = str(item, "sku");
        require(Boolean.TRUE.equals(item.get("active")), "SKU " + sku + " is inactive; it cannot be " + role);
        String status = str(item, "lifecycle_status");
        require(
                !SourcingRules.DISCONTINUED.equals(status) && !SourcingRules.BLOCKED.equals(status),
                "SKU " + sku + " is " + SourcingRules.label(status) + "; it cannot be " + role);
    }

    private Map<String, Object> substitute(Actor a, String itemId, String entryId) {
        return s.one("""
                SELECT x.*,i.sku FROM item_substitutes x
                JOIN items i ON i.tenant_id=x.tenant_id AND i.id=x.substitute_item_id
                WHERE x.tenant_id=? AND x.item_id=? AND x.id=?""", a.tenant(), itemId, entryId);
    }

    private static Map<String, Object> removed(String id) {
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("removed", true);
        return out;
    }
}
