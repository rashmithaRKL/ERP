package lk.dexlanka.erp.assistant;

import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The common data questions Ask ERP answers with a deterministic query ({@link AssistantData}) instead of letting a
 * model compute anything. {@link #detect} reads a normalized question ({@link AssistantScope#normalize});
 * {@link #followUp} turns a short follow-up ("and last month?", "which warehouse?", "what about PVC?") into a full
 * question using the previous one.
 *
 * <p>V134: the shop owner's questions (cash difference, tomorrow's bake, cake orders due, waste, margin alerts,
 * payments to verify, branch comparison, wholesale credit) in English, Sinhala or Singlish are read by {@link #owner}
 * before the romanised rewriting of {@link AssistantLanguage#plainQuestion}, which would read "heta mokakda hadanna
 * one" as a how-to question.
 */
final class AssistantIntents {
    enum Type {
        STOCK_ON_HAND,
        BELOW_REORDER,
        SALES_TOTAL,
        OPEN_SALES_ORDERS,
        OVERDUE_RECEIVABLES,
        OVERDUE_PAYABLES,
        TOP_SELLING,
        POS_TAKINGS,
        EXPIRING_LOTS,
        SERIAL_LOOKUP,
        PRODUCTION_IN_PROGRESS,
        /** V134 owner questions. */
        CASH_DIFFERENCE,
        BAKE_PLAN,
        CAKE_ORDERS_DUE,
        WASTE,
        MARGIN_ALERTS,
        PAYMENTS_TO_VERIFY,
        BRANCH_COMPARISON,
        WHOLESALE_CREDIT;

        /** The owner questions answered from the {@link AssistantPhrases} templates in every language. */
        boolean owner() {
            return ordinal() >= CASH_DIFFERENCE.ordinal();
        }

        /** Whether the question names a window ahead (tomorrow, this week) rather than a past period. */
        boolean ahead() {
            return this == BAKE_PLAN || this == CAKE_ORDERS_DUE || this == EXPIRING_LOTS;
        }
    }

    /**
     * One recognised data question. {@code item} and {@code place} are free text for stock questions ({@code place} may
     * name a warehouse); {@code periodPhrase} is the period as the user wrote it, or null for the intent's default.
     */
    record Intent(
            Type type,
            String item,
            String place,
            String periodPhrase,
            String serial,
            boolean byWarehouse,
            boolean expired,
            int top) {
        static Intent of(Type type) {
            return new Intent(type, null, null, null, null, false, false, 0);
        }

        Intent withPeriod(String phrase) {
            return new Intent(type, item, place, phrase, serial, byWarehouse, expired, top);
        }

        Intent withItem(String term) {
            return new Intent(type, term, place, periodPhrase, serial, byWarehouse, expired, top);
        }

        Intent withPlace(String term) {
            return new Intent(type, item, term, periodPhrase, serial, byWarehouse, expired, top);
        }

        Intent byWarehouses() {
            return new Intent(type, item, place, periodPhrase, serial, true, expired, top);
        }

        /** The period, with the intent's default when none was named; null when the named one is impossible. */
        ReportPeriod period(LocalDate today) {
            if (periodPhrase != null) return ReportPeriod.parse(periodPhrase, today);
            return switch (type) {
                case POS_TAKINGS, CASH_DIFFERENCE -> ReportPeriod.parse("today", today);
                case SALES_TOTAL, TOP_SELLING -> ReportPeriod.parse("this month", today);
                case WASTE, BRANCH_COMPARISON -> ReportPeriod.parse("last 7 days", today);
                default -> null;
            };
        }

        /** A full question that {@link #detect} reads back as this intent (the next turn's context). */
        String canonical() {
            String period = periodPhrase == null ? "" : " for " + periodPhrase;
            String in =
                    place == null ? "" : " in " + place + (place.matches(".*\\bwarehouse\\b.*") ? "" : " warehouse");
            return switch (type) {
                case STOCK_ON_HAND ->
                    (item == null ? "Stock on hand" : "Stock on hand of " + item)
                            + in
                            + (byWarehouse ? " by warehouse" : "");
                case BELOW_REORDER -> "Items below reorder point" + in + (byWarehouse ? " by warehouse" : "");
                case SALES_TOTAL -> "Sales" + period;
                case OPEN_SALES_ORDERS -> "Open sales orders";
                case OVERDUE_RECEIVABLES -> "Overdue receivables";
                case OVERDUE_PAYABLES -> "Overdue payables";
                case TOP_SELLING -> (top > 0 ? "Top " + top + " selling items" : "Top selling items") + period;
                case POS_TAKINGS -> "POS takings by register" + period;
                case EXPIRING_LOTS ->
                    expired
                            ? "Expired lots"
                            : periodPhrase == null ? "Lots expiring soon" : "Lots expiring " + periodPhrase;
                case SERIAL_LOOKUP -> "Serial number " + serial;
                case PRODUCTION_IN_PROGRESS -> "Production orders in progress";
                case CASH_DIFFERENCE -> "Cash difference" + period;
                case BAKE_PLAN -> "Bake plan for " + (periodPhrase == null ? "tomorrow" : periodPhrase);
                case CAKE_ORDERS_DUE -> "Cake orders due " + (periodPhrase == null ? "this week" : periodPhrase);
                case WASTE -> "Waste" + period;
                case MARGIN_ALERTS -> "Margin alerts";
                case PAYMENTS_TO_VERIFY -> "Payments to verify";
                case BRANCH_COMPARISON -> "Branch comparison" + period;
                case WHOLESALE_CREDIT -> "Wholesale credit due";
            };
        }
    }

    private static final Pattern HOW_TO = Pattern.compile(
            "^(?:please )?(?:how (?:do|can|should|would|to|does)|where (?:do|can)|what does|what is (?:a|an) |explain|steps|guide|teach|why |can i |is it possible|when should)");
    private static final Pattern PERIOD = Pattern.compile(
            "\\b(?:today|yesterday|this (?:week|month|quarter|year)|(?:last|previous) (?:week|month|quarter|year)|(?:last|past|previous) \\d{1,3} (?:days?|weeks?|months?)|month to date|year to date|quarter to date|ytd|mtd|q[1-4](?: (?:of )?\\d{4})?|(?:jan(?:uary)?|feb(?:ruary)?|march|apr(?:il)?|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)(?: \\d{4})?|(?:for|in|during) (?:may|mar)(?: \\d{4})?|\\d{4}-\\d{2}-\\d{2}(?: (?:to|and|until|-) \\d{4}-\\d{2}-\\d{2})?|(?:in|for|during) (?:19|20)\\d{2})\\b");

    private static final Pattern SERIAL = Pattern.compile(
            "\\b(?:serial(?: (?:number|no\\.?|#))?|imei|s/n)\\s*[:#]?\\s*(?:is |of |for |number |no )?([a-z0-9][a-z0-9-]{3,39})\\b");
    private static final Pattern SERIAL_AFTER =
            Pattern.compile("\\b([a-z0-9-]*\\d[a-z0-9-]{3,39})\\b\\s*(?:'s )?(?:serial|imei)\\b");
    private static final Pattern EXPIRY =
            Pattern.compile("\\b(?:expir\\w*|best before|shelf life|use by|going off|out of date)\\b");
    private static final Pattern NOT_LOT_EXPIRY =
            Pattern.compile("\\b(?:subscription|trial|licen[cs]e|password|warranty|session|link|token|plan)\\b");
    private static final Pattern BELOW_REORDER = Pattern.compile(
            String.join(
                    "|",
                    "\\b(?:below|under|beneath|less than|lower than|reached|hit|at or below|near|close to)\\s+(?:the |their |its |our )?(?:reorder|minimum|min)\\b",
                    "\\bneeds? (?:to be )?reorder\\w*|\\breorder (?:list|suggestions?)\\b|\\bitems? to reorder\\b|\\bwhat (?:should|do|must) (?:we|i) (?:re)?order\\b|\\bwhat to (?:re)?order\\b",
                    "\\brunning low\\b|\\blow (?:on )?stock\\b|\\bstock (?:is |running )?low\\b|\\bout of stock\\b|\\bstock ?outs?\\b|\\bshort(?:age)?s? (?:of|in) stock\\b"));
    private static final Pattern TOP_SELLING = Pattern.compile(
            "\\b(?:top|best|most|fastest|highest|biggest)[- ](?:\\d{1,2} )?(?:selling|sold|sellers?|moving|popular|products|items)\\b|\\bsold the most\\b|\\bsell the most\\b|\\bbest ?sellers?\\b|\\bfast[- ]moving\\b|\\bpopular (?:items|products)\\b");
    private static final Pattern TOP_N = Pattern.compile("\\btop (\\d{1,2})\\b");
    private static final Pattern SUPPLIER_SIDE = Pattern.compile(
            "\\b(?:payables?|creditors?|suppliers?|vendors?|bills? to pay|unpaid bills|accounts payable|we owe|do we owe|owe to)\\b");
    private static final Pattern CUSTOMER_SIDE = Pattern.compile(
            "\\b(?:receivables?|debtors?|owes? us|owed to us|owing us|customer balances?|customers? (?:who )?(?:owe|owing)|customers? (?:are |is |that are |who are )?(?:overdue|late|past due|behind)|unpaid (?:customer )?invoices|outstanding (?:customer )?invoices|overdue (?:customer )?invoices|overdue customers|accounts receivable|collections? due|who owes)\\b");
    private static final Pattern MONEY_STATE = Pattern.compile(
            "\\b(?:overdue|late|past due|outstanding|unpaid|owe|owed|owing|due|balances?|ageing|aging)\\b");
    private static final Pattern POS = Pattern.compile(
            "\\b(?:pos|point of sale|tills?|registers?|counter sales|shop sales|cash ?up|takings|z[- ]report|x[- ]report)\\b");
    private static final Pattern SALES_WORD = Pattern.compile(
            "\\b(?:sales|sale|revenue|turnover|sold|sell|selling|takings|income|taken|take|took|made|earn(?:ed)?)\\b");
    private static final Pattern SALES_TOTAL = Pattern.compile(
            "\\b(?:how much|total|what (?:were|are|is|was) (?:our |the |my |today'?s )?(?:sales|revenue|turnover)|sales figures?|revenue|turnover|did we (?:sell|make|earn)|we sold|sales (?:so far|to date|today|this))\\b");
    private static final Pattern OPEN_ORDERS = Pattern.compile(
            "\\b(?:open|pending|outstanding|undelivered|not (?:yet )?(?:delivered|dispatched|shipped)|unfulfilled|unshipped|backlog|awaiting (?:delivery|dispatch)|to (?:be )?(?:delivered|dispatched))\\b");
    private static final Pattern ORDERS = Pattern.compile("\\b(?:sales orders?|customer orders?|orders?)\\b");
    private static final Pattern PRODUCTION = Pattern.compile(
            "\\b(?:production|manufacturing orders?|work orders?|mos|producing|being made|on the (?:shop )?floor|shop floor)\\b");
    private static final Pattern PRODUCTION_STATE = Pattern.compile(
            "\\b(?:in progress|running|open|active|wip|current(?:ly)?|underway|ongoing|late|behind|overdue|now|right now|how many|list|which|what)\\b");
    private static final Pattern STOCK = Pattern.compile(
            "\\b(?:stock|stocks|on hand|in stock|inventory|stock levels?|quantity|qty|left|available|do we have|have we got)\\b|^how (?:much|many) .+ (?:is|are) (?:there )?(?:in|at) (?:the )?.*\\b(?:warehouse|store|stores|godown|location)\\b");
    private static final Pattern ACTIVITY = Pattern.compile(
            "\\b(?:operations|production postings|production activity|delivery lines|deliveries|inspections|postings|compare|changed)\\b");
    private static final Pattern STOCK_ITEM = Pattern.compile(String.join(
            "|",
            "(?:stock|inventory|quantity|qty|stock levels?|on hand|balance)(?: on hand| level| levels| available| left)?\\s+(?:of|for)\\s+(?<a>.+)",
            "how (?:much|many)\\s+(?<b>.+?)\\s+(?:do|did|have|are|is)\\s+(?:we|i|there)?\\s*(?:have|got|left|in stock|on hand|available|remaining)\\b.*",
            "how (?:much|many)\\s+(?<c>.+?)\\s+(?:is|are)\\s+(?:left|in stock|on hand|available|remaining)\\b.*",
            "how (?:much|many)\\s+(?<h>.+?)\\s+(?:is|are|do we have|have we got)\\s+(?:there\\s+)?(?:in|at)\\s+(?:the\\s+)?[a-z0-9].*",
            "(?:do we have|have we got|is there|are there|any)\\s+(?<d>.+?)\\s+(?:in stock|on hand|available|left)\\b.*",
            "is\\s+(?<e>.+?)\\s+(?:in stock|available|out of stock)\\b.*",
            "(?:what is|what's|show(?: me)?|check)\\s+(?:the |our )?(?<f>.+?)\\s+(?:stock|inventory|on hand|balance|stock level)\\b.*",
            "^(?<g>[a-z0-9][a-z0-9 .'/-]{1,60}?)\\s+(?:stock|on hand|in stock|inventory|stock level)\\b.*"));
    private static final Pattern PLACE = Pattern.compile(
            "^(?<item>.+?)\\s+(?:in|at|from)\\s+(?:the\\s+)?(?<place>[a-z0-9][a-z0-9 .'/-]{0,60}?)(?:\\s+(?:warehouse|store|stores|location|site|godown))?$");
    private static final Pattern WAREHOUSE_ONLY = Pattern.compile(
            "\\b(?:in|at)\\s+(?:the\\s+)?(?:warehouse\\s+(?<a>[a-z0-9][a-z0-9 .'/-]{0,40})|(?<b>[a-z0-9][a-z0-9 .'/-]{0,40}?)\\s+(?:warehouse|store|stores|godown))\\b");
    private static final Pattern BY_WAREHOUSE = Pattern.compile(
            "\\s*\\b(?:by|per|each|every|across|in which|which|in each) (?:warehouses?|locations?|stores?)\\b");
    private static final Pattern WAREHOUSE_ITEM =
            Pattern.compile("^(?<rest>.*?)\\s*\\b(?:warehouses?|stores?|godowns?)$");
    private static final Set<String> EVERY = Set.of("each", "every", "per", "by", "all the", "which", "our", "in each");
    private static final Pattern OTHER_PLACE =
            Pattern.compile("^(?:the )?(?:other|another)(?: (?:one|warehouse|store|location|godown))?s?$");
    private static final Pattern ALL_PLACES = Pattern.compile(
            "^(?:(?:all|every)(?: of)?(?: the| our)? (?:warehouses?|locations?|stores?)|overall|total|altogether|everywhere)$");
    private static final Set<String> GENERIC = Set.of(
            "",
            "our",
            "my",
            "the",
            "us",
            "current",
            "whole",
            "full",
            "stock",
            "stocks",
            "items",
            "item",
            "products",
            "product",
            "materials",
            "material",
            "things",
            "goods",
            "everything",
            "inventory",
            "all",
            "all items",
            "all products",
            "all stock",
            "our stock",
            "the stock",
            "it",
            "that",
            "this",
            "them",
            "total",
            "overall",
            "units",
            "lots",
            "we",
            "i");

    private AssistantIntents() {}

    /** "What does PARTIAL mean", "what are the order statuses": a question about the system, not the records. */
    private static final Pattern EXPLAIN = Pattern.compile(
            "\\bstatuses\\b|\\bwhat (?:does|do|is|are) .{1,60} (?:mean|stand for)\\b|\\bmeaning of\\b|\\bdifference between\\b|\\bwhat is (?:a|an|the) (?:blind count|payment run|lot|serial|reorder point|price book|credit note|debit note)\\b");

    static boolean howTo(String normalized) {
        return (HOW_TO.matcher(normalized).find() || EXPLAIN.matcher(normalized).find())
                && !normalized.startsWith("how much")
                && !normalized.startsWith("how many");
    }

    static Optional<Intent> detect(String normalized) {
        if (normalized == null || normalized.isBlank() || howTo(normalized)) return Optional.empty();
        var owner = owner(normalized);
        if (owner.isPresent()) return owner;
        String q = AssistantLanguage.plainQuestion(normalized);
        if (q.isBlank()) return Optional.empty();
        String period = periodPhrase(q);
        var serial = SERIAL.matcher(q);
        if (serial.find() && hasDigit(serial.group(1)))
            return Optional.of(new Intent(Type.SERIAL_LOOKUP, null, null, null, serial.group(1), false, false, 0));
        var serialAfter = SERIAL_AFTER.matcher(q);
        if (serialAfter.find())
            return Optional.of(new Intent(Type.SERIAL_LOOKUP, null, null, null, serialAfter.group(1), false, false, 0));
        if (EXPIRY.matcher(q).find() && !NOT_LOT_EXPIRY.matcher(q).find()) {
            boolean expired = q.contains("expired") || q.contains("out of date");
            return Optional.of(
                    new Intent(Type.EXPIRING_LOTS, null, null, expired ? null : ahead(q), null, false, expired, 0));
        }
        if (BELOW_REORDER.matcher(q).find()) {
            var intent = Intent.of(Type.BELOW_REORDER).withPlace(warehouseOnly(q));
            return Optional.of(BY_WAREHOUSE.matcher(q).find() ? intent.byWarehouses() : intent);
        }
        if (TOP_SELLING.matcher(q).find()) {
            var n = TOP_N.matcher(q);
            int top = n.find() ? Math.max(1, Math.min(20, Integer.parseInt(n.group(1)))) : 0;
            return Optional.of(new Intent(Type.TOP_SELLING, null, null, period, null, false, false, top));
        }
        boolean supplier = SUPPLIER_SIDE.matcher(q).find();
        if (supplier && (MONEY_STATE.matcher(q).find() || q.contains("payable") || q.contains("creditor")))
            return Optional.of(Intent.of(Type.OVERDUE_PAYABLES));
        if (CUSTOMER_SIDE.matcher(q).find()) return Optional.of(Intent.of(Type.OVERDUE_RECEIVABLES));
        if (POS.matcher(q).find() && (SALES_WORD.matcher(q).find() || period != null || q.contains("how much")))
            return Optional.of(Intent.of(Type.POS_TAKINGS).withPeriod(period));
        if (OPEN_ORDERS.matcher(q).find()
                && ORDERS.matcher(q).find()
                && !q.contains("purchase")
                && !q.contains("manufacturing")
                && !q.contains("production")
                && !q.contains("work order")) return Optional.of(Intent.of(Type.OPEN_SALES_ORDERS));
        if (PRODUCTION.matcher(q).find()
                && PRODUCTION_STATE.matcher(q).find()
                && !ACTIVITY.matcher(q).find()
                && (period == null || q.contains("in progress") || q.contains("running")))
            return Optional.of(Intent.of(Type.PRODUCTION_IN_PROGRESS));
        if (SALES_WORD.matcher(q).find()
                && !q.contains("forecast")
                && !q.contains("tax")
                && !q.contains("vat")
                && !q.contains("price")
                && !q.contains("report")
                && !q.contains("in stock")
                && !q.contains("on hand")
                && (period != null || SALES_TOTAL.matcher(q).find()))
            return Optional.of(Intent.of(Type.SALES_TOTAL).withPeriod(period));
        var holds = WHICH_HOLDS.matcher(q);
        if (holds.find() && !NOT_QUANTITY.matcher(q).find()) {
            String item = tidy(holds.group("item"));
            boolean named = !GENERIC.contains(item) && !item.matches(".*\\b(?:stock|most|least)\\b.*");
            return Optional.of(
                    Intent.of(Type.STOCK_ON_HAND).withItem(named ? item : null).byWarehouses());
        }
        if (STOCK.matcher(q).find() && !NOT_QUANTITY.matcher(q).find()) return stock(q);
        return Optional.empty();
    }

    /** "Which warehouse has PET resin?" */
    private static final Pattern WHICH_HOLDS = Pattern.compile(
            "^(?:in )?(?:which|what) (?:warehouses?|stores?|locations?|godowns?) (?:has|have|holds?|contains?|got|stocks?|keeps?) (?:the |our |any )?(?<item>.+?)(?: (?:in )?stock)?[?!.]*$");

    /** Stock questions about money, reports or counts go to the help corpus, not to the quantity answer. */
    private static final Pattern NOT_QUANTITY = Pattern.compile(
            "\\b(?:report|valuation|value|values|worth|cost|costs|price|prices|count|counts|counting|stocktake|adjust\\w*|transfer\\w*|ledger|movements?)\\b");

    private static Optional<Intent> stock(String q) {
        String clean = q.replaceAll("[?!.]+$", "").strip();
        boolean byWarehouse = BY_WAREHOUSE.matcher(clean).find();
        clean = BY_WAREHOUSE.matcher(clean).replaceAll("").strip();
        String item = null;
        Matcher m = STOCK_ITEM.matcher(clean);
        if (m.find()) {
            for (String group : new String[] {"a", "b", "c", "h", "d", "e", "f", "g"}) {
                String value = m.group(group);
                if (value != null) {
                    item = value;
                    break;
                }
            }
        }
        String place = null;
        if (item != null) {
            var located = PLACE.matcher(item.strip());
            if (located.matches()) {
                place = located.group("place").strip();
                item = located.group("item");
            }
            item = tidy(item);
            // "stock levels for warehouse" and "raw material warehouse stock" name places, not items.
            var named = WAREHOUSE_ITEM.matcher(item);
            if (named.matches()) {
                String rest = tidy(named.group("rest"));
                item = null;
                if (rest.isEmpty() || GENERIC.contains(rest) || EVERY.contains(rest)) byWarehouse = true;
                else if (place == null) place = rest;
            }
        }
        if (place == null) place = warehouseOnly(clean);
        if (item != null && GENERIC.contains(item)) item = null;
        if (item != null && (item.length() > 80 || item.split(" ").length > 8)) return Optional.empty();
        var intent = Intent.of(Type.STOCK_ON_HAND)
                .withItem(item)
                .withPlace(place == null || place.isBlank() || GENERIC.contains(place) ? null : place);
        return Optional.of(byWarehouse ? intent.byWarehouses() : intent);
    }

    private static String warehouseOnly(String q) {
        var m = WAREHOUSE_ONLY.matcher(q);
        if (!m.find()) return null;
        String value = m.group("a") != null ? m.group("a") : m.group("b");
        value = value == null ? null : value.replaceAll("[?!.]+$", "").strip();
        return value == null || value.isEmpty() || GENERIC.contains(value) ? null : value;
    }

    private static String tidy(String term) {
        String t = term.replaceAll("[?!.,]+$", "")
                .replaceAll(
                        "^(?:show(?: me)?|check|see|view|list|display|give me|tell me|get|find|what is|what's)(?:\\s+|$)",
                        "")
                .replaceAll("^(?:the|our|my|any|all|some|of|for|total)\\s+", "")
                .replaceAll(
                        "\\s+(?:do we have|have we got|we have|is there|are there|currently|right now|now|today|left|available|remaining|in stock|on hand|please|pls|there)$",
                        "")
                .strip();
        return t.replaceAll("^(?:the|our|my|any|all|some)\\s+", "").strip();
    }

    static String periodPhrase(String q) {
        var m = PERIOD.matcher(q);
        return m.find() ? m.group().strip() : null;
    }

    private static boolean hasDigit(String value) {
        return value.chars().anyMatch(Character::isDigit);
    }

    private static final Pattern LEAD = Pattern.compile(
            "^(?:(?:and|what about|how about|now|same|ok|okay|then|also|but)\\s+)*(?:(?:for|in|over|during|of)\\s+)?(?:the\\s+)?");
    private static final Pattern WHICH_WAREHOUSE = Pattern.compile(
            "^(?:(?:and|so|ok|okay)\\s+)?(?:(?:which|what|where|in which)\\s+(?:warehouses?|locations?|stores?|sites?)(?:\\s+(?:is it|are they|is that|is it in|are they in))?|(?:by|per|split by|broken down by|break(?: it)? down by)\\s+(?:warehouses?|locations?)|where(?:\\s+is it|\\s+are they)?)[?!. ]*$");

    /**
     * The follow-up as a full question, using the previous turn's question ({@code context}), or empty when {@code q} (a
     * normalized question) is not a follow-up of a data question. {@code warehouses} are the workspace's warehouse
     * names, so "what about finished goods?" switches the warehouse rather than the item.
     */
    static Optional<String> followUp(String q, String context, List<String> warehouses) {
        if (context == null || context.isBlank() || q.length() > 80) return Optional.empty();
        if (detect(q).isPresent()) return Optional.empty();
        var prior = detect(AssistantScope.normalize(context));
        if (prior.isEmpty()) return Optional.empty();
        Intent intent = prior.get();
        String bare = q.replaceAll("[?!.]+$", "").strip();
        boolean stock = intent.type() == Type.STOCK_ON_HAND || intent.type() == Type.BELOW_REORDER;
        if (WHICH_WAREHOUSE.matcher(q).matches())
            return stock ? Optional.of(intent.withPlace(null).byWarehouses().canonical()) : Optional.empty();
        String rest = LEAD.matcher(bare).replaceFirst("").strip();
        boolean led = !rest.equals(bare);
        if (stock) {
            var switched = switchWarehouse(rest, led, intent, warehouses);
            if (switched.isPresent()) return Optional.of(switched.get().canonical());
        }
        if (intent.type().ahead() && !intent.expired()) {
            String window = ahead(bare);
            if (window != null) return Optional.of(intent.withPeriod(window).canonical());
        }
        String period = periodPhrase(bare);
        if (period != null) {
            if (intent.type() == Type.SALES_TOTAL
                    || intent.type() == Type.TOP_SELLING
                    || intent.type() == Type.POS_TAKINGS
                    || intent.type() == Type.CASH_DIFFERENCE
                    || intent.type() == Type.WASTE
                    || intent.type() == Type.BRANCH_COMPARISON)
                return Optional.of(
                        intent.withPeriod(rest.isEmpty() ? period : rest).canonical());
            return Optional.empty();
        }
        if (intent.type() == Type.STOCK_ON_HAND && led && !rest.isEmpty()) {
            String term = tidy(rest);
            if (term.isEmpty() || term.length() > 60 || GENERIC.contains(term)) return Optional.empty();
            if (term.matches(".*\\b(?:warehouse|store|godown)\\b.*"))
                return Optional.of(intent.withPlace(shortPlace(term)).canonical());
            var located = PLACE.matcher(term);
            if (located.matches())
                return Optional.of(intent.withItem(tidy(located.group("item")))
                        .withPlace(located.group("place"))
                        .canonical());
            return Optional.of(intent.withItem(term).canonical());
        }
        return Optional.empty();
    }

    /** The same stock question in another warehouse: "the other one", "all warehouses", or one named by the follow-up. */
    private static Optional<Intent> switchWarehouse(String rest, boolean led, Intent intent, List<String> warehouses) {
        if (OTHER_PLACE.matcher(rest).matches()) {
            String current = intent.place();
            if (current != null && current.startsWith("other")) return Optional.of(intent);
            // AssistantData picks the warehouse when only one other exists, and asks which one otherwise.
            return Optional.of(intent.withPlace(current == null ? "other" : "other than " + current));
        }
        if (ALL_PLACES.matcher(rest).matches()) return Optional.of(intent.withPlace(null));
        String key = shortPlace(rest.replaceAll("\\s+one$", ""));
        for (String name : warehouses) {
            String full = name.toLowerCase(Locale.ROOT);
            if (full.equals(rest) || (!key.isEmpty() && shortPlace(full).equals(key)))
                return Optional.of(intent.withPlace(shortPlace(full)));
        }
        // "the finished goods one", when the thread is already about a warehouse.
        if (led && intent.place() != null && rest.endsWith(" one") && !key.isEmpty())
            return Optional.of(intent.withPlace(key));
        return Optional.empty();
    }

    private static String shortPlace(String name) {
        return name.replaceAll("\\s*\\b(?:warehouse|store|stores|godown)\\b\\s*", " ")
                .strip();
    }

    /** Whether a short question only moves the previous one to another warehouse or period ("and in the …"). */
    static boolean movesThread(String q) {
        String bare = q.replaceAll("[?!.]+$", "").strip();
        var lead = LEAD.matcher(bare);
        String rest = lead.replaceFirst("").strip();
        return !rest.equals(bare)
                && (rest.matches(".*\\b(?:warehouse|store|godown)\\b.*")
                        || OTHER_PLACE.matcher(rest).matches()
                        || periodPhrase(rest) != null
                        || ahead(rest) != null);
    }

    // ------------------------------------------------------------------ V134 owner questions

    /** A window ahead: "today", "tomorrow", "this week", "next 7 days". */
    private static final Pattern AHEAD = Pattern.compile(
            "\\b(?:today|tomorrow|this week|next week|(?:in )?the next \\d{1,2} days|next \\d{1,2} days|this month|next month)\\b");

    private static final String MONEY = "(?:cash|drawer|till|tills|float|money)";
    private static final String GAP =
            "(?:difference|differences|short|shortage|shortfall|variance|variances|mismatch|discrepanc\\w*|missing)";
    private static final Pattern CASH = Pattern.compile(String.join(
            "|",
            "\\bcash difference\\b|\\bover (?:and|or) short\\b",
            "\\b" + MONEY + "\\b.{0,40}?\\b(?:" + GAP + "|over(?! (?:the|last|past|a|an|this|previous|\\d))|low)\\b",
            "\\b" + GAP + "\\b.{0,40}?\\b(?:cash|drawer|till|tills|float)\\b"));
    private static final Pattern NOT_CASH = Pattern.compile(
            "\\b(?:cash flow|cash book|cashbook|bank|petty cash|cash on delivery|cod|price|prices|stock|lots?|count sheets?)\\b");
    private static final Pattern BAKE = Pattern.compile(String.join(
            "|",
            "\\bbake ?plan\\b|\\bbake ?list\\b|\\bbak(?:e|es|ed|ing)\\b",
            "\\b(?:make|prepare|hadanna|hadanne|hadana|hadanawa|hadanna one|hadanna ona)\\b.{0,40}\\btomorrow\\b",
            "\\btomorrow\\b.{0,40}\\b(?:make|prepare|hadanna|hadanne|hadana|hadanawa)\\b"));
    private static final Pattern NOT_BAKE = Pattern.compile(
            "\\b(?:cake orders?|bakery report|report|baked goods|sales|sold|sell\\w*|wasted?|margins?)\\b");
    private static final Pattern CAKE = Pattern.compile("\\bcakes?\\b");
    private static final Pattern CAKE_DUE = Pattern.compile(
            "\\b(?:orders?|due|pick ?ups?|collect\\w*|bookings?|booked|deliver\\w*|ready|custom|advance|balance)\\b");
    private static final Pattern WASTE_WORD =
            Pattern.compile("\\b(?:waste|wasted|wastage|thrown away|threw away|throw away|binned|spoilt|spoiled)\\b");
    private static final Pattern MARGIN = Pattern.compile(String.join(
            "|",
            "\\bmargin alerts?\\b",
            "\\bmargins?\\b.{0,30}\\b(?:alerts?|low|below|under|drop\\w*|fell|fall\\w*|target|warning\\w*|problems?|squeez\\w*|thin)\\b",
            "\\b(?:low|below|under|thin)\\b.{0,20}\\bmargins?\\b",
            "\\b(?:low|thin)\\b.{0,10}\\bprofit\\b|\\bprofit\\b.{0,20}\\b(?:low|dropp\\w*|fell|below target)\\b"));
    private static final Pattern PAYMENT =
            Pattern.compile("\\b(?:payments?|transfers?|deposits?|bank transfers?|lankaqr|qr payments?)\\b");
    private static final Pattern VERIFY = Pattern.compile(
            "\\b(?:verify|verif\\w*|confirm\\w*|check|pending|waiting|unverified|unconfirmed|awaiting|approve|reconcile)\\b");
    /** "Pending payments" alone may mean supplier payments: in English the question names a transfer or verifying. */
    private static final Pattern TILL_PAYMENT = Pattern.compile(
            "\\b(?:verify|verif\\w*|unverified|unconfirmed|confirm\\w*|transfers?|deposits?|lankaqr|qr)\\b");

    private static final Pattern NOT_TILL_PAYMENT = Pattern.compile(
            "\\b(?:suppliers?|vendors?|payables?|payment runs?|customers? payments?|receivables?|invoices?|stock|warehouses?|branch|lots?|salar\\w*|payroll|owe|bills?)\\b");
    private static final Pattern BRANCHES = Pattern.compile("\\b(?:branch|branches|shops|outlets?)\\b");
    private static final Pattern BRANCH_ASK = Pattern.compile(
            "\\b(?:compare|comparison|compared|vs|versus|best|worst|which|performance|perform\\w*|each|by|per|top|rank\\w*|sales|sold|takings|how much)\\b");
    private static final Pattern NOT_BRANCH = Pattern.compile(
            "\\b(?:transfers?|orders?|stock|prices?|price list|departments?|cost cent(?:re|er)s?|open (?:a|the|new))\\b");
    private static final Pattern WHOLESALE = Pattern.compile("\\bwholesale\\b");
    private static final Pattern CREDIT = Pattern.compile(
            "\\b(?:credit|owe|owed|owes|owing|due|balances?|outstanding|overdue|unpaid|debts?|receivables?|limit|collect\\w*|how much)\\b");
    /** Singlish and Sinhala forms of the existing questions, read before the romanised rewriting. */
    private static final Pattern GOODS =
            Pattern.compile("\\b(?:stock|stocks|items?|badu|products?|inventory|goods|thoga)\\b");

    private static final Pattern LOW = Pattern.compile("\\b(?:low|running out|out of stock|short)\\b");
    private static final Pattern RECEIPTS = Pattern.compile("\\breceipts\\b");
    private static final Pattern NOT_RECEIPT_COUNT = Pattern.compile(
            "\\b(?:reprint|print|void|email|send|find|goods receipts?|grns?|customer receipts?|payment)\\b");
    private static final Pattern BILLS = Pattern.compile("\\b(?:bills|bill|bil)\\b");
    private static final Pattern COUNTING = Pattern.compile("\\b(?:how many|how much|count|number of|total)\\b");

    /** A window ahead the question names, or null. */
    static String ahead(String q) {
        var m = AHEAD.matcher(q);
        return m.find() ? m.group().replaceFirst("^in the ", "").strip() : null;
    }

    /** The owner questions (V134), in English, Sinhala or Singlish; empty for every other question. */
    static Optional<Intent> owner(String q) {
        if (AssistantLanguage.howToDo(q)) return Optional.empty();
        String period = periodPhrase(q);
        if (CASH.matcher(q).find() && !NOT_CASH.matcher(q).find())
            return Optional.of(Intent.of(Type.CASH_DIFFERENCE).withPeriod(period));
        if (CAKE.matcher(q).find() && CAKE_DUE.matcher(q).find() && !q.contains("report"))
            return Optional.of(Intent.of(Type.CAKE_ORDERS_DUE).withPeriod(ahead(q)));
        if (BAKE.matcher(q).find() && !NOT_BAKE.matcher(q).find()) {
            String day = ahead(q);
            return Optional.of(Intent.of(Type.BAKE_PLAN).withPeriod(day != null && day.equals("today") ? day : null));
        }
        if (WASTE_WORD.matcher(q).find() && !q.contains("report") && !q.contains("record"))
            return Optional.of(Intent.of(Type.WASTE).withPeriod(period));
        if (MARGIN.matcher(q).find()) return Optional.of(Intent.of(Type.MARGIN_ALERTS));
        if (PAYMENT.matcher(q).find()
                && VERIFY.matcher(q).find()
                && (TILL_PAYMENT.matcher(q).find() || AssistantLanguage.romanisedOrNative(q))
                && !NOT_TILL_PAYMENT.matcher(q).find()) return Optional.of(Intent.of(Type.PAYMENTS_TO_VERIFY));
        if (WHOLESALE.matcher(q).find() && CREDIT.matcher(q).find())
            return Optional.of(Intent.of(Type.WHOLESALE_CREDIT));
        if (BRANCHES.matcher(q).find()
                && (BRANCH_ASK.matcher(q).find() || q.contains("compare"))
                && !NOT_BRANCH.matcher(q).find())
            return Optional.of(Intent.of(Type.BRANCH_COMPARISON).withPeriod(period));
        // Forms of the existing questions that the romanised rewriting would read as a stock question:
        // "badu adu wela" (items running low), "ada receipts keeyak" (how many receipts today).
        if (GOODS.matcher(q).find()
                && LOW.matcher(q).find()
                && !NOT_QUANTITY.matcher(q).find())
            return Optional.of(Intent.of(Type.BELOW_REORDER).withPlace(warehouseOnly(q)));
        if (RECEIPTS.matcher(q).find()
                && (COUNTING.matcher(q).find() || period != null)
                && !NOT_RECEIPT_COUNT.matcher(q).find())
            return Optional.of(Intent.of(Type.POS_TAKINGS).withPeriod(period));
        if (!AssistantLanguage.romanisedOrNative(q)) return Optional.empty();
        // "Bill" is a supplier bill in English and a till receipt in Singlish; "salli" is the till's cash.
        if ((BILLS.matcher(q).find() || q.matches(".*\\bcash\\b.*"))
                && (COUNTING.matcher(q).find() || period != null))
            return Optional.of(Intent.of(Type.POS_TAKINGS).withPeriod(period));
        return Optional.empty();
    }
}
