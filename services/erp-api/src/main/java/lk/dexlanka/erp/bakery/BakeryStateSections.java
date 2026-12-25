package lk.dexlanka.erp.bakery;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateRequest;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/**
 * {@code /api/state} key {@code bakery} (order 12700): tomorrow's bake (products, ingredients short, the plan's state,
 * the calendar day) and the products below their margin target. Null for a workspace without recipes.
 */
@Component
class BakeryStateSections implements StateContributor {
    private final Store s;
    private final BakePlanner planner;
    private final BakerySettings settings;
    private final RecipeBook book;
    private final IngredientCosts costs;

    BakeryStateSections(Store s, BakePlanner planner, BakerySettings settings, RecipeBook book, IngredientCosts costs) {
        this.s = s;
        this.planner = planner;
        this.settings = settings;
        this.book = book;
        this.costs = costs;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(
                StateSection.of("bakery", 12700, this::bakery).visibleToRoles("ADMIN", "PLANNER", "SALES", "FINANCE"));
    }

    private Map<String, Object> bakery(StateRequest r) {
        String tenant = r.tenant();
        if (s.list("SELECT 1 FROM bake_recipes WHERE tenant_id=? AND active LIMIT 1", tenant)
                .isEmpty()) return null;
        var out = new LinkedHashMap<String, Object>();
        var day = Store.today().plusDays(1);
        var set = settings.of(tenant);
        String warehouse = settings.warehouse(tenant, set);
        var tomorrow = new LinkedHashMap<String, Object>();
        tomorrow.put("date", day.toString());
        var calendar = planner.calendar(tenant, day);
        tomorrow.put("calendar", calendar == null ? null : calendar.get("label"));
        if (warehouse != null) {
            var plan = s.list("""
                    SELECT p.id,p.status FROM bake_plans p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.warehouse_id=?
                      AND p.plan_date=? AND p.status<>'CANCELLED'""", tenant, warehouse, day);
            var quantities = new LinkedHashMap<String, BigDecimal>();
            if (!plan.isEmpty()) {
                for (var l : s.list(
                        "SELECT l.item_id,l.planned_quantity FROM bake_plan_lines l WHERE l.tenant_id=? AND in_company(l.company_id) AND l.plan_id=?",
                        tenant,
                        plan.getFirst().get("id"))) quantities.put(str(l, "item_id"), dec(l.get("planned_quantity")));
            } else
                for (var l : planner.suggestions(tenant, warehouse, day))
                    quantities.put(str(l, "item_id"), dec(l.get("suggested_quantity")));
            quantities.values().removeIf(q -> q.signum() <= 0);
            var recipes = book.all(tenant);
            var leaves = new java.util.HashSet<String>();
            quantities.forEach((item, q) -> {
                if (recipes.containsKey(item))
                    leaves.addAll(RecipeBook.explode(recipes, item, q).keySet());
            });
            var needs =
                    planner.ingredients(tenant, quantities, costs.of(tenant, set.costMethod(), leaves, Store.today()));
            tomorrow.put("status", plan.isEmpty() ? "SUGGESTED" : str(plan.getFirst(), "status"));
            tomorrow.put("products", quantities.size());
            tomorrow.put("units", quantities.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add));
            tomorrow.put(
                    "ingredients_short",
                    needs.stream().filter(n -> dec(n.get("short")).signum() > 0).count());
        } else {
            tomorrow.put("status", "NO_WAREHOUSE");
            tomorrow.put("products", 0);
            tomorrow.put("units", BigDecimal.ZERO);
            tomorrow.put("ingredients_short", 0);
        }
        out.put("tomorrow", tomorrow);
        var alerts = s.list("""
                SELECT m.id,m.item_id,i.sku,i.name,m.margin_pct,m.threshold_pct,m.unit_cost,m.price,m.cause,m.raised_at
                FROM margin_alerts m JOIN items i ON i.tenant_id=m.tenant_id AND i.id=m.item_id
                WHERE m.tenant_id=? AND m.status='OPEN' ORDER BY m.margin_pct NULLS FIRST,m.raised_at DESC""", tenant);
        out.put("below_margin", alerts.size());
        out.put("alerts", alerts.size() > 5 ? alerts.subList(0, 5) : alerts);
        return out;
    }
}
