package lk.dexlanka.erp.bakery;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * Keeps the recipe cost history and the margin alerts current. Runs inside a command that moved a cost or a price (a
 * recorded supplier price, a recipe, the settings, a recompute) and from {@link MarginWatchConsumer} after goods
 * receipts, stock adjustments, opening stock, standard costs and price-book changes elsewhere in the ERP.
 *
 * <p>For each product with a recipe: a new {@code recipe_cost_snapshots} row when its unit cost, price or threshold
 * differs from its latest snapshot (to the cent); then, if its margin is below its threshold, the one open alert is
 * raised (audited {@code MARGIN_ALERT_RAISED}, which is also the outbox event the notifications centre can deliver) or
 * updated in place (dedupe: never a second open alert for the product); if it recovered, the open alert is resolved
 * ({@code MARGIN_ALERT_RESOLVED}). Products without a selling price never alert.
 */
@Component
class MarginWatch {
    private final Store s;
    private final MarginEngine engine;

    MarginWatch(Store s, MarginEngine engine) {
        this.s = s;
        this.engine = engine;
    }

    record Outcome(int snapshots, int raised, int updated, int resolved) {
        Map<String, Object> toMap() {
            return Map.of("snapshots", snapshots, "raised", raised, "updated", updated, "resolved", resolved);
        }
    }

    /** Runs in the caller's transaction, after the caller took the workspace lock. */
    Outcome recompute(Actor a, String cause) {
        var method = engine.compute(a, null, Map.of());
        if (method.isEmpty()) return new Outcome(0, 0, 0, 0);
        var latest = new HashMap<String, Map<String, Object>>();
        for (var r : s.list("""
                SELECT DISTINCT ON (item_id) item_id,unit_cost,price,threshold_pct,cost_method FROM recipe_cost_snapshots
                WHERE tenant_id=? ORDER BY item_id,computed_at DESC,id DESC""", a.tenant())) latest.put(str(r, "item_id"), r);
        var open = new HashMap<String, Map<String, Object>>();
        for (var r : s.list("SELECT * FROM margin_alerts WHERE tenant_id=? AND status='OPEN' FOR UPDATE", a.tenant()))
            open.put(str(r, "item_id"), r);
        String costMethod = methodOf(a);
        int snapshots = 0;
        int raised = 0;
        int updated = 0;
        int resolved = 0;
        String why = cause == null ? "" : cause.length() > 400 ? cause.substring(0, 400) : cause;
        for (var m : method) {
            var last = latest.get(m.itemId());
            BigDecimal cost = MarginEngine.money(m.unitCost());
            BigDecimal price = m.price() == null ? null : MarginEngine.money(m.price());
            boolean changed = last == null
                    || dec(last.get("unit_cost"))
                                    .setScale(2, RoundingMode.HALF_UP)
                                    .compareTo(cost)
                            != 0
                    || !sameMoney(last.get("price"), price)
                    || dec(last.get("threshold_pct")).compareTo(m.thresholdPct()) != 0
                    || !costMethod.equals(last.get("cost_method"));
            if (changed) {
                s.db().update(
                                """
                                INSERT INTO recipe_cost_snapshots(id,tenant_id,item_id,cost_method,material_cost,labour_overhead,unit_cost,
                                  price,margin_amount,margin_pct,threshold_pct,cause) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)""",
                                id(),
                                a.tenant(),
                                m.itemId(),
                                costMethod,
                                MarginEngine.money(m.materialCost()),
                                MarginEngine.money(m.labourOverhead()),
                                cost,
                                price,
                                m.marginAmount() == null ? null : MarginEngine.money(m.marginAmount()),
                                m.marginPct(),
                                m.thresholdPct(),
                                last == null ? "First costing" : why);
                snapshots++;
            }
            var alert = open.get(m.itemId());
            if (m.below()) {
                String detail = m.sku() + " " + m.name() + ": margin "
                        + m.marginPct().stripTrailingZeros().toPlainString()
                        + "% below the " + m.thresholdPct().stripTrailingZeros().toPlainString()
                        + "% target (cost Rs. " + cost.toPlainString() + ", price Rs. " + price.toPlainString() + ")";
                if (alert == null) {
                    String alertId = id();
                    s.db().update(
                                    """
                                    INSERT INTO margin_alerts(id,tenant_id,item_id,margin_pct,threshold_pct,unit_cost,price,cause)
                                    VALUES(?,?,?,?,?,?,?,?)""",
                                    alertId,
                                    a.tenant(),
                                    m.itemId(),
                                    m.marginPct(),
                                    m.thresholdPct(),
                                    cost,
                                    price,
                                    why);
                    s.audit(
                            a,
                            "MARGIN_ALERT_RAISED",
                            m.sku(),
                            detail + (why.isEmpty() ? "" : " · " + why),
                            "MARGIN_ALERT",
                            alertId);
                    raised++;
                } else if (dec(alert.get("margin_pct")).compareTo(m.marginPct()) != 0
                        || dec(alert.get("unit_cost")).compareTo(cost) != 0
                        || !sameMoney(alert.get("price"), price)
                        || dec(alert.get("threshold_pct")).compareTo(m.thresholdPct()) != 0) {
                    s.db().update(
                                    """
                                    UPDATE margin_alerts SET margin_pct=?,threshold_pct=?,unit_cost=?,price=?,cause=?,updated_at=now()
                                    WHERE tenant_id=? AND id=?""",
                                    m.marginPct(),
                                    m.thresholdPct(),
                                    cost,
                                    price,
                                    why.isEmpty() ? alert.get("cause") : why,
                                    a.tenant(),
                                    alert.get("id"));
                    updated++;
                }
            } else if (alert != null) {
                s.db().update(
                                "UPDATE margin_alerts SET status='RESOLVED',resolved_at=now(),updated_at=now() WHERE tenant_id=? AND id=?",
                                a.tenant(),
                                alert.get("id"));
                s.audit(
                        a,
                        "MARGIN_ALERT_RESOLVED",
                        m.sku(),
                        m.sku() + " " + m.name() + ": margin back to "
                                + (m.marginPct() == null
                                        ? "no price"
                                        : m.marginPct().stripTrailingZeros().toPlainString() + "%"),
                        "MARGIN_ALERT",
                        str(alert, "id"));
                resolved++;
            }
        }
        return new Outcome(snapshots, raised, updated, resolved);
    }

    private String methodOf(Actor a) {
        var rows = s.list("SELECT cost_method FROM bake_settings WHERE tenant_id=?", a.tenant());
        return rows.isEmpty() ? "LATEST" : str(rows.getFirst(), "cost_method");
    }

    private static boolean sameMoney(Object stored, BigDecimal now) {
        if (stored == null || now == null) return stored == null && now == null;
        return Objects.equals(dec(stored).setScale(2, RoundingMode.HALF_UP), now);
    }
}
