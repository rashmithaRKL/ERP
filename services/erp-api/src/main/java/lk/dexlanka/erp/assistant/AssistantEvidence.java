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
import java.util.Optional;
import java.util.regex.Pattern;
import lk.dexlanka.erp.analytics.OperationsAnalyticsQuery;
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
    private static final Pattern ORDER = Pattern.compile("\\bMO-[a-z0-9]+(?:-[a-z0-9]+)*\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern ISO_DATE = Pattern.compile("\\b\\d{4}-\\d{2}-\\d{2}\\b");
    private static final Pattern COUNT_ACTION = Pattern.compile(
            "^(?:please )?(?:start|create|set up|prepare|open) (?:a |an |the )?(?:(?:inventory|stock|cycle) )?count(?: (?:for|in|at) .+)?[?.!]?$");
    private static final Pattern PERIOD_FOLLOW_UP = Pattern.compile(
            "^(?:(?:what about|and|compare(?: with)?) )?(?:today|yesterday|(?:this|last) (?:week|month)|\\d{4}-\\d{2}-\\d{2}(?: to \\d{4}-\\d{2}-\\d{2})?)[?.!]?$");
    private static final Source ORDER_LIST = new Source("Manufacturing orders", "/manufacturing", null);
    private static final Source COUNTS = new Source("Inventory counts", "/inventory?tab=counts", null);
    private static final Source ANALYTICS = new Source("Operations analytics", "/analytics", null);
    private static final Source HOME = new Source("Workspace overview", "/", null);
    private final ManufacturingQuery orders;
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

    AssistantEvidence(ManufacturingQuery orders, OperationsAnalyticsQuery analytics, Entitlements entitlements) {
        this.orders = orders;
        this.analytics = analytics;
        this.entitlements = entitlements;
    }

    /**
     * The live lookups this class owns: a cycle count proposal, a manufacturing order by number and operations activity
     * counts. Empty for every other question (the controller answers those from {@link AssistantData} or the help
     * corpus).
     */
    Optional<Result> find(Actor actor, String question, String page) {
        String lower = question.toLowerCase(Locale.ROOT);
        if (COUNT_ACTION.matcher(lower).find())
            return Optional.of(included(actor, "INVENTORY") ? cycleCount(actor) : notIncluded("Inventory"));
        var order = ORDER.matcher(question);
        if (order.find())
            return Optional.of(
                    included(actor, "MANUFACTURING") ? order(actor, order.group()) : notIncluded("Manufacturing"));
        boolean help = lower.startsWith("how do ")
                || lower.startsWith("how can ")
                || lower.startsWith("where ")
                || lower.startsWith("what does ");
        if (!help && (asksAboutActivity(lower) || ("/analytics".equals(page) && lower.contains("report"))))
            return Optional.of(operations(actor, question));
        if (!help
                && lower.contains("order status")
                && !lower.contains("statuses")
                && !lower.contains("sales")
                && !lower.contains("purchase"))
            return Optional.of(note("Include the manufacturing order number, for example “Find MO-1042”.", ORDER_LIST));
        return Optional.empty();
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
                module + " is not part of your workspace's plan. Ask your service provider if you need it.",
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

    private static final Pattern ACTIVITY =
            Pattern.compile("\\b(?:operations|production postings|production activity|delivery lines)\\b");
    private static final Pattern ACTIVITY_METRIC =
            Pattern.compile("\\b(?:production|sales orders|deliveries|inspections)\\b");
    private static final Pattern ACTIVITY_ANALYSIS = Pattern.compile(
            "\\b(?:how many|count|counts|week|month|today|yesterday|compare|compared|changed|versus|vs)\\b|\\b\\d{4}-\\d{2}-\\d{2}\\b");

    /** Operations activity counts: whole words only ("account" is not a count, "in progress" is not activity). */
    static boolean asksAboutActivity(String question) {
        if (ACTIVITY.matcher(question).find()) return true;
        return ACTIVITY_METRIC.matcher(question).find()
                && ACTIVITY_ANALYSIS.matcher(question).find()
                && !question.contains("in progress")
                && !question.contains("open sales orders");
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
        return Pattern.compile("\\b(?:compare|compared|comparison|changed|versus|vs|more than|fewer than|less than)\\b")
                .matcher(question.toLowerCase(Locale.ROOT))
                .find();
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
