package lk.dexlanka.erp.costing;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Component;

/**
 * V51 standard cost roll-up (pure reads; the caller stores the result). A manufactured item's standard per good unit:
 *
 * <ul>
 *   <li>material: Σ component quantity per gross unit (BOM line ÷ (output × yield)) × the component's standard price,
 *       ÷ (1 − scrap %): the component's own approved standard in effect on the date, else rolled up from its own
 *       latest approved BOM and current routing (multi-level, cycle-safe), else the item master standard cost;
 *   <li>labour/machine: per routing operation, setup minutes × rate ÷ 60 ÷ lot size plus run minutes per unit × rate ÷
 *       60 ÷ (1 − scrap %), at the work center's standard rate (costing rate, else its hourly cost);
 *   <li>overhead: the same minutes at the work center's overhead per hour (HOUR basis: the rate; PERCENT: % of the
 *       labour/machine rate).
 * </ul>
 *
 * Every per-unit amount is kept with 12 decimals; the variance engine works from exactly these stored values.
 */
@Component
class StandardCostCalculator {
    static final MathContext MC = MathContext.DECIMAL128;
    static final int SCALE = 12;
    static final BigDecimal SIXTY = BigDecimal.valueOf(60);
    static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final int MAX_DEPTH = 8;

    private final Store s;

    StandardCostCalculator(Store s) {
        this.s = s;
    }

    record Line(
            String element,
            String itemId,
            BigDecimal quantity,
            BigDecimal price,
            String priceSource,
            String sourceVersionId,
            Integer seq,
            String operation,
            String machineId,
            BigDecimal minutes,
            BigDecimal rate,
            String overheadBasis,
            BigDecimal overheadRate,
            BigDecimal overheadPerHour,
            BigDecimal costPerUnit,
            BigDecimal overheadPerUnit) {}

    record Result(
            String bomId,
            String bomRevision,
            String routingId,
            String routingRevision,
            BigDecimal lotSize,
            BigDecimal scrapPct,
            BigDecimal material,
            BigDecimal labour,
            BigDecimal overhead,
            BigDecimal unit,
            List<Line> lines,
            List<String> warnings) {}

    record Price(BigDecimal price, String source, String versionId) {}

    static BigDecimal scale(BigDecimal v) {
        return v.setScale(SCALE, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ lookups shared with the variance engine

    /** The APPROVED or SUPERSEDED version of an item in effect on {@code on} (latest effective date, then approval). */
    Map<String, Object> inEffect(String tenant, String itemId, LocalDate on) {
        var rows = s.list("""
                SELECT * FROM standard_cost_versions
                WHERE tenant_id=? AND item_id=? AND status IN ('APPROVED','SUPERSEDED') AND effective_from<=?
                ORDER BY effective_from DESC, approved_at DESC, id DESC LIMIT 1""", tenant, itemId, on);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** The item's latest approved BOM revision, or null. */
    Map<String, Object> latestBom(String tenant, String itemId) {
        var rows = s.list(
                "SELECT * FROM boms WHERE tenant_id=? AND product_id=? AND status='APPROVED' ORDER BY created_at DESC,revision DESC LIMIT 1",
                tenant,
                itemId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** The item's current routing revision (routing_defaults), or null. */
    String currentRouting(String tenant, String itemId) {
        var rows = s.list("SELECT routing_id FROM routing_defaults WHERE tenant_id=? AND product_id=?", tenant, itemId);
        return rows.isEmpty() ? null : str(rows.getFirst(), "routing_id");
    }

    /** Standard rate per hour, overhead basis and rate of a work center (costing rates, else its hourly cost). */
    Map<String, Object> rates(String tenant, String machineId) {
        return s.one("""
                SELECT m.id,m.code,m.hourly_rate,COALESCE(r.standard_rate,m.hourly_rate) AS rate,
                       COALESCE(r.overhead_basis,'NONE') AS overhead_basis,COALESCE(r.overhead_rate,0) AS overhead_rate
                FROM machines m LEFT JOIN costing_work_center_rates r ON r.tenant_id=m.tenant_id AND r.machine_id=m.id
                WHERE m.tenant_id=? AND m.id=?""", tenant, machineId);
    }

    /** Overhead per work-center hour for a rate row of {@link #rates}. */
    static BigDecimal overheadPerHour(Map<String, Object> rates) {
        return overheadPerHour(str(rates, "overhead_basis"), dec(rates.get("rate")), dec(rates.get("overhead_rate")));
    }

    static BigDecimal overheadPerHour(String basis, BigDecimal rate, BigDecimal overheadRate) {
        return switch (basis) {
            case "HOUR" -> overheadRate;
            case "PERCENT" -> scale(rate.multiply(overheadRate, MC).divide(HUNDRED, MC));
            default -> BigDecimal.ZERO;
        };
    }

    /** A component's standard price on {@code on}; see the class comment for the fallbacks. */
    Price price(String tenant, String itemId, LocalDate on, List<String> warnings) {
        return price(tenant, itemId, on, 0, new HashSet<>(), warnings);
    }

    private Price price(
            String tenant, String itemId, LocalDate on, int depth, Set<String> visiting, List<String> warnings) {
        var version = inEffect(tenant, itemId, on);
        if (version != null) return new Price(scale(dec(version.get("unit_cost"))), "STANDARD", str(version, "id"));
        var item = s.one("SELECT sku,type,standard_cost FROM items WHERE tenant_id=? AND id=?", tenant, itemId);
        var bom =
                Set.of("FINISHED_GOOD", "SEMI_FINISHED").contains(str(item, "type")) ? latestBom(tenant, itemId) : null;
        if (bom != null && depth < MAX_DEPTH && !visiting.contains(itemId)) {
            var next = new HashSet<>(visiting);
            next.add(itemId);
            var sub = compute(
                    tenant,
                    itemId,
                    bom,
                    currentRouting(tenant, itemId),
                    on,
                    dec(bom.get("output_qty")),
                    BigDecimal.ZERO,
                    depth + 1,
                    next,
                    new ArrayList<>());
            warnings.add(str(item, "sku") + " has no approved standard: rolled up from BOM " + str(bom, "revision"));
            return new Price(sub.unit(), "ROLLUP", null);
        }
        warnings.add(str(item, "sku") + " has no approved standard price: the item master standard cost is used");
        return new Price(scale(dec(item.get("standard_cost"))), "ITEM_STANDARD", null);
    }

    // ------------------------------------------------------------------ roll-up

    /** Validates the chosen BOM and routing of {@code itemId} and computes its standard per good unit. */
    Result manufactured(
            String tenant,
            String itemId,
            String bomId,
            String routingId,
            LocalDate on,
            BigDecimal lotSize,
            BigDecimal scrapPct) {
        var item = s.one("SELECT type,active FROM items WHERE tenant_id=? AND id=?", tenant, itemId);
        require(
                Set.of("FINISHED_GOOD", "SEMI_FINISHED").contains(str(item, "type")),
                "Only finished and semi-finished items have a manufactured standard; use a purchased standard price");
        Map<String, Object> bom;
        if (bomId == null || bomId.isBlank()) {
            bom = latestBom(tenant, itemId);
            require(bom != null, "This item has no approved BOM revision to compute a standard from");
        } else {
            bom = s.one("SELECT * FROM boms WHERE tenant_id=? AND id=?", tenant, bomId);
            require(itemId.equals(bom.get("product_id")), "The BOM revision belongs to a different item");
            require("APPROVED".equals(bom.get("status")), "Choose an approved BOM revision");
        }
        String routing = routingId == null || routingId.isBlank() ? currentRouting(tenant, itemId) : routingId;
        if (routing != null) {
            var r = s.one("SELECT product_id,status FROM routings WHERE tenant_id=? AND id=?", tenant, routing);
            require(itemId.equals(r.get("product_id")), "The routing belongs to a different item");
            require("APPROVED".equals(r.get("status")), "Choose an approved routing revision");
        }
        BigDecimal lot = lotSize == null ? dec(bom.get("output_qty")) : lotSize;
        BigDecimal scrap = scrapPct == null ? BigDecimal.ZERO : scrapPct;
        var visiting = new HashSet<String>();
        visiting.add(itemId);
        var warnings = new ArrayList<String>();
        var result = compute(tenant, itemId, bom, routing, on, lot, scrap, 0, visiting, warnings);
        if (routing == null) warnings.add("No routing: the standard has no labour, machine or overhead cost");
        return result;
    }

    private Result compute(
            String tenant,
            String itemId,
            Map<String, Object> bom,
            String routingId,
            LocalDate on,
            BigDecimal lotSize,
            BigDecimal scrapPct,
            int depth,
            Set<String> visiting,
            List<String> warnings) {
        BigDecimal yield = BigDecimal.ONE.subtract(scrapPct.divide(HUNDRED, MC));
        BigDecimal outputBase = dec(bom.get("output_qty")).multiply(dec(bom.get("yield_factor")));
        var lines = new ArrayList<Line>();
        BigDecimal material = BigDecimal.ZERO, labour = BigDecimal.ZERO, overhead = BigDecimal.ZERO;
        for (var l : s.list(
                "SELECT bl.item_id,bl.quantity FROM bom_lines bl JOIN items i ON i.tenant_id=bl.tenant_id AND i.id=bl.item_id WHERE bl.tenant_id=? AND bl.bom_id=? ORDER BY i.sku,bl.item_id",
                tenant,
                bom.get("id"))) {
            String component = str(l, "item_id");
            BigDecimal quantity = scale(dec(l.get("quantity")).divide(outputBase, MC));
            Price p = price(tenant, component, on, depth, visiting, warnings);
            BigDecimal cost = scale(quantity.multiply(p.price(), MC).divide(yield, MC));
            material = material.add(cost);
            lines.add(new Line(
                    "MATERIAL",
                    component,
                    quantity,
                    p.price(),
                    p.source(),
                    p.versionId(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    cost,
                    BigDecimal.ZERO));
        }
        String routingRevision = null;
        if (routingId != null) {
            routingRevision = str(
                    s.one("SELECT revision FROM routings WHERE tenant_id=? AND id=?", tenant, routingId), "revision");
            for (var op : s.list(
                    "SELECT seq,name,machine_id,setup_minutes,run_minutes_per_unit FROM routing_operations WHERE tenant_id=? AND routing_id=? ORDER BY seq",
                    tenant,
                    routingId)) {
                var rates = rates(tenant, str(op, "machine_id"));
                BigDecimal rate = dec(rates.get("rate"));
                BigDecimal ohHour = overheadPerHour(rates);
                BigDecimal setup = dec(op.get("setup_minutes"));
                BigDecimal run = dec(op.get("run_minutes_per_unit"));
                BigDecimal setupCost =
                        scale(setup.multiply(rate, MC).divide(SIXTY, MC).divide(lotSize, MC));
                BigDecimal setupOh =
                        scale(setup.multiply(ohHour, MC).divide(SIXTY, MC).divide(lotSize, MC));
                BigDecimal runCost =
                        scale(run.multiply(rate, MC).divide(SIXTY, MC).divide(yield, MC));
                BigDecimal runOh =
                        scale(run.multiply(ohHour, MC).divide(SIXTY, MC).divide(yield, MC));
                for (var e : List.of("SETUP", "RUN")) {
                    boolean isSetup = e.equals("SETUP");
                    lines.add(new Line(
                            e,
                            null,
                            null,
                            null,
                            null,
                            null,
                            ((Number) op.get("seq")).intValue(),
                            str(op, "name"),
                            str(op, "machine_id"),
                            scale(isSetup ? setup : run),
                            dec(rates.get("rate")),
                            str(rates, "overhead_basis"),
                            dec(rates.get("overhead_rate")),
                            ohHour,
                            isSetup ? setupCost : runCost,
                            isSetup ? setupOh : runOh));
                }
                labour = labour.add(setupCost).add(runCost);
                overhead = overhead.add(setupOh).add(runOh);
            }
        }
        return new Result(
                str(bom, "id"),
                str(bom, "revision"),
                routingId,
                routingRevision,
                lotSize,
                scrapPct,
                material,
                labour,
                overhead,
                material.add(labour).add(overhead),
                lines,
                warnings);
    }
}
