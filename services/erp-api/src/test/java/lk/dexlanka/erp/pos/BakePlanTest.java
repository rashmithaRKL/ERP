package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.bakery.BakeryCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * V125 bake plan and recipe margins through the API, on the POS fixture (a till, VAT-inclusive prices, cake orders):
 * the forecast's inputs (till sales and imported history, cake orders, sellable stock, the calendar), confirming and
 * revising a plan, recording the bake (balanced stock and ledgers), shortages, production orders and purchase drafts,
 * plan against sold, margins with alerts (multi-level, deduplicated, resolved, category targets), the what-if, roles
 * and other workspaces.
 */
class BakePlanTest extends PosTestSupport {
    private static final String PLAN = "/api/bakery/plan";
    private static final String PLANS = "/api/bakery/plans";
    private static final String RECIPES = "/api/bakery/recipes";
    private static final String PRICES = "/api/bakery/ingredient-prices";
    private static final String MARGINS = "/api/bakery/margins";

    Actor planner;
    String flour;
    String egg;
    String butter;
    String sponge;
    String cake;
    String bun;

    /**
     * Flour 240/kg, eggs 55, butter 2,600/kg. A vanilla sponge sub-recipe (per kg: 0.3 kg flour, 5 eggs, 0.2 kg butter
     * = Rs. 867) under a cake sold at Rs. 5,000 (4 a batch: 2.8 kg sponge, 0.4 kg butter, Rs. 600 labour and overhead
     * = Rs. 1,016.90 each); fish buns at Rs. 120 (40 a batch: 2 kg flour, 2 eggs, Rs. 400 = Rs. 24.75 each, trays of 10).
     */
    @BeforeEach
    void bakery() throws Exception {
        planner = createUser(t.id(), "PLANNER");
        flour = item("RM-FLOUR", "Wheat flour", "RAW_MATERIAL", "kg", "240");
        egg = item("RM-EGG", "Eggs", "RAW_MATERIAL", "pcs", "55");
        butter = item("RM-BUTTER", "Butter", "RAW_MATERIAL", "kg", "2600");
        sponge = item("SF-SPONGE", "Vanilla sponge", "SEMI_FINISHED", "kg", "0");
        cake = item("CK-VAN", "Vanilla cake 1 kg", "FINISHED_GOOD", "pcs", "900");
        bun = item("PS-BUN", "Fish bun", "FINISHED_GOOD", "pcs", "20");
        price(cake, "pcs", "5000.00");
        price(bun, "pcs", "120.00");
        openingStock(admin, flour, t.rawWarehouse(), "20", "240");
        openingStock(admin, egg, t.rawWarehouse(), "100", "55");
        openingStock(admin, butter, t.rawWarehouse(), "5", "2600");
        recipe(sponge, "1", null, "0", "0", null, "", false, "flour 0.3", "egg 5", "butter 0.2");
        recipe(cake, "4", "1", "400", "200", 3, "Cakes", true, "sponge 2.8", "butter 0.4");
        recipe(bun, "40", "10", "300", "100", 1, "Short eats", true, "flour 2", "egg 2");
    }

    // ------------------------------------------------------------------ the forecast's inputs

    @Test
    void suggestionsWeighTheWeekdayHistoryCakeOrdersAndOnlySellableStock() throws Exception {
        LocalDate today = Store.today();
        LocalDate day = today.plusDays(7);
        // Six same weekdays imported from the old till; the latest also had a till sale of 6 (44 in all).
        var history = new ArrayList<BakeryCommands.HistoryLine>();
        String[] imported = {"38", "40", "38", "36", "34", "120"};
        for (int i = 0; i < imported.length; i++)
            history.add(new BakeryCommands.HistoryLine(
                    bun, today.minusDays(7L * (i + 1)).toString(), bd(imported[i])));
        ok(planner, "/api/bakery/sales-history", new BakeryCommands.HistoryImport(history));
        sellOn(today.minusDays(7), "6");
        // Sellable on the day: 6 expiring that day; not the 5 expiring the day before, nor the 9 in quarantine, nor
        // today's 7 without an expiry date (the buns keep one day).
        lot(bun, "6", "20", day);
        lot(bun, "5", "20", day.minusDays(1));
        String held = lot(bun, "9", "20", null);
        update("UPDATE lots SET status='QUARANTINE' WHERE tenant_id=? AND id=?", t.id(), held);
        lot(bun, "7", "20", null);
        // A cake order of 4 buns collected that day.
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Office','CUSTOMER')", customer, t.id());
        var order = cart(customer, line(bun, "4"));
        ok(
                cashier,
                "/api/pos/pickups",
                new PosCommands.BookPickup(
                        session, "CAKE", day + "T10:00", "Office tea", bd("50"), quote(cashier, order), order));

        var plan = get(manager, PLAN + "?date=" + day);
        assertThat(plan).containsEntry("date", day.toString()).containsEntry("warehouse_id", t.finishedWarehouse());
        assertThat(plan.get("plan")).isNull();
        var line = byItem(list(plan, "suggestions"), bun);
        assertThat(line)
                .containsEntry("status", "AVAILABLE")
                .containsEntry("history_days", 6)
                .containsEntry("trimmed_days", 1);
        assertThat(dec(line.get("weekday_average"))).isEqualByComparingTo("38.40");
        assertThat(dec(line.get("trend_pct"))).isEqualByComparingTo("4.2");
        assertThat(dec(line.get("orders_quantity"))).isEqualByComparingTo("4");
        assertThat(dec(line.get("on_hand"))).isEqualByComparingTo("6");
        // 40.01 × 1.1 + 4 − 6 = 42.01, in trays of 10.
        assertThat(dec(line.get("suggested_quantity"))).isEqualByComparingTo("50");
        assertThat(str(line, "reason"))
                .startsWith("Avg " + day.getDayOfWeek().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " 38")
                .contains("1 unusual day left out", "trend +4.2%", "orders 4", "on hand 6")
                .endsWith("→ bake 50");
        assertThat(byItem(list(plan, "suggestions"), cake)).containsEntry("status", "NO_HISTORY");
        // The sub-recipe is costed, not planned.
        assertThat(list(plan, "suggestions")).extracting(l -> l.get("item_id")).doesNotContain(sponge);
        // 50 buns: 2.5 kg flour; 2.5 eggs are 3 whole ones.
        var needs = list(plan, "ingredients");
        assertThat(dec(byItem(needs, flour).get("needed"))).isEqualByComparingTo("2.5");
        assertThat(dec(byItem(needs, egg).get("needed"))).isEqualByComparingTo("3");
        assertThat(dec(byItem(needs, flour).get("short"))).isZero();

        // Tomorrow all three released lots are still good: 6 + 5 + 7.
        assertThat(dec(byItem(list(get(manager, PLAN), "suggestions"), bun).get("on_hand")))
                .isEqualByComparingTo("18");

        // A Poya day on the calendar lifts the day's forecast.
        putJson(
                        manager,
                        "/api/bakery/calendar",
                        new BakeryCommands.CalendarDay(day.toString(), "POYA", "Poya", bd("1.5")))
                .andExpect(status().isOk());
        var poya = byItem(list(get(manager, PLAN + "?date=" + day), "suggestions"), bun);
        assertThat(dec(poya.get("day_multiplier"))).isEqualByComparingTo("1.5");
        assertThat(str(poya, "reason")).contains("day ×1.5");
    }

    // ------------------------------------------------------------------ confirm and bake

    @Test
    void aConfirmedPlanIsRevisedWithItsVersionAndTheBakePostsBalancedStockAndLedgers() throws Exception {
        String day = Store.today().plusDays(1).toString();
        var first = ok(manager, PLANS, confirm(day, null, cake, "4", bun, "20"));
        String plan = str(first, "id");
        assertThat(first).containsEntry("status", "CONFIRMED").containsEntry("version", 1);
        assertThat(list(first, "lines")).hasSize(2);
        // A plan exists for the day: a new one is refused, so is a stale version, so are part pieces.
        post(manager, PLANS, confirm(day, null, cake, "3", bun, "20")).andExpect(status().isConflict());
        var revised = ok(manager, PLANS, confirm(day, 1, cake, "2", bun, "20"));
        assertThat(revised).containsEntry("id", plan).containsEntry("version", 2);
        post(manager, PLANS, confirm(day, 1, cake, "1", bun, "20")).andExpect(status().isConflict());
        post(manager, PLANS, confirm(day, 2, cake, "1.5", bun, "20")).andExpect(status().isConflict());

        BigDecimal fg = balance("FG_INVENTORY");
        BigDecimal raw = balance("RAW_INVENTORY");
        String key = id();
        var bake = new BakeryCommands.RecordBake(
                List.of(new BakeryCommands.PlanLine(cake, bd("2")), new BakeryCommands.PlanLine(bun, bd("20"))));
        var baked =
                json(command(manager, PLANS + "/" + plan + "/bake", bake, key).andExpect(status().isOk()));
        assertThat(baked).containsEntry("status", "BAKED").containsEntry("bake_kind", "RECORDED");
        // 2 cakes: 1.4 kg sponge (0.42 kg flour, 7 eggs, 0.28 kg butter) and 0.2 kg butter; 20 buns: 1 kg flour, 1 egg.
        // Flour 1.42 × 240 + eggs 8 × 55 + butter 0.48 × 2,600 = 340.80 + 440 + 1,248.
        assertThat(dec(baked.get("bake_value"))).isEqualByComparingTo("2028.80");
        assertThat(decimal(
                        "SELECT SUM(value_delta) FROM stock_ledger WHERE tenant_id=? AND reason='BAKE_CONSUMPTION'",
                        t.id()))
                .isEqualByComparingTo("-2028.80");
        assertThat(decimal(
                        "SELECT SUM(value_delta) FROM stock_ledger WHERE tenant_id=? AND reason='BAKE_OUTPUT'", t.id()))
                .isEqualByComparingTo("2028.80");
        var lots = rows(
                "SELECT item_id,status,unit_cost,expiry_date::text AS expiry,warehouse_id FROM lots WHERE tenant_id=? AND source_type='BAKE'",
                t.id());
        assertThat(lots)
                .hasSize(2)
                .allSatisfy(l -> assertThat(l)
                        .containsEntry("status", "RELEASED")
                        .containsEntry("warehouse_id", t.finishedWarehouse()));
        var cakeLot = byItem(lots, cake);
        // (0.42 × 240 + 7 × 55 + 0.48 × 2,600) / 2
        assertThat(dec(cakeLot.get("unit_cost"))).isEqualByComparingTo("866.90");
        assertThat(cakeLot)
                .containsEntry("expiry", LocalDate.parse(day).plusDays(3).toString());
        // Dr finished goods, Cr raw materials; every journal balances.
        assertThat(balance("FG_INVENTORY").subtract(fg)).isEqualByComparingTo("2028.80");
        assertThat(balance("RAW_INVENTORY").subtract(raw)).isEqualByComparingTo("-2028.80");
        trialBalanceBalances();
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action='BAKE_RECORDED' AND entity_id=?",
                        t.id(),
                        plan))
                .isEqualTo(1);

        // A replay returns the stored result and posts nothing; a second bake, a cancel or a revision is refused.
        long ledger = count("SELECT count(*) FROM stock_ledger WHERE tenant_id=?", t.id());
        command(manager, PLANS + "/" + plan + "/bake", bake, key).andExpect(status().isOk());
        assertThat(count("SELECT count(*) FROM stock_ledger WHERE tenant_id=?", t.id()))
                .isEqualTo(ledger);
        post(manager, PLANS + "/" + plan + "/bake", bake).andExpect(status().isConflict());
        post(manager, PLANS + "/" + plan + "/cancel", null).andExpect(status().isConflict());
        post(manager, PLANS, confirm(day, 3, cake, "1", bun, "10")).andExpect(status().isConflict());
    }

    @Test
    void shortIngredientsAreShownAndRefuseTheBakeNamingEachOne() throws Exception {
        String day = Store.today().plusDays(2).toString();
        String plan = str(ok(manager, PLANS, confirm(day, null, cake, "0", bun, "2000")), "id");
        var needs = list(get(manager, PLAN + "?date=" + day), "ingredients");
        // 2,000 buns: 100 kg flour against 20.
        assertThat(dec(byItem(needs, flour).get("needed"))).isEqualByComparingTo("100");
        assertThat(dec(byItem(needs, flour).get("short"))).isEqualByComparingTo("80");
        assertThat(dec(byItem(needs, flour).get("short_value"))).isEqualByComparingTo("19200");
        assertThat(dec(byItem(needs, egg).get("short"))).isZero();
        assertThat(needs.getFirst()).containsEntry("item_id", flour);
        // While editing: 40 buns and 4 cakes need 2 + 4 × 0.7 × 0.3 kg flour.
        var editing = get(manager, PLAN + "/needs?item=" + bun + "&quantity=40&item=" + cake + "&quantity=4");
        assertThat(dec(byItem(list(editing, "ingredients"), flour).get("needed")))
                .isEqualByComparingTo("2.84");

        String refused = post(
                        manager,
                        PLANS + "/" + plan + "/bake",
                        new BakeryCommands.RecordBake(List.of(new BakeryCommands.PlanLine(bun, bd("2000")))))
                .andExpect(status().isConflict())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(refused).contains("Not enough stock to record this bake: Wheat flour short 80 kg");
        assertThat(count("SELECT count(*) FROM stock_ledger WHERE tenant_id=? AND reason LIKE 'BAKE%'", t.id()))
                .isZero();
        // Baking what the stock allows is fine.
        ok(
                manager,
                PLANS + "/" + plan + "/bake",
                new BakeryCommands.RecordBake(List.of(new BakeryCommands.PlanLine(bun, bd("400")))));
        assertThat(decimal(
                        "SELECT COALESCE(SUM(b.quantity),0) FROM stock_balances b JOIN lots l ON l.tenant_id=b.tenant_id AND l.id=b.lot_id WHERE b.tenant_id=? AND l.item_id=?",
                        t.id(),
                        flour))
                .isZero();
        trialBalanceBalances();
    }

    @Test
    void manufacturingWorkspacesOrderBomProductsAndProcurementDraftsTheShortages() throws Exception {
        String roll = item("BR-ROLL", "Dinner roll", "FINISHED_GOOD", "pcs", "30");
        String machine = id();
        update(
                "INSERT INTO machines(id,tenant_id,factory_id,code,name,kind,status,hourly_rate) VALUES(?,?,?,'OVEN-1','Deck oven','Oven','IDLE',10)",
                machine,
                t.id(),
                t.plant());
        String bom = id();
        update(
                "INSERT INTO boms(id,tenant_id,product_id,revision,status,output_qty) VALUES(?,?,?,'R1','DRAFT',10)",
                bom,
                t.id(),
                roll);
        update(
                "INSERT INTO bom_lines(id,tenant_id,bom_id,item_id,quantity) VALUES(?,?,?,?,0.5)",
                id(),
                t.id(),
                bom,
                flour);
        update("UPDATE boms SET status='APPROVED' WHERE tenant_id=? AND id=?", t.id(), bom);

        assertThat(byItem(list(get(planner, RECIPES), "recipes"), roll)).containsEntry("source", "BOM");
        String day = Store.today().plusDays(3).toString();
        String plan = str(ok(planner, PLANS, confirm(day, null, cake, "0", bun, "2000", roll, "30")), "id");

        // SALES plans and bakes; production and purchasing are the planner's.
        post(manager, PLANS + "/" + plan + "/production-orders", new BakeryCommands.ProductionOrders(machine))
                .andExpect(status().isForbidden());
        post(manager, PLANS + "/" + plan + "/purchase-draft", null).andExpect(status().isForbidden());
        var ordered =
                ok(planner, PLANS + "/" + plan + "/production-orders", new BakeryCommands.ProductionOrders(machine));
        var rollLine = byItem(list(ordered, "lines"), roll);
        assertThat(rollLine.get("production_order")).isNotNull();
        var mo = row(
                "SELECT quantity,status,due_date::text AS due FROM manufacturing_orders WHERE tenant_id=? AND id=?",
                t.id(),
                rollLine.get("production_order_id"));
        assertThat(mo).containsEntry("status", "DRAFT").containsEntry("due", day);
        assertThat(dec(mo.get("quantity"))).isEqualByComparingTo("30");
        // The own-recipe buns still wait for their bake.
        assertThat(ordered).containsEntry("status", "CONFIRMED");

        var drafted = ok(planner, PLANS + "/" + plan + "/purchase-draft", null);
        @SuppressWarnings("unchecked")
        var po = (Map<String, Object>) drafted.get("purchase_order");
        var poLines = rows(
                "SELECT item_id,quantity FROM purchase_order_lines WHERE tenant_id=? AND purchase_order_id=?",
                t.id(),
                po.get("id"));
        // 2,000 buns need 100 kg flour against 20 (the rolls are on their production order); the eggs are covered.
        assertThat(poLines).hasSize(1);
        assertThat(poLines.getFirst()).containsEntry("item_id", flour);
        assertThat(dec(poLines.getFirst().get("quantity"))).isEqualByComparingTo("80");
        assertThat(row("SELECT status FROM purchase_orders WHERE tenant_id=? AND id=?", t.id(), po.get("id")))
                .containsEntry("status", "DRAFT");
    }

    @Test
    void afterTheDayThePlanShowsWhatSoldWhatWasLeftAndSellOutsLiftTheNextForecast() throws Exception {
        LocalDate yesterday = Store.today().minusDays(1);
        String plan = str(ok(manager, PLANS, confirm(yesterday.toString(), null, cake, "2", bun, "20")), "id");
        sellOn(yesterday, "20");

        var results = get(manager, "/api/bakery/results");
        var past = list(results, "plans").getFirst();
        assertThat(past).containsEntry("id", plan).containsEntry("past", true);
        var bunLine = byItem(list(past, "lines"), bun);
        assertThat(dec(bunLine.get("sold_quantity"))).isEqualByComparingTo("20");
        assertThat(dec(bunLine.get("leftover_quantity"))).isZero();
        assertThat(bunLine).containsEntry("sold_out", true);
        var cakeLine = byItem(list(past, "lines"), cake);
        // No bake recorded here: the two unsold cakes at today's recipe cost.
        assertThat(dec(cakeLine.get("leftover_cost"))).isEqualByComparingTo("2033.80");
        // 100 − (|20 − 20| + |2 − 0|) / 22
        assertThat(dec(past.get("accuracy_pct"))).isEqualByComparingTo("90.9");
        assertThat(dec(results.get("leftover_cost"))).isEqualByComparingTo("2033.80");

        // The next plan stores the outcome; the same weekday next week reads the sell-out as 10 % more demand.
        LocalDate next = yesterday.plusDays(7);
        ok(manager, PLANS, confirm(next.toString(), null, cake, "0", bun, "30"));
        assertThat(row("SELECT reviewed_at FROM bake_plans WHERE id=?", plan).get("reviewed_at"))
                .isNotNull();
        assertThat(row("SELECT sold_out FROM bake_plan_lines WHERE plan_id=? AND item_id=?", plan, bun))
                .containsEntry("sold_out", true);
        var lifted = byItem(list(get(manager, PLAN + "?date=" + next), "suggestions"), bun);
        assertThat(dec(lifted.get("weekday_average"))).isEqualByComparingTo("22");
    }

    // ------------------------------------------------------------------ margins

    @Test
    void anIngredientPriceMovesEveryProductAboveItAndAlertsOncePerProductUntilItRecovers() throws Exception {
        var margins = get(finance, MARGINS);
        assertThat(margins).containsEntry("method", "LATEST");
        var cakeMargin = byItem(list(margins, "products"), cake);
        // 0.7 kg sponge × 867 + 0.1 kg butter × 2,600 + 600 / 4
        assertThat(dec(cakeMargin.get("unit_cost"))).isEqualByComparingTo("1016.90");
        assertThat(dec(cakeMargin.get("gross_price"))).isEqualByComparingTo("5000");
        // Net of 18 % VAT.
        assertThat(dec(cakeMargin.get("price"))).isEqualByComparingTo("4237.29");
        assertThat(dec(cakeMargin.get("margin_pct"))).isEqualByComparingTo("76.0");
        assertThat(cakeMargin).containsEntry("below_threshold", false);
        assertThat(list(margins, "alerts")).isEmpty();

        // Eggs at Rs. 1,000: through the sponge, the cake costs more than it sells for.
        var priced = ok(finance, PRICES, new BakeryCommands.IngredientPrice(egg, bd("1000"), null, "Shortage"));
        assertThat(priced.get("margins").toString()).contains("raised=1");
        var alert = row("SELECT * FROM margin_alerts WHERE tenant_id=? AND status='OPEN'", t.id());
        assertThat(alert).containsEntry("item_id", cake);
        assertThat(dec(alert.get("margin_pct")).signum()).isNegative();
        assertThat(str(alert, "cause")).contains("Eggs Rs. 1000/pcs");
        assertThat(count(
                        "SELECT count(*) FROM outbox_events WHERE tenant_id=? AND event_type='MARGIN_ALERT_RAISED'",
                        t.id()))
                .isEqualTo(1);
        // The buns use eggs directly: (480 + 2,000) / 40 + 10 = 72, still above 25 %.
        assertThat(byItem(list(get(finance, MARGINS), "products"), bun)).containsEntry("below_threshold", false);

        // A further rise updates the one open alert.
        ok(finance, PRICES, new BakeryCommands.IngredientPrice(egg, bd("1050"), null, null));
        assertThat(count("SELECT count(*) FROM margin_alerts WHERE tenant_id=? AND status='OPEN'", t.id()))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action='MARGIN_ALERT_RAISED'", t.id()))
                .isEqualTo(1);
        // Back down: resolved.
        ok(finance, PRICES, new BakeryCommands.IngredientPrice(egg, bd("50"), null, null));
        assertThat(count("SELECT count(*) FROM margin_alerts WHERE tenant_id=? AND status='OPEN'", t.id()))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action='MARGIN_ALERT_RESOLVED'",
                        t.id()))
                .isEqualTo(1);
        // The cost history (the sparkline): first costing, the rise, the further rise, the fall.
        assertThat(list(byItem(list(get(finance, MARGINS), "products"), cake), "history"))
                .hasSize(4);

        // A category target above the buns' margin alerts them; removing the target resolves it.
        String shortEats = id();
        update("INSERT INTO item_categories(id,tenant_id,name) VALUES(?,?,'Short eats')", shortEats, t.id());
        update("UPDATE items SET category_id=? WHERE tenant_id=? AND id=?", shortEats, t.id(), bun);
        putJson(finance, "/api/bakery/margin-thresholds", new BakeryCommands.CategoryThreshold(shortEats, bd("80")))
                .andExpect(status().isOk());
        var bunAlert =
                row("SELECT item_id,threshold_pct FROM margin_alerts WHERE tenant_id=? AND status='OPEN'", t.id());
        assertThat(bunAlert).containsEntry("item_id", bun);
        assertThat(dec(bunAlert.get("threshold_pct"))).isEqualByComparingTo("80");
        putJson(finance, "/api/bakery/margin-thresholds", new BakeryCommands.CategoryThreshold(shortEats, null))
                .andExpect(status().isOk());
        assertThat(count("SELECT count(*) FROM margin_alerts WHERE tenant_id=? AND status='OPEN'", t.id()))
                .isZero();
    }

    @Test
    void theWhatIfPricesEveryAffectedProductForTheTargetMarginAndWritesNothing() throws Exception {
        long snapshots = count("SELECT count(*) FROM recipe_cost_snapshots WHERE tenant_id=?", t.id());
        var whatIf = get(manager, MARGINS + "/what-if?item=" + flour + "&cost=480&target=50");
        var products = list(whatIf, "products");
        assertThat(products).extracting(p -> p.get("item_id")).containsExactlyInAnyOrder(sponge, cake, bun);
        var cakeRow = byItem(products, cake);
        // The sponge's flour costs 0.3 × 240 more a kg: the cake 0.7 × 72 more.
        assertThat(dec(cakeRow.get("new_unit_cost"))).isEqualByComparingTo("1067.30");
        // 1,067.30 at 50 % is 2,134.60 net, 2,518.83 with VAT: up to the next Rs. 10.
        assertThat(dec(cakeRow.get("suggested_price"))).isEqualByComparingTo("2520");
        var bunRow = byItem(products, bun);
        // (2 × 480 + 2 × 55) / 40 + 10 = 36.75; 73.50 net, 86.73 with VAT: up to the next Rs. 5.
        assertThat(dec(bunRow.get("new_unit_cost"))).isEqualByComparingTo("36.75");
        assertThat(dec(bunRow.get("suggested_price"))).isEqualByComparingTo("90");
        assertThat(bunRow).containsEntry("below_target", false);
        assertThat(count("SELECT count(*) FROM recipe_cost_snapshots WHERE tenant_id=?", t.id()))
                .isEqualTo(snapshots);
        query(manager, MARGINS + "/what-if?item=" + flour + "&cost=480&item=" + egg)
                .andExpect(status().isConflict());
        query(manager, MARGINS + "/what-if?item=" + flour + "&cost=480&target=99")
                .andExpect(status().isConflict());
    }

    // ------------------------------------------------------------------ roles and workspaces

    @Test
    void rolesAndOtherWorkspacesAreKeptOut() throws Exception {
        String day = Store.today().plusDays(1).toString();
        String plan = str(ok(manager, PLANS, confirm(day, null, cake, "1", bun, "10")), "id");
        Actor warehouse = createUser(t.id(), "WAREHOUSE");
        query(warehouse, PLAN).andExpect(status().isForbidden());
        query(cashier, PLAN).andExpect(status().isForbidden());
        query(cashier, MARGINS).andExpect(status().isForbidden());
        query(finance, PLAN).andExpect(status().isForbidden());
        query(finance, MARGINS).andExpect(status().isOk());
        query(finance, RECIPES).andExpect(status().isOk());
        post(finance, PLANS, confirm(day, 1, cake, "1", bun, "10")).andExpect(status().isForbidden());
        putJson(manager, RECIPES, recipeCommand(bun, "40", null, "0", "0", null, "", true, "flour 1"))
                .andExpect(status().isForbidden());
        post(manager, PRICES, new BakeryCommands.IngredientPrice(flour, bd("1"), null, null))
                .andExpect(status().isForbidden());

        // Another workspace sees none of it.
        var other = createTenant("Other bakery");
        Actor stranger = createUser(other.id(), "ADMIN");
        var theirs = get(stranger, PLAN + "?date=" + day);
        assertThat(theirs.get("plan")).isNull();
        assertThat(list(theirs, "suggestions")).isEmpty();
        post(stranger, PLANS + "/" + plan + "/cancel", null).andExpect(status().isNotFound());
        post(
                        stranger,
                        PLANS + "/" + plan + "/bake",
                        new BakeryCommands.RecordBake(List.of(new BakeryCommands.PlanLine(cake, bd("1")))))
                .andExpect(status().isNotFound());
        assertThat(list(get(stranger, MARGINS), "products")).isEmpty();

        // A recipe cannot use itself, even through a product made from it.
        putJson(planner, RECIPES, recipeCommand(sponge, "1", null, "0", "0", null, "", false, "cake 1"))
                .andExpect(status().isConflict());
        // The plan belongs to the workspace's primary company; cancelling it frees the day.
        assertThat(row("SELECT company_id FROM bake_plans WHERE id=?", plan)).containsEntry("company_id", t.id());
        ok(manager, PLANS + "/" + plan + "/cancel", null);
        assertThat(row("SELECT status FROM bake_plans WHERE id=?", plan)).containsEntry("status", "CANCELLED");
        ok(manager, PLANS, confirm(day, null, cake, "1", bun, "10"));
    }

    // ------------------------------------------------------------------ helpers

    /** {@code quantity} buns sold at the till, the sale moved to {@code day}. */
    private void sellOn(LocalDate day, String quantity) throws Exception {
        lot(bun, quantity, "20", null);
        String sale =
                str(sale(sell(cart(null, line(bun, quantity)), total -> List.of(cash(total.toPlainString())))), "id");
        withTriggersOff(
                db -> db.update("UPDATE pos_sales SET business_date=? WHERE tenant_id=? AND id=?", day, t.id(), sale));
    }

    private void recipe(
            String product,
            String batch,
            String roundTo,
            String labour,
            String overhead,
            Integer shelfLife,
            String section,
            boolean planned,
            String... lines)
            throws Exception {
        putJson(
                        planner,
                        RECIPES,
                        recipeCommand(product, batch, roundTo, labour, overhead, shelfLife, section, planned, lines))
                .andExpect(status().isOk());
    }

    /** Lines as {@code "flour 0.3"}; the recipe's current version when it has one. */
    private BakeryCommands.Recipe recipeCommand(
            String product,
            String batch,
            String roundTo,
            String labour,
            String overhead,
            Integer shelfLife,
            String section,
            boolean planned,
            String... lines) {
        var names = new HashMap<String, String>();
        names.put("flour", flour);
        names.put("egg", egg);
        names.put("butter", butter);
        names.put("sponge", sponge);
        names.put("cake", cake);
        var out = new ArrayList<BakeryCommands.RecipeLine>();
        for (String l : lines) {
            String[] p = l.split(" ");
            out.add(new BakeryCommands.RecipeLine(names.get(p[0]), bd(p[1])));
        }
        Integer version =
                rows("SELECT version FROM bake_recipes WHERE tenant_id=? AND item_id=?", t.id(), product).stream()
                        .map(r -> ((Number) r.get("version")).intValue())
                        .findFirst()
                        .orElse(null);
        return new BakeryCommands.Recipe(
                product,
                bd(batch),
                roundTo == null ? null : bd(roundTo),
                bd(labour),
                bd(overhead),
                shelfLife,
                section,
                planned,
                null,
                out,
                version);
    }

    private static BakeryCommands.ConfirmPlan confirm(String day, Integer version, String... itemQuantity) {
        var lines = new ArrayList<BakeryCommands.PlanLine>();
        for (int i = 0; i + 1 < itemQuantity.length; i += 2)
            lines.add(new BakeryCommands.PlanLine(itemQuantity[i], new BigDecimal(itemQuantity[i + 1])));
        return new BakeryCommands.ConfirmPlan(day, null, "Test plan", lines, version);
    }

    private ResultActions putJson(Actor a, String path, Object body) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.put(path)
                .with(csrf())
                .with(as(a))
                .header("Idempotency-Key", id())
                .contentType("application/json")
                .content(toJson(body)));
    }

    private static Map<String, Object> byItem(List<Map<String, Object>> rows, String item) {
        return rows.stream()
                .filter(r -> item.equals(r.get("item_id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no row for " + item + " in " + rows));
    }
}
