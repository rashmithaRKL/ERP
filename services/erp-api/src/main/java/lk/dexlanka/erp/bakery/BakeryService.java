package lk.dexlanka.erp.bakery;

import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V125 workspace commands: recipes, supplier prices of ingredients, the bake calendar, settings, category margin
 * thresholds, imported sales history and a margin recompute. Every command that can move a cost, a price or a threshold
 * runs the {@link MarginWatch} in its own transaction, so alerts are current when it returns.
 */
@Service
public class BakeryService {
    /** Products a recipe can make. */
    private static final Set<String> PRODUCTS = Set.of("FINISHED_GOOD", "SEMI_FINISHED", ItemTypes.MADE_TO_ORDER);

    private final Store s;
    private final RecipeBook book;
    private final MarginWatch watch;

    BakeryService(Store s, RecipeBook book, MarginWatch watch) {
        this.s = s;
        this.book = book;
        this.watch = watch;
    }

    @Transactional
    public Map<String, Object> saveRecipe(Actor a, BakeryCommands.Recipe c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "bake-recipe:" + c.itemId(), c, () -> {
            var product = item(a, c.itemId());
            require(Boolean.TRUE.equals(product.get("active")), "This product is inactive");
            require(
                    PRODUCTS.contains(str(product, "type")),
                    "A recipe makes a finished good, a semi-finished item or a made-to-order cake");
            s.quantity(str(product, "uom"), c.batchQuantity());
            if (c.roundTo() != null) s.quantity(str(product, "uom"), c.roundTo());
            var seen = new HashSet<String>();
            var lines = new ArrayList<RecipeBook.Line>();
            for (var line : c.lines()) {
                require(!line.itemId().equals(c.itemId()), "A product cannot be its own ingredient");
                require(seen.add(line.itemId()), "Each ingredient is listed once");
                var ingredient = item(a, line.itemId());
                require(
                        ItemTypes.stocked(ingredient.get("type")),
                        str(ingredient, "name") + " is not a stocked item and cannot be an ingredient");
                s.quantity(str(ingredient, "uom"), line.quantity());
                lines.add(new RecipeBook.Line(line.itemId(), line.quantity()));
            }
            require(
                    !RecipeBook.cycle(book.all(a.tenant()), c.itemId(), lines),
                    "This recipe would use itself through its ingredients");
            var existing = s.list(
                    "SELECT * FROM bake_recipes WHERE tenant_id=? AND item_id=? FOR UPDATE", a.tenant(), c.itemId());
            String recipeId;
            boolean replaced = !existing.isEmpty();
            if (replaced) {
                var r = existing.getFirst();
                require(
                        Boolean.FALSE.equals(r.get("active"))
                                || c.version() != null && c.version() == ((Number) r.get("version")).intValue(),
                        "The recipe was changed by someone else; reload it");
                recipeId = str(r, "id");
                s.db().update(
                                """
                                UPDATE bake_recipes SET batch_quantity=?,round_to=?,labour_per_batch=?,overhead_per_batch=?,shelf_life_days=?,
                                  section=?,planned=?,active=true,notes=?,version=version+1,updated_by=?,updated_at=now()
                                WHERE tenant_id=? AND id=?""",
                                c.batchQuantity(),
                                c.roundTo(),
                                c.labourPerBatch(),
                                c.overheadPerBatch(),
                                c.shelfLifeDays(),
                                blank(c.section()),
                                c.planned(),
                                blank(c.notes()),
                                a.id(),
                                a.tenant(),
                                recipeId);
                s.db().update("DELETE FROM bake_recipe_lines WHERE tenant_id=? AND recipe_id=?", a.tenant(), recipeId);
            } else {
                require(c.version() == null, "The recipe was removed; reload it");
                recipeId = id();
                s.db().update(
                                """
                                INSERT INTO bake_recipes(id,tenant_id,item_id,batch_quantity,round_to,labour_per_batch,overhead_per_batch,
                                  shelf_life_days,section,planned,notes,created_by,updated_by) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                                recipeId,
                                a.tenant(),
                                c.itemId(),
                                c.batchQuantity(),
                                c.roundTo(),
                                c.labourPerBatch(),
                                c.overheadPerBatch(),
                                c.shelfLifeDays(),
                                blank(c.section()),
                                c.planned(),
                                blank(c.notes()),
                                a.id(),
                                a.id());
            }
            int lineNo = 0;
            for (var line : c.lines())
                s.db().update(
                                "INSERT INTO bake_recipe_lines(tenant_id,recipe_id,line_no,item_id,quantity) VALUES(?,?,?,?,?)",
                                a.tenant(),
                                recipeId,
                                ++lineNo,
                                line.itemId(),
                                line.quantity());
            s.audit(
                    a,
                    "RECIPE_SAVED",
                    str(product, "sku"),
                    str(product, "name") + ": " + c.lines().size() + " ingredients per batch of "
                            + BakePlanService.qty(c.batchQuantity()) + " " + str(product, "uom"),
                    "RECIPE",
                    recipeId);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", recipeId);
            out.put("item_id", c.itemId());
            out.put(
                    "margins",
                    watch.recompute(a, "Recipe of " + str(product, "name") + " changed")
                            .toMap());
            return out;
        });
    }

    @Transactional
    public Map<String, Object> removeRecipe(Actor a, String itemId, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "bake-recipe-remove:" + itemId, Map.of("item", itemId), () -> {
            var r = s.one("""
                    SELECT r.id,i.sku,i.name FROM bake_recipes r JOIN items i ON i.tenant_id=r.tenant_id AND i.id=r.item_id
                    WHERE r.tenant_id=? AND r.item_id=? AND r.active FOR UPDATE OF r""", a.tenant(), itemId);
            s.db().update(
                            "UPDATE bake_recipes SET active=false,version=version+1,updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.tenant(),
                            r.get("id"));
            s.audit(a, "RECIPE_REMOVED", str(r, "sku"), str(r, "name") + ": recipe removed", "RECIPE", str(r, "id"));
            watch.recompute(a, "Recipe of " + str(r, "name") + " removed");
            return Map.of("id", r.get("id"), "item_id", itemId);
        });
    }

    /** A supplier's new price (per base unit); with the LATEST cost method it is the ingredient's cost from its date. */
    @Transactional
    public Map<String, Object> recordPrice(Actor a, BakeryCommands.IngredientPrice c, String key) {
        a.allow("PLANNER", "FINANCE");
        return s.once(a, key, "bake-price", c, () -> {
            var item = item(a, c.itemId());
            require(ItemTypes.stocked(item.get("type")), "Prices are recorded for stocked ingredients");
            LocalDate from = c.effectiveFrom() == null ? Store.today() : LocalDate.parse(c.effectiveFrom());
            require(!from.isAfter(Store.today().plusDays(365)), "Record a price from within the next year");
            String priceId = id();
            s.db().update("""
                            INSERT INTO bake_ingredient_prices(id,tenant_id,item_id,unit_cost,effective_from,note,created_by)
                            VALUES(?,?,?,?,?,?,?)""", priceId, a.tenant(), c.itemId(), c.unitCost(), from, blank(c.note()), a.id());
            String what = str(item, "name") + " Rs. "
                    + c.unitCost().stripTrailingZeros().toPlainString() + "/" + str(item, "uom") + " from " + from;
            s.audit(a, "INGREDIENT_PRICE_RECORDED", str(item, "sku"), what, "INGREDIENT_PRICE", priceId);
            var out = new LinkedHashMap<String, Object>();
            out.put("id", priceId);
            out.put("margins", watch.recompute(a, "Supplier price: " + what).toMap());
            return out;
        });
    }

    @Transactional
    public Map<String, Object> saveDay(Actor a, BakeryCommands.CalendarDay c, String key) {
        a.allow("PLANNER", "SALES");
        s.validDate(c.date());
        return s.once(a, key, "bake-day:" + c.date(), c, () -> {
            boolean closed = c.kind().equals("CLOSED");
            require(!closed || c.multiplier().signum() == 0, "A closed day has a multiplier of 0");
            require(closed || c.multiplier().signum() > 0, "Use a multiplier above 0, or mark the day closed");
            s.db().update(
                            """
                            INSERT INTO bake_calendar_days(tenant_id,day,kind,label,multiplier,updated_by) VALUES(?,?,?,?,?,?)
                            ON CONFLICT (tenant_id,day) DO UPDATE SET kind=EXCLUDED.kind,label=EXCLUDED.label,
                              multiplier=EXCLUDED.multiplier,updated_by=EXCLUDED.updated_by,updated_at=now()""",
                            a.tenant(),
                            LocalDate.parse(c.date()),
                            c.kind(),
                            c.label().strip(),
                            c.multiplier(),
                            a.id());
            s.audit(
                    a,
                    "BAKE_DAY_SAVED",
                    c.date(),
                    c.label().strip() + " (" + c.kind() + ", ×"
                            + c.multiplier().stripTrailingZeros().toPlainString() + ")");
            return Map.of("date", c.date());
        });
    }

    @Transactional
    public Map<String, Object> removeDay(Actor a, String date, String key) {
        a.allow("PLANNER", "SALES");
        s.validDate(date);
        return s.once(a, key, "bake-day-remove:" + date, Map.of("date", date), () -> {
            var day = s.one(
                    "SELECT label FROM bake_calendar_days WHERE tenant_id=? AND day=? FOR UPDATE",
                    a.tenant(),
                    LocalDate.parse(date));
            s.db().update(
                            "DELETE FROM bake_calendar_days WHERE tenant_id=? AND day=?",
                            a.tenant(),
                            LocalDate.parse(date));
            s.audit(a, "BAKE_DAY_REMOVED", date, str(day, "label") + " removed from the bake calendar");
            return Map.of("date", date);
        });
    }

    @Transactional
    public Map<String, Object> saveSettings(Actor a, BakeryCommands.Settings c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "bake-settings", c, () -> {
            String warehouse = c.warehouseId() == null || c.warehouseId().isBlank()
                    ? null
                    : c.warehouseId().strip();
            if (warehouse != null) s.one("SELECT id FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), warehouse);
            s.db().update(
                            """
                            INSERT INTO bake_settings(tenant_id,history_weeks,buffer_pct,trend_cap_pct,sold_out_uplift_pct,
                              margin_threshold_pct,cost_method,warehouse_id,updated_by) VALUES(?,?,?,?,?,?,?,?,?)
                            ON CONFLICT (tenant_id) DO UPDATE SET history_weeks=EXCLUDED.history_weeks,buffer_pct=EXCLUDED.buffer_pct,
                              trend_cap_pct=EXCLUDED.trend_cap_pct,sold_out_uplift_pct=EXCLUDED.sold_out_uplift_pct,
                              margin_threshold_pct=EXCLUDED.margin_threshold_pct,cost_method=EXCLUDED.cost_method,
                              warehouse_id=EXCLUDED.warehouse_id,updated_by=EXCLUDED.updated_by,updated_at=now()""",
                            a.tenant(),
                            c.historyWeeks(),
                            c.bufferPct(),
                            c.trendCapPct(),
                            c.soldOutUpliftPct(),
                            c.marginThresholdPct(),
                            c.costMethod(),
                            warehouse,
                            a.id());
            s.audit(
                    a,
                    "BAKE_SETTINGS_SAVED",
                    "BAKERY",
                    c.historyWeeks() + " weeks of history, buffer " + pct(c.bufferPct()) + ", margin target "
                            + pct(c.marginThresholdPct()) + ", "
                            + c.costMethod().toLowerCase() + " cost");
            return Map.of(
                    "margins", watch.recompute(a, "Bakery settings changed").toMap());
        });
    }

    @Transactional
    public Map<String, Object> saveThreshold(Actor a, BakeryCommands.CategoryThreshold c, String key) {
        a.allow("PLANNER", "FINANCE");
        return s.once(a, key, "bake-threshold:" + c.categoryId(), c, () -> {
            var category =
                    s.one("SELECT id,name FROM item_categories WHERE tenant_id=? AND id=?", a.tenant(), c.categoryId());
            if (c.thresholdPct() == null)
                s.db().update(
                                "DELETE FROM bake_category_thresholds WHERE tenant_id=? AND category_id=?",
                                a.tenant(),
                                c.categoryId());
            else s.db().update("""
                                INSERT INTO bake_category_thresholds(tenant_id,category_id,threshold_pct,updated_by) VALUES(?,?,?,?)
                                ON CONFLICT (tenant_id,category_id) DO UPDATE SET threshold_pct=EXCLUDED.threshold_pct,
                                  updated_by=EXCLUDED.updated_by,updated_at=now()""", a.tenant(), c.categoryId(), c.thresholdPct(), a.id());
            s.audit(
                    a,
                    "MARGIN_THRESHOLD_SAVED",
                    str(category, "name"),
                    str(category, "name") + ": margin target "
                            + (c.thresholdPct() == null ? "back to the workspace target" : pct(c.thresholdPct())));
            return Map.of(
                    "margins",
                    watch.recompute(a, "Margin target of " + str(category, "name") + " changed")
                            .toMap());
        });
    }

    /** Daily sales from the till used before (replaces the stored quantity of the same product and day). */
    @Transactional
    public Map<String, Object> importHistory(Actor a, BakeryCommands.HistoryImport c, String key) {
        a.allow("PLANNER");
        return s.once(a, key, "bake-history", c, () -> {
            var known = new HashMap<String, Boolean>();
            var seen = new HashSet<String>();
            for (var line : c.lines()) {
                s.validDate(line.date());
                require(LocalDate.parse(line.date()).isBefore(Store.today()), "Import days before today");
                require(seen.add(line.itemId() + "|" + line.date()), "Each product and day is imported once");
                known.computeIfAbsent(
                        line.itemId(),
                        id -> !s.list("SELECT 1 FROM items WHERE tenant_id=? AND id=?", a.tenant(), id)
                                .isEmpty());
                require(known.get(line.itemId()), "Import sales of your own items");
            }
            for (var line : c.lines())
                s.db().update("""
                                INSERT INTO bake_sales_history(tenant_id,item_id,day,quantity,imported_by) VALUES(?,?,?,?,?)
                                ON CONFLICT (tenant_id,item_id,day) DO UPDATE SET quantity=EXCLUDED.quantity,
                                  imported_by=EXCLUDED.imported_by,imported_at=now()""", a.tenant(), line.itemId(), LocalDate.parse(line.date()), line.quantity(), a.id());
            s.audit(
                    a,
                    "SALES_HISTORY_IMPORTED",
                    "BAKERY",
                    c.lines().size() + " product-days of earlier sales for " + known.size() + " products");
            return Map.of("lines", c.lines().size(), "products", known.size());
        });
    }

    @Transactional
    public Map<String, Object> recomputeMargins(Actor a, String key) {
        a.allow("PLANNER", "FINANCE");
        return s.once(a, key, "bake-margins-recompute", Map.of(), () -> {
            var outcome = watch.recompute(a, "Recomputed by " + a.name());
            s.audit(
                    a,
                    "MARGINS_RECOMPUTED",
                    "BAKERY",
                    "Recipe margins recomputed: " + outcome.raised() + " alerts raised, " + outcome.resolved()
                            + " resolved");
            return outcome.toMap();
        });
    }

    private Map<String, Object> item(Actor a, String itemId) {
        return s.one("SELECT id,sku,name,uom,type,active FROM items WHERE tenant_id=? AND id=?", a.tenant(), itemId);
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? "" : v.strip();
    }

    private static String pct(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString() + "%";
    }
}
