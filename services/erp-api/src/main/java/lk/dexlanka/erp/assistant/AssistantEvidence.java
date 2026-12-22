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
import lk.dexlanka.erp.platform.FieldAccess;
import lk.dexlanka.erp.platform.ReadAccess;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;

/**
 * Selects bounded ERP reads and projects their results to fields approved for the pilot. EP-1a: it reads through the
 * caller's {@link Actor} under the same tables as the HTTP API: {@link ReadAccess} decides which reads and pages a role
 * may use, and {@link FieldAccess} removes the cost, value and price fields the role may not see before any fact is
 * built.
 */
@Service
class AssistantEvidence {
    private static final int LOT_LIMIT = 5;
    private static final Pattern ORDER = Pattern.compile("\\bMO-[a-z0-9]+(?:-[a-z0-9]+)*\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern STOCK_TERM =
            Pattern.compile("\\b(?:for|of|called)\\s+(.+?)[?.!]*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern ISO_DATE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");
    private static final Pattern COUNT_ACTION = Pattern.compile(
            "^(?:please )?(?:start|create|set up|prepare|open) (?:a |an |the )?(?:(?:inventory|stock|cycle) )?count(?: (?:for|in|at) .+)?[?.!]?$");
    private static final Pattern PERIOD_FOLLOW_UP = Pattern.compile(
            "^(?:(?:what about|and|compare(?: with)?) )?(?:today|yesterday|(?:this|last) (?:week|month)|\\d{4}-\\d{2}-\\d{2}(?: to \\d{4}-\\d{2}-\\d{2})?)[?.!]?$");
    private static final Pattern STOCK_FOLLOW_UP =
            Pattern.compile("^(?:(?:and|what about) (?:for )?|for )(.+?)[?.!]*$", Pattern.CASE_INSENSITIVE);
    private static final Source ORDER_LIST = new Source("Manufacturing orders", "/manufacturing", null);
    private static final Source INVENTORY = new Source("Inventory lots", "/inventory?tab=lots", null);
    private static final Source COUNTS = new Source("Inventory counts", "/inventory?tab=counts", null);
    private static final Source PURCHASING = new Source("Purchasing", "/purchasing", null);
    private static final Source SALES = new Source("Sales orders", "/sales", null);
    private static final Source TRACEABILITY = new Source("Traceability & recalls", "/traceability", null);
    private static final Source ANALYTICS = new Source("Operations analytics", "/analytics", null);
    private static final Source HOME = new Source("Workspace overview", "/", null);
    private final ManufacturingQuery orders;
    private final InventoryQuery inventory;
    private final OperationsAnalyticsQuery analytics;
    private final Entitlements entitlements;

    record Fact(String label, String value) {}

    record Source(String label, String path, String orderId) {}

    enum Action {
        START_CYCLE_COUNT
    }

    record Result(
            String summary,
            List<Fact> facts,
            List<Source> sources,
            boolean live,
            boolean explainable,
            List<String> steps,
            Action action) {
        Result(String summary, List<Fact> facts, List<Source> sources, boolean live, boolean explainable) {
            this(summary, facts, sources, live, explainable, List.of(), null);
        }
    }

    record Range(LocalDate from, LocalDate to) {}

    record Guide(String keywords, String summary, Source source, List<String> steps, List<String> roles) {
        Guide(String keywords, String summary, Source source, List<String> steps) {
            this(keywords, summary, source, steps, List.of());
        }
    }

    private static final List<Guide> GUIDES = List.of(
            new Guide(
                    "cycle count|stock count|inventory count",
                    "A cycle count compares physical quantities with the ERP quantities recorded when the count starts.",
                    COUNTS,
                    List.of(
                            "Open Inventory and select Counts.",
                            "Choose Start count, select the warehouse and pick any item filters you need.",
                            "Enter the quantities you count, then submit the count for review.")),
            new Guide(
                    "trace a lot|traceability|lot genealogy|recall",
                    "Traceability shows where a lot came from and which orders or deliveries used it.",
                    TRACEABILITY,
                    List.of(
                            "Open Traceability & recalls.",
                            "Search for the lot number or the related order.",
                            "Follow links back to the source and forward to the affected records.")),
            new Guide(
                    "purchase order|purchasing|supplier receipt|goods receipt",
                    "Purchasing connects supplier orders to goods receipts.",
                    PURCHASING,
                    List.of(
                            "Open Purchasing and search for the purchase order or supplier.",
                            "Open the matching order and review its ordered and received quantities.",
                            "Review the receipts linked to the order to see what has arrived."),
                    List.copyOf(ReadAccess.PURCHASING_PAGE)),
            new Guide(
                    "sales order|customer order|customer delivery|dispatch",
                    "Sales orders show what the customer requested and how far fulfillment has progressed.",
                    SALES,
                    List.of(
                            "Open Sales orders and search for the order number or customer.",
                            "Open the matching order and review its status and order lines.",
                            "Check its deliveries to see what has shipped."),
                    List.copyOf(ReadAccess.SALES_PAGE)),
            new Guide(
                    "quarantine|inspection hold|quality status",
                    "Quarantine keeps a lot separate while it waits for a quality decision. Open Inventory, choose Lots, and open the lot to check its status and inspection history. An authorized team member records the quality decision.",
                    INVENTORY,
                    List.of(
                            "Open Inventory and select Lots.",
                            "Search for the lot number or SKU.",
                            "Open the lot and review its quality status. Ask your quality team about any hold.")),
            new Guide(
                    "issue materials|reserve materials|reserve stock|material issue|release order",
                    "An approved manufacturing order lists its materials. Reserve the needed stock first. A warehouse user can then issue the materials and release the order. Open the order to review its material snapshot and next available action.",
                    ORDER_LIST,
                    List.of(
                            "Open Manufacturing orders and select the approved order.",
                            "Check the material list and reserve the required stock.",
                            "Have an authorized warehouse user issue the materials and release the order.")),
            new Guide(
                    "stock|inventory|warehouse|lot",
                    "Open Inventory and select Lots. Search for a lot number, SKU, or item name. Each row shows its warehouse, quality status, and on-hand quantity. Reserved stock has already been set aside for work.",
                    INVENTORY,
                    List.of(
                            "Open Inventory and select Lots.",
                            "Enter a lot number, SKU, or item name in Search.",
                            "Check the warehouse, quality status, on-hand quantity and reserved quantity.")),
            new Guide(
                    "manufacturing order|production order|order status|production run",
                    "Open Manufacturing orders and search for the order number or product. Open a matching row to see its current stage, material snapshot, operations, and history.",
                    ORDER_LIST,
                    List.of(
                            "Open Manufacturing orders and search for the order number or product.",
                            "Open the matching order and check its current status.",
                            "Review the material snapshot, operations, and history before taking the next action.")));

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
        if (COUNT_ACTION.matcher(lower).find())
            return included(actor, "INVENTORY") ? cycleCount(actor) : notIncluded("Inventory");
        var order = ORDER.matcher(question);
        if (order.find())
            return included(actor, "MANUFACTURING") ? order(actor, order.group()) : notIncluded("Manufacturing");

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
            if (item.find())
                return included(actor, "INVENTORY") ? lots(actor, item.group(1).strip()) : notIncluded("Inventory");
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
        return guide(actor, lower, page);
    }

    static String resolve(String question, String contextQuestion) {
        if (contextQuestion == null || contextQuestion.isBlank()) return question;
        String context = contextQuestion.strip();
        String prior = context.toLowerCase(Locale.ROOT);
        String lower = question.toLowerCase(Locale.ROOT);
        if (asksAboutActivity(prior)) {
            if (PERIOD_FOLLOW_UP.matcher(lower).matches()) {
                return (lower.startsWith("compare") ? "Compare operations " : "Operations ") + question;
            }
            if (lower.matches("^(?:and )?compare (?:it |that )?(?:with|to) (?:the )?previous period[?.!]?$")) {
                String comparison = "Compare " + context;
                return comparison.length() <= 500 ? comparison : question;
            }
        }
        if (ORDER.matcher(context).find()
                && lower.matches(
                        "^(?:and )?(?:what(?:'s| is) (?:the )?(?:status|next step)|what should i do next|what about it)[?.!]?$"))
            return context;
        if (prior.startsWith("stock for ") || prior.startsWith("inventory for ") || prior.startsWith("lots for ")) {
            var followUp = STOCK_FOLLOW_UP.matcher(question);
            if (followUp.matches() && followUp.group(1).length() <= 80) return "Stock for " + followUp.group(1);
        }
        if (lower.matches("^(?:and )?(?:where do i find (?:it|that)|can you show (?:me )?the steps)[?.!]?$")) {
            return COUNT_ACTION.matcher(prior).matches() ? "How do I start a cycle count?" : context;
        }
        return question;
    }

    /** V113 (MB-0h): lookups of a module the workspace does not include answer nothing from its records. */
    private boolean included(Actor actor, String module) {
        return entitlements.of(actor.tenant()).includes(module);
    }

    private static Result notIncluded(String module) {
        return new Result(
                module + " is not included in your plan. Ask your service provider to add it.",
                List.of(),
                List.of(),
                false,
                false);
    }

    private static Result cycleCount(Actor actor) {
        if (!List.of("ADMIN", "WAREHOUSE", "PLANNER").contains(actor.role())) {
            return note("A warehouse user, planner, or administrator can start a cycle count.", COUNTS);
        }
        return new Result(
                "I can prepare a cycle count for you. Choose the warehouse and confirm when you are ready.",
                List.of(),
                List.of(COUNTS),
                false,
                false,
                List.of(),
                Action.START_CYCLE_COUNT);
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
        var page = FieldAccess.redact(actor, "/api/manufacturing/orders", orders.page(actor, "all", number, 8, null));
        var matches = page instanceof Map<?, ?> values ? values.get("items") : null;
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
        var page = (Map<?, ?>) FieldAccess.redact(
                actor,
                "/api/inventory/lots",
                inventory.lots(actor, null, null, null, term, false, false, LOT_LIMIT, null));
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
        return ReadAccess.allows(actor.role(), "/api/analytics/operations")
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

    private Result guide(Actor actor, String lower, String page) {
        for (var guide : GUIDES) {
            for (String keyword : guide.keywords().split("\\|")) {
                if (lower.contains(keyword)) {
                    if (!guide.roles().isEmpty() && !guide.roles().contains(actor.role())) {
                        return note(
                                "Open this page with a role that has access to "
                                        + guide.source().label() + ".",
                                HOME);
                    }
                    return new Result(
                            guide.summary(), List.of(), List.of(guide.source()), false, true, guide.steps(), null);
                }
            }
        }
        if ("/inventory".equals(page))
            return note(
                    "I need a little more detail. Ask how to find an inventory lot, or give me an item name or SKU.",
                    INVENTORY);
        if ("/manufacturing".equals(page))
            return note(
                    "I need a little more detail. Give me a manufacturing order number, or ask how to issue materials.",
                    ORDER_LIST);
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
