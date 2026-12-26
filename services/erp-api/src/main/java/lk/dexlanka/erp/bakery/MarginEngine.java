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
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.tax.TaxService;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Recipe cost and margin of every product with a recipe: the ingredients' unit costs ({@link IngredientCosts}) rolled
 * up through sub-recipes plus labour and overhead per batch, against the selling price in the POS price book (the
 * workspace-wide entry in force today, in the product's base unit; tax taken out by the tax engine when the registers'
 * prices include it). Margin % is on the net selling price. Pure computation: nothing is written here.
 */
@Component
class MarginEngine {
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final Store s;
    private final RecipeBook book;
    private final IngredientCosts costs;
    private final BakerySettings settings;
    private final TaxService taxes;

    MarginEngine(Store s, RecipeBook book, IngredientCosts costs, BakerySettings settings, TaxService taxes) {
        this.s = s;
        this.book = book;
        this.costs = costs;
        this.settings = settings;
        this.taxes = taxes;
    }

    record Part(String itemId, BigDecimal perUnit, BigDecimal unitCost, BigDecimal cost, String source) {}

    record Margin(
            String itemId,
            String sku,
            String name,
            String uom,
            String type,
            String category,
            String recipeSource,
            BigDecimal materialCost,
            BigDecimal labourOverhead,
            BigDecimal unitCost,
            BigDecimal grossPrice,
            BigDecimal price,
            BigDecimal marginAmount,
            BigDecimal marginPct,
            BigDecimal thresholdPct,
            List<Part> parts) {
        boolean below() {
            return marginPct != null && marginPct.compareTo(thresholdPct) < 0;
        }

        Map<String, Object> toMap(Map<String, String> names) {
            var m = new LinkedHashMap<String, Object>();
            m.put("item_id", itemId);
            m.put("sku", sku);
            m.put("name", name);
            m.put("uom", uom);
            m.put("type", type);
            m.put("category", category);
            m.put("recipe_source", recipeSource);
            m.put("material_cost", money(materialCost));
            m.put("labour_overhead", money(labourOverhead));
            m.put("unit_cost", money(unitCost));
            m.put("gross_price", grossPrice);
            m.put("price", price == null ? null : money(price));
            m.put("margin_amount", marginAmount == null ? null : money(marginAmount));
            m.put("margin_pct", marginPct);
            m.put("threshold_pct", thresholdPct);
            m.put("below_threshold", below());
            m.put(
                    "parts",
                    parts.stream()
                            .map(p -> {
                                var x = new LinkedHashMap<String, Object>();
                                x.put("item_id", p.itemId());
                                x.put("name", names.getOrDefault(p.itemId(), p.itemId()));
                                x.put("per_unit", p.perUnit().setScale(6, RoundingMode.HALF_UP));
                                x.put("unit_cost", p.unitCost().setScale(4, RoundingMode.HALF_UP));
                                x.put("cost", money(p.cost()));
                                x.put("source", p.source());
                                return x;
                            })
                            .toList());
            return m;
        }
    }

    /** The context of one computation: recipes, leaf costs (with what-if overrides) and the memo of rolled-up costs. */
    private record Roll(
            Map<String, RecipeBook.Recipe> recipes,
            Map<String, IngredientCosts.Cost> leaves,
            Map<String, BigDecimal> memo) {}

    /** Every product with a recipe, by the workspace's cost method unless {@code method} is given. */
    List<Margin> compute(Actor a, String method, Map<String, BigDecimal> overrides) {
        var set = settings.of(a.tenant());
        String m = method == null || method.isBlank() ? set.costMethod() : method;
        var recipes = book.all(a.tenant());
        if (recipes.isEmpty()) return List.of();
        var leafIds = new HashSet<String>();
        for (var r : recipes.values())
            for (var l : r.lines()) if (!recipes.containsKey(l.itemId())) leafIds.add(l.itemId());
        var leaves = new HashMap<>(costs.of(a.tenant(), m, leafIds, Store.today()));
        overrides.forEach((item, cost) -> leaves.put(item, new IngredientCosts.Cost(cost, "What-if price")));
        var roll = new Roll(recipes, leaves, new HashMap<>());

        var items = new HashMap<String, Map<String, Object>>();
        for (var r : s.list("""
                SELECT i.id,i.sku,i.name,i.uom,i.type,i.category_id,c.name AS category,c.parent_id
                FROM items i LEFT JOIN item_categories c ON c.tenant_id=i.tenant_id AND c.id=i.category_id
                WHERE i.tenant_id=? AND i.id=ANY(string_to_array(?,','))""", a.tenant(), String.join(",", recipes.keySet()))) items.put(str(r, "id"), r);
        var prices = prices(a, recipes.keySet());
        var thresholds = settings.categoryThresholds(a.tenant());

        var out = new ArrayList<Margin>();
        for (var recipe : recipes.values()) {
            var item = items.get(recipe.itemId());
            if (item == null) continue;
            var parts = new ArrayList<Part>();
            BigDecimal material = BigDecimal.ZERO;
            for (var line : recipe.lines()) {
                BigDecimal per = recipe.perUnit(line.quantity());
                BigDecimal unit = unitCost(roll, line.itemId(), 0);
                BigDecimal cost = per.multiply(unit);
                material = material.add(cost);
                var leaf = leaves.get(line.itemId());
                parts.add(new Part(
                        line.itemId(),
                        per,
                        unit,
                        cost,
                        recipes.containsKey(line.itemId())
                                ? "Own recipe"
                                : leaf == null ? "No cost recorded" : leaf.source()));
            }
            BigDecimal conversion = recipe.conversionPerUnit();
            BigDecimal unitCost = material.add(conversion);
            var price = prices.get(recipe.itemId());
            BigDecimal gross = price == null ? null : price[0];
            BigDecimal net = price == null ? null : price[1];
            BigDecimal amount = net == null ? null : net.subtract(unitCost);
            BigDecimal pct = net == null || net.signum() == 0
                    ? null
                    : amount.multiply(HUNDRED).divide(net, 1, RoundingMode.HALF_UP);
            BigDecimal threshold = thresholds.getOrDefault(
                    str(item, "category_id"),
                    thresholds.getOrDefault(
                            item.get("parent_id") == null ? "" : str(item, "parent_id"), set.marginThresholdPct()));
            out.add(new Margin(
                    recipe.itemId(),
                    str(item, "sku"),
                    str(item, "name"),
                    str(item, "uom"),
                    str(item, "type"),
                    item.get("category") == null ? "" : str(item, "category"),
                    recipe.source(),
                    material,
                    conversion,
                    unitCost,
                    gross,
                    net,
                    amount,
                    pct,
                    threshold,
                    List.copyOf(parts)));
        }
        return out;
    }

    /** The full unit cost of every product with a recipe, by the workspace's cost method (no prices, no tax). */
    Map<String, BigDecimal> unitCosts(String tenant) {
        var recipes = book.all(tenant);
        var out = new HashMap<String, BigDecimal>();
        if (recipes.isEmpty()) return out;
        var leafIds = new HashSet<String>();
        for (var r : recipes.values())
            for (var l : r.lines()) if (!recipes.containsKey(l.itemId())) leafIds.add(l.itemId());
        var roll = new Roll(
                recipes,
                new HashMap<>(costs.of(tenant, settings.of(tenant).costMethod(), leafIds, Store.today())),
                new HashMap<>());
        for (String item : recipes.keySet()) out.put(item, unitCost(roll, item, 0));
        return out;
    }

    /** The full unit cost of an item: rolled up from its recipe, else its leaf cost (zero when none is recorded). */
    private BigDecimal unitCost(Roll roll, String itemId, int depth) {
        var known = roll.memo().get(itemId);
        if (known != null) return known;
        var recipe = roll.recipes().get(itemId);
        BigDecimal cost;
        if (recipe == null || depth > 8) {
            var leaf = roll.leaves().get(itemId);
            cost = leaf == null ? BigDecimal.ZERO : leaf.unitCost();
        } else {
            cost = recipe.conversionPerUnit();
            for (var line : recipe.lines())
                cost = cost.add(recipe.perUnit(line.quantity()).multiply(unitCost(roll, line.itemId(), depth + 1)));
        }
        roll.memo().put(itemId, cost);
        return cost;
    }

    /**
     * Price-book price per base unit in force today, workspace-wide entries before register ones: {gross, net}. The net
     * comes from the tax engine (one OUTPUT document, the registers' tax-inclusive setting); without a tax result the
     * gross is used.
     */
    Map<String, BigDecimal[]> prices(Actor a, Set<String> itemIds) {
        var out = new HashMap<String, BigDecimal[]>();
        if (itemIds.isEmpty()) return out;
        LocalDate today = Store.today();
        var rows = s.list("""
                SELECT DISTINCT ON (e.item_id) e.item_id,e.price,e.tax_code_id FROM pos_price_entries e
                JOIN items i ON i.tenant_id=e.tenant_id AND i.id=e.item_id AND e.unit=i.uom
                WHERE e.tenant_id=? AND e.kind='ITEM' AND e.active AND e.item_id=ANY(string_to_array(?,','))
                  AND e.effective_from<=? AND (e.effective_to IS NULL OR e.effective_to>=?)
                ORDER BY e.item_id,(e.register_id IS NULL) DESC,(e.branch_id IS NULL) DESC,e.effective_from DESC,e.created_at DESC,e.id""", a.tenant(), String.join(",", itemIds), today, today);
        if (rows.isEmpty()) return out;
        var inclusive = s.list(
                "SELECT prices_include_tax FROM pos_registers WHERE tenant_id=? AND active ORDER BY code,id LIMIT 1",
                a.tenant());
        boolean pricesIncludeTax =
                inclusive.isEmpty() || Boolean.TRUE.equals(inclusive.getFirst().get("prices_include_tax"));
        var inputs = new ArrayList<TaxService.LineInput>();
        for (int i = 0; i < rows.size(); i++) {
            var r = rows.get(i);
            out.put(str(r, "item_id"), new BigDecimal[] {dec(r.get("price")), dec(r.get("price"))});
            inputs.add(new TaxService.LineInput(
                    i + 1, str(r, "item_id"), BigDecimal.ONE, dec(r.get("price")), null, (String)
                            r.get("tax_code_id")));
        }
        try {
            var result = taxes.calculate(a, new TaxService.Document("OUTPUT", today, null, pricesIncludeTax, inputs));
            for (var line : result.lines()) {
                var price = out.get(line.itemId());
                if (price != null && line.base() != null) price[1] = line.base();
            }
        } catch (ResponseStatusException e) {
            // A tax code without a rate today: margins on the price as entered (the price book shows the problem).
        }
        return out;
    }

    static BigDecimal money(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    /** {@code price} rounded up to Rs. 5 below Rs. 1,000 and to Rs. 10 from there. */
    static BigDecimal roundPrice(BigDecimal price) {
        BigDecimal step = price.compareTo(BigDecimal.valueOf(1000)) < 0 ? BigDecimal.valueOf(5) : BigDecimal.TEN;
        return price.divide(step, 0, RoundingMode.CEILING).multiply(step);
    }
}
