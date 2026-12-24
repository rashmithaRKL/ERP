package lk.dexlanka.erp.bakery;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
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
import java.util.TreeMap;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.manufacturing.ManufacturingCommands;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.procurement.ProcurementCommands;
import lk.dexlanka.erp.procurement.PurchaseOrderService;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V125 bake plan commands. A plan belongs to the actor's company (it posts that company's stock); one live plan per
 * company, warehouse and day.
 *
 * <ul>
 *   <li>Confirm: saves the day's quantities with the reasoning that suggested them (revising needs the version).
 *   <li>Record bake (shops without Manufacturing, own recipes): consumes the recipe's bought ingredients from released,
 *       unexpired, recall-free stock (the bake warehouse first, earliest expiry first), and puts the products into a new
 *       released lot each, valued at the ingredients' cost (journal Dr finished goods / Cr raw materials; cakes made to
 *       order go straight to cost of goods sold). Refused whole, with every shortage named, when stock is short.
 *   <li>Production orders (Manufacturing, BOM products): one draft manufacturing order per product through the
 *       manufacturing command, due on the plan day.
 *   <li>Purchase draft (Procurement): one draft purchase order for the ingredients short.
 * </ul>
 *
 * Earlier plans of the warehouse are reviewed when a plan is confirmed or baked: what sold, what was left and whether
 * the product sold out are stored on their lines (the forecast reads the sell-outs; waste reporting reads the rest).
 */
@Service
public class BakePlanService {
    private static final int PAST_DAYS = 14;
    private static final int FUTURE_DAYS = 60;

    private final Store s;
    private final RecipeBook book;
    private final BakePlanner planner;
    private final BakerySettings settings;
    private final IngredientCosts costs;
    private final Entitlements entitlements;
    private final ManufacturingService manufacturing;
    private final PurchaseOrderService purchases;

    BakePlanService(
            Store s,
            RecipeBook book,
            BakePlanner planner,
            BakerySettings settings,
            IngredientCosts costs,
            Entitlements entitlements,
            ManufacturingService manufacturing,
            PurchaseOrderService purchases) {
        this.s = s;
        this.book = book;
        this.planner = planner;
        this.settings = settings;
        this.costs = costs;
        this.entitlements = entitlements;
        this.manufacturing = manufacturing;
        this.purchases = purchases;
    }

    @Transactional
    public Map<String, Object> confirm(Actor a, BakeryCommands.ConfirmPlan c, String key) {
        a.allow("PLANNER", "SALES");
        s.validDate(c.date());
        LocalDate date = LocalDate.parse(c.date());
        LocalDate today = Store.today();
        return s.once(a, key, "bake-plan-confirm", c, () -> {
            require(
                    !date.isBefore(today.minusDays(PAST_DAYS)) && !date.isAfter(today.plusDays(FUTURE_DAYS)),
                    "Plan a day from " + PAST_DAYS + " days ago to " + FUTURE_DAYS + " days ahead");
            String warehouse = warehouse(a, c.warehouseId());
            review(a, warehouse);
            var existing = s.list("""
                    SELECT * FROM bake_plans p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.warehouse_id=? AND p.plan_date=?
                      AND p.status<>'CANCELLED' FOR UPDATE""", a.tenant(), warehouse, date);
            var suggestions = new HashMap<String, Map<String, Object>>();
            for (var line : planner.suggestions(a.tenant(), warehouse, date))
                suggestions.put(str(line, "item_id"), line);
            var seen = new HashSet<String>();
            var units = new HashMap<String, String>();
            for (var r : s.list(
                    "SELECT id,uom FROM items WHERE tenant_id=? AND id=ANY(string_to_array(?,','))",
                    a.tenant(),
                    String.join(
                            ",",
                            c.lines().stream()
                                    .map(BakeryCommands.PlanLine::itemId)
                                    .toList()))) units.put(str(r, "id"), str(r, "uom"));
            BigDecimal total = BigDecimal.ZERO;
            for (var line : c.lines()) {
                require(seen.add(line.itemId()), "Each product is planned once");
                require(
                        suggestions.containsKey(line.itemId()),
                        "Only products with a planned recipe can be on the bake plan");
                s.quantity(units.get(line.itemId()), line.quantity());
                total = total.add(line.quantity());
            }
            String planId;
            String number;
            int version;
            boolean revised = !existing.isEmpty();
            if (revised) {
                var plan = existing.getFirst();
                require(str(plan, "status").equals("CONFIRMED"), "This day's bake is already recorded");
                require(
                        c.version() != null && c.version() == ((Number) plan.get("version")).intValue(),
                        "The plan was changed by someone else; reload it");
                planId = str(plan, "id");
                number = str(plan, "number");
                version = c.version() + 1;
                s.db().update(
                                "DELETE FROM bake_plan_lines l WHERE l.tenant_id=? AND in_company(l.company_id) AND l.plan_id=?",
                                a.tenant(),
                                planId);
                s.db().update("""
                                UPDATE bake_plans p SET notes=?,version=?,confirmed_by=?,confirmed_at=now()
                                WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?""", blank(c.notes()), version, a.id(), a.tenant(), planId);
            } else {
                require(c.version() == null, "The plan was cancelled or removed; reload it");
                planId = id();
                number = s.number(a, "BP");
                version = 1;
                s.db().update("""
                                INSERT INTO bake_plans(id,tenant_id,number,plan_date,warehouse_id,notes,confirmed_by)
                                VALUES(?,?,?,?,?,?,?)""", planId, a.tenant(), number, date, warehouse, blank(c.notes()), a.id());
            }
            int lineNo = 0;
            for (var line : c.lines()) {
                var sug = suggestions.get(line.itemId());
                s.db().update(
                                """
                                INSERT INTO bake_plan_lines(tenant_id,plan_id,line_no,item_id,section,weekday_average,trend_pct,day_multiplier,
                                  orders_quantity,on_hand,buffer_pct,suggested_quantity,reason,planned_quantity)
                                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                                a.tenant(),
                                planId,
                                ++lineNo,
                                line.itemId(),
                                str(sug, "section"),
                                sug.get("weekday_average"),
                                sug.get("trend_pct"),
                                sug.get("day_multiplier"),
                                sug.get("orders_quantity"),
                                sug.get("on_hand"),
                                sug.get("buffer_pct"),
                                sug.get("suggested_quantity"),
                                str(sug, "reason"),
                                line.quantity());
            }
            long products =
                    c.lines().stream().filter(l -> l.quantity().signum() > 0).count();
            s.audit(
                    a,
                    revised ? "BAKE_PLAN_REVISED" : "BAKE_PLAN_CONFIRMED",
                    number,
                    "Bake plan for " + date + ": " + products + " products, " + qty(total) + " units",
                    "BAKE_PLAN",
                    planId);
            return planner.plan(a.tenant(), planId);
        });
    }

    @Transactional
    public Map<String, Object> cancel(Actor a, String planId, String key) {
        a.allow("PLANNER", "SALES");
        return s.once(a, key, "bake-plan-cancel:" + planId, Map.of("plan", planId), () -> {
            var plan = lockPlan(a, planId);
            require(
                    str(plan, "status").equals("CONFIRMED"),
                    "Only a confirmed plan that is not baked can be cancelled");
            s.db().update(
                            "UPDATE bake_plans p SET status='CANCELLED',version=version+1 WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?",
                            a.tenant(),
                            planId);
            s.audit(
                    a,
                    "BAKE_PLAN_CANCELLED",
                    str(plan, "number"),
                    "Bake plan for " + plan.get("plan_date") + " cancelled",
                    "BAKE_PLAN",
                    planId);
            return planner.plan(a.tenant(), planId);
        });
    }

    /** Posts what came out of the oven for the plan's own-recipe products (see the class comment). */
    @Transactional
    public Map<String, Object> recordBake(Actor a, String planId, BakeryCommands.RecordBake c, String key) {
        a.allow("PLANNER", "SALES");
        return s.once(a, key, "bake-record:" + planId, c, () -> {
            var plan = lockPlan(a, planId);
            require(str(plan, "status").equals("CONFIRMED"), "Record the bake of a confirmed plan");
            String number = str(plan, "number");
            String warehouse = str(plan, "warehouse_id");
            LocalDate date = ((java.sql.Date) plan.get("plan_date")).toLocalDate();
            var lines = lines(a, planId);
            var recipes = book.all(a.tenant());
            var byItem = new LinkedHashMap<String, Map<String, Object>>();
            for (var l : lines) byItem.put(str(l, "item_id"), l);
            var given = new LinkedHashMap<String, BigDecimal>();
            for (var l : c.lines()) {
                var line = byItem.get(l.itemId());
                require(line != null, "Only products on the plan can be recorded");
                require(given.put(l.itemId(), l.quantity()) == null, "Each product is recorded once");
                var recipe = recipes.get(l.itemId());
                require(recipe != null, "The recipe of a planned product was removed; add it again first");
                require(
                        recipe.source().equals("RECIPE"),
                        str(line, "name") + " is made by a production order (its BOM), not recorded here");
                require(line.get("baked_quantity") == null, str(line, "name") + " is already recorded");
                s.quantity(str(line, "uom"), l.quantity());
            }
            // Every leaf ingredient of the whole bake, checked together so the refusal names every shortage.
            var items = new HashMap<String, Map<String, Object>>();
            var needs = new LinkedHashMap<String, Map<String, BigDecimal>>();
            var total = new TreeMap<String, BigDecimal>();
            for (var e : given.entrySet()) {
                if (e.getValue().signum() <= 0) continue;
                var leaf = RecipeBook.explode(recipes, e.getKey(), e.getValue());
                needs.put(e.getKey(), leaf);
                leaf.forEach((k, v) -> total.merge(k, v, BigDecimal::add));
            }
            if (!total.isEmpty())
                for (var r : s.list(
                        "SELECT id,name,uom,type FROM items WHERE tenant_id=? AND id=ANY(string_to_array(?,','))",
                        a.tenant(),
                        String.join(",", total.keySet()))) items.put(str(r, "id"), r);
            var shortages = new ArrayList<String>();
            var available = new HashMap<String, BigDecimal>();
            for (var e : total.entrySet()) {
                var item = items.get(e.getKey());
                if (item == null || !ItemTypes.stocked(item.get("type"))) continue;
                BigDecimal need = BakePlanner.whole(item, e.getValue());
                BigDecimal have = dec(s.one(
                                "SELECT COALESCE(SUM(b.quantity-b.reserved),0) AS q FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND in_company(l.company_id) AND b.lot_id=l.id"
                                        + " WHERE l.tenant_id=? AND l.item_id=? AND l.status='RELEASED' AND (l.expiry_date IS NULL OR l.expiry_date>=?)"
                                        + " AND b.quantity-b.reserved>0 AND " + RecallHolds.free("l"),
                                a.tenant(),
                                e.getKey(),
                                Store.today())
                        .get("q"));
                available.put(e.getKey(), have);
                if (have.compareTo(need) < 0)
                    shortages.add(str(item, "name") + " short " + qty(need.subtract(have)) + " " + str(item, "uom"));
            }
            require(shortages.isEmpty(), "Not enough stock to record this bake: " + String.join(", ", shortages));
            if (!total.isEmpty()) s.openPeriod(a);

            BigDecimal bakeValue = BigDecimal.ZERO;
            var journal = new TreeMap<String, BigDecimal>();
            var products = new HashMap<String, Map<String, Object>>();
            for (var r : s.list(
                    "SELECT id,type,uom FROM items WHERE tenant_id=? AND id=ANY(string_to_array(?,','))",
                    a.tenant(),
                    String.join(",", byItem.keySet()))) products.put(str(r, "id"), r);
            // Pieces are consumed whole per product: the eggs of each product's bake are rounded up on their own.
            for (var line : lines) {
                String item = str(line, "item_id");
                var recipe = recipes.get(item);
                if (recipe != null && !recipe.source().equals("RECIPE")) continue;
                BigDecimal q = given.getOrDefault(item, BigDecimal.ZERO);
                BigDecimal value = BigDecimal.ZERO;
                var consumedByAccount = new TreeMap<String, BigDecimal>();
                if (q.signum() > 0)
                    for (var need : needs.get(item).entrySet()) {
                        var ingredient = items.get(need.getKey());
                        if (ingredient == null || !ItemTypes.stocked(ingredient.get("type"))) continue;
                        BigDecimal v = consume(
                                a, need.getKey(), warehouse, BakePlanner.whole(ingredient, need.getValue()), number);
                        value = value.add(v);
                        consumedByAccount.merge(account(ingredient.get("type")), v, BigDecimal::add);
                    }
                String lot = null;
                var product = products.get(item);
                if (q.signum() > 0 && ItemTypes.stocked(product.get("type"))) {
                    lot = id();
                    LocalDate expiry = recipe.shelfLifeDays() == null ? null : date.plusDays(recipe.shelfLifeDays());
                    s.db().update(
                                    """
                                    INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost,expiry_date)
                                    VALUES(?,?,?,?,?,'RELEASED','BAKE',?,?,?)""",
                                    lot,
                                    a.tenant(),
                                    s.number(a, "BK"),
                                    item,
                                    warehouse,
                                    planId,
                                    value.divide(q, 6, RoundingMode.HALF_UP),
                                    expiry);
                    s.ledger(a, lot, q, number, "BAKE_OUTPUT", Store.money(value));
                }
                String debit = q.signum() <= 0
                        ? null
                        : ItemTypes.stocked(product.get("type")) ? account(product.get("type")) : "COST_OF_GOODS_SOLD";
                if (debit != null)
                    for (var e : consumedByAccount.entrySet())
                        if (!e.getKey().equals(debit))
                            journal.merge(debit + ">" + e.getKey(), e.getValue(), BigDecimal::add);
                bakeValue = bakeValue.add(value);
                s.db().update("""
                                UPDATE bake_plan_lines l SET baked_quantity=?,bake_value=?,output_lot_id=?
                                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.plan_id=? AND l.item_id=?""", q, Store.money(value), lot, a.tenant(), planId, item);
            }
            for (var e : journal.entrySet()) {
                String[] pair = e.getKey().split(">");
                s.journal(a, number, "Bake of " + date + ": ingredients into products", pair[0], pair[1], e.getValue());
            }
            boolean done = finish(a, planId, "RECORDED", bakeValue);
            long baked = given.values().stream().filter(v -> v.signum() > 0).count();
            s.audit(
                    a,
                    "BAKE_RECORDED",
                    number,
                    "Bake of " + date + " recorded: " + baked + " products, ingredients Rs. "
                            + bakeValue.setScale(2, RoundingMode.HALF_UP).toPlainString()
                            + (done ? "" : " (production orders pending)"),
                    "BAKE_PLAN",
                    planId);
            return planner.plan(a.tenant(), planId);
        });
    }

    /** Draft manufacturing orders for the plan's BOM products (Manufacturing workspaces). */
    @Transactional
    public Map<String, Object> productionOrders(Actor a, String planId, BakeryCommands.ProductionOrders c, String key) {
        a.allow("PLANNER");
        require(
                entitlements.of(a.tenant()).includes("MANUFACTURING"),
                "Production orders need the Manufacturing module; record the bake instead");
        return s.once(a, key, "bake-production:" + planId, c, () -> {
            var plan = lockPlan(a, planId);
            require(str(plan, "status").equals("CONFIRMED"), "Create production orders from a confirmed plan");
            var recipes = book.all(a.tenant());
            int created = 0;
            for (var line : lines(a, planId)) {
                var recipe = recipes.get(str(line, "item_id"));
                BigDecimal q = dec(line.get("planned_quantity"));
                if (recipe == null
                        || !recipe.source().equals("BOM")
                        || q.signum() <= 0
                        || line.get("production_order_id") != null) continue;
                var order = manufacturing.create(
                        a,
                        new ManufacturingCommands.Manufacture(
                                recipe.id(),
                                c.machineId(),
                                null,
                                q,
                                "NORMAL",
                                plan.get("plan_date").toString()),
                        key + "-mo" + line.get("line_no"));
                s.db().update(
                                "UPDATE bake_plan_lines l SET production_order_id=? WHERE l.tenant_id=? AND in_company(l.company_id) AND l.plan_id=? AND l.line_no=?",
                                order.get("id"),
                                a.tenant(),
                                planId,
                                line.get("line_no"));
                created++;
            }
            require(created > 0, "No product of this plan is made from an approved BOM");
            finish(a, planId, "ORDERS", null);
            s.audit(
                    a,
                    "BAKE_PRODUCTION_ORDERED",
                    str(plan, "number"),
                    created + " production orders for the bake of " + plan.get("plan_date"),
                    "BAKE_PLAN",
                    planId);
            return planner.plan(a.tenant(), planId);
        });
    }

    /** A draft purchase order for the ingredients the plan's unbaked quantities are short of (Procurement workspaces). */
    @Transactional
    public Map<String, Object> purchaseDraft(Actor a, String planId, String key) {
        a.allow("PLANNER");
        require(
                entitlements.of(a.tenant()).includes("SALES_PROCUREMENT"),
                "Purchase orders need the Sales and procurement module");
        return s.once(a, key, "bake-purchase:" + planId, Map.of("plan", planId), () -> {
            var plan = lockPlan(a, planId);
            require(!str(plan, "status").equals("CANCELLED"), "The plan is cancelled");
            var quantities = new LinkedHashMap<String, BigDecimal>();
            for (var line : lines(a, planId))
                if (line.get("baked_quantity") == null && line.get("production_order_id") == null)
                    quantities.put(str(line, "item_id"), dec(line.get("planned_quantity")));
            var leafIds = new HashSet<String>();
            var recipes = book.all(a.tenant());
            quantities.forEach((item, q) -> {
                if (recipes.containsKey(item) && q.signum() > 0)
                    leafIds.addAll(RecipeBook.explode(recipes, item, q).keySet());
            });
            var cost = costs.of(a.tenant(), settings.of(a.tenant()).costMethod(), leafIds, Store.today());
            var orderLines = new ArrayList<ProcurementCommands.OrderLine>();
            LocalDate due = ((java.sql.Date) plan.get("plan_date")).toLocalDate();
            if (due.isBefore(Store.today())) due = Store.today();
            for (var need : planner.ingredients(a.tenant(), quantities, cost)) {
                BigDecimal shortQty = dec(need.get("short"));
                if (shortQty.signum() <= 0) continue;
                BigDecimal q = "pcs".equals(need.get("uom"))
                        ? shortQty.setScale(0, RoundingMode.CEILING)
                        : shortQty.setScale(3, RoundingMode.CEILING);
                orderLines.add(new ProcurementCommands.OrderLine(
                        null,
                        str(need, "item_id"),
                        q,
                        null,
                        need.get("unit_cost") == null
                                ? BigDecimal.ZERO
                                : dec(need.get("unit_cost")).setScale(6, RoundingMode.HALF_UP),
                        due.toString()));
            }
            require(!orderLines.isEmpty(), "No ingredient is short for this plan");
            var order = purchases.create(
                    a,
                    new ProcurementCommands.Order(
                            null,
                            null,
                            due.toString(),
                            "Ingredients short for bake plan " + plan.get("number"),
                            orderLines),
                    key + "-po");
            s.audit(
                    a,
                    "BAKE_PURCHASE_DRAFTED",
                    str(plan, "number"),
                    "Draft purchase order " + order.get("number") + " for " + orderLines.size() + " ingredients short",
                    "BAKE_PLAN",
                    planId);
            var out = new LinkedHashMap<String, Object>(planner.plan(a.tenant(), planId));
            out.put("purchase_order", Map.of("id", order.get("id"), "number", Store.str(order, "number")));
            return out;
        });
    }

    /**
     * Stores the outcome of the warehouse's past plans that were not reviewed yet (sold, left over, sold out). Runs in
     * the caller's command.
     */
    void review(Actor a, String warehouse) {
        for (var plan : s.list("""
                SELECT p.* FROM bake_plans p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.warehouse_id=?
                  AND p.status<>'CANCELLED' AND p.reviewed_at IS NULL AND p.plan_date<? ORDER BY p.plan_date LIMIT 60""", a.tenant(), warehouse, Store.today())) {
            var lines = lines(a, str(plan, "id"));
            var outcome = planner.outcome(a.tenant(), plan, lines);
            for (var line : lines) {
                var o = outcome.get(str(line, "item_id"));
                s.db().update(
                                """
                                UPDATE bake_plan_lines l SET sold_quantity=?,leftover_quantity=?,leftover_cost=?,sold_out=?
                                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.plan_id=? AND l.line_no=?""",
                                o.get("sold_quantity"),
                                o.get("leftover_quantity"),
                                o.get("leftover_cost"),
                                o.get("sold_out"),
                                a.tenant(),
                                plan.get("id"),
                                line.get("line_no"));
            }
            s.db().update(
                            "UPDATE bake_plans p SET reviewed_at=now() WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?",
                            a.tenant(),
                            plan.get("id"));
        }
    }

    /** Marks the plan baked once no planned product is left without a recorded bake or a production order. */
    private boolean finish(Actor a, String planId, String kind, BigDecimal value) {
        var recipes = book.all(a.tenant());
        boolean pending = false;
        boolean recorded = false;
        for (var line : lines(a, planId)) {
            if (line.get("baked_quantity") != null) recorded = true;
            var recipe = recipes.get(str(line, "item_id"));
            boolean bom = recipe != null && recipe.source().equals("BOM");
            if (bom
                    ? dec(line.get("planned_quantity")).signum() > 0 && line.get("production_order_id") == null
                    : line.get("baked_quantity") == null) pending = true;
        }
        if (value != null)
            s.db().update(
                            "UPDATE bake_plans p SET bake_value=COALESCE(bake_value,0)+? WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?",
                            Store.money(value),
                            a.tenant(),
                            planId);
        if (pending) return false;
        s.db().update("""
                        UPDATE bake_plans p SET status='BAKED',baked_by=?,baked_at=now(),bake_kind=?,version=version+1
                        WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?""", a.id(), recorded ? "RECORDED" : kind, a.tenant(), planId);
        return true;
    }

    /**
     * Issues {@code quantity} of an ingredient from its released, unexpired, recall-free lots (the bake warehouse first,
     * then earliest expiry, oldest first) and returns the value issued.
     */
    private BigDecimal consume(Actor a, String item, String warehouse, BigDecimal quantity, String reference) {
        BigDecimal left = quantity;
        BigDecimal value = BigDecimal.ZERO;
        for (var lot : s.list(
                "SELECT l.id,b.quantity-b.reserved AS free FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND in_company(l.company_id) AND b.lot_id=l.id"
                        + " WHERE l.tenant_id=? AND l.item_id=? AND l.status='RELEASED' AND (l.expiry_date IS NULL OR l.expiry_date>=?)"
                        + " AND b.quantity-b.reserved>0 AND " + RecallHolds.free("l")
                        + " ORDER BY (l.warehouse_id=?) DESC,l.expiry_date NULLS LAST,l.created_at,l.id FOR UPDATE OF b",
                a.tenant(),
                item,
                Store.today(),
                warehouse)) {
            if (left.signum() <= 0) break;
            BigDecimal take = left.min(dec(lot.get("free")));
            value = value.add(s.ledger(a, str(lot, "id"), take.negate(), reference, "BAKE_CONSUMPTION")
                    .negate());
            left = left.subtract(take);
        }
        require(left.signum() <= 0, "Not enough stock to record this bake");
        return value;
    }

    /** The inventory account of an item type (the same rule as till sales and stock adjustments). */
    static String account(Object type) {
        return "FINISHED_GOOD".equals(type) ? "FG_INVENTORY" : "RAW_INVENTORY";
    }

    private Map<String, Object> lockPlan(Actor a, String planId) {
        return s.one(
                "SELECT p.* FROM bake_plans p WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=? FOR UPDATE",
                a.tenant(),
                planId);
    }

    private List<Map<String, Object>> lines(Actor a, String planId) {
        return s.list("""
                SELECT l.*,i.name,i.uom,i.type FROM bake_plan_lines l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.plan_id=? ORDER BY l.line_no""", a.tenant(), planId);
    }

    private String warehouse(Actor a, String requested) {
        String warehouse = requested == null || requested.isBlank()
                ? settings.warehouse(a.tenant(), settings.of(a.tenant()))
                : requested;
        require(warehouse != null, "Add a warehouse first");
        s.one("SELECT id FROM warehouses WHERE tenant_id=? AND id=?", a.tenant(), warehouse);
        return warehouse;
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? "" : v.strip();
    }

    static String qty(BigDecimal v) {
        return v.stripTrailingZeros().scale() <= 0
                ? v.setScale(0, RoundingMode.HALF_UP).toPlainString()
                : v.setScale(v.compareTo(BigDecimal.TEN) >= 0 ? 1 : 3, RoundingMode.HALF_UP)
                        .stripTrailingZeros()
                        .toPlainString();
    }
}
