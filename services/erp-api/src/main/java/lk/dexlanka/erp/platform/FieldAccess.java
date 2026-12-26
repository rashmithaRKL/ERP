package lk.dexlanka.erp.platform;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * EP-1a: the one table of who may see cost, value and price fields (SEC-004, SEC-050). <b>Proposed, awaiting the
 * owner's sign-off</b>; documented in {@code docs/FEATURES.md} (Role access matrix → Cost and price fields).
 *
 * <p>{@link FieldAccessAdvice} removes the fields of every group a role may not see from every JSON response under
 * {@code /api} (lists, details, JSON exports and every {@code /api/state} section); the assistant applies
 * {@link #redact} to the rows it reads. A field is recognised by its name wherever it appears ({@link #FIELDS}), or by
 * its name inside a named parent on one endpoint ({@link #SCOPED}) when the name alone is too generic. Read services
 * that mix money and non-money values under one generic name decide with {@link #sees}.
 *
 * <p>To change who sees a group, change {@link #ROLES}; to classify a new field, add it to {@link #FIELDS}.
 */
public final class FieldAccess {
    /** A family of money fields with one audience. */
    public enum Group {
        /** Production, maintenance and quality cost: order costs, BOM roll-ups, machine and labour rates, COGS. */
        COST,
        /**
         * Inventory value: lot unit cost, stock and movement values, adjustment, transfer and count values, and the
         * item standard cost that values found stock and pre-fills purchase prices.
         */
        STOCK_VALUE,
        /** Supplier prices: purchase order line prices and supplier invoice price variances. */
        PURCHASE_PRICE,
        /** Customer prices: sales order line prices, totals and delivered revenue. */
        SALES_PRICE
    }

    /**
     * Who sees each group. ADMIN, FINANCE and PLANNER see all of them. WAREHOUSE sees stock values (its Inventory
     * page shows the valuation tab, value-thresholded adjustments and transfer values, and purchase orders it raises
     * default to the standard cost), purchase prices (it opens Purchasing and Payables) and sales prices (its Sales
     * page dispatch dialog shows the net unit price). SALES and the V84 CASHIER see sales prices. OPERATOR, QUALITY, MAINTENANCE and VIEWER
     * see none.
     */
    static final Map<Group, Set<String>> ROLES = Map.of(
            Group.COST, Set.of("ADMIN", "FINANCE", "PLANNER"),
            Group.STOCK_VALUE, Set.of("ADMIN", "FINANCE", "PLANNER", "WAREHOUSE"),
            Group.PURCHASE_PRICE, Set.of("ADMIN", "FINANCE", "PLANNER", "WAREHOUSE"),
            Group.SALES_PRICE, Set.of("ADMIN", "FINANCE", "PLANNER", "SALES", "WAREHOUSE", "CASHIER"));

    /** Field names that carry a group wherever they appear. */
    static final Map<String, Group> FIELDS = Map.ofEntries(
            // manufacturing orders and production actuals
            Map.entry("estimated_cost", Group.COST),
            Map.entry("material_cost", Group.COST),
            Map.entry("conversion_cost", Group.COST),
            Map.entry("wip_cost", Group.COST),
            Map.entry("finished_cost", Group.COST),
            Map.entry("scrap_cost", Group.COST),
            Map.entry("labour_cost", Group.COST),
            Map.entry("machine_cost", Group.COST),
            // work-center and maintenance rates and costs
            Map.entry("hourly_rate", Group.COST),
            Map.entry("parts_cost", Group.COST),
            Map.entry("total_cost", Group.COST),
            Map.entry("labour_rate", Group.COST),
            Map.entry("labourRate", Group.COST),
            // rework, quality cost summary, post-production scrap, cost of goods sold, BOM roll-ups
            Map.entry("input_value", Group.COST),
            Map.entry("output_value", Group.COST),
            Map.entry("scrapValue", Group.COST),
            Map.entry("reworkCost", Group.COST),
            Map.entry("reworkInputValue", Group.COST),
            Map.entry("postProductionScrapValue", Group.COST),
            Map.entry("cost_amount", Group.COST),
            Map.entry("margin_amount", Group.COST),
            Map.entry("singleLevelCost", Group.COST),
            // V82 labour cost by work center and week (attended hours × the employee's rate)
            Map.entry("attended_cost", Group.COST),
            Map.entry("productive_cost", Group.COST),
            Map.entry("idle_cost", Group.COST),
            // V132 sales, margin and waste by branch: the cost of what each branch sold and its margin
            Map.entry("branch_cogs", Group.COST),
            Map.entry("branch_margin", Group.COST),
            Map.entry("branch_margin_pct", Group.COST),
            // inventory value
            Map.entry("standard_cost", Group.STOCK_VALUE),
            Map.entry("unit_cost", Group.STOCK_VALUE),
            Map.entry("unitCost", Group.STOCK_VALUE),
            Map.entry("lot_unit_cost", Group.STOCK_VALUE),
            Map.entry("value_amount", Group.STOCK_VALUE),
            Map.entry("value_delta", Group.STOCK_VALUE),
            Map.entry("stock_value", Group.STOCK_VALUE),
            Map.entry("total_value", Group.STOCK_VALUE),
            Map.entry("variance_value", Group.STOCK_VALUE),
            Map.entry("value_increase", Group.STOCK_VALUE),
            Map.entry("value_decrease", Group.STOCK_VALUE),
            Map.entry("gross_value", Group.STOCK_VALUE),
            Map.entry("net_value", Group.STOCK_VALUE),
            Map.entry("reserved_value", Group.STOCK_VALUE),
            Map.entry("released_value", Group.STOCK_VALUE),
            Map.entry("quarantine_value", Group.STOCK_VALUE),
            Map.entry("rejected_value", Group.STOCK_VALUE),
            // V132 branch transfers at cost: sent, received in good order, and short or damaged
            Map.entry("dispatched_value", Group.STOCK_VALUE),
            Map.entry("received_value", Group.STOCK_VALUE),
            Map.entry("loss_value", Group.STOCK_VALUE),
            // supplier prices
            Map.entry("base_unit_cost", Group.PURCHASE_PRICE),
            Map.entry("po_unit_cost", Group.PURCHASE_PRICE),
            // V111 supplier links and reorder suggestions: agreed and last supplier prices, the suggested order value
            Map.entry("agreed_price", Group.PURCHASE_PRICE),
            Map.entry("last_price", Group.PURCHASE_PRICE),
            Map.entry("estimated_value", Group.PURCHASE_PRICE),
            Map.entry("price_variance", Group.PURCHASE_PRICE),
            // customer prices
            Map.entry("unit_price", Group.SALES_PRICE),
            Map.entry("base_unit_price", Group.SALES_PRICE),
            Map.entry("entered_unit_price", Group.SALES_PRICE),
            Map.entry("line_total", Group.SALES_PRICE),
            Map.entry("subtotal", Group.SALES_PRICE),
            Map.entry("discount_total", Group.SALES_PRICE),
            Map.entry("revenue_amount", Group.SALES_PRICE),
            Map.entry("credit_amount", Group.SALES_PRICE),
            // EP-1c customer credit limits (partner rows, the state's partners) go with the customer prices
            Map.entry("credit_limit", Group.SALES_PRICE));

    /**
     * A generic field name that is money only inside {@code parent} on the endpoints matching {@code pattern}; the parent
     * {@link #ANY_PARENT} matches every parent, the top level included.
     */
    record Scoped(String pattern, String parent, String field, Group group) {}

    /** {@link Scoped#parent} for an endpoint that is one money read model: the name is money wherever it appears. */
    static final String ANY_PARENT = "*";

    /**
     * V81 standard costs and variances: money under generic names everywhere on {@code /api/costing} (standard and actual
     * amounts, rates, prices, the variance and each of its drivers, the setup and run efficiency variances included).
     * Quantities, minutes and the variance percentage stay; {@code unit_cost}, {@code standard_cost}, {@code material_cost}, {@code price_variance} and the
     * like are already money everywhere ({@link #FIELDS}).
     */
    private static final List<String> COSTING_MONEY = List.of(
            "overhead_cost",
            "item_standard_cost",
            "price",
            "rate",
            "standard_rate",
            "overhead_rate",
            "overhead_per_hour",
            "cost_per_unit",
            "overhead_per_unit",
            "last_purchase_price",
            "average_cost",
            "standard",
            "actual",
            "variance",
            "amount",
            "actual_cost",
            "standard_unit_cost",
            "actual_unit_cost",
            "standard_price",
            "actual_price",
            "yield_variance",
            "usage_variance",
            "substitution_variance",
            "rate_variance",
            "setup_efficiency",
            "run_efficiency",
            "lot_size_variance",
            "overhead_spending",
            "overhead_efficiency",
            "unexplained",
            "by_type");

    static final List<Scoped> SCOPED = scoped(
            // a work order's labour lines: the technician's rate and the costed hours
            new Scoped("/api/maintenance/work-orders/*", "labour", "rate", Group.COST),
            new Scoped("/api/maintenance/work-orders/*", "labour", "cost", Group.COST),
            // the value of posted scrap dispositions, reported apart from OEE
            new Scoped("/api/performance/**", "postProduction", "value", Group.COST),
            // EP-1c: a sales order's credit exposure, its parts and limit, and the exposure on its overrides
            new Scoped("/api/sales/orders/*", "credit", "exposure", Group.SALES_PRICE),
            new Scoped("/api/sales/orders/*", "credit", "receivables", Group.SALES_PRICE),
            new Scoped("/api/sales/orders/*", "credit", "open_orders", Group.SALES_PRICE),
            new Scoped("/api/sales/orders/*", "credit", "limit", Group.SALES_PRICE),
            new Scoped("/api/sales/orders/*", "overrides", "exposure", Group.SALES_PRICE),
            // V132: a wholesale customer's or order's credit position, like a sales order's
            new Scoped("/api/wholesale/**", "credit", "exposure", Group.SALES_PRICE),
            new Scoped("/api/wholesale/**", "credit", "receivables", Group.SALES_PRICE),
            new Scoped("/api/wholesale/**", "credit", "open_orders", Group.SALES_PRICE),
            new Scoped("/api/wholesale/**", "credit", "limit", Group.SALES_PRICE),
            // V81: the costing state key's largest unfavourable variances
            new Scoped("/api/state", "unfavourable", "variance", Group.COST),
            // V111: a reorder suggestion's unit_price is the supplier's price, not a customer price
            new Scoped("/api/purchases/reorder-suggestions", ANY_PARENT, "unit_price", Group.PURCHASE_PRICE));

    private static List<Scoped> scoped(Scoped... rules) {
        var out = new ArrayList<>(List.of(rules));
        for (String field : COSTING_MONEY) out.add(new Scoped("/api/costing/**", ANY_PARENT, field, Group.COST));
        return List.copyOf(out);
    }

    private static final PathPatternParser PARSER = new PathPatternParser();
    private static final List<PathPattern> SCOPED_PATTERNS =
            SCOPED.stream().map(s -> PARSER.parse(s.pattern())).toList();

    private FieldAccess() {}

    /** Whether the actor's role sees fields of {@code group}. */
    public static boolean sees(Actor a, Group group) {
        return sees(a.role(), group);
    }

    public static boolean sees(String role, Group group) {
        return ROLES.get(group).contains(role);
    }

    /** The groups {@code role} may not see (empty for ADMIN, FINANCE and PLANNER). */
    public static Set<Group> hidden(String role) {
        var hidden = EnumSet.noneOf(Group.class);
        for (var g : Group.values()) if (!sees(role, g)) hidden.add(g);
        return hidden;
    }

    /** The field names {@code role} may not see anywhere (for tests and documentation). */
    public static Set<String> hiddenFields(String role) {
        var hidden = hidden(role);
        var names = new java.util.TreeSet<String>();
        FIELDS.forEach((name, group) -> {
            if (hidden.contains(group)) names.add(name);
        });
        return names;
    }

    /**
     * {@code body} without the fields the actor may not see, for the endpoint with mapping pattern {@code pattern}.
     * Maps and collections are copied where needed; other values are returned as they are. Returns {@code body} itself
     * when the actor sees every group.
     */
    public static Object redact(Actor a, String pattern, Object body) {
        return redact(a.role(), pattern, body);
    }

    public static Object redact(String role, String pattern, Object body) {
        var hidden = hidden(role);
        if (hidden.isEmpty() || body == null) return body;
        var scoped = new ArrayList<Scoped>();
        if (pattern != null) {
            var path = PathContainer.parsePath(pattern);
            for (int i = 0; i < SCOPED.size(); i++) {
                if (hidden.contains(SCOPED.get(i).group())
                        && SCOPED_PATTERNS.get(i).matches(path)) scoped.add(SCOPED.get(i));
            }
        }
        return walk(body, null, hidden, scoped);
    }

    private static Object walk(Object value, String parent, Set<Group> hidden, List<Scoped> scoped) {
        if (value instanceof Map<?, ?> map) {
            var out = new LinkedHashMap<Object, Object>(map.size() * 2);
            for (var e : map.entrySet()) {
                if (e.getKey() instanceof String key && removed(key, parent, hidden, scoped)) continue;
                String name = e.getKey() instanceof String key ? key : null;
                out.put(e.getKey(), walk(e.getValue(), name, hidden, scoped));
            }
            return out;
        }
        if (value instanceof Collection<?> items) {
            var out = new ArrayList<Object>(items.size());
            for (var item : items) out.add(walk(item, parent, hidden, scoped));
            return out;
        }
        return value;
    }

    private static boolean removed(String key, String parent, Set<Group> hidden, List<Scoped> scoped) {
        var group = FIELDS.get(key);
        if (group != null && hidden.contains(group)) return true;
        for (var s : scoped)
            if (s.field().equals(key)
                    && (ANY_PARENT.equals(s.parent()) || s.parent().equals(parent))) return true;
        return false;
    }
}
