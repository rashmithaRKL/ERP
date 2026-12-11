package lk.dexlanka.erp.traceability;

import static lk.dexlanka.erp.platform.Store.require;

import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;

/**
 * Recall holds (V70, EP-1d): containment holds every lot of a recall's affected set, independent of the lot's quality
 * status. While the hold stands the lot is not released by a passed inspection or a settled NCR, and it is not
 * reserved, issued, transferred, reworked or dispatched. The rule lives in the database function {@code
 * active_recall_hold(tenant, lot)}; quality, manufacturing, inventory and sales call these helpers inside their own
 * command transaction (a deliberate cross-package dependency, like containment's call into {@code
 * quality.NcrService}). Static helpers over the caller's {@link Store}, so callers need no new constructor argument.
 */
public final class RecallHolds {
    private RecallHolds() {}

    /** The number of the contained recall holding {@code lotId}, or null when no recall holds it. */
    public static String holdingRecall(Store s, String tenant, String lotId) {
        if (lotId == null) return null;
        return s.db().queryForObject("SELECT active_recall_hold(?,?)", String.class, tenant, lotId);
    }

    /**
     * 409 when a contained recall holds the lot: "Lot … is on hold for recall RCL-…; release it from the recall before
     * it can be {@code action}".
     */
    public static void requireFree(Store s, Actor a, String lotId, Object lotNumber, String action) {
        String recall = holdingRecall(s, a.tenant(), lotId);
        if (recall != null) require(false, message(lotNumber, recall, action));
    }

    public static String message(Object lotNumber, String recall, String action) {
        return "Lot " + lotNumber + " is on hold for recall " + recall
                + "; release it from the recall before it can be " + action;
    }

    /** SQL predicate for lot queries: true when no contained recall holds the lot of alias {@code lotAlias}. */
    public static String free(String lotAlias) {
        return "active_recall_hold(" + lotAlias + ".tenant_id," + lotAlias + ".id) IS NULL";
    }
}
