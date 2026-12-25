package lk.dexlanka.erp.bakery;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** V125 reads: the day's bake plan, results, recipes, calendar, settings, margins and the what-if. */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class BakeryQuery {
    private final Store s;
    private final RecipeBook book;
    private final BakePlanner planner;
    private final BakerySettings settings;
    private final IngredientCosts costs;
    private final MarginEngine engine;
    private final Entitlements entitlements;

    BakeryQuery(
            Store s,
            RecipeBook book,
            BakePlanner planner,
            BakerySettings settings,
            IngredientCosts costs,
            MarginEngine engine,
            Entitlements entitlements) {
        this.s = s;
        this.book = book;
        this.planner = planner;
        this.settings = settings;
        this.costs = costs;
        this.engine = engine;
        this.entitlements = entitlements;
    }

    /**
     * The plan of a day (default tomorrow) at a warehouse (default the bake warehouse): the confirmed plan if there is
     * one, the suggestions with their reasoning, and the ingredients the plan (or, before confirming, the suggestions)
     * needs against stock.
     */
    public Map<String, Object> plan(Actor a, String date, String warehouseId) {
        LocalDate day = date == null || date.isBlank() ? Store.today().plusDays(1) : parse(date);
        var set = settings.of(a.tenant());
        String warehouse =
                warehouseId == null || warehouseId.isBlank() ? settings.warehouse(a.tenant(), set) : warehouseId;
        var out = new LinkedHashMap<String, Object>();
        out.put("date", day.toString());
        out.put("today", Store.today().toString());
        out.put("warehouse_id", warehouse);
        out.put("warehouses", warehouses(a));
        out.put("settings", set.toMap());
        out.put("calendar", planner.calendar(a.tenant(), day));
        var entitlement = entitlements.of(a.tenant());
        out.put("manufacturing", entitlement.includes("MANUFACTURING"));
        out.put("procurement", entitlement.includes("SALES_PROCUREMENT"));
        out.put(
                "machines",
                entitlement.includes("MANUFACTURING")
                        ? s.list("SELECT id,code,name FROM machines WHERE tenant_id=? ORDER BY name,id", a.tenant())
                        : List.of());
        if (warehouse == null) {
            out.put("plan", null);
            out.put("suggestions", List.of());
            out.put("ingredients", List.of());
            return out;
        }
        s.one("SELECT id FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), warehouse);
        var plans = s.list("""
                SELECT p.id FROM bake_plans p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.warehouse_id=? AND p.plan_date=?
                  AND p.status<>'CANCELLED'""", a.tenant(), warehouse, day);
        var plan = plans.isEmpty() ? null : planner.plan(a.tenant(), str(plans.getFirst(), "id"));
        var suggestions = planner.suggestions(a.tenant(), warehouse, day);
        out.put("plan", plan);
        out.put("suggestions", suggestions);
        var quantities = new LinkedHashMap<String, BigDecimal>();
        if (plan != null) {
            @SuppressWarnings("unchecked")
            var lines = (List<Map<String, Object>>) plan.get("lines");
            for (var l : lines)
                if (l.get("baked_quantity") == null && l.get("production_order_id") == null)
                    quantities.put(str(l, "item_id"), dec(l.get("planned_quantity")));
        } else for (var l : suggestions) quantities.put(str(l, "item_id"), dec(l.get("suggested_quantity")));
        out.put("ingredients", ingredients(a, quantities, set.costMethod()));
        return out;
    }

    /** Ingredient needs of any quantities (the page recomputes while the planner edits). */
    public Map<String, Object> needs(Actor a, List<String> items, List<BigDecimal> quantities) {
        require(items.size() == quantities.size() && items.size() <= 200, "Send one quantity per product");
        var map = new LinkedHashMap<String, BigDecimal>();
        for (int i = 0; i < items.size(); i++)
            map.merge(items.get(i), quantities.get(i).max(BigDecimal.ZERO), BigDecimal::add);
        return Map.of("ingredients", ingredients(a, map, settings.of(a.tenant()).costMethod()));
    }

    private List<Map<String, Object>> ingredients(Actor a, Map<String, BigDecimal> quantities, String method) {
        var recipes = book.all(a.tenant());
        var leaves = new HashSet<String>();
        quantities.forEach((item, q) -> {
            if (recipes.containsKey(item) && q.signum() > 0)
                leaves.addAll(RecipeBook.explode(recipes, item, q).keySet());
        });
        return planner.ingredients(a.tenant(), quantities, costs.of(a.tenant(), method, leaves, Store.today()));
    }

    /** Past plans from {@code from} to {@code to} (default the last 14 days): plan vs sold vs left over. */
    public Map<String, Object> results(Actor a, String from, String to, String warehouseId) {
        LocalDate end = to == null || to.isBlank() ? Store.today().minusDays(1) : parse(to);
        LocalDate start = from == null || from.isBlank() ? end.minusDays(13) : parse(from);
        require(!start.isAfter(end) && !start.isBefore(end.minusDays(92)), "Choose up to 93 days");
        var plans = new ArrayList<Map<String, Object>>();
        BigDecimal leftoverCost = BigDecimal.ZERO;
        BigDecimal wasteCost = BigDecimal.ZERO;
        BigDecimal accuracy = BigDecimal.ZERO;
        int measured = 0;
        for (var r : s.list("""
                SELECT p.id FROM bake_plans p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.status<>'CANCELLED'
                  AND p.plan_date BETWEEN ? AND ? AND p.plan_date<? AND (?::text IS NULL OR p.warehouse_id=?)
                ORDER BY p.plan_date DESC,p.id DESC""", a.tenant(), start, end, Store.today(), warehouseId, warehouseId)) {
            var plan = planner.plan(a.tenant(), str(r, "id"));
            plans.add(plan);
            leftoverCost = leftoverCost.add(dec(plan.get("leftover_cost_total")));
            wasteCost = wasteCost.add(dec(plan.get("waste_cost_total")));
            if (plan.get("accuracy_pct") != null) {
                accuracy = accuracy.add(dec(plan.get("accuracy_pct")));
                measured++;
            }
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("from", start.toString());
        out.put("to", end.toString());
        out.put("plans", plans);
        out.put("days", plans.size());
        out.put("leftover_cost", leftoverCost.setScale(2, RoundingMode.HALF_UP));
        out.put("waste_cost", wasteCost.setScale(2, RoundingMode.HALF_UP));
        out.put(
                "accuracy_pct",
                measured == 0 ? null : accuracy.divide(BigDecimal.valueOf(measured), 1, RoundingMode.HALF_UP));
        return out;
    }

    /** Recipes (own and, with Manufacturing, approved BOMs), the products that could have one, and the ingredients. */
    public Map<String, Object> recipes(Actor a) {
        var recipes = book.all(a.tenant());
        var ids = new HashSet<String>(recipes.keySet());
        recipes.values().forEach(r -> r.lines().forEach(l -> ids.add(l.itemId())));
        var items = names(a, ids);
        var versions = new HashMap<String, Integer>();
        for (var r : s.list("SELECT item_id,version,notes FROM bake_recipes WHERE tenant_id=? AND active", a.tenant()))
            versions.put(str(r, "item_id"), ((Number) r.get("version")).intValue());
        var list = new ArrayList<Map<String, Object>>();
        for (var r : recipes.values()) {
            var item = items.get(r.itemId());
            if (item == null) continue;
            var m = new LinkedHashMap<String, Object>();
            m.put("item_id", r.itemId());
            m.put("sku", item.get("sku"));
            m.put("name", item.get("name"));
            m.put("uom", item.get("uom"));
            m.put("type", item.get("type"));
            m.put("source", r.source());
            m.put("batch_quantity", r.batchQuantity());
            m.put("round_to", r.roundTo());
            m.put("labour_per_batch", r.labourPerBatch());
            m.put("overhead_per_batch", r.overheadPerBatch());
            m.put("shelf_life_days", r.shelfLifeDays());
            m.put("section", r.section());
            m.put("planned", r.planned());
            m.put("version", versions.get(r.itemId()));
            m.put(
                    "lines",
                    r.lines().stream()
                            .map(l -> {
                                var x = new LinkedHashMap<String, Object>();
                                var ing = items.get(l.itemId());
                                x.put("item_id", l.itemId());
                                x.put("sku", ing == null ? "" : ing.get("sku"));
                                x.put("name", ing == null ? l.itemId() : ing.get("name"));
                                x.put("uom", ing == null ? "" : ing.get("uom"));
                                x.put("quantity", l.quantity());
                                x.put("sub_recipe", recipes.containsKey(l.itemId()));
                                return x;
                            })
                            .toList());
            list.add(m);
        }
        list.sort((x, y) -> str(x, "name").compareToIgnoreCase(str(y, "name")));
        var out = new LinkedHashMap<String, Object>();
        out.put("recipes", list);
        out.put("products", s.list("""
                        SELECT id,sku,name,uom,type FROM items WHERE tenant_id=? AND active
                          AND type IN ('FINISHED_GOOD','SEMI_FINISHED','MADE_TO_ORDER') ORDER BY name,id LIMIT 2000""", a.tenant()));
        out.put("ingredients", s.list("""
                        SELECT id,sku,name,uom,type FROM items WHERE tenant_id=? AND active
                          AND type IN ('RAW_MATERIAL','SEMI_FINISHED','FINISHED_GOOD','PACKAGING','CONSUMABLE','TRADING_GOOD','SPARE_PART')
                        ORDER BY name,id LIMIT 2000""", a.tenant()));
        return out;
    }

    public Map<String, Object> calendar(Actor a, String from, String to) {
        LocalDate start = from == null || from.isBlank() ? Store.today().minusDays(7) : parse(from);
        LocalDate end = to == null || to.isBlank() ? start.plusDays(120) : parse(to);
        require(!start.isAfter(end) && !end.isAfter(start.plusDays(400)), "Choose up to 400 days");
        return Map.of("from", start.toString(), "to", end.toString(), "days", s.list("""
                        SELECT day::text AS day,kind,label,multiplier,updated_at FROM bake_calendar_days
                        WHERE tenant_id=? AND day BETWEEN ? AND ? ORDER BY day""", a.tenant(), start, end));
    }

    public Map<String, Object> settings(Actor a) {
        var set = settings.of(a.tenant());
        var out = new LinkedHashMap<String, Object>(set.toMap());
        out.put("bake_warehouse_id", settings.warehouse(a.tenant(), set));
        out.put("warehouses", warehouses(a));
        out.put("categories", s.list("""
                        SELECT c.id,c.name,t.threshold_pct FROM item_categories c
                        LEFT JOIN bake_category_thresholds t ON t.tenant_id=c.tenant_id AND t.category_id=c.id
                        WHERE c.tenant_id=? ORDER BY c.name,c.id""", a.tenant()));
        out.put(
                "history_imported",
                s.one(
                        "SELECT COUNT(*) AS days,MIN(day)::text AS first,MAX(day)::text AS last FROM bake_sales_history WHERE tenant_id=?",
                        a.tenant()));
        return out;
    }

    /**
     * Every product with a recipe: cost, price, margin, threshold and the last costings (sparkline); the open alerts
     * and the bought ingredients with their current cost (the what-if picker).
     */
    public Map<String, Object> margins(Actor a, String method) {
        String m = method(a, method);
        var margins = engine.compute(a, m, Map.of());
        var ids = new HashSet<String>();
        margins.forEach(x -> {
            ids.add(x.itemId());
            x.parts().forEach(p -> ids.add(p.itemId()));
        });
        var names = new HashMap<String, String>();
        names(a, ids).forEach((k, v) -> names.put(k, str(v, "name")));
        var history = new HashMap<String, List<Map<String, Object>>>();
        for (var r : s.list("""
                SELECT item_id,computed_at,unit_cost,price,margin_pct,cause FROM (
                  SELECT x.*,row_number() OVER (PARTITION BY item_id ORDER BY computed_at DESC,id DESC) AS n
                  FROM recipe_cost_snapshots x WHERE x.tenant_id=?) h
                WHERE n<=12 ORDER BY item_id,computed_at,id""", a.tenant())) {
            var point = new LinkedHashMap<String, Object>();
            point.put("at", r.get("computed_at"));
            point.put("unit_cost", r.get("unit_cost"));
            point.put("price", r.get("price"));
            point.put("margin_pct", r.get("margin_pct"));
            point.put("cause", r.get("cause"));
            history.computeIfAbsent(str(r, "item_id"), k -> new ArrayList<>()).add(point);
        }
        var rows = new ArrayList<Map<String, Object>>();
        for (var x : margins) {
            var row = x.toMap(names);
            row.put("history", history.getOrDefault(x.itemId(), List.of()));
            rows.add(row);
        }
        rows.sort((p, q) -> {
            BigDecimal mp = p.get("margin_pct") == null ? null : dec(p.get("margin_pct"));
            BigDecimal mq = q.get("margin_pct") == null ? null : dec(q.get("margin_pct"));
            if (mp == null || mq == null) return mp == null ? (mq == null ? 0 : 1) : -1;
            return mp.compareTo(mq);
        });
        var out = new LinkedHashMap<String, Object>();
        out.put("method", m);
        out.put("threshold_pct", settings.of(a.tenant()).marginThresholdPct());
        out.put("products", rows);
        out.put("alerts", s.list("""
                        SELECT m.id,m.item_id,i.sku,i.name,m.status,m.margin_pct,m.threshold_pct,m.unit_cost,m.price,m.cause,
                               m.raised_at,m.updated_at,m.resolved_at
                        FROM margin_alerts m JOIN items i ON i.tenant_id=m.tenant_id AND i.id=m.item_id
                        WHERE m.tenant_id=? AND (m.status='OPEN' OR m.resolved_at>now()-interval '30 days')
                        ORDER BY (m.status='OPEN') DESC,m.margin_pct NULLS LAST,m.raised_at DESC LIMIT 100""", a.tenant()));
        out.put("ingredients", whatIfIngredients(a, m));
        return out;
    }

    /**
     * What if these ingredients cost this much (per base unit): every product whose cost moves, its new cost and margin,
     * and the price that restores the target margin ({@code target}, else the product's threshold), rounded up to Rs. 5
     * (Rs. 10 from Rs. 1,000), tax included the way the till prices it.
     */
    public Map<String, Object> whatIf(
            Actor a, List<String> items, List<BigDecimal> unitCosts, BigDecimal target, String method) {
        require(
                !items.isEmpty() && items.size() == unitCosts.size() && items.size() <= 20,
                "Name up to 20 ingredients, each with a cost");
        require(
                target == null || target.signum() >= 0 && target.compareTo(BigDecimal.valueOf(95)) <= 0,
                "Use a target margin from 0 to 95%");
        String m = method(a, method);
        var overrides = new HashMap<String, BigDecimal>();
        for (int i = 0; i < items.size(); i++) {
            require(unitCosts.get(i) != null && unitCosts.get(i).signum() >= 0, "Use a cost of 0 or more");
            overrides.put(items.get(i), unitCosts.get(i));
        }
        var before = new HashMap<String, MarginEngine.Margin>();
        engine.compute(a, m, Map.of()).forEach(x -> before.put(x.itemId(), x));
        var rows = new ArrayList<Map<String, Object>>();
        for (var after : engine.compute(a, m, overrides)) {
            var was = before.get(after.itemId());
            if (was == null || MarginEngine.money(was.unitCost()).compareTo(MarginEngine.money(after.unitCost())) == 0)
                continue;
            BigDecimal goal = target != null ? target : after.thresholdPct();
            var row = new LinkedHashMap<String, Object>();
            row.put("item_id", after.itemId());
            row.put("sku", after.sku());
            row.put("name", after.name());
            row.put("uom", after.uom());
            row.put("unit_cost", MarginEngine.money(was.unitCost()));
            row.put("new_unit_cost", MarginEngine.money(after.unitCost()));
            row.put("cost_change", MarginEngine.money(after.unitCost().subtract(was.unitCost())));
            row.put("gross_price", after.grossPrice());
            row.put("price", after.price() == null ? null : MarginEngine.money(after.price()));
            row.put("margin_pct", was.marginPct());
            row.put("new_margin_pct", after.marginPct());
            row.put("threshold_pct", after.thresholdPct());
            row.put("target_pct", goal);
            row.put(
                    "below_target",
                    after.marginPct() != null && after.marginPct().compareTo(goal) < 0);
            BigDecimal net = goal.compareTo(BigDecimal.valueOf(100)) >= 0
                    ? null
                    : after.unitCost()
                            .multiply(BigDecimal.valueOf(100))
                            .divide(BigDecimal.valueOf(100).subtract(goal), 6, RoundingMode.HALF_UP);
            BigDecimal gross = net;
            if (net != null && after.price() != null && after.price().signum() > 0 && after.grossPrice() != null)
                gross = net.multiply(after.grossPrice()).divide(after.price(), 6, RoundingMode.HALF_UP);
            row.put("suggested_price", gross == null ? null : MarginEngine.roundPrice(gross));
            rows.add(row);
        }
        rows.sort((x, y) -> dec(y.get("cost_change")).compareTo(dec(x.get("cost_change"))));
        var names = names(a, overrides.keySet());
        var changes = new ArrayList<Map<String, Object>>();
        overrides.forEach((item, cost) -> {
            var n = names.get(item);
            if (n == null)
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Record not found in your organization");
            changes.add(Map.of("item_id", item, "name", n.get("name"), "uom", n.get("uom"), "unit_cost", cost));
        });
        return Map.of("method", m, "changes", changes, "products", rows);
    }

    /** Bought ingredients of the recipes, with their current cost (what-if picker). */
    private List<Map<String, Object>> whatIfIngredients(Actor a, String method) {
        var recipes = book.all(a.tenant());
        var leaves = new HashSet<String>();
        recipes.values()
                .forEach(r -> r.lines().forEach(l -> {
                    if (!recipes.containsKey(l.itemId())) leaves.add(l.itemId());
                }));
        var cost = costs.of(a.tenant(), method, leaves, Store.today());
        var used = new HashMap<String, Integer>();
        for (var r : recipes.values()) for (var l : r.lines()) used.merge(l.itemId(), 1, Integer::sum);
        var out = new ArrayList<Map<String, Object>>();
        names(a, leaves).forEach((id, item) -> {
            var c = cost.get(id);
            var m = new LinkedHashMap<String, Object>();
            m.put("item_id", id);
            m.put("sku", item.get("sku"));
            m.put("name", item.get("name"));
            m.put("uom", item.get("uom"));
            m.put("unit_cost", c == null ? null : c.unitCost().setScale(4, RoundingMode.HALF_UP));
            m.put("source", c == null ? "No cost recorded" : c.source());
            m.put("used_in", used.getOrDefault(id, 0));
            out.add(m);
        });
        out.sort((x, y) -> str(x, "name").compareToIgnoreCase(str(y, "name")));
        return out;
    }

    private String method(Actor a, String method) {
        if (method == null || method.isBlank()) return settings.of(a.tenant()).costMethod();
        require(List.of("LATEST", "AVERAGE", "STANDARD").contains(method), "Use LATEST, AVERAGE or STANDARD");
        return method;
    }

    private Map<String, Map<String, Object>> names(Actor a, java.util.Collection<String> ids) {
        var out = new HashMap<String, Map<String, Object>>();
        if (ids.isEmpty()) return out;
        for (var r : s.list(
                "SELECT id,sku,name,uom,type FROM items WHERE tenant_id=? AND id=ANY(string_to_array(?,','))",
                a.tenant(),
                String.join(",", ids))) out.put(str(r, "id"), r);
        return out;
    }

    private List<Map<String, Object>> warehouses(Actor a) {
        return s.list(
                "SELECT id,code,name,kind FROM warehouses WHERE tenant_id=? AND active ORDER BY name,id", a.tenant());
    }

    private static LocalDate parse(String date) {
        try {
            return LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a valid date (YYYY-MM-DD)");
        }
    }
}
