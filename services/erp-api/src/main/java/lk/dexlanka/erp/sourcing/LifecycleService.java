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
 * V111 item lifecycle: ACTIVE, PHASE_OUT, DISCONTINUED, BLOCKED, with a reason (required except for ACTIVE), an
 * optional replacement item for PHASE_OUT/DISCONTINUED and an append-only history. The database enforces what each
 * status refuses (V111 triggers on purchase-order, sales-order and point-of-sale lines). PLANNER, ADMIN.
 */
@Service
public class LifecycleService {
    private final Store s;
    private final SourcingRules rules;

    LifecycleService(Store s, SourcingRules rules) {
        this.s = s;
        this.rules = rules;
    }

    @Transactional
    public Map<String, Object> change(Actor a, String itemId, SourcingCommands.Lifecycle c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "item-lifecycle:" + itemId, c, () -> {
            var item = rules.lockedItem(a, itemId);
            String sku = str(item, "sku");
            String from = str(item, "lifecycle_status");
            String to = c.status();
            require(!from.equals(to), "SKU " + sku + " is already " + SourcingRules.label(to));
            String reason = blankToNull(c.reason());
            require(
                    reason != null || to.equals(SourcingRules.ACTIVE),
                    "Give a reason why SKU " + sku + " is " + SourcingRules.label(to));
            String replacement = blankToNull(c.replacementItemId());
            String replacementSku = null;
            if (replacement != null) {
                require(
                        to.equals(SourcingRules.PHASE_OUT) || to.equals(SourcingRules.DISCONTINUED),
                        "Only an item being phased out or discontinued names a replacement");
                require(!replacement.equals(itemId), "An item cannot replace itself");
                var r = rules.item(a, replacement);
                replacementSku = str(r, "sku");
                require(
                        Boolean.TRUE.equals(r.get("active")) && SourcingRules.ACTIVE.equals(r.get("lifecycle_status")),
                        "Replacement SKU " + replacementSku + " must be an active item");
            }
            s.db().update(
                            "UPDATE items SET lifecycle_status=?,lifecycle_reason=?,lifecycle_replacement_id=?,lifecycle_changed_at=now(),lifecycle_changed_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            to,
                            reason,
                            replacement,
                            a.id(),
                            a.tenant(),
                            itemId);
            s.db().update(
                            "INSERT INTO item_lifecycle_events(id,tenant_id,item_id,from_status,to_status,reason,replacement_item_id,changed_by) VALUES(?,?,?,?,?,?,?,?)",
                            id(),
                            a.tenant(),
                            itemId,
                            from,
                            to,
                            reason,
                            replacement,
                            a.id());
            long open = openPurchaseLines(a, itemId);
            s.audit(
                    a,
                    "ITEM_LIFECYCLE_CHANGED",
                    sku,
                    "Now " + SourcingRules.label(to) + (reason == null ? "" : ": " + reason)
                            + (replacementSku == null ? "" : " · replaced by SKU " + replacementSku)
                            + (open > 0 ? " · " + open + " open purchase-order line(s) stay valid" : ""),
                    "ITEM",
                    itemId,
                    Store.values(
                            "lifecycle_status",
                            from,
                            "lifecycle_reason",
                            item.get("lifecycle_reason"),
                            "lifecycle_replacement_id",
                            item.get("lifecycle_replacement_id")),
                    Store.values(
                            "lifecycle_status",
                            to,
                            "lifecycle_reason",
                            reason,
                            "lifecycle_replacement_id",
                            replacement));
            var out = new LinkedHashMap<String, Object>();
            out.put("id", itemId);
            out.put("status", to);
            out.put("previousStatus", from);
            out.put("openPurchaseLines", open);
            return out;
        });
    }

    long openPurchaseLines(Actor a, String itemId) {
        return ((Number) s.one("""
                        SELECT COUNT(*) AS n FROM purchase_order_lines l
                        JOIN purchase_orders po ON po.tenant_id=l.tenant_id AND in_company(po.company_id) AND po.id=l.purchase_order_id
                        WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? AND l.received<l.base_quantity
                          AND po.status IN ('DRAFT','SUBMITTED','APPROVED','PARTIAL')""", a.tenant(), itemId).get("n")).longValue();
    }
}
