package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.bakery.BakeryCommands;
import lk.dexlanka.erp.notifications.NotificationCommands;
import lk.dexlanka.erp.notifications.NotificationTestSupport;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.waste.Markdowns;
import lk.dexlanka.erp.waste.WasteCommands;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * V128 waste and expiry control through the API, on the POS fixture: the end-of-day leftovers (waste at lot cost with a
 * balanced journal, markdown and keep carry-overs held to the shelf life), markdown rules at the till (the evening
 * window, day-old units, the cashier's limit on top, the booking quote, the offline pack and an imported offline sale),
 * expiry alerts per category window (raised once, cleared, the owner's message), the waste report and its CSV, the bake
 * plan's waste and heavy-waste days, roles and other workspaces.
 */
class WasteControlTest extends PosTestSupport {
    private static final String LEFTOVERS = "/api/waste/leftovers";
    private static final String RULES = "/api/waste/markdowns";
    private static final String DEVICE = "device-wwww-0001";

    @Autowired
    ApplicationContext context;

    Actor planner;
    String bakery;
    String cakes;
    String dairy;
    String bun;
    String slice;
    String cheese;
    LocalDate today;

    /** Fish buns (Rs. 120) in "Bread and buns", cake slices (Rs. 400) under "Cakes", cream cheese in "Dairy". */
    @BeforeEach
    void shop() throws Exception {
        planner = createUser(t.id(), "PLANNER");
        today = Store.today();
        bakery = category("Bread and buns", null);
        cakes = category("Cakes", null);
        String slices = category("Cake slices", cakes);
        dairy = category("Dairy", null);
        bun = item("PS-BUN", "Fish bun", "FINISHED_GOOD", "pcs", "20");
        slice = item("CK-SLC", "Chocolate cake slice", "FINISHED_GOOD", "pcs", "150");
        cheese = item("RM-CHEESE", "Cream cheese", "RAW_MATERIAL", "kg", "3800");
        update("UPDATE items SET category_id=? WHERE tenant_id=? AND id=?", bakery, t.id(), bun);
        update("UPDATE items SET category_id=? WHERE tenant_id=? AND id=?", slices, t.id(), slice);
        update("UPDATE items SET category_id=? WHERE tenant_id=? AND id=?", dairy, t.id(), cheese);
        price(bun, "pcs", "120.00");
        price(slice, "pcs", "400.00");
    }

    @AfterEach
    void clock() {
        Markdowns.clock(null);
    }

    // ------------------------------------------------------------------ leftovers

    @Test
    void leftoversAreWastedAtLotCostWithABalancedJournalOrCarriedOverWithinTheShelfLife() throws Exception {
        String buns = lot(bun, "10", "20", today);
        String slices = lot(slice, "4", "150", today);
        String old = lot(slice, "1", "150", today.minusDays(2));
        lot(slice, "6", "150", today.plusDays(2));
        ok(admin, RULES, rule("Day-old cakes", "DAY_OLD", cakes, "40", null, null, 1));

        var lines = list(get(manager, LEFTOVERS), "lines");
        assertThat(lines).extracting(l -> l.get("lot_id")).containsExactlyInAnyOrder(buns, slices, old);
        var bunLine = byLot(lines, buns);
        assertThat(bunLine.get("markdown")).as("bread has no day-old rule").isNull();
        assertThat(bunLine).containsEntry("can_keep", true).containsEntry("keep_until", tomorrow());
        assertThat(dec(bunLine.get("value"))).isEqualByComparingTo("200.00");
        assertThat(map(byLot(lines, slices), "markdown"))
                .containsEntry("sellable_until", tomorrow())
                .containsEntry("extra_days", 1);
        // Two days past its last day: even a day-old day ended yesterday.
        assertThat(byLot(lines, old)).containsEntry("days_over", 2);
        assertThat(byLot(lines, old).get("markdown")).isNull();

        // The attention center asks for them at closing (the hint time), or at once for the lot a day was missed on.
        at(12, 0);
        assertThat(map(map(get(manager, "/api/state?days=14"), "waste"), "leftovers"))
                .containsEntry("lots", 3)
                .containsEntry("overdue", 1)
                .containsEntry("due", false);
        at(17, 30);
        assertThat(map(map(get(manager, "/api/state?days=14"), "waste"), "leftovers"))
                .containsEntry("due", true)
                .containsEntry("recorded", false);
        Markdowns.clock(null);

        // What the screen refuses.
        reject(leftovers(waste(buns, "EXPIRED", "11")), "only 10 are free to waste");
        reject(leftovers(waste(buns, "EXPIRED", "3"), carry(buns, "KEEP", "5")), "carries over the whole rest");
        reject(leftovers(carry(buns, "MARKDOWN", "10")), "has no day-old markdown rule");
        reject(leftovers(carry(old, "MARKDOWN", "1")), "past its shelf life even with 1 day-old day");
        reject(leftovers(new WasteCommands.LeftoverLine(buns, "WASTE", null, bd("1"))), "choose why it is wasted");
        command(cashier, LEFTOVERS, leftovers(waste(buns, "EXPIRED", "1"))).andExpect(status().isForbidden());
        query(finance, LEFTOVERS).andExpect(status().isForbidden());

        var record = ok(
                manager,
                LEFTOVERS,
                leftovers(
                        waste(buns, "EXPIRED", "3"),
                        carry(buns, "KEEP", "7"),
                        carry(slices, "MARKDOWN", "4"),
                        waste(old, "QUALITY", "1")));
        // 3 buns at Rs. 20 and the old slice at Rs. 150.
        assertThat(dec(record.get("waste_value"))).isEqualByComparingTo("210");
        assertThat(dec(record.get("waste_quantity"))).isEqualByComparingTo("4");
        assertThat(dec(record.get("markdown_quantity"))).isEqualByComparingTo("4");
        assertThat(dec(record.get("kept_quantity"))).isEqualByComparingTo("7");
        assertThat(balance("WASTE_EXPENSE")).isEqualByComparingTo("210");
        assertThat(onHand(buns)).isEqualByComparingTo("7");
        assertThat(onHand(old)).isZero();
        assertThat(onHand(slices)).isEqualByComparingTo("4");
        assertThat(expiry(buns)).isEqualTo(tomorrow());
        assertThat(expiry(slices)).isEqualTo(tomorrow());
        assertThat(row(
                        "SELECT markdown_pct,sellable_until::text AS until FROM waste_record_lines WHERE tenant_id=? AND lot_id=? AND action='MARKDOWN'",
                        t.id(),
                        slices))
                .containsEntry("until", tomorrow());
        assertThat(count(
                        "SELECT COUNT(*) FROM stock_ledger WHERE tenant_id=? AND reason='WASTE' AND reference=?",
                        t.id(),
                        record.get("number")))
                .isEqualTo(2);
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='WASTE_RECORDED' AND entity_type='WASTE_RECORD'",
                        t.id()))
                .isEqualTo(1);
        trialBalanceBalances();

        // Carried once only, and the screen is clear until tomorrow.
        reject(leftovers(carry(buns, "KEEP", "7")), "already carried over once");
        assertThat(list(get(manager, LEFTOVERS), "lines")).isEmpty();
        assertThat(list(get(manager, LEFTOVERS), "records")).hasSize(1);
    }

    // ------------------------------------------------------------------ markdowns at the till

    @Test
    void anEveningMarkdownPricesTheTillInsideItsWindowAndTheCashiersOwnDiscountStaysWithinTheLimit() throws Exception {
        at(19, 0);
        ok(admin, RULES, rule("Evening bread", "EVENING", bakery, "30", "18:00", "21:00", null));
        command(manager, RULES, rule("Mine", "EVENING", bakery, "20", "18:00", null, null))
                .andExpect(status().isForbidden());
        reject(
                command(admin, RULES, rule("Again", "EVENING", bakery, "20", "19:00", null, null)),
                "already marks this down");
        reject(command(admin, RULES, rule("Backwards", "EVENING", cakes, "20", "19:00", "18:00", null)), "end after");
        lot(bun, "20", "20", null);
        var buns = cart(null, line(bun, "2"));

        var quote = ok(cashier, quotePath(), buns);
        // 2 × 120 less 30 %.
        assertThat(dec(quote.get("total_amount"))).isEqualByComparingTo("168.00");
        assertThat(map(list(quote, "lines").getFirst(), "markdown"))
                .containsEntry("label", "Evening bread −30%")
                .containsEntry("kind", "EVENING");
        assertThat(list(quote, "overrides")).isEmpty();
        // The register's 10 % on top of the markdown needs no approval; 15 % does.
        var tenPct = cart(null, new PosCommands.Line(bun, null, null, bd("2"), null, bd("10"), null));
        var ten = ok(cashier, quotePath(), tenPct);
        assertThat(dec(ten.get("total_amount"))).isEqualByComparingTo("151.20");
        assertThat(list(ten, "overrides")).isEmpty();
        var fifteen = ok(
                cashier, quotePath(), cart(null, new PosCommands.Line(bun, null, null, bd("2"), null, bd("15"), null)));
        assertThat(list(fifteen, "overrides")).extracting(o -> o.get("action")).containsExactly("DISCOUNT");
        // A pickup booking is quoted (and booked) without today's markdowns.
        assertThat(dec(ok(cashier, quotePath() + "?markdowns=false", buns).get("total_amount")))
                .isEqualByComparingTo("240.00");

        String sale = str(sale(sell(buns, total -> List.of(cash(total.toPlainString())))), "id");
        assertThat(row(
                        "SELECT kind,evening_quantity,day_old_quantity,discount_amount FROM pos_markdown_lines WHERE tenant_id=? AND sale_id=?",
                        t.id(),
                        sale))
                .containsEntry("kind", "EVENING");
        assertThat(decimal(
                        "SELECT discount_amount FROM pos_markdown_lines WHERE tenant_id=? AND sale_id=?", t.id(), sale))
                .isEqualByComparingTo("72.00");
        assertThat(decimal("SELECT total_amount FROM pos_sales WHERE tenant_id=? AND id=?", t.id(), sale))
                .isEqualByComparingTo("168.00");
        trialBalanceBalances();

        // Before the window: full price.
        at(12, 0);
        assertThat(quote(cashier, buns)).isEqualByComparingTo("240.00");
        var rules = get(planner, RULES);
        assertThat(list(rules, "items"))
                .singleElement()
                .satisfies(r -> assertThat(r)
                        .containsEntry("name", "Evening bread")
                        .containsEntry("kind", "EVENING")
                        .containsEntry("starts_at", "18:00"));
        assertThat(dec(map(rules, "given").get("amount"))).isEqualByComparingTo("72.00");
    }

    @Test
    void dayOldUnitsSellFirstAtTheirMarkdownAndTheOfflinePackCarriesTheRules() throws Exception {
        at(12, 0);
        ok(admin, RULES, rule("Day-old cakes", "DAY_OLD", cakes, "40", null, null, 1));
        ok(admin, RULES, rule("All-day buns", "EVENING", bakery, "20", "00:00", null, null));
        String carried = lot(slice, "3", "150", today);
        String fresh = lot(slice, "5", "150", today.plusDays(2));
        ok(manager, LEFTOVERS, leftovers(carry(carried, "MARKDOWN", "3")));

        // The pack: the buns' evening rule and the three day-old slices.
        ok(cashier, "/api/pos/offline/blocks", new PosOfflineCommands.Block(register, DEVICE));
        var pack = get(cashier, "/api/pos/offline/pack?registerId=" + register + "&deviceId=" + DEVICE);
        var markdowns = map(pack, "markdowns");
        assertThat(list(markdowns, "evening")).singleElement().satisfies(e -> {
            assertThat(e).containsEntry("item_id", bun).containsEntry("starts_at", "00:00");
            assertThat(e.get("uom")).isNotNull();
            assertThat(dec(e.get("percent"))).isEqualByComparingTo("20");
        });
        assertThat(list(markdowns, "day_old")).singleElement().satisfies(d -> {
            assertThat(d).containsEntry("item_id", slice);
            assertThat(d.get("uom")).isNotNull();
            assertThat(dec(d.get("quantity"))).isEqualByComparingTo("3");
            assertThat(dec(d.get("percent"))).isEqualByComparingTo("40");
        });

        // Four slices: the three day-old at 40 % off, one fresh at full price.
        var slices = cart(null, line(slice, "4"));
        var quote = ok(cashier, quotePath(), slices);
        assertThat(dec(quote.get("total_amount"))).isEqualByComparingTo("1120.00");
        assertThat(map(list(quote, "lines").getFirst(), "markdown")).containsEntry("label", "Day-old −40% ×3");
        String sale = str(sale(sell(slices, total -> List.of(cash(total.toPlainString())))), "id");
        assertThat(onHand(carried)).as("first expiry first").isZero();
        assertThat(onHand(fresh)).isEqualByComparingTo("4");
        assertThat(row(
                        "SELECT kind,day_old_quantity FROM pos_markdown_lines WHERE tenant_id=? AND sale_id=?",
                        t.id(),
                        sale))
                .containsEntry("kind", "DAY_OLD");
        assertThat(quote(cashier, cart(null, line(slice, "1")))).isEqualByComparingTo("400.00");

        // Offline, the till folded the buns' 20 % (Rs. 48) into the line and the cashier added Rs. 12 more (within
        // 10 % of what was left): imported with no approval flag, the markdown recorded at what it was.
        lot(bun, "5", "20", null);
        var block = str(ok(cashier, "/api/pos/offline/blocks", new PosOfflineCommands.Block(register, DEVICE)), "id");
        var cart = cart(null, new PosCommands.Line(bun, null, null, bd("2"), null, null, bd("60")));
        var imported = json(command(
                        cashier,
                        "/api/pos/offline/sales",
                        new PosOfflineCommands.Sale(
                                register,
                                session,
                                block,
                                DEVICE,
                                pack(block),
                                "FC-O-" + String.format("%06d", pack(block)),
                                OffsetDateTime.now(ZoneOffset.UTC)
                                        .truncatedTo(ChronoUnit.SECONDS)
                                        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                                "pack-v1",
                                cart,
                                List.of(bd("120")),
                                List.of(cash("200")),
                                bd("180")),
                        "offline-markdown-1")
                .andExpect(status().isOk()));
        assertThat(list(imported, "conflicts")).extracting(c -> c.get("code")).doesNotContain("APPROVAL_SKIPPED");
        assertThat(decimal(
                        "SELECT discount_amount FROM pos_markdown_lines m JOIN pos_sales s ON s.tenant_id=m.tenant_id AND s.id=m.sale_id WHERE m.tenant_id=? AND s.number=?",
                        t.id(),
                        "FC-O-" + String.format("%06d", pack(block))))
                .isEqualByComparingTo("48.00");
        trialBalanceBalances();
    }

    // ------------------------------------------------------------------ expiry alerts

    @Test
    void expiryAlertsFollowTheCategoryWindowAreRaisedOnceClearedAndSentToTheOwner() throws Exception {
        NotificationTestSupport.registerStockExpiry(context);
        ok(
                admin,
                "/api/admin/notifications/settings",
                new NotificationCommands.SaveSettings(
                        null, null, null, "en", "0779991234", "owner@bakery.test", "21:00", "10:00", 100, 100, 100, 0));
        ok(
                admin,
                "/api/admin/notifications/events/STOCK_EXPIRING",
                new NotificationCommands.SaveEvent(List.of("SMS", "EMAIL")));
        String soon = lot(cheese, "2", "3800", today.plusDays(3));
        lot(cheese, "1", "3800", today.plusDays(10));
        lot(cap, "5", "2", today.minusDays(1));

        var expiry = get(finance, "/api/waste/expiry");
        assertThat(list(expiry, "items")).extracting(i -> i.get("days_left")).containsExactly(-1, 3);
        assertThat(dec(map(expiry, "totals").get("week_value"))).isEqualByComparingTo("7600.00");
        assertThat(dec(map(expiry, "totals").get("expired_value"))).isEqualByComparingTo("10.00");

        var scan = ok(manager, "/api/waste/expiry/scan", null);
        assertThat(scan).containsEntry("raised", 1);
        assertThat(ok(manager, "/api/waste/expiry/scan", null)).containsEntry("raised", 0);
        assertThat(count("SELECT COUNT(*) FROM stock_expiry_alerts WHERE tenant_id=? AND status='OPEN'", t.id()))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='STOCK_EXPIRING'", t.id()))
                .isEqualTo(1);
        assertThat(NotificationTestSupport.deliverStockExpiry(
                        context,
                        () -> count(
                                        "SELECT COUNT(*) FROM notification_messages WHERE tenant_id=? AND event_key='STOCK_EXPIRING' AND status='SENT'",
                                        t.id())
                                == 2))
                .isTrue();
        assertThat(rows(
                        "SELECT i.body FROM notification_dev_inbox i JOIN notification_messages m ON m.id=i.message_id WHERE i.tenant_id=? AND m.event_key='STOCK_EXPIRING' AND m.channel='SMS'",
                        t.id()))
                .singleElement()
                .satisfies(
                        m -> assertThat(str(m, "body")).contains("Rs. 7,600.00").contains("Cream cheese"));

        // Dairy is watched two weeks ahead: the later lot comes in.
        ok(
                admin,
                "/api/waste/settings",
                new WasteCommands.Settings(
                        null, 7, bd("15"), "17:00", bd("20"), List.of(new WasteCommands.CategoryDays(dairy, 14))));
        assertThat(ok(manager, "/api/waste/expiry/scan", null)).containsEntry("raised", 1);
        // The soon lot is wasted (damaged): its alert clears on the next scan.
        ok(manager, LEFTOVERS, leftovers(waste(soon, "DAMAGED", "2")));
        assertThat(ok(manager, "/api/waste/expiry/scan", null))
                .containsEntry("cleared", 1)
                .containsEntry("open", 1);
        @SuppressWarnings("unchecked")
        var state = (Map<String, Object>) get(manager, "/api/state?days=14").get("waste");
        assertThat(map(state, "expiring")).containsEntry("lots", 2);
        assertThat(state).containsEntry("alerts_open", 1);
        // The morning scan is booked.
        assertThat(count(
                        "SELECT COUNT(*) FROM background_jobs WHERE tenant_id=? AND kind='WASTE_EXPIRY_SCAN' AND status='QUEUED'",
                        t.id()))
                .isEqualTo(1);
    }

    // ------------------------------------------------------------------ the report

    @Test
    void theWasteReportWeighsWasteAgainstWhatSoldAndExportsEveryLine() throws Exception {
        LocalDate day = today.minusDays(3);
        lot(slice, "1", "150", null);
        sellOn(day, "36");
        var book = new WasteCommands.History(
                null,
                null,
                List.of(
                        new WasteCommands.HistoryLine(day.toString(), bun, "EXPIRED", bd("4"), bd("20")),
                        new WasteCommands.HistoryLine(day.toString(), bun, "DAMAGED", bd("1"), bd("20")),
                        new WasteCommands.HistoryLine(
                                today.minusDays(10).toString(), slice, "QUALITY", bd("2"), null)));
        command(manager, "/api/waste/history", book).andExpect(status().isForbidden());
        assertThat(ok(admin, "/api/waste/history", book)).containsEntry("days", 2);

        String range = "?from=" + today.minusDays(13) + "&to=" + today;
        var report = get(planner, "/api/waste/report" + range + "&group=week");
        var headline = map(report, "headline");
        // 5 buns at Rs. 20 and 2 slices at the slice's latest lot cost (Rs. 150).
        assertThat(dec(headline.get("money_lost"))).isEqualByComparingTo("400.00");
        assertThat(dec(headline.get("waste_quantity"))).isEqualByComparingTo("7");
        assertThat(headline.get("change_pct")).isNull();
        var products = list(report, "products");
        assertThat(products).extracting(p -> p.get("sku")).containsExactly("CK-SLC", "PS-BUN");
        var buns = products.get(1);
        assertThat(dec(buns.get("sold_quantity"))).isEqualByComparingTo("36");
        // 5 / (36 + 5)
        assertThat(dec(buns.get("waste_pct"))).isEqualByComparingTo("12.2");
        assertThat(buns).containsEntry("top_reason", "EXPIRED");
        assertThat(list(report, "reasons"))
                .extracting(r -> r.get("reason"))
                .containsExactly("QUALITY", "EXPIRED", "DAMAGED");
        assertThat(list(get(finance, "/api/waste/report" + range + "&group=day"), "trend"))
                .hasSize(2);
        query(planner, "/api/waste/report?group=year").andExpect(status().isBadRequest());
        query(cashier, "/api/waste/report").andExpect(status().isForbidden());

        String csv = query(finance, "/api/waste/report/export" + range)
                .andExpect(status().isOk())
                .andExpect(header().string(
                                "Content-Disposition", "attachment; filename=\"waste-report-to-" + today + ".csv\""))
                .andReturn()
                .getResponse()
                .getContentAsString();
        var rows = csv.strip().split("\n");
        assertThat(rows).hasSize(5);
        assertThat(rows[1]).isEqualTo("date,record,kind,sku,product,reason,quantity,unit,unit_cost,value,lot");
        assertThat(csv).contains("PS-BUN", "Expired", "IMPORTED");
    }

    // ------------------------------------------------------------------ the bake plan

    @Test
    void aLateHeavyWasteRecordKeepsTheSellOutFromLiftingNextWeeksForecast() throws Exception {
        String flour = item("RM-FLOUR", "Wheat flour", "RAW_MATERIAL", "kg", "240");
        ok(
                planner,
                "/api/bakery/recipes",
                new BakeryCommands.Recipe(
                        bun,
                        bd("40"),
                        bd("10"),
                        bd("300"),
                        bd("100"),
                        1,
                        "Short eats",
                        true,
                        null,
                        List.of(new BakeryCommands.RecipeLine(flour, bd("2"))),
                        null));
        LocalDate yesterday = today.minusDays(1);
        String plan = str(ok(manager, "/api/bakery/plans", plan(yesterday, "20")), "id");
        sellOn(yesterday, "20");
        ok(manager, "/api/bakery/plans", plan(yesterday.plusDays(7), "30"));
        assertThat(row("SELECT sold_out FROM bake_plan_lines WHERE plan_id=? AND item_id=?", plan, bun))
                .containsEntry("sold_out", true);
        // Six of the twenty came back damaged and were written off after the plan was reviewed.
        ok(
                admin,
                "/api/waste/history",
                new WasteCommands.History(
                        null,
                        "Late count",
                        List.of(new WasteCommands.HistoryLine(yesterday.toString(), bun, "DAMAGED", bd("6"), null))));
        var line = list(get(manager, "/api/bakery/plan?date=" + yesterday.plusDays(7)), "suggestions").stream()
                .filter(s -> bun.equals(s.get("item_id")))
                .findFirst()
                .orElseThrow();
        assertThat(dec(line.get("weekday_average"))).isEqualByComparingTo("20");
        assertThat(str(line, "reason")).contains("1 heavy-waste day not lifted");
        var past = list(get(manager, "/api/bakery/results"), "plans").stream()
                .filter(p -> plan.equals(p.get("id")))
                .findFirst()
                .orElseThrow();
        assertThat(dec(list(past, "lines").getFirst().get("waste_quantity"))).isEqualByComparingTo("6");
        assertThat(dec(past.get("waste_total"))).isEqualByComparingTo("6");
    }

    // ------------------------------------------------------------------ other workspaces

    @Test
    void anotherWorkspaceSeesNoneOfItAndCannotTouchItsLots() throws Exception {
        String buns = lot(bun, "4", "20", today);
        var record = ok(manager, LEFTOVERS, leftovers(waste(buns, "EXPIRED", "1")));
        ok(admin, RULES, rule("Evening bread", "EVENING", bakery, "30", "18:00", null, null));
        var other = createTenant("Other bakery");
        var stranger = createUser(other.id(), "SALES");
        var strangerAdmin = createUser(other.id(), "ADMIN");
        query(stranger, "/api/waste/records/" + record.get("id")).andExpect(status().isNotFound());
        command(stranger, LEFTOVERS, leftovers(waste(buns, "EXPIRED", "1"))).andExpect(status().isNotFound());
        assertThat(list(get(strangerAdmin, RULES), "items")).isEmpty();
        assertThat(list(get(stranger, "/api/waste/records"), "items")).isEmpty();
        command(strangerAdmin, RULES, rule("Theirs", "EVENING", bakery, "30", "18:00", null, null))
                .andExpect(status().isNotFound());
        assertThat(onHand(buns)).isEqualByComparingTo("3");
    }

    // ------------------------------------------------------------------ helpers

    private String category(String name, String parent) {
        String id = id();
        update("INSERT INTO item_categories(id,tenant_id,name,parent_id) VALUES(?,?,?,?)", id, t.id(), name, parent);
        return id;
    }

    private void at(int hour, int minute) {
        Markdowns.clock(Clock.fixed(
                today.atTime(hour, minute).atZone(Store.BUSINESS_ZONE).toInstant(), Store.BUSINESS_ZONE));
    }

    private String quotePath() {
        return "/api/pos/registers/" + register + "/quote";
    }

    private String tomorrow() {
        return today.plusDays(1).toString();
    }

    private String expiry(String lot) {
        return str(row("SELECT expiry_date::text AS d FROM lots WHERE tenant_id=? AND id=?", t.id(), lot), "d");
    }

    /** The next free number of the register's offline block. */
    private long pack(String block) {
        return ((Number) row("SELECT first_no FROM pos_offline_blocks WHERE tenant_id=? AND id=?", t.id(), block)
                        .get("first_no"))
                .longValue();
    }

    private void sellOn(LocalDate day, String quantity) throws Exception {
        lot(bun, quantity, "20", null);
        String sale =
                str(sale(sell(cart(null, line(bun, quantity)), total -> List.of(cash(total.toPlainString())))), "id");
        withTriggersOff(
                db -> db.update("UPDATE pos_sales SET business_date=? WHERE tenant_id=? AND id=?", day, t.id(), sale));
    }

    private BakeryCommands.ConfirmPlan plan(LocalDate day, String quantity) {
        return new BakeryCommands.ConfirmPlan(
                day.toString(), null, "Test plan", List.of(new BakeryCommands.PlanLine(bun, bd(quantity))), null);
    }

    private static WasteCommands.Rule rule(
            String name,
            String kind,
            String category,
            String percent,
            String startsAt,
            String endsAt,
            Integer extraDays) {
        return new WasteCommands.Rule(name, kind, null, category, bd(percent), startsAt, endsAt, extraDays, true, null);
    }

    private static WasteCommands.LeftoverLine waste(String lot, String reason, String quantity) {
        return new WasteCommands.LeftoverLine(lot, "WASTE", reason, bd(quantity));
    }

    private static WasteCommands.LeftoverLine carry(String lot, String action, String quantity) {
        return new WasteCommands.LeftoverLine(lot, action, null, bd(quantity));
    }

    private static WasteCommands.Leftovers leftovers(WasteCommands.LeftoverLine... lines) {
        return new WasteCommands.Leftovers(null, null, "Evening count", List.of(lines));
    }

    private void reject(WasteCommands.Leftovers body, String message) throws Exception {
        reject(command(manager, LEFTOVERS, body), message);
    }

    private void reject(org.springframework.test.web.servlet.ResultActions result, String message) throws Exception {
        result.andExpect(status().isConflict());
        assertThat(result.andReturn().getResponse().getContentAsString()).contains(message);
    }

    private static Map<String, Object> byLot(List<Map<String, Object>> lines, String lot) {
        return lines.stream()
                .filter(l -> lot.equals(l.get("lot_id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no line for " + lot + " in " + lines));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> body, String key) {
        return (Map<String, Object>) body.get(key);
    }
}
