package lk.dexlanka.erp.bakery;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lk.dexlanka.erp.catalog.ItemTypes;
import lk.dexlanka.erp.forecasting.DailyDemandForecaster;
import lk.dexlanka.erp.forecasting.DailyDemandForecaster.Observation;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.OnlineCakeOrders;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * The bake plan's inputs and suggestions for one warehouse and day (read only; shared by the query and the commands).
 *
 * <ul>
 *   <li>Products: every active item with a planned recipe (or, with Manufacturing, an approved BOM).
 *   <li>History: completed till sales at the warehouse's registers by business date (base units; cake-order
 *       collections left out, because their orders are counted separately), plus imported history; from the product's
 *       first recorded sale on, a day without sales counts as zero.
 *   <li>Orders: open cake orders picked up that day at the warehouse (booked − collected − released, in base units).
 *       Reservations are not orders: their stock is already held, and held stock is not on hand. V131: an online cake
 *       order (one {@code ONLINE_CAKE} charge line) counts as its portal cake's linked item, the chosen size's quantity
 *       of it. V132: a supplied shop's cake orders are on its central bakery's plan, not on the shop's.
 *   <li>On hand: released stock in the warehouse that is not expired on the plan day, not on a recall hold and not held
 *       by a reservation.
 * </ul>
 */
@Component
class BakePlanner {
    private final Store s;
    private final RecipeBook book;
    private final BakerySettings settings;
    private final MarginEngine engine;
    private final ObjectProvider<BakeDemand> demand;

    BakePlanner(
            Store s, RecipeBook book, BakerySettings settings, MarginEngine engine, ObjectProvider<BakeDemand> demand) {
        this.s = s;
        this.book = book;
        this.settings = settings;
        this.engine = engine;
        this.demand = demand;
    }

    /** The plan day's calendar entry or null. */
    Map<String, Object> calendar(String tenant, LocalDate day) {
        var rows = s.list(
                "SELECT day,kind,label,multiplier FROM bake_calendar_days WHERE tenant_id=? AND day=?", tenant, day);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** Products on the plan: item facts and recipe, in section then name order. */
    List<Map<String, Object>> products(String tenant, Map<String, RecipeBook.Recipe> recipes) {
        var planned = recipes.values().stream()
                .filter(RecipeBook.Recipe::planned)
                .map(RecipeBook.Recipe::itemId)
                .collect(Collectors.joining(","));
        if (planned.isEmpty()) return List.of();
        var out = new ArrayList<Map<String, Object>>();
        for (var r : s.list("""
                SELECT i.id,i.sku,i.name,i.uom,i.type,c.name AS category FROM items i
                LEFT JOIN item_categories c ON c.tenant_id=i.tenant_id AND c.id=i.category_id
                WHERE i.tenant_id=? AND i.active AND i.id=ANY(string_to_array(?,','))""", tenant, planned)) {
            var m = new LinkedHashMap<String, Object>(r);
            var recipe = recipes.get(str(r, "id"));
            String section = recipe.section().isBlank()
                    ? (r.get("category") == null ? "Other" : str(r, "category"))
                    : recipe.section();
            m.put("section", section);
            m.put("recipe_source", recipe.source());
            m.put("rounding", recipe.rounding());
            out.add(m);
        }
        out.sort((x, y) -> {
            int c = str(x, "section").compareToIgnoreCase(str(y, "section"));
            return c != 0 ? c : str(x, "name").compareToIgnoreCase(str(y, "name"));
        });
        return out;
    }

    /** One suggestion per product, with the reasoning fields. */
    List<Map<String, Object>> suggestions(String tenant, String warehouse, LocalDate date) {
        var set = settings.of(tenant);
        var recipes = book.all(tenant);
        var products = products(tenant, recipes);
        if (products.isEmpty()) return List.of();
        LocalDate today = Store.today();
        var days = historyDays(date, today, set.historyWeeks());
        var sales = sales(tenant, warehouse, days, true);
        var first = firstSales(tenant, warehouse);
        var calendar = new HashMap<LocalDate, BigDecimal>();
        if (!days.isEmpty())
            for (var r : s.list(
                    "SELECT day,multiplier FROM bake_calendar_days WHERE tenant_id=? AND day=ANY(string_to_array(?,',')::date[])",
                    tenant,
                    join(days))) calendar.put(((java.sql.Date) r.get("day")).toLocalDate(), dec(r.get("multiplier")));
        var soldOut = soldOut(tenant, warehouse, days);
        var heavyWaste = heavyWaste(tenant, warehouse, days, sales);
        var sources = demand.orderedStream().toList();
        var orders = sources.stream().anyMatch(x -> x.cakesBakedElsewhere(tenant, warehouse))
                ? new HashMap<String, BigDecimal>()
                : orders(tenant, List.of(warehouse), date);
        // V132: branch and wholesale orders for the day count with the cake orders, and so do supplied shops' cakes.
        var demands = new ArrayList<BakeDemand.Demand>();
        var shopCakes = new HashMap<String, List<BakeDemand.Demand>>();
        for (var source : sources) {
            demands.addAll(source.demand(tenant, warehouse, date));
            for (var shop : source.suppliedCakePickups(tenant, warehouse))
                orders(tenant, shop.warehouseIds(), date).forEach((item, q) -> {
                    var cakes = new BakeDemand.Demand(item, shop.label(), q);
                    demands.add(cakes);
                    shopCakes.computeIfAbsent(item, k -> new ArrayList<>()).add(cakes);
                });
        }
        var other = new HashMap<String, List<Map<String, Object>>>();
        for (var d : demands) {
            if (d.quantity() == null || d.quantity().signum() <= 0) continue;
            orders.merge(d.itemId(), d.quantity(), BigDecimal::add);
            var row = new LinkedHashMap<String, Object>();
            row.put("label", d.label());
            row.put("quantity", d.quantity());
            other.computeIfAbsent(d.itemId(), k -> new ArrayList<>()).add(row);
        }
        var onHand = onHand(tenant, warehouse, date);
        var dayEntry = calendar(tenant, date);
        BigDecimal multiplier = dayEntry == null ? BigDecimal.ONE : dec(dayEntry.get("multiplier"));
        var forecastSettings =
                new DailyDemandForecaster.Settings(set.bufferPct(), set.trendCapPct(), set.soldOutUpliftPct());

        var out = new ArrayList<Map<String, Object>>();
        for (var p : products) {
            String item = str(p, "id");
            LocalDate since = first.get(item);
            var history = new ArrayList<Observation>();
            for (LocalDate d : days) {
                if (since == null || d.isBefore(since)) continue;
                history.add(new Observation(
                        d,
                        sales.getOrDefault(item + "|" + d, BigDecimal.ZERO),
                        calendar.getOrDefault(d, BigDecimal.ONE),
                        soldOut.contains(item + "|" + d),
                        heavyWaste.contains(item + "|" + d)));
            }
            boolean stocked = ItemTypes.stocked(p.get("type"));
            var suggestion = DailyDemandForecaster.suggest(
                    history,
                    new DailyDemandForecaster.Day(
                            date,
                            multiplier,
                            orders.getOrDefault(item, BigDecimal.ZERO),
                            stocked ? onHand.getOrDefault(item, BigDecimal.ZERO) : BigDecimal.ZERO,
                            (BigDecimal) p.get("rounding"),
                            ordersNote(shopCakes.getOrDefault(item, List.of()))),
                    forecastSettings);
            var m = new LinkedHashMap<String, Object>();
            m.put("item_id", item);
            m.put("sku", p.get("sku"));
            m.put("name", p.get("name"));
            m.put("uom", p.get("uom"));
            m.put("type", p.get("type"));
            m.put("section", p.get("section"));
            m.put("recipe_source", p.get("recipe_source"));
            m.put("rounding", p.get("rounding"));
            m.put("status", suggestion.status().name());
            m.put("history_days", suggestion.observedDays());
            m.put("trimmed_days", suggestion.trimmedDays());
            m.put("weekday_average", suggestion.weekdayAverage());
            m.put("trend_pct", suggestion.trendPct());
            m.put("day_multiplier", suggestion.dayMultiplier());
            m.put("forecast", suggestion.forecast());
            m.put("buffer_pct", suggestion.bufferPct());
            m.put("orders_quantity", suggestion.orders());
            m.put("other_orders", other.getOrDefault(item, List.of()));
            m.put("on_hand", suggestion.onHand());
            m.put("need", suggestion.need());
            m.put("suggested_quantity", suggestion.suggested());
            m.put("reason", suggestion.reason());
            out.add(m);
        }
        return out;
    }

    /** Which of a line's orders are supplied shops' cakes, short enough for the plan line's stored reason. */
    private static String ordersNote(List<BakeDemand.Demand> shopCakes) {
        if (shopCakes.isEmpty()) return "";
        String named = shopCakes.stream()
                .map(d -> d.label() + " " + plain(d.quantity()))
                .collect(Collectors.joining(", "));
        if (named.length() <= 150) return named;
        var total = shopCakes.stream().map(BakeDemand.Demand::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        return "shop cake orders " + plain(total);
    }

    private static String plain(BigDecimal q) {
        return q.stripTrailingZeros().toPlainString();
    }

    /** The same weekday before today, most recent first, {@code weeks} of them. */
    static List<LocalDate> historyDays(LocalDate date, LocalDate today, int weeks) {
        LocalDate d = date.minusWeeks(1);
        while (!d.isBefore(today)) d = d.minusWeeks(1);
        var out = new ArrayList<LocalDate>();
        for (int i = 0; i < weeks; i++) out.add(d.minusWeeks(i));
        return out;
    }

    /**
     * Base quantities sold per {@code item|date} at the warehouse's registers, plus imported history; cake-order
     * collections left out when {@code walkIn} (their orders are counted separately).
     */
    Map<String, BigDecimal> sales(String tenant, String warehouse, List<LocalDate> days, boolean walkIn) {
        var out = new HashMap<String, BigDecimal>();
        if (days.isEmpty()) return out;
        String pickups = walkIn ? """
                  AND NOT EXISTS (SELECT 1 FROM pos_pickup_orders p WHERE p.tenant_id=x.tenant_id AND p.sale_id=x.id)
                  AND NOT EXISTS (SELECT 1 FROM pos_pickup_collections c WHERE c.tenant_id=x.tenant_id AND c.sale_id=x.id)
                  """ : "";
        for (var r : s.list("""
                SELECT l.item_id,x.business_date AS day,SUM(l.base_quantity) AS q FROM pos_sale_lines l
                JOIN pos_sales x ON x.tenant_id=l.tenant_id AND x.id=l.sale_id
                JOIN pos_registers g ON g.tenant_id=x.tenant_id AND g.id=x.register_id
                WHERE l.tenant_id=? AND l.kind='ITEM' AND x.status='COMPLETED' AND g.warehouse_id=?
                  AND x.business_date=ANY(string_to_array(?,',')::date[])
                """ + pickups + " GROUP BY l.item_id,x.business_date", tenant, warehouse, join(days)))
            out.merge(key(r), dec(r.get("q")), BigDecimal::add);
        // V131: a collected online cake sold its portal cake's linked item (a cake order, so not walk-in history).
        if (!walkIn)
            for (var r : s.list("""
                    SELECT cp.item_id,x.business_date AS day,SUM(l.quantity*COALESCE((cr.selection->>'quantity')::numeric,1)) AS q
                    FROM pos_sale_lines l
                    JOIN pos_sales x ON x.tenant_id=l.tenant_id AND x.id=l.sale_id
                    JOIN pos_registers g ON g.tenant_id=x.tenant_id AND g.id=x.register_id
                    JOIN pos_pickup_collections pc ON pc.tenant_id=x.tenant_id AND pc.sale_id=x.id
                    JOIN cake_portal_requests cr ON cr.tenant_id=pc.tenant_id AND cr.pickup_id=pc.pickup_id
                    JOIN cake_portal_products cp ON cp.tenant_id=cr.tenant_id AND cp.id=cr.product_id
                    WHERE l.tenant_id=? AND l.kind='CHARGE' AND l.charge_code=? AND x.status='COMPLETED' AND g.warehouse_id=?
                      AND cp.item_id IS NOT NULL AND x.business_date=ANY(string_to_array(?,',')::date[])
                    GROUP BY cp.item_id,x.business_date""", tenant, OnlineCakeOrders.CHARGE, warehouse, join(days)))
                out.merge(key(r), dec(r.get("q")), BigDecimal::add);
        for (var r : s.list(
                "SELECT item_id,day,quantity AS q FROM bake_sales_history WHERE tenant_id=? AND day=ANY(string_to_array(?,',')::date[])",
                tenant,
                join(days))) out.merge(key(r), dec(r.get("q")), BigDecimal::add);
        return out;
    }

    /** The first day each product sold (till or imported history): earlier days are not zeros, the product was new. */
    private Map<String, LocalDate> firstSales(String tenant, String warehouse) {
        var out = new HashMap<String, LocalDate>();
        for (var r : s.list("""
                SELECT l.item_id,MIN(x.business_date) AS day FROM pos_sale_lines l
                JOIN pos_sales x ON x.tenant_id=l.tenant_id AND x.id=l.sale_id
                JOIN pos_registers g ON g.tenant_id=x.tenant_id AND g.id=x.register_id
                WHERE l.tenant_id=? AND l.kind='ITEM' AND x.status='COMPLETED' AND g.warehouse_id=?
                GROUP BY l.item_id
                UNION ALL
                SELECT item_id,MIN(day) FROM bake_sales_history WHERE tenant_id=? GROUP BY item_id""", tenant, warehouse, tenant)) {
            LocalDate d = ((java.sql.Date) r.get("day")).toLocalDate();
            out.merge(str(r, "item_id"), d, (x, y) -> x.isBefore(y) ? x : y);
        }
        return out;
    }

    /** {@code item|date} of reviewed plan lines that sold out (demand was higher than the sales show). */
    private java.util.Set<String> soldOut(String tenant, String warehouse, List<LocalDate> days) {
        var out = new java.util.HashSet<String>();
        if (days.isEmpty()) return out;
        for (var r : s.list("""
                SELECT l.item_id,p.plan_date AS day FROM bake_plan_lines l
                JOIN bake_plans p ON p.tenant_id=l.tenant_id AND in_company(p.company_id) AND p.id=l.plan_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND p.warehouse_id=? AND p.status<>'CANCELLED' AND l.sold_out
                  AND p.plan_date=ANY(string_to_array(?,',')::date[])""", tenant, warehouse, join(days))) out.add(key(r));
        return out;
    }

    /**
     * V128: what the leftovers screen (and imported waste books) wasted at the warehouse per {@code item|date}: base
     * quantity and cost.
     */
    Map<String, BigDecimal[]> waste(String tenant, String warehouse, List<LocalDate> days) {
        var out = new HashMap<String, BigDecimal[]>();
        if (days.isEmpty()) return out;
        for (var r : s.list("""
                SELECT l.item_id,w.business_date AS day,SUM(l.quantity) AS q,SUM(l.value) AS v FROM waste_record_lines l
                JOIN waste_records w ON w.tenant_id=l.tenant_id AND in_company(w.company_id) AND w.id=l.record_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.action='WASTE' AND w.warehouse_id=?
                  AND w.business_date=ANY(string_to_array(?,',')::date[])
                GROUP BY l.item_id,w.business_date""", tenant, warehouse, join(days)))
            out.put(key(r), new BigDecimal[] {dec(r.get("q")), dec(r.get("v"))});
        return out;
    }

    /**
     * V128: {@code item|date} whose waste reached the heavy-waste share (waste settings, 15 % by default) of what was
     * made: the plan's baked (else planned) quantity, else what sold plus what was wasted.
     */
    private java.util.Set<String> heavyWaste(
            String tenant, String warehouse, List<LocalDate> days, Map<String, BigDecimal> sales) {
        var waste = waste(tenant, warehouse, days);
        if (waste.isEmpty()) return java.util.Set.of();
        var settings = s.list("SELECT heavy_waste_pct FROM waste_settings WHERE tenant_id=?", tenant);
        BigDecimal pct = settings.isEmpty()
                ? BigDecimal.valueOf(15)
                : dec(settings.getFirst().get("heavy_waste_pct"));
        var made = new HashMap<String, BigDecimal>();
        for (var r : s.list("""
                SELECT l.item_id,p.plan_date AS day,COALESCE(l.baked_quantity,l.planned_quantity) AS q FROM bake_plan_lines l
                JOIN bake_plans p ON p.tenant_id=l.tenant_id AND in_company(p.company_id) AND p.id=l.plan_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND p.warehouse_id=? AND p.status<>'CANCELLED'
                  AND p.plan_date=ANY(string_to_array(?,',')::date[])""", tenant, warehouse, join(days))) made.merge(key(r), dec(r.get("q")), BigDecimal::add);
        var out = new java.util.HashSet<String>();
        waste.forEach((k, w) -> {
            BigDecimal base = made.getOrDefault(k, BigDecimal.ZERO);
            if (base.signum() <= 0)
                base = sales.getOrDefault(k, BigDecimal.ZERO).add(w[0]);
            if (base.signum() > 0 && w[0].multiply(BigDecimal.valueOf(100)).compareTo(pct.multiply(base)) >= 0)
                out.add(k);
        });
        return out;
    }

    /** Open cake orders picked up on {@code date} at the warehouses, per item, in base units. */
    Map<String, BigDecimal> orders(String tenant, List<String> warehouses, LocalDate date) {
        String at = String.join(",", warehouses);
        var out = new HashMap<String, BigDecimal>();
        for (var r :
                s.list("""
                SELECT pl.item_id,pl.unit,i.uom,SUM(pl.booked_quantity-pl.collected_quantity-pl.released_quantity) AS q
                FROM pos_pickup_lines pl
                JOIN pos_pickup_orders p ON p.tenant_id=pl.tenant_id AND p.id=pl.pickup_id
                JOIN items i ON i.tenant_id=pl.tenant_id AND i.id=pl.item_id
                WHERE pl.tenant_id=? AND pl.kind='ITEM' AND p.kind='CAKE' AND p.status='OPEN'
                  AND p.warehouse_id=ANY(string_to_array(?,',')) AND p.pickup_at>=? AND p.pickup_at<?
                GROUP BY pl.item_id,pl.unit,i.uom""", tenant, at, date.atStartOfDay(), date.plusDays(1).atStartOfDay())) {
            BigDecimal q = dec(r.get("q"));
            if (q.signum() <= 0) continue;
            String unit = (String) r.get("unit");
            BigDecimal factor = unit == null || unit.equals(r.get("uom"))
                    ? BigDecimal.ONE
                    : factor(tenant, str(r, "item_id"), unit);
            out.merge(str(r, "item_id"), q.multiply(factor), BigDecimal::add);
        }
        for (var r : s.list(
                """
                SELECT cp.item_id,SUM((pl.booked_quantity-pl.collected_quantity-pl.released_quantity)
                                      *COALESCE((cr.selection->>'quantity')::numeric,1)) AS q
                FROM pos_pickup_lines pl
                JOIN pos_pickup_orders p ON p.tenant_id=pl.tenant_id AND p.id=pl.pickup_id
                JOIN cake_portal_requests cr ON cr.tenant_id=p.tenant_id AND cr.pickup_id=p.id
                JOIN cake_portal_products cp ON cp.tenant_id=cr.tenant_id AND cp.id=cr.product_id
                WHERE pl.tenant_id=? AND pl.kind='CHARGE' AND pl.charge_code=? AND p.kind='CAKE' AND p.status='OPEN'
                  AND p.warehouse_id=ANY(string_to_array(?,',')) AND p.pickup_at>=? AND p.pickup_at<?
                  AND cp.item_id IS NOT NULL
                GROUP BY cp.item_id""",
                tenant,
                OnlineCakeOrders.CHARGE,
                at,
                date.atStartOfDay(),
                date.plusDays(1).atStartOfDay())) {
            BigDecimal q = dec(r.get("q"));
            if (q.signum() > 0) out.merge(str(r, "item_id"), q, BigDecimal::add);
        }
        return out;
    }

    /** Base units in one {@code unit} of the item (the item's own conversion, else the units of the same kind; 1). */
    private BigDecimal factor(String tenant, String item, String unit) {
        var own = s.list(
                "SELECT factor FROM item_unit_conversions WHERE tenant_id=? AND item_id=? AND unit_code=?",
                tenant,
                item,
                unit);
        if (!own.isEmpty()) return dec(own.getFirst().get("factor"));
        var std = s.list("""
                SELECT u.ratio/b.ratio AS f FROM items i
                JOIN units b ON b.tenant_id=i.tenant_id AND b.code=i.uom
                JOIN units u ON u.tenant_id=i.tenant_id AND u.code=? AND u.kind=b.kind
                WHERE i.tenant_id=? AND i.id=? AND u.ratio IS NOT NULL AND b.ratio IS NOT NULL AND b.ratio<>0""", unit, tenant, item);
        return std.isEmpty() ? BigDecimal.ONE : dec(std.getFirst().get("f"));
    }

    /**
     * Stock the till can sell on {@code date}, per item, in the warehouse. A lot without an expiry date of a product
     * with a shelf life on its recipe sells for that many days counting the day it came in ({@link
     * RecipeBook#lastSellableDay}): a 1-day loaf baked today is not tomorrow's stock.
     */
    Map<String, BigDecimal> onHand(String tenant, String warehouse, LocalDate date) {
        var out = new HashMap<String, BigDecimal>();
        for (var r : s.list(
                "SELECT l.item_id,SUM(b.quantity-b.reserved) AS q FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND in_company(l.company_id) AND b.lot_id=l.id"
                        + " LEFT JOIN bake_recipes r ON r.tenant_id=l.tenant_id AND r.item_id=l.item_id AND r.active"
                        + " WHERE l.tenant_id=? AND l.warehouse_id=? AND l.status='RELEASED'"
                        + " AND COALESCE(l.expiry_date,(l.created_at AT TIME ZONE 'Asia/Colombo')::date"
                        + "+CASE WHEN r.shelf_life_days>0 THEN r.shelf_life_days-1 ELSE r.shelf_life_days END,?)>=?"
                        + " AND b.quantity-b.reserved>0 AND "
                        + RecallHolds.free("l")
                        + " GROUP BY l.item_id",
                tenant,
                warehouse,
                date,
                date)) out.put(str(r, "item_id"), dec(r.get("q")));
        return out;
    }

    /**
     * Ingredient needs of {@code quantities} (product → units) exploded to bought ingredients, against the free stock
     * of every warehouse today; pieces are rounded up to whole ones.
     */
    List<Map<String, Object>> ingredients(
            String tenant, Map<String, BigDecimal> quantities, Map<String, IngredientCosts.Cost> costs) {
        var recipes = book.all(tenant);
        var needs = new LinkedHashMap<String, BigDecimal>();
        quantities.forEach((item, q) -> {
            if (q.signum() > 0 && recipes.containsKey(item))
                RecipeBook.explode(recipes, item, q).forEach((k, v) -> needs.merge(k, v, BigDecimal::add));
        });
        if (needs.isEmpty()) return List.of();
        var items = new HashMap<String, Map<String, Object>>();
        for (var r : s.list(
                "SELECT id,sku,name,uom,type FROM items WHERE tenant_id=? AND id=ANY(string_to_array(?,','))",
                tenant,
                String.join(",", needs.keySet()))) items.put(str(r, "id"), r);
        var stock = new HashMap<String, BigDecimal>();
        for (var r : s.list(
                "SELECT l.item_id,SUM(b.quantity-b.reserved) AS q FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND in_company(l.company_id) AND b.lot_id=l.id"
                        + " WHERE l.tenant_id=? AND l.item_id=ANY(string_to_array(?,',')) AND l.status='RELEASED'"
                        + " AND (l.expiry_date IS NULL OR l.expiry_date>=?) AND b.quantity-b.reserved>0 AND "
                        + RecallHolds.free("l")
                        + " GROUP BY l.item_id",
                tenant,
                String.join(",", needs.keySet()),
                Store.today())) stock.put(str(r, "item_id"), dec(r.get("q")));
        var out = new ArrayList<Map<String, Object>>();
        for (var e : needs.entrySet()) {
            var item = items.get(e.getKey());
            if (item == null) continue;
            BigDecimal need = whole(item, e.getValue());
            boolean stocked = ItemTypes.stocked(item.get("type"));
            BigDecimal available = stock.getOrDefault(e.getKey(), BigDecimal.ZERO);
            BigDecimal shortQty = stocked ? need.subtract(available).max(BigDecimal.ZERO) : BigDecimal.ZERO;
            var cost = costs.get(e.getKey());
            var m = new LinkedHashMap<String, Object>();
            m.put("item_id", e.getKey());
            m.put("sku", item.get("sku"));
            m.put("name", item.get("name"));
            m.put("uom", item.get("uom"));
            m.put("type", item.get("type"));
            m.put("stocked", stocked);
            m.put("needed", need.setScale(3, RoundingMode.HALF_UP));
            m.put("available", available.setScale(3, RoundingMode.HALF_UP));
            m.put("short", shortQty.setScale(3, RoundingMode.HALF_UP));
            m.put("unit_cost", cost == null ? null : cost.unitCost());
            m.put(
                    "short_value",
                    cost == null ? null : shortQty.multiply(cost.unitCost()).setScale(2, RoundingMode.HALF_UP));
            out.add(m);
        }
        out.sort((x, y) -> {
            int c = dec(y.get("short")).signum() - dec(x.get("short")).signum();
            return c != 0 ? c : str(x, "name").compareToIgnoreCase(str(y, "name"));
        });
        return out;
    }

    /** Pieces are consumed whole: a recipe's 3.75 eggs uses 4. */
    static BigDecimal whole(Map<String, Object> item, BigDecimal quantity) {
        return "pcs".equals(item.get("uom"))
                ? quantity.setScale(0, RoundingMode.CEILING)
                : quantity.setScale(6, RoundingMode.HALF_UP);
    }

    /**
     * After the day: per product of the plan, what sold that day at the warehouse (every till sale, cake orders
     * included) and what was left of what was made (baked, else planned), valued at the bake's cost when it was recorded
     * here, else at today's recipe cost. Sold out: nothing left, sales reached what was made and (V128) nothing was
     * wasted (day-old units sold at a markdown count as sales of the day, so sales alone can overstate a sell-out).
     */
    Map<String, Map<String, Object>> outcome(String tenant, Map<String, Object> plan, List<Map<String, Object>> lines) {
        LocalDate date = ((java.sql.Date) plan.get("plan_date")).toLocalDate();
        var sold = sales(tenant, str(plan, "warehouse_id"), List.of(date), false);
        var waste = waste(tenant, str(plan, "warehouse_id"), List.of(date));
        var out = new HashMap<String, Map<String, Object>>();
        Map<String, BigDecimal> recipeCosts = null;
        for (var l : lines) {
            String item = str(l, "item_id");
            BigDecimal soldQty = sold.getOrDefault(item + "|" + date, BigDecimal.ZERO);
            BigDecimal made =
                    l.get("baked_quantity") != null ? dec(l.get("baked_quantity")) : dec(l.get("planned_quantity"));
            BigDecimal left = made.subtract(soldQty).max(BigDecimal.ZERO);
            BigDecimal unitCost;
            if (made.signum() > 0 && l.get("bake_value") != null && l.get("baked_quantity") != null)
                unitCost = dec(l.get("bake_value")).divide(made, 6, RoundingMode.HALF_UP);
            else {
                // Not recorded here (made by a production order, or baked outside the plan): today's recipe cost.
                if (recipeCosts == null) recipeCosts = engine.unitCosts(tenant);
                unitCost = recipeCosts.getOrDefault(item, BigDecimal.ZERO);
            }
            var m = new LinkedHashMap<String, Object>();
            m.put("sold_quantity", soldQty);
            m.put("leftover_quantity", left);
            m.put("leftover_cost", left.multiply(unitCost).setScale(2, RoundingMode.HALF_UP));
            m.put("sold_out", made.signum() > 0 && left.signum() == 0 && !waste.containsKey(item + "|" + date));
            out.put(item, m);
        }
        return out;
    }

    /**
     * A plan with its lines; a past plan's lines carry what sold and what was left (stored once reviewed, live before
     * that) and the plan its accuracy: 100 − Σ|made − sold| / Σ made, in %, for plans whose day has passed.
     */
    Map<String, Object> plan(String tenant, String planId) {
        var plan = s.one("""
                SELECT p.*,w.name AS warehouse_name,cu.name AS confirmed_by_name,bu.name AS baked_by_name FROM bake_plans p
                JOIN warehouses w ON w.tenant_id=p.tenant_id AND w.id=p.warehouse_id
                LEFT JOIN users cu ON cu.id=p.confirmed_by LEFT JOIN users bu ON bu.id=p.baked_by
                WHERE p.tenant_id=? AND in_company(p.company_id) AND p.id=?""", tenant, planId);
        var lines = s.list("""
                SELECT l.*,i.sku,i.name,i.uom,i.type,lt.number AS output_lot,mo.number AS production_order
                FROM bake_plan_lines l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                LEFT JOIN lots lt ON lt.tenant_id=l.tenant_id AND in_company(lt.company_id) AND lt.id=l.output_lot_id
                LEFT JOIN manufacturing_orders mo ON mo.tenant_id=l.tenant_id AND in_company(mo.company_id) AND mo.id=l.production_order_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.plan_id=? ORDER BY l.section,i.name,l.line_no""", tenant, planId);
        LocalDate date = ((java.sql.Date) plan.get("plan_date")).toLocalDate();
        boolean past = date.isBefore(Store.today()) && !"CANCELLED".equals(plan.get("status"));
        if (past && plan.get("reviewed_at") == null) {
            var outcome = outcome(tenant, plan, lines);
            for (var l : lines) l.putAll(outcome.get(str(l, "item_id")));
        }
        if (past) {
            var waste = waste(tenant, str(plan, "warehouse_id"), List.of(date));
            for (var l : lines) {
                var w = waste.get(str(l, "item_id") + "|" + date);
                l.put("waste_quantity", w == null ? BigDecimal.ZERO : w[0]);
                l.put("waste_cost", (w == null ? BigDecimal.ZERO : w[1]).setScale(2, RoundingMode.HALF_UP));
            }
        }
        var out = new LinkedHashMap<String, Object>(plan);
        out.put("lines", lines);
        out.put("past", past);
        if (past) out.putAll(accuracy(lines));
        return out;
    }

    /** Totals and accuracy of reviewed (or live) lines. */
    static Map<String, Object> accuracy(List<Map<String, Object>> lines) {
        BigDecimal made = BigDecimal.ZERO;
        BigDecimal sold = BigDecimal.ZERO;
        BigDecimal left = BigDecimal.ZERO;
        BigDecimal leftCost = BigDecimal.ZERO;
        BigDecimal miss = BigDecimal.ZERO;
        BigDecimal waste = BigDecimal.ZERO;
        BigDecimal wasteCost = BigDecimal.ZERO;
        int soldOut = 0;
        for (var l : lines) {
            BigDecimal m =
                    l.get("baked_quantity") != null ? dec(l.get("baked_quantity")) : dec(l.get("planned_quantity"));
            BigDecimal q = l.get("sold_quantity") == null ? BigDecimal.ZERO : dec(l.get("sold_quantity"));
            made = made.add(m);
            sold = sold.add(q);
            left = left.add(l.get("leftover_quantity") == null ? BigDecimal.ZERO : dec(l.get("leftover_quantity")));
            leftCost = leftCost.add(l.get("leftover_cost") == null ? BigDecimal.ZERO : dec(l.get("leftover_cost")));
            miss = miss.add(m.subtract(q).abs());
            if (l.get("waste_quantity") != null) waste = waste.add(dec(l.get("waste_quantity")));
            if (l.get("waste_cost") != null) wasteCost = wasteCost.add(dec(l.get("waste_cost")));
            if (Boolean.TRUE.equals(l.get("sold_out"))) soldOut++;
        }
        var m = new LinkedHashMap<String, Object>();
        m.put("made_total", made);
        m.put("sold_total", sold);
        m.put("leftover_total", left);
        m.put("leftover_cost_total", leftCost.setScale(2, RoundingMode.HALF_UP));
        m.put("sold_out_count", soldOut);
        m.put("waste_total", waste);
        m.put("waste_cost_total", wasteCost.setScale(2, RoundingMode.HALF_UP));
        m.put(
                "waste_pct",
                made.signum() == 0
                        ? null
                        : waste.multiply(BigDecimal.valueOf(100)).divide(made, 1, RoundingMode.HALF_UP));
        m.put(
                "accuracy_pct",
                made.signum() == 0
                        ? null
                        : BigDecimal.valueOf(100)
                                .subtract(miss.multiply(BigDecimal.valueOf(100)).divide(made, 1, RoundingMode.HALF_UP))
                                .max(BigDecimal.ZERO));
        return m;
    }

    private static String key(Map<String, Object> r) {
        return str(r, "item_id") + "|" + ((java.sql.Date) r.get("day")).toLocalDate();
    }

    private static String join(List<LocalDate> days) {
        return days.stream().map(LocalDate::toString).collect(Collectors.joining(","));
    }
}
