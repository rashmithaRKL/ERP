package lk.dexlanka.erp.costing;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.money;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.FieldAccess;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V81 costing read model (ADMIN, FINANCE, PLANNER and VIEWER): standard cost versions and their breakdown, item
 * coverage, price proposals, work-center rates, the manufacturing-order variance register (keyset-paged), one order's
 * variance drill-down, roll-ups by month, product, work center and variance type, the register CSV and the attention
 * figures of the {@code costing} state key. Variances are computed on read by {@link VarianceEngine}; nothing is stored.
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class CostingQuery {
    static final String[] READ = {"FINANCE", "PLANNER", "VIEWER"};
    /** Orders analysed per batch while scanning the register or a roll-up. */
    private static final int BATCH = 100;
    /** Completed orders a roll-up or export covers at most. */
    static final int CAP = 5000;
    /** Completed orders of the month the costing state key analyses at most (EP-1e: flagged when cut). */
    static final int ATTENTION_CAP = 500;

    private final Store s;
    private final VarianceEngine engine;
    private final StandardCostCalculator calc;

    CostingQuery(Store s, VarianceEngine engine, StandardCostCalculator calc) {
        this.s = s;
        this.engine = engine;
        this.calc = calc;
    }

    // ------------------------------------------------------------------ standard cost versions

    private static final String VERSION_SELECT = """
            SELECT v.id,v.number,v.item_id,v.kind,v.status,v.effective_from,v.bom_id,v.bom_revision,v.routing_id,
                   v.routing_revision,v.lot_size,v.scrap_pct,v.price_source,v.material_cost,v.labour_cost,v.overhead_cost,
                   v.unit_cost,v.notes,v.computed_at,v.created_by,v.created_at,v.updated_at,v.approved_by,v.approved_at,
                   v.superseded_by,v.superseded_at,v.cancelled_at,v.warnings::text AS warnings_json,
                   jsonb_array_length(v.warnings) AS warning_count,i.sku,i.name AS item_name,i.type AS item_type,i.uom,i.standard_cost AS item_standard_cost,
                   cu.name AS created_by_name,au.name AS approved_by_name,s2.number AS superseded_by_number
            FROM standard_cost_versions v
            JOIN items i ON i.tenant_id=v.tenant_id AND i.id=v.item_id
            JOIN users cu ON cu.id=v.created_by
            LEFT JOIN users au ON au.id=v.approved_by
            LEFT JOIN standard_cost_versions s2 ON s2.tenant_id=v.tenant_id AND s2.id=v.superseded_by
            """;

    /** Keyset-paged versions, newest first; {@code status} one of DRAFT/APPROVED/SUPERSEDED/CANCELLED or blank. */
    public Map<String, Object> standards(Actor a, String status, String itemId, String q, int limit, String before) {
        a.allow(READ);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        require(
                status == null
                        || status.isBlank()
                        || Set.of("DRAFT", "APPROVED", "SUPERSEDED", "CANCELLED")
                                .contains(status),
                "Unknown status");
        String like = q == null || q.isBlank() ? null : "%" + q.strip().toLowerCase() + "%";
        var rows = s.list(
                VERSION_SELECT + """
                        WHERE v.tenant_id=?
                          AND (?::text IS NULL OR v.status=?)
                          AND (?::text IS NULL OR v.item_id=?)
                          AND (?::text IS NULL OR lower(i.sku) LIKE ? OR lower(i.name) LIKE ? OR lower(v.number) LIKE ?)
                          AND (?::text IS NULL OR (v.created_at,v.id) <
                               (SELECT c.created_at,c.id FROM standard_cost_versions c WHERE c.tenant_id=v.tenant_id AND c.id=?))
                        ORDER BY v.created_at DESC,v.id DESC LIMIT ?""",
                a.tenant(),
                blank(status),
                blank(status),
                blank(itemId),
                blank(itemId),
                like,
                like,
                like,
                like,
                blank(before),
                blank(before),
                limit + 1);
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        var counts = new LinkedHashMap<String, Object>();
        for (var r : s.list(
                "SELECT status,COUNT(*) AS n FROM standard_cost_versions WHERE tenant_id=? GROUP BY status",
                a.tenant())) counts.put(str(r, "status"), r.get("n"));
        return Map.of("items", items, "next", more ? str(items.getLast(), "id") : "", "counts", counts);
    }

    /** One version with its breakdown lines and the item's other versions. */
    public Map<String, Object> standard(Actor a, String id) {
        a.allow(READ);
        var v = s.one(VERSION_SELECT + " WHERE v.tenant_id=? AND v.id=?", a.tenant(), id);
        var lines = s.list("""
                SELECT l.*,i.sku,i.name AS item_name,i.uom,m.code AS machine_code,sv.number AS source_number
                FROM standard_cost_lines l
                LEFT JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                LEFT JOIN machines m ON m.tenant_id=l.tenant_id AND m.id=l.machine_id
                LEFT JOIN standard_cost_versions sv ON sv.tenant_id=l.tenant_id AND sv.id=l.source_version_id
                WHERE l.tenant_id=? AND l.version_id=? ORDER BY l.line_no""", a.tenant(), id);
        var history = s.list("""
                SELECT id,number,status,effective_from,unit_cost,approved_at,created_at FROM standard_cost_versions
                WHERE tenant_id=? AND item_id=? ORDER BY created_at DESC,id DESC LIMIT 50""", a.tenant(), v.get("item_id"));
        var out = new LinkedHashMap<String, Object>(v);
        out.remove("warnings_json");
        out.put("warnings", s.decode("{\"w\":" + str(v, "warnings_json") + "}").get("w"));
        out.put("lines", lines);
        out.put("history", history);
        return out;
    }

    /**
     * Items and their standard coverage (keyset-paged by SKU): the standard in effect today, a pending draft and
     * whether a manufactured standard can be computed (an approved BOM). {@code coverage}: {@code missing} lists the
     * items without a standard in effect today.
     */
    public Map<String, Object> items(Actor a, String type, String coverage, String q, int limit, String after) {
        a.allow(READ);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String like = q == null || q.isBlank() ? null : "%" + q.strip().toLowerCase() + "%";
        boolean missing = "missing".equals(coverage);
        var rows = s.list(
                """
                SELECT i.id,i.sku,i.name,i.type,i.uom,i.standard_cost AS item_standard_cost,
                       EXISTS (SELECT 1 FROM boms b WHERE b.tenant_id=i.tenant_id AND b.product_id=i.id AND b.status='APPROVED') AS has_bom,
                       cur.id AS standard_id,cur.number AS standard_number,cur.kind AS standard_kind,cur.unit_cost,
                       cur.effective_from,d.id AS draft_id,d.number AS draft_number
                FROM items i
                LEFT JOIN LATERAL (SELECT v.* FROM standard_cost_versions v WHERE v.tenant_id=i.tenant_id AND v.item_id=i.id
                                     AND v.status IN ('APPROVED','SUPERSEDED') AND v.effective_from<=?
                                   ORDER BY v.effective_from DESC,v.approved_at DESC,v.id DESC LIMIT 1) cur ON true
                LEFT JOIN standard_cost_versions d ON d.tenant_id=i.tenant_id AND d.item_id=i.id AND d.status='DRAFT'
                WHERE i.tenant_id=? AND i.active AND i.type<>'SPARE_PART'
                  AND (?::text IS NULL OR i.type=?)
                  AND (?::text IS NULL OR lower(i.sku) LIKE ? OR lower(i.name) LIKE ?)
                  AND (NOT ? OR cur.id IS NULL)
                  AND (?::text IS NULL OR i.sku > ?)
                ORDER BY i.sku LIMIT ?""",
                Store.today(),
                a.tenant(),
                blank(type),
                blank(type),
                like,
                like,
                like,
                missing,
                blank(after),
                blank(after),
                limit + 1);
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        return Map.of("items", items, "next", more ? str(items.getLast(), "sku") : "");
    }

    /**
     * What a new standard of an item would start from: its approved BOM revisions and routings (current ones flagged),
     * the standard in effect today, the item master standard cost and, for a purchased standard price, the last
     * approved purchase price and the current average cost of its stock.
     */
    public Map<String, Object> proposal(Actor a, String itemId) {
        a.allow(READ);
        var item = s.one(
                "SELECT id,sku,name,type,uom,standard_cost FROM items WHERE tenant_id=? AND id=?", a.tenant(), itemId);
        var latest = calc.latestBom(a.tenant(), itemId);
        String current = calc.currentRouting(a.tenant(), itemId);
        var boms = s.list(
                "SELECT id,revision,output_qty,yield_factor,created_at FROM boms WHERE tenant_id=? AND product_id=? AND status='APPROVED' ORDER BY created_at DESC,revision DESC",
                a.tenant(),
                itemId);
        var routings = s.list(
                "SELECT id,number,revision,approved_at,(id=?) AS current FROM routings WHERE tenant_id=? AND product_id=? AND status='APPROVED' ORDER BY approved_at DESC",
                current,
                a.tenant(),
                itemId);
        var out = new LinkedHashMap<String, Object>();
        out.put("item", item);
        out.put(
                "kind",
                latest != null && Set.of("FINISHED_GOOD", "SEMI_FINISHED").contains(str(item, "type"))
                        ? "MANUFACTURED"
                        : "PURCHASED");
        out.put("boms", boms);
        out.put("default_bom_id", latest == null ? null : latest.get("id"));
        out.put("default_lot_size", latest == null ? null : latest.get("output_qty"));
        out.put("routings", routings);
        out.put("current_routing_id", current);
        var effective = calc.inEffect(a.tenant(), itemId, Store.today());
        out.put(
                "in_effect",
                effective == null
                        ? null
                        : Map.of(
                                "id", effective.get("id"),
                                "number", effective.get("number"),
                                "unit_cost", effective.get("unit_cost"),
                                "effective_from", str(effective, "effective_from")));
        out.put("item_standard_cost", item.get("standard_cost"));
        out.put("last_purchase_price", lastPurchasePrice(a.tenant(), itemId));
        out.put("average_cost", averageCost(a.tenant(), itemId));
        return out;
    }

    /** Base-unit price of the item's latest approved purchase order line, or null. */
    BigDecimal lastPurchasePrice(String tenant, String itemId) {
        var rows = s.list("""
                SELECT l.base_unit_cost FROM purchase_order_lines l
                JOIN purchase_orders p ON p.tenant_id=l.tenant_id AND in_company(p.company_id) AND p.id=l.purchase_order_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? AND p.status IN ('APPROVED','PARTIAL','RECEIVED','CLOSED')
                ORDER BY COALESCE(p.approved_at,p.created_at) DESC,l.line_no DESC LIMIT 1""", tenant, itemId);
        return rows.isEmpty() ? null : dec(rows.getFirst().get("base_unit_cost"));
    }

    /** Value-weighted average cost of the item's stock on hand, or null without stock. */
    BigDecimal averageCost(String tenant, String itemId) {
        var r = s.one("""
                SELECT COALESCE(SUM(b.quantity),0) AS q,COALESCE(SUM(b.value_amount),0) AS v FROM stock_balances b
                JOIN lots l ON l.tenant_id=b.tenant_id AND in_company(l.company_id) AND l.id=b.lot_id WHERE b.tenant_id=? AND in_company(b.company_id) AND l.item_id=? AND b.quantity>0""", tenant, itemId);
        BigDecimal q = dec(r.get("q"));
        return q.signum() == 0 ? null : dec(r.get("v")).divide(q, 6, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ work-center rates

    private static final String RATES = """
            SELECT m.id,m.code,m.name,m.kind,m.hourly_rate,r.standard_rate,COALESCE(r.standard_rate,m.hourly_rate) AS rate,
                   COALESCE(r.overhead_basis,'NONE') AS overhead_basis,COALESCE(r.overhead_rate,0) AS overhead_rate,
                   r.updated_at,u.name AS updated_by_name
            FROM machines m
            LEFT JOIN costing_work_center_rates r ON r.tenant_id=m.tenant_id AND r.machine_id=m.id
            LEFT JOIN users u ON u.id=r.updated_by
            """;

    public Map<String, Object> workCenters(Actor a) {
        a.allow(READ);
        var rows = s.list(RATES + " WHERE m.tenant_id=? ORDER BY m.code", a.tenant());
        rows.forEach(r -> r.put("overhead_per_hour", StandardCostCalculator.overheadPerHour(r)));
        return Map.of("items", rows);
    }

    public Map<String, Object> workCenter(Actor a, String machineId) {
        a.allow(READ);
        var r = new LinkedHashMap<>(s.one(RATES + " WHERE m.tenant_id=? AND m.id=?", a.tenant(), machineId));
        r.put("overhead_per_hour", StandardCostCalculator.overheadPerHour(r));
        return r;
    }

    // ------------------------------------------------------------------ variances

    /** Register and roll-up filters. Months are {@code yyyy-MM} of the order's last output (Asia/Colombo). */
    public record Filter(
            String from,
            String to,
            String productId,
            String workCenterId,
            String type,
            String scope,
            boolean unfavourable,
            BigDecimal minPct) {
        LocalDate start() {
            return from == null || from.isBlank() ? null : month(from).atDay(1);
        }

        LocalDate end() {
            return to == null || to.isBlank() ? null : month(to).atEndOfMonth();
        }

        void check() {
            require(
                    scope == null || Set.of("completed", "in_progress", "all").contains(scope),
                    "Scope must be completed, in_progress or all");
            require(type == null || type.isBlank() || VarianceEngine.TYPES.contains(type), "Unknown variance type");
            if (start() != null && end() != null) require(!start().isAfter(end()), "The period ends before it starts");
        }

        boolean matches(VarianceEngine.Analysis an) {
            if (type != null && !type.isBlank()) {
                if (!an.hasStandard()) return false;
                @SuppressWarnings("unchecked")
                var byType = (Map<String, BigDecimal>) an.row().get("by_type");
                if (byType.getOrDefault(type, BigDecimal.ZERO).signum() == 0) return false;
            }
            if (workCenterId != null && !workCenterId.isBlank()) {
                boolean at = an.hasStandard()
                        ? an.lines().stream()
                                .anyMatch(l -> workCenterId.equals(l.workCenterId())
                                        && l.amount().signum() != 0)
                        : workCenterId.equals(an.row().get("machine_id"));
                if (!at) return false;
            }
            if (unfavourable && (!an.hasStandard() || an.variance().signum() <= 0)) return false;
            if (minPct != null) {
                Object pct = an.row().get("variance_pct");
                if (pct == null || ((BigDecimal) pct).compareTo(minPct) < 0) return false;
            }
            return true;
        }
    }

    static YearMonth month(String value) {
        try {
            return YearMonth.parse(value);
        } catch (DateTimeParseException e) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "Months are written yyyy-MM");
        }
    }

    /** Candidate orders (with output) in register order, after {@code before}, at most {@code limit}. */
    private List<Map<String, Object>> candidates(Actor a, Filter f, String before, int limit) {
        String scope = f.scope() == null ? "completed" : f.scope();
        String statusClause = switch (scope) {
            case "completed" -> " AND o.status IN ('QUALITY_REVIEW','COMPLETED','CLOSED')";
            case "in_progress" -> " AND o.status NOT IN ('QUALITY_REVIEW','COMPLETED','CLOSED')";
            default -> "";
        };
        return s.list(
                VarianceEngine.ORDERS
                        + " WHERE o.tenant_id=?"
                        + statusClause
                        + " AND (?::date IS NULL OR (x.last_output_at AT TIME ZONE 'Asia/Colombo')::date>=?::date)"
                        + " AND (?::date IS NULL OR (x.last_output_at AT TIME ZONE 'Asia/Colombo')::date<=?::date)"
                        + " AND (?::text IS NULL OR o.product_id=?)"
                        + " AND (?::text IS NULL OR (x.last_output_at,o.id) <"
                        + " ((SELECT MAX(p.created_at) FROM production_actuals p WHERE p.tenant_id=o.tenant_id AND in_company(p.company_id) AND p.order_id=?),?))"
                        + " ORDER BY x.last_output_at DESC,o.id DESC LIMIT ?",
                a.tenant(),
                a.tenant(),
                f.start(),
                f.start(),
                f.end(),
                f.end(),
                blank(f.productId()),
                blank(f.productId()),
                blank(before),
                blank(before),
                blank(before),
                limit);
    }

    /** Scans the matching analyses in register order, stopping after {@code max} matches. */
    private List<VarianceEngine.Analysis> scan(Actor a, Filter f, String before, int max) {
        var out = new ArrayList<VarianceEngine.Analysis>();
        String cursor = blank(before);
        while (out.size() < max) {
            var batch = candidates(a, f, cursor, BATCH);
            if (batch.isEmpty()) break;
            for (var an : engine.analyse(a.tenant(), batch)) {
                if (f.matches(an)) out.add(an);
                if (out.size() >= max) break;
            }
            if (batch.size() < BATCH) break;
            cursor = str(batch.getLast(), "id");
        }
        return out;
    }

    /** The variance register: one row per order with output, latest output first, keyset-paged by order id. */
    public Map<String, Object> orders(Actor a, Filter f, int limit, String before) {
        a.allow(READ);
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        f.check();
        var found = scan(a, f, before, limit + 1);
        boolean more = found.size() > limit;
        var page = more ? found.subList(0, limit) : found;
        var items = page.stream().map(VarianceEngine.Analysis::row).toList();
        return Map.of("items", items, "next", more ? str(items.getLast(), "id") : "");
    }

    /** One order's variance drill-down: totals by type, materials, operations and every driver line. */
    public Map<String, Object> order(Actor a, String id) {
        a.allow(READ);
        var o = s.one(
                "SELECT id,number,status FROM manufacturing_orders WHERE tenant_id=? AND in_company(manufacturing_orders.company_id) AND id=?",
                a.tenant(),
                id);
        var rows = s.list(VarianceEngine.ORDERS + " WHERE o.tenant_id=? AND o.id=?", a.tenant(), a.tenant(), id);
        if (rows.isEmpty()) {
            var out = new LinkedHashMap<String, Object>();
            out.put("id", o.get("id"));
            out.put("number", o.get("number"));
            out.put("status", o.get("status"));
            out.put("analysis", "NO_OUTPUT");
            return out;
        }
        var an = engine.analyse(a.tenant(), rows).getFirst();
        var out = new LinkedHashMap<String, Object>(an.row());
        out.put(
                "analysis",
                an.hasStandard()
                        ? (Boolean.TRUE.equals(an.row().get("partial")) ? "PARTIAL" : "COMPLETE")
                        : "NO_STANDARD");
        out.put("materials", an.materials());
        out.put("operations", an.operations());
        out.put(
                "lines",
                an.lines().stream()
                        .filter(l -> l.amount().signum() != 0)
                        .map(l -> {
                            var m = new LinkedHashMap<String, Object>();
                            m.put("type", l.type());
                            m.put("work_center_id", l.workCenterId());
                            m.put("key", l.key());
                            m.put("label", l.label());
                            m.put("amount", l.amount());
                            return m;
                        })
                        .toList());
        return out;
    }

    /**
     * Roll-up of the matching orders (default: completed orders whose last output falls in the last six months) by
     * {@code month}, {@code product}, {@code workCenter} or variance {@code type}: actual, standard and variance with %
     * of standard, the amounts per variance type and the top three drivers of each group. {@code totals} equal the sums
     * of the register rows of the same filter; orders without an applicable standard are counted separately.
     */
    public Map<String, Object> rollup(Actor a, String groupBy, Filter f) {
        a.allow(READ);
        require(
                Set.of("month", "product", "workCenter", "type").contains(groupBy),
                "Group by month, product, workCenter or type");
        f = defaultPeriod(f);
        f.check();
        require(!f.end().isAfter(f.start().plusMonths(24)), "Choose a period of at most 24 months");
        var all = scan(a, f, null, CAP + 1);
        boolean truncated = all.size() > CAP;
        if (truncated) all = all.subList(0, CAP);
        var with = all.stream().filter(VarianceEngine.Analysis::hasStandard).toList();

        var totals = new Group("total", "All orders");
        for (var an : with) totals.addOrder(an, an.lines(), an.parts());
        var groups = new LinkedHashMap<String, Group>();
        switch (groupBy) {
            case "month" -> {
                for (var an : with) {
                    String key = an.completedOn().substring(0, 7);
                    groups.computeIfAbsent(key, k -> new Group(k, k)).addOrder(an, an.lines(), an.parts());
                }
            }
            case "product" -> {
                for (var an : with)
                    groups.computeIfAbsent(
                                    str(an.row(), "product_id"),
                                    k -> new Group(k, str(an.row(), "sku") + " · " + str(an.row(), "product")))
                            .addOrder(an, an.lines(), an.parts());
            }
            case "workCenter" -> {
                var codes = new HashMap<String, String>();
                for (var r : s.list("SELECT id,code,name FROM machines WHERE tenant_id=?", a.tenant()))
                    codes.put(str(r, "id"), str(r, "code") + " · " + str(r, "name"));
                for (var an : with) {
                    var wcs = new HashSet<String>();
                    an.lines().forEach(l -> wcs.add(l.workCenterId()));
                    an.parts().forEach(p -> wcs.add(p.workCenterId()));
                    for (String wc : wcs)
                        groups.computeIfAbsent(wc, k -> new Group(k, codes.getOrDefault(k, k)))
                                .addOrder(
                                        an,
                                        an.lines().stream()
                                                .filter(l -> wc.equals(l.workCenterId()))
                                                .toList(),
                                        an.parts().stream()
                                                .filter(p -> wc.equals(p.workCenterId()))
                                                .toList());
                }
            }
            default -> {
                for (String t : VarianceEngine.TYPES) {
                    var g = new Group(t, t);
                    for (var an : with)
                        g.addOrder(
                                an,
                                an.lines().stream()
                                        .filter(l -> t.equals(l.type()))
                                        .toList(),
                                List.of());
                    g.standard = totals.standard;
                    groups.put(t, g);
                }
            }
        }
        var rows = new ArrayList<Map<String, Object>>();
        var ordered = new ArrayList<>(groups.values());
        if (groupBy.equals("month")) ordered.sort(Comparator.comparing((Group g) -> g.key));
        else if (!groupBy.equals("type"))
            ordered.sort(Comparator.comparing((Group g) -> g.variance.abs()).reversed());
        for (var g : ordered) rows.add(g.json(groupBy.equals("type")));
        var out = new LinkedHashMap<String, Object>();
        out.put("group_by", groupBy);
        out.put("from", f.from());
        out.put("to", f.to());
        out.put("items", rows);
        out.put("totals", totals.json(false));
        out.put("no_standard_orders", all.size() - with.size());
        out.put("truncated", truncated);
        return out;
    }

    private static Filter defaultPeriod(Filter f) {
        String to = f.to() == null || f.to().isBlank()
                ? YearMonth.from(Store.today()).toString()
                : f.to();
        String from = f.from() == null || f.from().isBlank()
                ? month(to).minusMonths(5).toString()
                : f.from();
        return new Filter(from, to, f.productId(), f.workCenterId(), f.type(), f.scope(), f.unfavourable(), f.minPct());
    }

    /** One roll-up group: sums of the drivers and standard parts of its orders, and its drivers for the top list. */
    private static final class Group {
        final String key, label;
        final Set<String> orders = new HashSet<>();
        BigDecimal standard = BigDecimal.ZERO, variance = BigDecimal.ZERO;
        final Map<String, BigDecimal> byType = new LinkedHashMap<>();
        final Map<String, Object[]> drivers = new HashMap<>();

        Group(String key, String label) {
            this.key = key;
            this.label = label;
            for (var t : VarianceEngine.TYPES) byType.put(t, BigDecimal.ZERO.setScale(6));
        }

        void addOrder(VarianceEngine.Analysis an, List<VarianceEngine.Line> lines, List<VarianceEngine.Part> parts) {
            boolean any = false;
            for (var l : lines) {
                if (l.amount().signum() == 0) continue;
                any = true;
                variance = variance.add(l.amount());
                byType.merge(l.type(), l.amount(), BigDecimal::add);
                String dk = l.type() + "|" + l.label();
                var d = drivers.computeIfAbsent(
                        dk, k -> new Object[] {l.type(), l.label(), BigDecimal.ZERO, new HashSet<String>()});
                d[2] = ((BigDecimal) d[2]).add(l.amount());
                @SuppressWarnings("unchecked")
                var ids = (Set<String>) d[3];
                ids.add(str(an.row(), "id"));
            }
            for (var p : parts) {
                standard = standard.add(p.amount());
                if (p.amount().signum() != 0) any = true;
            }
            if (any) orders.add(str(an.row(), "id"));
        }

        Map<String, Object> json(boolean typeRow) {
            var m = new LinkedHashMap<String, Object>();
            BigDecimal std = money(standard);
            m.put("key", key);
            m.put("label", label);
            m.put("orders", orders.size());
            m.put("standard", std);
            m.put("actual", typeRow ? null : std.add(variance));
            m.put("variance", variance);
            m.put(
                    "variance_pct",
                    std.signum() == 0
                            ? null
                            : variance.multiply(BigDecimal.valueOf(100)).divide(std, 2, RoundingMode.HALF_UP));
            m.put("favourable", variance.signum() <= 0);
            m.put("by_type", byType);
            m.put(
                    "top_drivers",
                    drivers.values().stream()
                            .sorted(Comparator.comparing((Object[] d) -> ((BigDecimal) d[2]).abs())
                                    .reversed())
                            .limit(3)
                            .map(d -> Map.of(
                                    "type", d[0], "label", d[1], "amount", d[2], "orders", ((Set<?>) d[3]).size()))
                            .toList());
            return m;
        }
    }

    // ------------------------------------------------------------------ CSV

    /**
     * The register for a filter as CSV (at most {@link #CAP} orders); the controller audits the download. EP-1a: a role
     * outside the COST group ({@link FieldAccess}) gets the same rows without the money columns (standard and actual
     * cost, the variance and its drivers), as the JSON register leaves those fields out for it.
     */
    public String csv(Actor a, Filter f) {
        a.allow(READ);
        f.check();
        boolean money = FieldAccess.sees(a, FieldAccess.Group.COST);
        var all = scan(a, f, null, CAP + 1);
        var out = new StringBuilder();
        var head = new ArrayList<>(List.of(
                "Order",
                "SKU",
                "Product",
                "Status",
                "Partial",
                "Work center",
                "Started",
                "Last output",
                "Good",
                "Scrap",
                "Standard",
                "Standard effective"));
        if (money)
            head.addAll(List.of("Standard unit cost", "Actual cost", "Standard cost of good output", "Variance"));
        head.add("Variance %");
        if (money) VarianceEngine.TYPES.forEach(head::add);
        out.append(String.join(",", head.stream().map(CostingQuery::cell).toList()))
                .append("\r\n");
        var keys = new ArrayList<>(List.of(
                "number",
                "sku",
                "product",
                "status",
                "partial",
                "work_center",
                "start_date",
                "completed_on",
                "good_qty",
                "scrap_qty",
                "standard_number",
                "standard_effective_from"));
        if (money) keys.addAll(List.of("standard_unit_cost", "actual_cost", "standard_cost", "variance"));
        keys.add("variance_pct");
        for (var an : all.subList(0, Math.min(all.size(), CAP))) {
            var r = an.row();
            var cells = new ArrayList<String>();
            for (var k : keys) cells.add(cell(r.get(k)));
            if (money) {
                @SuppressWarnings("unchecked")
                var byType = (Map<String, BigDecimal>) r.get("by_type");
                for (var t : VarianceEngine.TYPES) cells.add(byType.containsKey(t) ? cell(byType.get(t)) : "");
            }
            out.append(String.join(",", cells)).append("\r\n");
        }
        if (all.size() > CAP)
            out.append(cell("Only the first " + CAP + " orders are listed")).append("\r\n");
        return out.toString();
    }

    static String cell(Object v) {
        if (v == null) return "";
        String text = v instanceof BigDecimal b ? b.toPlainString() : v.toString();
        // CSV injection: a leading formula character is neutralized.
        if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0 && !(v instanceof BigDecimal)) text = "'" + text;
        return "\"" + text.replace("\"", "\"\"") + "\"";
    }

    // ------------------------------------------------------------------ attention (state key)

    /**
     * The {@code costing} state key: completed orders of the current month (by last output, Asia/Colombo) and how many
     * of them have an unfavourable variance above {@code thresholdPct} % of standard, the five largest, and the active
     * finished/semi-finished items with an approved BOM but no standard cost in effect today.
     */
    Map<String, Object> attention(Actor a, BigDecimal thresholdPct) {
        YearMonth month = YearMonth.from(Store.today());
        var f = new Filter(month.toString(), month.toString(), null, null, null, "completed", false, null);
        // EP-1e: at most ATTENTION_CAP orders are analysed; "truncated" says when the month has more.
        var scanned = scan(a, f, null, ATTENTION_CAP + 1);
        boolean truncated = scanned.size() > ATTENTION_CAP;
        var all = truncated ? scanned.subList(0, ATTENTION_CAP) : scanned;
        var flagged = all.stream()
                .filter(VarianceEngine.Analysis::hasStandard)
                .filter(an -> an.variance().signum() > 0
                        && an.row().get("variance_pct") != null
                        && ((BigDecimal) an.row().get("variance_pct")).compareTo(thresholdPct) > 0)
                .sorted(Comparator.comparing((VarianceEngine.Analysis an) ->
                                (BigDecimal) an.row().get("variance_pct"))
                        .reversed())
                .toList();
        var missing = s.one("""
                SELECT COUNT(*) AS n FROM items i
                WHERE i.tenant_id=? AND i.active AND i.type IN ('FINISHED_GOOD','SEMI_FINISHED')
                  AND EXISTS (SELECT 1 FROM boms b WHERE b.tenant_id=i.tenant_id AND b.product_id=i.id AND b.status='APPROVED')
                  AND NOT EXISTS (SELECT 1 FROM standard_cost_versions v WHERE v.tenant_id=i.tenant_id AND v.item_id=i.id
                                    AND v.status IN ('APPROVED','SUPERSEDED') AND v.effective_from<=?)""", a.tenant(), Store.today());
        Function<VarianceEngine.Analysis, Map<String, Object>> brief = an -> {
            var m = new LinkedHashMap<String, Object>();
            for (var k : List.of("id", "number", "sku", "product", "variance", "variance_pct", "completed_on"))
                m.put(k, an.row().get(k));
            return m;
        };
        var out = new LinkedHashMap<String, Object>();
        out.put("month", month.toString());
        out.put("threshold_pct", thresholdPct);
        out.put("completed_orders", all.size());
        out.put("without_standard", all.stream().filter(an -> !an.hasStandard()).count());
        out.put("unfavourable_orders", flagged.size());
        out.put("unfavourable", flagged.stream().limit(5).map(brief).toList());
        out.put("items_without_standard", ((Number) missing.get("n")).longValue());
        out.put(
                "drafts",
                ((Number) s.one(
                                        "SELECT COUNT(*) AS n FROM standard_cost_versions WHERE tenant_id=? AND status='DRAFT'",
                                        a.tenant())
                                .get("n"))
                        .longValue());
        out.put("truncated", truncated);
        return out;
    }

    static String blank(String v) {
        return v == null || v.isBlank() ? null : v;
    }
}
