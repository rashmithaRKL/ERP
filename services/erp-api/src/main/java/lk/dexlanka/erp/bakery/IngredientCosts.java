package lk.dexlanka.erp.bakery;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * The unit cost (per base unit) of bought ingredients, by the workspace's cost method:
 *
 * <ul>
 *   <li>{@code LATEST} (default, so a price rise shows at once): the most recent of the owner's recorded supplier price
 *       ({@code bake_ingredient_prices}, effective today or earlier) and the cost of the latest lot that came in
 *       (purchase receipt, opening stock or adjustment); else the item master's standard cost.
 *   <li>{@code AVERAGE}: the value-weighted average cost of the stock on hand (FIFO lots, as V81's average cost); else
 *       LATEST.
 *   <li>{@code STANDARD}: the V81 approved standard in effect today; else the item master's standard cost.
 * </ul>
 */
@Component
class IngredientCosts {
    private final Store s;

    IngredientCosts(Store s) {
        this.s = s;
    }

    /** A cost and where it came from (shown in the recipe breakdown). */
    record Cost(BigDecimal unitCost, String source) {}

    Map<String, Cost> of(String tenant, String method, Collection<String> itemIds, LocalDate today) {
        var out = new HashMap<String, Cost>();
        if (itemIds.isEmpty()) return out;
        String ids = String.join(",", itemIds);
        if (method.equals("STANDARD")) {
            for (var r : s.list("""
                    SELECT DISTINCT ON (item_id) item_id,unit_cost,effective_from FROM standard_cost_versions
                    WHERE tenant_id=? AND item_id=ANY(string_to_array(?,',')) AND status IN ('APPROVED','SUPERSEDED')
                      AND effective_from<=?
                    ORDER BY item_id,effective_from DESC,approved_at DESC,id DESC""", tenant, ids, today))
                out.put(
                        str(r, "item_id"),
                        new Cost(scale(r.get("unit_cost")), "Approved standard from " + r.get("effective_from")));
            standard(tenant, ids, out);
            return out;
        }
        if (method.equals("AVERAGE")) {
            for (var r : s.list("""
                    SELECT l.item_id,SUM(b.quantity) AS q,SUM(b.value_amount) AS v FROM stock_balances b
                    JOIN lots l ON l.tenant_id=b.tenant_id AND in_company(l.company_id) AND l.id=b.lot_id
                    WHERE b.tenant_id=? AND in_company(b.company_id) AND l.item_id=ANY(string_to_array(?,',')) AND b.quantity>0
                    GROUP BY l.item_id""", tenant, ids)) {
                BigDecimal q = dec(r.get("q"));
                if (q.signum() > 0)
                    out.put(
                            str(r, "item_id"),
                            new Cost(
                                    dec(r.get("v")).divide(q, 6, RoundingMode.HALF_UP),
                                    "Average cost of stock on hand"));
            }
        }
        latest(tenant, ids, today, out);
        standard(tenant, ids, out);
        return out;
    }

    /** The owner's recorded price or the latest incoming lot, whichever was recorded last (keeps entries present). */
    private void latest(String tenant, String ids, LocalDate today, Map<String, Cost> out) {
        var recorded = new HashMap<String, Map<String, Object>>();
        for (var r : s.list("""
                SELECT DISTINCT ON (item_id) item_id,unit_cost,effective_from,created_at FROM bake_ingredient_prices
                WHERE tenant_id=? AND item_id=ANY(string_to_array(?,',')) AND effective_from<=?
                ORDER BY item_id,effective_from DESC,created_at DESC,id DESC""", tenant, ids, today)) recorded.put(str(r, "item_id"), r);
        var lots = new HashMap<String, Map<String, Object>>();
        for (var r : s.list("""
                SELECT DISTINCT ON (l.item_id) l.item_id,l.unit_cost,l.created_at,l.number,l.source_type FROM lots l
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=ANY(string_to_array(?,','))
                  AND l.source_type IN ('PURCHASE','OPENING','ADJUSTMENT')
                ORDER BY l.item_id,l.created_at DESC,l.id DESC""", tenant, ids)) lots.put(str(r, "item_id"), r);
        for (String item : ids.split(",")) {
            if (out.containsKey(item)) continue;
            var price = recorded.get(item);
            var lot = lots.get(item);
            if (price != null && (lot == null || !at(price).isBefore(at(lot))))
                out.put(
                        item,
                        new Cost(scale(price.get("unit_cost")), "Supplier price from " + price.get("effective_from")));
            else if (lot != null) out.put(item, new Cost(scale(lot.get("unit_cost")), source(lot)));
        }
    }

    private void standard(String tenant, String ids, Map<String, Cost> out) {
        for (var r : s.list(
                "SELECT id,standard_cost FROM items WHERE tenant_id=? AND id=ANY(string_to_array(?,','))", tenant, ids))
            out.putIfAbsent(str(r, "id"), new Cost(scale(r.get("standard_cost")), "Item standard cost"));
    }

    static Instant at(Map<String, Object> row) {
        Object v = row.get("created_at");
        if (v instanceof OffsetDateTime o) return o.toInstant();
        if (v instanceof java.util.Date d) return d.toInstant();
        return Instant.EPOCH;
    }

    private static String source(Map<String, Object> lot) {
        return switch (str(lot, "source_type")) {
            case "PURCHASE" -> "Latest receipt, lot " + lot.get("number");
            case "OPENING" -> "Opening stock, lot " + lot.get("number");
            default -> "Latest stock in, lot " + lot.get("number");
        };
    }

    private static BigDecimal scale(Object v) {
        return dec(v).setScale(6, RoundingMode.HALF_UP);
    }
}
