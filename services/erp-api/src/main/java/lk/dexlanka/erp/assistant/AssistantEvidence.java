package lk.dexlanka.erp.assistant;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import lk.dexlanka.erp.analytics.OperationsAnalyticsQuery;
import lk.dexlanka.erp.inventory.InventoryQuery;
import lk.dexlanka.erp.manufacturing.ManufacturingQuery;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Entitlements;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;

/** Selects bounded ERP reads and projects their results to fields approved for the pilot. */
@Service
class AssistantEvidence {
    private static final int LOT_LIMIT = 5;
    private static final Pattern ORDER = Pattern.compile("\\bMO-[a-z0-9]+(?:-[a-z0-9]+)*\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern STOCK_TERM =
            Pattern.compile("\\b(?:for|of|called)\\s+(.+?)[?.!]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ISO_DATE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");
    private static final Source ORDER_LIST = new Source("Manufacturing orders", "/manufacturing", null);
    private static final Source INVENTORY = new Source("Inventory lots", "/inventory?tab=lots", null);
    private static final Source ANALYTICS = new Source("Operations analytics", "/analytics", null);
    private static final Source HOME = new Source("Workspace overview", "/", null);
    private final ManufacturingQuery orders;
    private final InventoryQuery inventory;
    private final OperationsAnalyticsQuery analytics;
    private final Entitlements entitlements;

    record Fact(String label, String value) {}

    record Source(String label, String path, String orderId) {}

    record Result(String summary, List<Fact> facts, List<Source> sources, boolean live, boolean explainable) {}

    record Range(LocalDate from, LocalDate to) {}

    record Guide(String keywords, String summary, Source source) {}

    private static final List<Guide> GUIDES = List.of(
            new Guide(
                    "quarantine inspection hold",
                    "Quarantine keeps a lot separate while it waits for a quality decision. Open Inventory, choose Lots, and open the lot to check its status and inspection history. An authorized team member records the quality decision.",
                    INVENTORY),
            new Guide(
                    "issue materials reserve wip approved bom start",
                    "An approved manufacturing order lists its materials. Reserve the needed stock first. A warehouse user can then issue the materials and release the order. Open the order to review its material snapshot and next available action.",
                    ORDER_LIST),
            new Guide(
                    "stock inventory warehouse lot available count",
                    "Open Inventory and select Lots. Search for a lot number, SKU, or item name. Each row shows its warehouse, quality status, and on-hand quantity. Reserved stock has already been set aside for work.",
                    INVENTORY),
            new Guide(
                    "manufacturing order orders production planned",
                    "Open Manufacturing orders and search for the order number or product. Open a matching row to see its current stage, material snapshot, operations, and history.",
                    ORDER_LIST));

    AssistantEvidence(
            ManufacturingQuery orders,
            InventoryQuery inventory,
            OperationsAnalyticsQuery analytics,
            Entitlements entitlements) {
        this.orders = orders;
        this.inventory = inventory;
        this.analytics = analytics;
        this.entitlements = entitlements;
    }

    Result find(Actor actor, String question, String page) {
        String lower = question.toLowerCase(Locale.ROOT);
        var order = ORDER.matcher(question);
        if (order.find()) return order(actor, order.group());

        boolean help = lower.startsWith("how do ")
                || lower.startsWith("how can ")
                || lower.startsWith("where ")
                || lower.startsWith("what does ");
        if (!help
                && (lower.contains("stock")
                        || lower.contains("inventory")
                        || lower.contains("lots")
                        || lower.contains("on hand"))) {
            var item = STOCK_TERM.matcher(question);
            if (item.find()) return lots(actor, item.group(1).strip());
        }
        if (!help && (asksAboutActivity(lower) || ("/analytics".equals(page) && lower.contains("report")))) {
            return operations(actor, question);
        }
        if (!help && lower.contains("order status")) {
            return note("Include the manufacturing order number, for example “Find MO-1042”.", ORDER_LIST);
        }
        if (lower.contains("forecast") && canReadAnalytics(actor)) {
            return guide(
                    "Open Demand forecasts and choose a finished item. Shipment history shows past deliveries. The forecast estimates future demand, and the backtest shows how close earlier estimates were to actual shipments.",
                    new Source("Demand forecasts", "/forecasts", null));
        }
        return guide(lower, page);
    }

    private static boolean asksAboutActivity(String question) {
        if (question.contains("operations")
                || question.contains("production postings")
                || question.contains("production activity")
                || question.contains("delivery lines")) return true;
        boolean metric = question.contains("production")
                || question.contains("sales orders")
                || question.contains("deliveries")
                || question.contains("inspections");
        boolean analysis = question.contains("how many")
                || question.contains("count")
                || question.contains("week")
                || question.contains("month")
                || question.contains("today")
                || question.contains("yesterday")
                || comparesPeriods(question)
                || ISO_DATE.matcher(question).find();
        return metric && analysis;
    }

    private Result order(Actor actor, String number) {
        var matches = orders.page(actor, "all", number, 8, null).get("items");
        if (!(matches instanceof List<?> rows)) return note("The order lookup is unavailable.", ORDER_LIST);
        for (var row : rows) {
            if (row instanceof Map<?, ?> values && number.equalsIgnoreCase(text(values, "number"))) {
                String actual = text(values, "number");
                String stage = label(text(values, "status"));
                String unit = text(values, "uom");
                return new Result(
                        actual + " is at the “" + stage + "” stage. Open the order to review its next action.",
                        List.of(
                                new Fact("Product", text(values, "product")),
                                new Fact("Status", stage),
                                new Fact("Due date", text(values, "due_date")),
                                new Fact("Planned", quantity(values, "quantity", unit)),
                                new Fact("Good output", quantity(values, "good_qty", unit)),
                                new Fact("Scrap", quantity(values, "scrap_qty", unit))),
                        List.of(new Source(actual, "/manufacturing", text(values, "id"))),
                        true,
                        true);
            }
        }
        return note(
                "I couldn’t find that order number in this workspace. Check the number on Manufacturing orders.",
                ORDER_LIST);
    }

    private Result lots(Actor actor, String term) {
        if (term.length() > 80 || term.isBlank()) {
            return note("Try a specific item name, SKU or lot number, for example “Stock for PET resin”.", INVENTORY);
        }
        var page = inventory.lots(actor, null, null, null, term, false, false, LOT_LIMIT, null);
        if (!(page.get("items") instanceof List<?> rows) || rows.isEmpty()) {
            return note(
                    "I couldn’t find a stocked lot matching that name or number. Try the SKU or use Inventory filters.",
                    INVENTORY);
        }
        var facts = new ArrayList<Fact>();
        for (var row : rows) {
            if (row instanceof Map<?, ?> values) {
                String unit = text(values, "uom");
                facts.add(new Fact(
                        text(values, "number") + " · " + text(values, "item"),
                        text(values, "warehouse") + " · " + label(text(values, "status")) + " · "
                                + quantity(values, "quantity", unit) + " on hand · "
                                + quantity(values, "reserved", unit) + " reserved"));
            }
        }
        String summary = "Here are matching lots with stock. Check the quality status before using a lot.";
        if (page.get("next") instanceof String next && !next.isBlank()) {
            summary = "Here are the first " + LOT_LIMIT + " matching lots. Open Inventory for more results.";
        }
        return new Result(summary, List.copyOf(facts), List.of(INVENTORY), true, true);
    }

    private boolean canReadAnalytics(Actor actor) {
        return ("ADMIN".equals(actor.role()) || "PLANNER".equals(actor.role()))
                && entitlements.of(actor.tenant()).includes("ANALYTICS");
    }

    private Result operations(Actor actor, String question) {
        if (!canReadAnalytics(actor)) {
            return note(
                    "Operations analytics requires a planner or administrator role and access to the analytics module.",
                    HOME);
        }
        Range range = range(question, Store.today());
        if (range == null) {
            return note(
                    "Choose dates in YYYY-MM-DD format, ending today or earlier, with up to 31 days in one question.",
                    ANALYTICS);
        }
        var counts = analytics.operations(actor, range.from(), range.to()).totals();
        String filter = "/analytics?from=" + range.from() + "&to=" + range.to();
        var sources = new ArrayList<Source>();
        sources.add(new Source(ANALYTICS.label(), filter, null));
        String summary = "These are the recorded activity counts from " + range.from() + " to " + range.to()
                + " (Asia/Colombo).";
        OperationsAnalyticsQuery.Counts before = null;
        if (comparesPeriods(question)) {
            long days = ChronoUnit.DAYS.between(range.from(), range.to()) + 1;
            LocalDate priorStart = range.from().minusDays(days);
            LocalDate priorEnd = range.from().minusDays(1);
            if (priorStart.getYear() >= 1) {
                before = analytics.operations(actor, priorStart, priorEnd).totals();
                summary += " The previous " + days + " days ran from " + priorStart + " to " + priorEnd + ".";
                sources.add(new Source("Previous period", "/analytics?from=" + priorStart + "&to=" + priorEnd, null));
            }
        }
        return new Result(
                summary,
                List.of(
                        metric("Sales orders", counts.salesOrders(), before == null ? null : before.salesOrders()),
                        metric(
                                "Production postings",
                                counts.productionPostings(),
                                before == null ? null : before.productionPostings()),
                        metric(
                                "Delivery lines",
                                counts.deliveryLines(),
                                before == null ? null : before.deliveryLines()),
                        metric(
                                "Passed inspections",
                                counts.inspectionsPassed(),
                                before == null ? null : before.inspectionsPassed()),
                        metric(
                                "Failed inspections",
                                counts.inspectionsFailed(),
                                before == null ? null : before.inspectionsFailed())),
                List.copyOf(sources),
                true,
                true);
    }

    private static boolean comparesPeriods(String question) {
        String lower = question.toLowerCase(Locale.ROOT);
        return lower.contains("compare")
                || lower.contains("changed")
                || lower.contains("more")
                || lower.contains("versus")
                || lower.contains(" vs ");
    }

    private static Fact metric(String label, long count, Long previous) {
        return new Fact(label, previous == null ? Long.toString(count) : count + " (previous period " + previous + ")");
    }

    static Range range(String question, LocalDate today) {
        String lower = question.toLowerCase(Locale.ROOT);
        var date = ISO_DATE.matcher(question);
        try {
            if (date.find()) {
                LocalDate from = LocalDate.parse(date.group());
                LocalDate to = date.find() ? LocalDate.parse(date.group()) : from;
                if (from.getYear() < 1
                        || from.isAfter(to)
                        || to.isAfter(today)
                        || ChronoUnit.DAYS.between(from, to) > 30) return null;
                return new Range(from, to);
            }
        } catch (DateTimeParseException e) {
            return null;
        }
        LocalDate monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        if (lower.contains("this week")) return new Range(monday, today);
        if (lower.contains("last week")) return new Range(monday.minusWeeks(1), monday.minusDays(1));
        LocalDate monthStart = today.withDayOfMonth(1);
        if (lower.contains("this month")) return new Range(monthStart, today);
        if (lower.contains("last month")) return new Range(monthStart.minusMonths(1), monthStart.minusDays(1));
        if (lower.contains("yesterday")) return new Range(today.minusDays(1), today.minusDays(1));
        if (lower.contains("today")) return new Range(today, today);
        return new Range(today.minusDays(6), today);
    }

    private Result guide(String lower, String page) {
        for (var guide : GUIDES) {
            for (String keyword : guide.keywords().split(" ")) {
                if (lower.contains(keyword)) return guide(guide.summary(), guide.source());
            }
        }
        if ("/inventory".equals(page)) return guide(GUIDES.get(2).summary(), INVENTORY);
        if ("/manufacturing".equals(page)) return guide(GUIDES.get(3).summary(), ORDER_LIST);
        return note(
                "Try asking about a manufacturing order, a stocked item, operations activity, or how to use Inventory.",
                HOME);
    }

    private static Result guide(String text, Source source) {
        return new Result(text, List.of(), List.of(source), false, true);
    }

    private static Result note(String text, Source source) {
        return new Result(text, List.of(), List.of(source), false, false);
    }

    private static String quantity(Map<?, ?> row, String key, String unit) {
        Object value = row.get(key);
        String amount = value instanceof java.math.BigDecimal decimal
                ? decimal.stripTrailingZeros().toPlainString()
                : Objects.toString(value, "");
        return (amount + " " + unit).strip();
    }

    private static String label(String status) {
        return status.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private static String text(Map<?, ?> row, String key) {
        String value = Objects.toString(row.get(key), "");
        return value.length() > 140 ? value.substring(0, 140) : value;
    }
}
