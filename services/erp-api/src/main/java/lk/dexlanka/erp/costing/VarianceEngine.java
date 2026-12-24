package lk.dexlanka.erp.costing;

import static lk.dexlanka.erp.costing.StandardCostCalculator.MC;
import static lk.dexlanka.erp.costing.StandardCostCalculator.SIXTY;
import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.money;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * V81 variance analysis of manufacturing orders (read model). The actual cost of an order is exactly what the existing
 * actual costing posted ({@code material_cost + conversion_cost}: FIFO material issues and the labour/machine cost
 * entered with each output); its standard cost is the good output × the unit cost of the item's standard in effect on
 * the order's start date. The difference is split into drivers whose amounts add up to it exactly (amounts are positive
 * when unfavourable, negative when favourable), with notation G = good output, S = scrap, Ga = G + S (actual gross
 * output) and, per standard line, q/p the component quantity per gross unit and its price, su/r the setup minutes per
 * lot and run minutes per gross unit, R/h the labour/machine and overhead rates per hour, cpu/ohpu the line's unit
 * cost and overhead per good unit:
 *
 * <ul>
 *   <li>MATERIAL_PRICE = actual cost − actual quantity × p; MATERIAL_USAGE = (actual quantity − q × Ga) × p;
 *       components not in the standard: SUBSTITUTION = actual quantity × their own standard price (price variance on
 *       the rest), or the whole actual cost when they have none;
 *   <li>LABOUR_RATE = actual conversion cost − actual minutes at standard rates (allocated to operations by their
 *       share); SETUP_EFFICIENCY = (actual − standard setup minutes) × R ÷ 60; RUN_EFFICIENCY = (actual run minutes −
 *       r × Ga) × R ÷ 60; orders without time logs take the standard minutes for their output (efficiency 0, the whole
 *       difference is a rate/spending variance);
 *   <li>OVERHEAD_EFFICIENCY = (actual − standard minutes) × h ÷ 60; OVERHEAD_SPENDING = − actual minutes × h ÷ 60
 *       (actual costing posts no overhead, so the overhead the standard expects on the actual hours is not in the
 *       actual cost);
 *   <li>LOT_SIZE = one setup at standard − the setup share of the good output (G ÷ lot size);
 *   <li>YIELD = the standard cost of the actual gross output (material and run, at standard) − the standard cost of the
 *       good output: positive when more units were scrapped than the standard expects;
 *   <li>UNEXPLAINED = (actual − standard) − Σ of the drivers at full precision, rounded to 6 decimals: zero in normal
 *       cases, otherwise a material issue whose ledger value differs from the order's material cost. The drivers are
 *       rounded to 6 decimals and that rounding (millionths of a rupee) is added to the largest one.
 * </ul>
 */
@Component
class VarianceEngine {
    static final List<String> TYPES = List.of(
            "MATERIAL_PRICE",
            "MATERIAL_USAGE",
            "SUBSTITUTION",
            "LABOUR_RATE",
            "SETUP_EFFICIENCY",
            "RUN_EFFICIENCY",
            "OVERHEAD_EFFICIENCY",
            "OVERHEAD_SPENDING",
            "LOT_SIZE",
            "YIELD",
            "UNEXPLAINED");
    /** All output posted: the order is complete for costing (still in quality review or closed). */
    static final Set<String> DONE = Set.of("QUALITY_REVIEW", "COMPLETED", "CLOSED");

    /**
     * The orders the variance read model knows: every order with posted output (production_actuals), with its start
     * date (Asia/Colombo), last output time and completion date. Callers append {@code WHERE}/{@code ORDER BY}.
     */
    static final String ORDERS = """
            SELECT o.id,o.number,o.product_id,i.sku,i.name AS product,i.uom,o.status,o.quantity,o.good_qty,o.scrap_qty,
                   o.material_cost,o.conversion_cost,o.wip_cost,o.machine_id,m.code AS work_center,o.routing_id,
                   COALESCE((o.started_at AT TIME ZONE 'Asia/Colombo')::date,(o.created_at AT TIME ZONE 'Asia/Colombo')::date) AS start_date,
                   x.last_output_at,(x.last_output_at AT TIME ZONE 'Asia/Colombo')::date AS completed_on
            FROM manufacturing_orders o
            JOIN (SELECT order_id,MAX(created_at) AS last_output_at FROM production_actuals WHERE tenant_id=? AND in_company(production_actuals.company_id) GROUP BY order_id) x
              ON x.order_id=o.id
            JOIN items i ON i.tenant_id=o.tenant_id AND in_company(o.company_id) AND i.id=o.product_id
            JOIN machines m ON m.tenant_id=o.tenant_id AND m.id=o.machine_id
            """;

    /** One driver amount (unrounded until {@link #analyse} rounds it) attributed to a work center. */
    record Line(String type, String workCenterId, String key, String label, BigDecimal amount) {}

    /** The standard cost of the good output attributed to a work center. */
    record Part(String workCenterId, BigDecimal amount) {}

    record Analysis(
            Map<String, Object> row,
            List<Line> lines,
            List<Part> parts,
            List<Map<String, Object>> materials,
            List<Map<String, Object>> operations) {
        boolean hasStandard() {
            return Boolean.TRUE.equals(row.get("has_standard"));
        }

        BigDecimal variance() {
            return row.get("variance") == null ? null : (BigDecimal) row.get("variance");
        }

        BigDecimal standard() {
            return (BigDecimal) row.get("standard_cost");
        }

        String completedOn() {
            return str(row, "completed_on");
        }
    }

    private final Store s;
    private final StandardCostCalculator calc;

    VarianceEngine(Store s, StandardCostCalculator calc) {
        this.s = s;
        this.calc = calc;
    }

    /** Analyses a batch of order rows selected with {@link #ORDERS}. */
    List<Analysis> analyse(String tenant, List<Map<String, Object>> orders) {
        if (orders.isEmpty()) return List.of();
        String numbers =
                String.join(",", orders.stream().map(o -> str(o, "number")).toList());
        String ids = String.join(",", orders.stream().map(o -> str(o, "id")).toList());
        String products = String.join(
                ",", orders.stream().map(o -> str(o, "product_id")).distinct().toList());

        var issues = new HashMap<String, List<Map<String, Object>>>();
        for (var r : s.list("""
                SELECT l.reference,l.item_id,i.sku,i.name,i.uom,-SUM(l.delta) AS quantity,-SUM(l.value_delta) AS cost
                FROM stock_ledger l JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.reason='MATERIAL_ISSUE' AND l.reference=ANY(string_to_array(?,','))
                GROUP BY l.reference,l.item_id,i.sku,i.name,i.uom ORDER BY i.sku""", tenant, numbers))
            issues.computeIfAbsent(str(r, "reference"), k -> new ArrayList<>()).add(r);

        var logs = new HashMap<String, List<Map<String, Object>>>();
        for (var r : s.list("""
                SELECT l.order_id,op.seq,op.name,l.machine_id,m.code,l.activity,SUM(l.minutes) AS minutes
                FROM mo_operation_time_logs l
                JOIN mo_operations op ON op.tenant_id=l.tenant_id AND in_company(op.company_id) AND op.id=l.operation_id
                JOIN machines m ON m.tenant_id=l.tenant_id AND m.id=l.machine_id
                WHERE l.tenant_id=? AND in_company(l.company_id) AND l.order_id=ANY(string_to_array(?,',')) AND l.ended_at IS NOT NULL
                GROUP BY l.order_id,op.seq,op.name,l.machine_id,m.code,l.activity ORDER BY op.seq""", tenant, ids))
            logs.computeIfAbsent(str(r, "order_id"), k -> new ArrayList<>()).add(r);

        var versions = new HashMap<String, List<Map<String, Object>>>();
        for (var r : s.list("""
                SELECT * FROM standard_cost_versions
                WHERE tenant_id=? AND status IN ('APPROVED','SUPERSEDED') AND item_id=ANY(string_to_array(?,','))
                ORDER BY effective_from DESC,approved_at DESC,id DESC""", tenant, products))
            versions.computeIfAbsent(str(r, "item_id"), k -> new ArrayList<>()).add(r);

        var chosen = new LinkedHashMap<String, Map<String, Object>>();
        for (var o : orders) {
            var v = select(versions.get(str(o, "product_id")), LocalDate.parse(str(o, "start_date")));
            if (v != null) chosen.put(str(o, "id"), v);
        }
        var stdLines = new HashMap<String, List<Map<String, Object>>>();
        if (!chosen.isEmpty())
            for (var r : s.list(
                    """
                    SELECT l.*,i.sku,i.name AS item_name,i.uom,m.code AS machine_code
                    FROM standard_cost_lines l
                    LEFT JOIN items i ON i.tenant_id=l.tenant_id AND i.id=l.item_id
                    LEFT JOIN machines m ON m.tenant_id=l.tenant_id AND m.id=l.machine_id
                    WHERE l.tenant_id=? AND l.version_id=ANY(string_to_array(?,',')) ORDER BY l.line_no""",
                    tenant,
                    String.join(
                            ",",
                            chosen.values().stream()
                                    .map(v -> str(v, "id"))
                                    .distinct()
                                    .toList())))
                stdLines.computeIfAbsent(str(r, "version_id"), k -> new ArrayList<>())
                        .add(r);

        var rates = new HashMap<String, Map<String, Object>>();
        for (var r : s.list("""
                SELECT m.id,m.code,COALESCE(r.standard_rate,m.hourly_rate) AS rate,
                       COALESCE(r.overhead_basis,'NONE') AS overhead_basis,COALESCE(r.overhead_rate,0) AS overhead_rate
                FROM machines m LEFT JOIN costing_work_center_rates r ON r.tenant_id=m.tenant_id AND r.machine_id=m.id
                WHERE m.tenant_id=?""", tenant)) rates.put(str(r, "id"), r);

        var componentPrices = new HashMap<String, Map<String, Object>>();
        var out = new ArrayList<Analysis>();
        for (var o : orders) {
            var v = chosen.get(str(o, "id"));
            out.add(
                    v == null
                            ? withoutStandard(o)
                            : analyse(
                                    tenant,
                                    o,
                                    v,
                                    stdLines.getOrDefault(str(v, "id"), List.of()),
                                    issues.getOrDefault(str(o, "number"), List.of()),
                                    logs.getOrDefault(str(o, "id"), List.of()),
                                    rates,
                                    componentPrices));
        }
        return out;
    }

    /** The version in effect on {@code on} among an item's versions (sorted latest effective first). */
    static Map<String, Object> select(List<Map<String, Object>> versions, LocalDate on) {
        if (versions == null) return null;
        for (var v : versions) if (!LocalDate.parse(str(v, "effective_from")).isAfter(on)) return v;
        return null;
    }

    private static Map<String, Object> header(Map<String, Object> o) {
        var row = new LinkedHashMap<String, Object>();
        for (var k : List.of(
                "id",
                "number",
                "product_id",
                "sku",
                "product",
                "uom",
                "status",
                "quantity",
                "good_qty",
                "scrap_qty",
                "machine_id",
                "work_center",
                "start_date",
                "completed_on"))
            row.put(k, o.get(k) == null ? null : o.get(k) instanceof Number ? o.get(k) : str(o, k));
        row.put("partial", !DONE.contains(str(o, "status")));
        BigDecimal actual = dec(o.get("material_cost")).add(dec(o.get("conversion_cost")));
        row.put("material_cost", dec(o.get("material_cost")));
        row.put("conversion_cost", dec(o.get("conversion_cost")));
        row.put("wip_cost", dec(o.get("wip_cost")));
        row.put("actual_cost", actual);
        BigDecimal good = dec(o.get("good_qty"));
        row.put("actual_unit_cost", good.signum() == 0 ? null : actual.divide(good, 6, RoundingMode.HALF_UP));
        return row;
    }

    private static Analysis withoutStandard(Map<String, Object> o) {
        var row = header(o);
        row.put("has_standard", false);
        row.put("standard_id", null);
        row.put("standard_number", null);
        row.put("standard_status", null);
        row.put("standard_effective_from", null);
        row.put("standard_unit_cost", null);
        row.put("standard_cost", null);
        row.put("variance", null);
        row.put("variance_pct", null);
        row.put("favourable", null);
        row.put("timed", null);
        row.put("by_type", Map.of());
        return new Analysis(row, List.of(), List.of(), List.of(), List.of());
    }

    private Analysis analyse(
            String tenant,
            Map<String, Object> o,
            Map<String, Object> v,
            List<Map<String, Object>> std,
            List<Map<String, Object>> issued,
            List<Map<String, Object>> logged,
            Map<String, Map<String, Object>> rates,
            Map<String, Map<String, Object>> componentPrices) {
        BigDecimal g = dec(o.get("good_qty"));
        BigDecimal gross = g.add(dec(o.get("scrap_qty")));
        String orderWc = str(o, "machine_id");
        String orderWcCode = str(o, "work_center");
        LocalDate start = LocalDate.parse(str(o, "start_date"));
        var lines = new ArrayList<Line>();
        var parts = new ArrayList<Part>();
        var materials = new ArrayList<Map<String, Object>>();
        var operations = new ArrayList<Map<String, Object>>();

        // ---------------------------------------------------------------- materials
        var actualByItem = new LinkedHashMap<String, Map<String, Object>>();
        for (var r : issued) actualByItem.put(str(r, "item_id"), r);
        var seen = new java.util.HashSet<String>();
        for (var l : std) {
            if (!"MATERIAL".equals(l.get("element"))) continue;
            String item = str(l, "item_id");
            seen.add(item);
            var a = actualByItem.get(item);
            BigDecimal aq = a == null ? BigDecimal.ZERO : dec(a.get("quantity"));
            BigDecimal ac = a == null ? BigDecimal.ZERO : dec(a.get("cost"));
            BigDecimal q = dec(l.get("quantity")), p = dec(l.get("price")), cpu = dec(l.get("cost_per_unit"));
            BigDecimal stdQty = q.multiply(gross, MC);
            BigDecimal sc = g.multiply(cpu, MC);
            BigDecimal price = ac.subtract(aq.multiply(p, MC), MC);
            BigDecimal usage = aq.subtract(stdQty, MC).multiply(p, MC);
            BigDecimal yield = stdQty.multiply(p, MC).subtract(sc, MC);
            String label = str(l, "sku");
            lines.add(new Line("MATERIAL_PRICE", orderWc, item, label, price));
            lines.add(new Line("MATERIAL_USAGE", orderWc, item, label, usage));
            lines.add(new Line("YIELD", orderWc, item, label, yield));
            parts.add(new Part(orderWc, sc));
            var m = material(l, aq, ac);
            m.put("in_standard", true);
            m.put("standard_quantity", money(stdQty));
            m.put("standard_quantity_good", money(q.multiply(g, MC).divide(yieldFactor(v), MC)));
            m.put("standard_price", p);
            m.put("price_source", str(l, "price_source"));
            m.put("standard_cost", money(sc));
            m.put("price_variance", money(price));
            m.put("usage_variance", money(usage));
            m.put("yield_variance", money(yield));
            m.put("substitution_variance", BigDecimal.ZERO.setScale(6));
            m.put("variance", money(price).add(money(usage)).add(money(yield)));
            materials.add(m);
        }
        for (var a : issued) {
            String item = str(a, "item_id");
            if (seen.contains(item)) continue;
            BigDecimal aq = dec(a.get("quantity")), ac = dec(a.get("cost"));
            var priced = componentPrices.computeIfAbsent(item + "@" + start, k -> calc.inEffect(tenant, item, start));
            BigDecimal p = priced == null ? null : dec(priced.get("unit_cost"));
            BigDecimal price = p == null ? BigDecimal.ZERO : ac.subtract(aq.multiply(p, MC), MC);
            BigDecimal sub = p == null ? ac : aq.multiply(p, MC);
            String label = str(a, "sku");
            if (p != null) lines.add(new Line("MATERIAL_PRICE", orderWc, item, label, price));
            lines.add(new Line("SUBSTITUTION", orderWc, item, label, sub));
            var m = new LinkedHashMap<String, Object>();
            m.put("item_id", item);
            m.put("sku", str(a, "sku"));
            m.put("name", str(a, "name"));
            m.put("uom", str(a, "uom"));
            m.put("actual_quantity", aq);
            m.put("actual_cost", ac);
            m.put("actual_price", aq.signum() == 0 ? null : ac.divide(aq, 6, RoundingMode.HALF_UP));
            m.put("in_standard", false);
            m.put("standard_quantity", BigDecimal.ZERO.setScale(6));
            m.put("standard_quantity_good", BigDecimal.ZERO.setScale(6));
            m.put("standard_price", p);
            m.put("price_source", p == null ? null : "STANDARD");
            m.put("standard_cost", BigDecimal.ZERO.setScale(6));
            m.put("price_variance", money(price));
            m.put("usage_variance", BigDecimal.ZERO.setScale(6));
            m.put("yield_variance", BigDecimal.ZERO.setScale(6));
            m.put("substitution_variance", money(sub));
            m.put("variance", money(price).add(money(sub)));
            materials.add(m);
        }

        // ---------------------------------------------------------------- operations
        boolean timed = logged.stream().anyMatch(r -> dec(r.get("minutes")).signum() > 0);
        var logsBySeq = new LinkedHashMap<Integer, List<Map<String, Object>>>();
        for (var r : logged)
            logsBySeq
                    .computeIfAbsent(((Number) r.get("seq")).intValue(), k -> new ArrayList<>())
                    .add(r);
        var stdOps = new LinkedHashMap<Integer, Map<String, Map<String, Object>>>();
        for (var l : std) {
            if ("MATERIAL".equals(l.get("element"))) continue;
            stdOps.computeIfAbsent(((Number) l.get("operation_seq")).intValue(), k -> new HashMap<>())
                    .put(str(l, "element"), l);
        }
        record Op(String wc, String wcCode, String key, String label, BigDecimal asr, Map<String, Object> row) {}
        var ops = new ArrayList<Op>();
        BigDecimal asrTotal = BigDecimal.ZERO;
        for (var e : stdOps.entrySet()) {
            int seq = e.getKey();
            var setupLine = e.getValue().get("SETUP");
            var runLine = e.getValue().get("RUN");
            var any = setupLine != null ? setupLine : runLine;
            BigDecimal su = setupLine == null ? BigDecimal.ZERO : dec(setupLine.get("minutes"));
            BigDecimal r = runLine == null ? BigDecimal.ZERO : dec(runLine.get("minutes"));
            BigDecimal rate = dec(any.get("rate")).divide(SIXTY, MC);
            BigDecimal oh = dec(any.get("overhead_per_hour")).divide(SIXTY, MC);
            BigDecimal cpuS = setupLine == null ? BigDecimal.ZERO : dec(setupLine.get("cost_per_unit"));
            BigDecimal cpuR = runLine == null ? BigDecimal.ZERO : dec(runLine.get("cost_per_unit"));
            BigDecimal ohS = setupLine == null ? BigDecimal.ZERO : dec(setupLine.get("overhead_per_unit"));
            BigDecimal ohR = runLine == null ? BigDecimal.ZERO : dec(runLine.get("overhead_per_unit"));
            var opLogs = logsBySeq.getOrDefault(seq, List.of());
            BigDecimal stdRun = r.multiply(gross, MC);
            BigDecimal ams = timed ? minutes(opLogs, "SETUP") : su;
            BigDecimal amr = timed ? minutes(opLogs, "RUN") : stdRun;
            String wc = str(any, "machine_id"), wcCode = str(any, "machine_code");
            if (timed && !opLogs.isEmpty()) {
                var main = opLogs.stream()
                        .max((x, y) -> dec(x.get("minutes")).compareTo(dec(y.get("minutes"))))
                        .orElseThrow();
                wc = str(main, "machine_id");
                wcCode = str(main, "code");
            }
            BigDecimal asr = ams.add(amr).multiply(rate, MC);
            asrTotal = asrTotal.add(asr);
            BigDecimal setupEff = ams.subtract(su).multiply(rate, MC);
            BigDecimal runEff = amr.subtract(stdRun, MC).multiply(rate, MC);
            BigDecimal lot = su.multiply(rate, MC).add(su.multiply(oh, MC)).subtract(g.multiply(cpuS.add(ohS), MC), MC);
            BigDecimal yield =
                    stdRun.multiply(rate, MC).add(stdRun.multiply(oh, MC)).subtract(g.multiply(cpuR.add(ohR), MC), MC);
            BigDecimal ohEff = ams.subtract(su).add(amr.subtract(stdRun, MC)).multiply(oh, MC);
            BigDecimal ohSpend = ams.add(amr).multiply(oh, MC).negate();
            BigDecimal sc = g.multiply(cpuS.add(cpuR).add(ohS).add(ohR), MC);
            String key = "op:" + seq;
            String label = seq + " " + str(any, "operation_name");
            lines.add(new Line("SETUP_EFFICIENCY", wc, key, label, setupEff));
            lines.add(new Line("RUN_EFFICIENCY", wc, key, label, runEff));
            lines.add(new Line("OVERHEAD_EFFICIENCY", wc, key, label, ohEff));
            lines.add(new Line("OVERHEAD_SPENDING", wc, key, label, ohSpend));
            lines.add(new Line("LOT_SIZE", wc, key, label, lot));
            lines.add(new Line("YIELD", wc, key, label, yield));
            parts.add(new Part(wc, sc));
            var row = new LinkedHashMap<String, Object>();
            row.put("seq", seq);
            row.put("name", str(any, "operation_name"));
            row.put("in_standard", true);
            row.put("work_center_id", wc);
            row.put("work_center", wcCode);
            row.put("standard_work_center", str(any, "machine_code"));
            row.put("rate", dec(any.get("rate")));
            row.put("overhead_per_hour", dec(any.get("overhead_per_hour")));
            row.put("standard_setup_minutes", money(su));
            row.put("standard_run_minutes", money(stdRun));
            row.put("actual_setup_minutes", money(ams));
            row.put("actual_run_minutes", money(amr));
            row.put("standard_cost", money(sc));
            row.put("setup_efficiency", money(setupEff));
            row.put("run_efficiency", money(runEff));
            row.put("overhead_efficiency", money(ohEff));
            row.put("overhead_spending", money(ohSpend));
            row.put("lot_size_variance", money(lot));
            row.put("yield_variance", money(yield));
            ops.add(new Op(wc, wcCode, key, label, asr, row));
        }
        for (var e : logsBySeq.entrySet()) {
            if (stdOps.containsKey(e.getKey())) continue;
            var first = e.getValue().getFirst();
            String wc = str(first, "machine_id");
            var wr = rates.get(wc);
            BigDecimal rate = dec(wr.get("rate")).divide(SIXTY, MC);
            BigDecimal oh = StandardCostCalculator.overheadPerHour(wr).divide(SIXTY, MC);
            BigDecimal ams = minutes(e.getValue(), "SETUP"), amr = minutes(e.getValue(), "RUN");
            BigDecimal asr = ams.add(amr).multiply(rate, MC);
            asrTotal = asrTotal.add(asr);
            String key = "op:" + e.getKey();
            String label = e.getKey() + " " + str(first, "name");
            lines.add(new Line("SETUP_EFFICIENCY", wc, key, label, ams.multiply(rate, MC)));
            lines.add(new Line("RUN_EFFICIENCY", wc, key, label, amr.multiply(rate, MC)));
            lines.add(
                    new Line("OVERHEAD_EFFICIENCY", wc, key, label, ams.add(amr).multiply(oh, MC)));
            lines.add(new Line(
                    "OVERHEAD_SPENDING",
                    wc,
                    key,
                    label,
                    ams.add(amr).multiply(oh, MC).negate()));
            var row = new LinkedHashMap<String, Object>();
            row.put("seq", e.getKey());
            row.put("name", str(first, "name"));
            row.put("in_standard", false);
            row.put("work_center_id", wc);
            row.put("work_center", str(first, "code"));
            row.put("standard_work_center", null);
            row.put("rate", dec(wr.get("rate")));
            row.put("overhead_per_hour", StandardCostCalculator.overheadPerHour(wr));
            row.put("standard_setup_minutes", BigDecimal.ZERO.setScale(6));
            row.put("standard_run_minutes", BigDecimal.ZERO.setScale(6));
            row.put("actual_setup_minutes", money(ams));
            row.put("actual_run_minutes", money(amr));
            row.put("standard_cost", BigDecimal.ZERO.setScale(6));
            row.put("setup_efficiency", money(ams.multiply(rate, MC)));
            row.put("run_efficiency", money(amr.multiply(rate, MC)));
            row.put("overhead_efficiency", money(ams.add(amr).multiply(oh, MC)));
            row.put("overhead_spending", money(ams.add(amr).multiply(oh, MC).negate()));
            row.put("lot_size_variance", BigDecimal.ZERO.setScale(6));
            row.put("yield_variance", BigDecimal.ZERO.setScale(6));
            ops.add(new Op(wc, str(first, "code"), key, label, asr, row));
        }
        BigDecimal conversion = dec(o.get("conversion_cost"));
        if (asrTotal.signum() > 0) {
            for (var op : ops) {
                BigDecimal rateVariance =
                        conversion.multiply(op.asr(), MC).divide(asrTotal, MC).subtract(op.asr(), MC);
                lines.add(new Line("LABOUR_RATE", op.wc(), op.key(), op.label(), rateVariance));
                op.row().put("rate_variance", money(rateVariance));
            }
        } else {
            lines.add(new Line("LABOUR_RATE", orderWc, "conversion", orderWcCode + " conversion", conversion));
            for (var op : ops) op.row().put("rate_variance", BigDecimal.ZERO.setScale(6));
        }
        for (var op : ops) {
            var row = op.row();
            BigDecimal total = BigDecimal.ZERO;
            for (var k : List.of(
                    "rate_variance",
                    "setup_efficiency",
                    "run_efficiency",
                    "overhead_efficiency",
                    "overhead_spending",
                    "lot_size_variance",
                    "yield_variance")) total = total.add((BigDecimal) row.get(k));
            row.put("variance", total);
            operations.add(row);
        }

        // ---------------------------------------------------------------- totals and reconciliation
        var rounded = new ArrayList<Line>();
        for (var l : lines) rounded.add(new Line(l.type(), l.workCenterId(), l.key(), l.label(), money(l.amount())));
        BigDecimal unit = dec(v.get("unit_cost"));
        BigDecimal standard = money(g.multiply(unit));
        BigDecimal actual = dec(o.get("material_cost")).add(dec(o.get("conversion_cost")));
        BigDecimal variance = actual.subtract(standard);
        // What the drivers do not explain at full precision (normally nothing), rounded to 6 decimals; the rounding of
        // the drivers themselves goes to the largest driver, so the lines add up exactly.
        BigDecimal full = lines.stream().map(Line::amount).reduce(BigDecimal.ZERO, (x, y) -> x.add(y, MC));
        BigDecimal unexplained = money(variance.subtract(full, MC));
        BigDecimal explained = rounded.stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal residual = variance.subtract(unexplained).subtract(explained);
        if (residual.signum() != 0 && !rounded.isEmpty()) {
            int largest = 0;
            for (int i = 1; i < rounded.size(); i++)
                if (rounded.get(i)
                                .amount()
                                .abs()
                                .compareTo(rounded.get(largest).amount().abs())
                        > 0) largest = i;
            var l = rounded.get(largest);
            rounded.set(
                    largest,
                    new Line(
                            l.type(),
                            l.workCenterId(),
                            l.key(),
                            l.label(),
                            l.amount().add(residual)));
        } else unexplained = unexplained.add(residual);
        rounded.add(new Line("UNEXPLAINED", orderWc, "unexplained", "Unexplained / rounding", unexplained));
        var byType = new LinkedHashMap<String, BigDecimal>();
        for (var t : TYPES) byType.put(t, BigDecimal.ZERO.setScale(6));
        for (var l : rounded) byType.merge(l.type(), l.amount(), BigDecimal::add);
        // Standard parts per work center, rounded so that they add up to the order's rounded standard cost exactly.
        var roundedParts = new ArrayList<Part>();
        BigDecimal partSum = BigDecimal.ZERO;
        for (var p : parts) {
            var r = new Part(p.workCenterId(), money(p.amount()));
            partSum = partSum.add(r.amount());
            roundedParts.add(r);
        }
        if (roundedParts.isEmpty()) roundedParts.add(new Part(orderWc, BigDecimal.ZERO.setScale(6)));
        var last = roundedParts.removeLast();
        roundedParts.add(new Part(last.workCenterId(), last.amount().add(standard.subtract(partSum))));

        var row = header(o);
        row.put("has_standard", true);
        row.put("standard_id", str(v, "id"));
        row.put("standard_number", str(v, "number"));
        row.put("standard_status", str(v, "status"));
        row.put("standard_effective_from", str(v, "effective_from"));
        row.put("standard_unit_cost", unit.setScale(6, RoundingMode.HALF_UP));
        row.put("standard_cost", standard);
        row.put("variance", variance);
        row.put(
                "variance_pct",
                standard.signum() == 0
                        ? null
                        : variance.multiply(StandardCostCalculator.HUNDRED).divide(standard, 2, RoundingMode.HALF_UP));
        row.put("favourable", variance.signum() <= 0);
        row.put("timed", timed);
        row.put("by_type", byType);
        row.put("unexplained", unexplained);
        return new Analysis(row, rounded, roundedParts, materials, operations);
    }

    private static BigDecimal yieldFactor(Map<String, Object> v) {
        return BigDecimal.ONE.subtract(dec(v.get("scrap_pct")).divide(StandardCostCalculator.HUNDRED, MC));
    }

    private static Map<String, Object> material(Map<String, Object> l, BigDecimal aq, BigDecimal ac) {
        var m = new LinkedHashMap<String, Object>();
        m.put("item_id", str(l, "item_id"));
        m.put("sku", str(l, "sku"));
        m.put("name", str(l, "item_name"));
        m.put("uom", str(l, "uom"));
        m.put("actual_quantity", aq);
        m.put("actual_cost", ac);
        m.put("actual_price", aq.signum() == 0 ? null : ac.divide(aq, 6, RoundingMode.HALF_UP));
        return m;
    }

    private static BigDecimal minutes(List<Map<String, Object>> logs, String activity) {
        return logs.stream()
                .filter(r -> activity.equals(r.get("activity")))
                .map(r -> dec(r.get("minutes")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
