package lk.dexlanka.erp.bakery;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * The recipes of a workspace: the bakery's own ({@code bake_recipes}) and, with the Manufacturing module, the latest
 * approved BOM of a product that has no recipe of its own. Multi-level: an ingredient with a recipe is made from its own
 * ingredients (sponge, buttercream), so explosion and costing walk down to bought ingredients (leaves).
 */
@Component
class RecipeBook {
    private static final int MAX_DEPTH = 8;

    private final Store s;
    private final Entitlements entitlements;

    RecipeBook(Store s, Entitlements entitlements) {
        this.s = s;
        this.entitlements = entitlements;
    }

    record Line(String itemId, BigDecimal quantity) {}

    /** One product's recipe; {@code source} RECIPE or BOM; line quantities are per batch of {@code batchQuantity}. */
    record Recipe(
            String itemId,
            String source,
            String id,
            BigDecimal batchQuantity,
            BigDecimal roundTo,
            BigDecimal labourPerBatch,
            BigDecimal overheadPerBatch,
            Integer shelfLifeDays,
            String section,
            boolean planned,
            List<Line> lines) {
        /** Ingredient per unit of the product. */
        BigDecimal perUnit(BigDecimal batchLine) {
            return batchLine.divide(batchQuantity, 12, RoundingMode.HALF_UP);
        }

        /** Labour and overhead per unit of the product. */
        BigDecimal conversionPerUnit() {
            return labourPerBatch.add(overheadPerBatch).divide(batchQuantity, 12, RoundingMode.HALF_UP);
        }

        /** The bake rounding multiple: {@code round_to}, else a whole batch. */
        BigDecimal rounding() {
            return roundTo != null ? roundTo : batchQuantity;
        }
    }

    /**
     * The last day stock made on {@code made} can be sold: the shelf life counts the day it was made, so 1 day (and 0)
     * sells that day only, 3 days that day and the next two. Null when the recipe has no shelf life (it keeps).
     */
    static LocalDate lastSellableDay(LocalDate made, Integer shelfLifeDays) {
        return shelfLifeDays == null ? null : made.plusDays(Math.max(shelfLifeDays - 1, 0));
    }

    /** Every active recipe by product (and the approved BOMs of products without one when Manufacturing is on). */
    Map<String, Recipe> all(String tenant) {
        var out = new LinkedHashMap<String, Recipe>();
        var lines = new HashMap<String, List<Line>>();
        for (var l : s.list(
                "SELECT recipe_id,item_id,quantity FROM bake_recipe_lines WHERE tenant_id=? ORDER BY recipe_id,line_no",
                tenant))
            lines.computeIfAbsent(str(l, "recipe_id"), k -> new ArrayList<>())
                    .add(new Line(str(l, "item_id"), dec(l.get("quantity"))));
        for (var r : s.list("SELECT * FROM bake_recipes WHERE tenant_id=? AND active ORDER BY id", tenant)) {
            out.put(
                    str(r, "item_id"),
                    new Recipe(
                            str(r, "item_id"),
                            "RECIPE",
                            str(r, "id"),
                            dec(r.get("batch_quantity")),
                            r.get("round_to") == null ? null : dec(r.get("round_to")),
                            dec(r.get("labour_per_batch")),
                            dec(r.get("overhead_per_batch")),
                            r.get("shelf_life_days") == null ? null : ((Number) r.get("shelf_life_days")).intValue(),
                            str(r, "section"),
                            Boolean.TRUE.equals(r.get("planned")),
                            List.copyOf(lines.getOrDefault(str(r, "id"), List.of()))));
        }
        if (entitlements.of(tenant).includes("MANUFACTURING")) {
            var bomLines = new HashMap<String, List<Line>>();
            for (var l : s.list("""
                    SELECT bl.bom_id,bl.item_id,bl.quantity FROM bom_lines bl
                    JOIN boms b ON b.tenant_id=bl.tenant_id AND b.id=bl.bom_id
                    WHERE bl.tenant_id=? AND b.status='APPROVED' ORDER BY bl.bom_id,bl.item_id""", tenant))
                bomLines.computeIfAbsent(str(l, "bom_id"), k -> new ArrayList<>())
                        .add(new Line(str(l, "item_id"), dec(l.get("quantity"))));
            for (var b : s.list("""
                    SELECT DISTINCT ON (b.product_id) b.id,b.product_id,b.output_qty,b.yield_factor FROM boms b
                    JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.product_id AND i.active
                    WHERE b.tenant_id=? AND b.status='APPROVED'
                    ORDER BY b.product_id,b.created_at DESC,b.revision DESC""", tenant)) {
                String product = str(b, "product_id");
                if (out.containsKey(product)) continue;
                out.put(
                        product,
                        new Recipe(
                                product,
                                "BOM",
                                str(b, "id"),
                                dec(b.get("output_qty")).multiply(dec(b.get("yield_factor"))),
                                null,
                                BigDecimal.ZERO,
                                BigDecimal.ZERO,
                                null,
                                "",
                                true,
                                List.copyOf(bomLines.getOrDefault(str(b, "id"), List.of()))));
            }
        }
        return out;
    }

    /** Bought ingredients (no recipe of their own) for {@code quantity} of the product, walking down sub-recipes. */
    static Map<String, BigDecimal> explode(Map<String, Recipe> recipes, String itemId, BigDecimal quantity) {
        var out = new LinkedHashMap<String, BigDecimal>();
        explode(recipes, itemId, quantity, out, 0);
        return out;
    }

    private static void explode(
            Map<String, Recipe> recipes, String itemId, BigDecimal quantity, Map<String, BigDecimal> out, int depth) {
        var recipe = recipes.get(itemId);
        if (recipe == null || depth > MAX_DEPTH) {
            out.merge(itemId, quantity, BigDecimal::add);
            return;
        }
        for (var line : recipe.lines())
            explode(recipes, line.itemId(), recipe.perUnit(line.quantity()).multiply(quantity), out, depth + 1);
    }

    /** The products whose cost depends on any of {@code ingredients}, at any level (the ingredients excluded). */
    static Set<String> whereUsed(Map<String, Recipe> recipes, Set<String> ingredients) {
        var affected = new HashSet<String>();
        boolean grew = true;
        var frontier = new HashSet<>(ingredients);
        while (grew) {
            grew = false;
            for (var r : recipes.values()) {
                if (affected.contains(r.itemId())) continue;
                if (r.lines().stream().anyMatch(l -> frontier.contains(l.itemId()))) {
                    affected.add(r.itemId());
                    frontier.add(r.itemId());
                    grew = true;
                }
            }
        }
        return affected;
    }

    /** True when {@code product} would use itself through {@code lines} (directly or through other recipes). */
    static boolean cycle(Map<String, Recipe> recipes, String product, List<Line> lines) {
        var seen = new HashSet<String>();
        var stack = new ArrayList<String>();
        lines.forEach(l -> stack.add(l.itemId()));
        while (!stack.isEmpty()) {
            String next = stack.removeLast();
            if (next.equals(product)) return true;
            if (!seen.add(next)) continue;
            var r = recipes.get(next);
            if (r != null) r.lines().forEach(l -> stack.add(l.itemId()));
        }
        return false;
    }
}
