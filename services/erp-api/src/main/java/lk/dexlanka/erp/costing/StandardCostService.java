package lk.dexlanka.erp.costing;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V81 standard cost commands (ADMIN, FINANCE and PLANNER): create and edit a draft version (computed and stored with
 * its breakdown), approve it (its breakdown is then immutable; the item's earlier approved versions become SUPERSEDED),
 * discard a draft, and maintain the work-center standard rates and overhead. Every command follows the write pattern
 * (role, tenant lock + idempotency, rules, writes, audit) and posts nothing to the ledger.
 */
@Service
public class StandardCostService {
    static final String[] ACT = {"FINANCE", "PLANNER"};

    private final Store s;
    private final StandardCostCalculator calc;
    private final CostingQuery query;

    StandardCostService(Store s, StandardCostCalculator calc, CostingQuery query) {
        this.s = s;
        this.calc = calc;
        this.query = query;
    }

    @Transactional
    public Map<String, Object> create(Actor a, CostingCommands.Standard c, String key) {
        a.allow(ACT);
        s.validDate(c.effectiveFrom());
        return s.once(a, key, "standard-cost:create", c, () -> {
            var item = s.one("SELECT id,sku,active FROM items WHERE tenant_id=? AND id=?", a.tenant(), c.itemId());
            require(Boolean.TRUE.equals(item.get("active")), "This item is inactive");
            require(
                    s.list(
                                    "SELECT 1 FROM standard_cost_versions WHERE tenant_id=? AND item_id=? AND status='DRAFT'",
                                    a.tenant(),
                                    c.itemId())
                            .isEmpty(),
                    "This item already has a draft standard cost; edit or discard it first");
            String id = id();
            String number = s.number(a, "SC");
            s.db().update(
                            "INSERT INTO standard_cost_versions(id,tenant_id,number,item_id,kind,effective_from,bom_id,lot_size,price_source,created_by,updated_by) VALUES(?,?,?,?,?,?::date,?,?,?,?,?)",
                            id,
                            a.tenant(),
                            number,
                            c.itemId(),
                            c.kind(),
                            c.effectiveFrom(),
                            // Placeholders satisfying the kind shape; write() sets the computed values.
                            c.kind().equals("MANUFACTURED") ? placeholderBom(a, c.itemId(), c.bomId()) : null,
                            c.kind().equals("MANUFACTURED") ? BigDecimal.ONE : null,
                            c.kind().equals("PURCHASED") ? "MANUAL" : null,
                            a.id(),
                            a.id());
            var summary = write(a, id, c);
            s.audit(a, "STANDARD_COST_CREATED", number, str(item, "sku") + ": " + summary);
            return query.standard(a, id);
        });
    }

    @Transactional
    public Map<String, Object> update(Actor a, String id, CostingCommands.Standard c, String key) {
        a.allow(ACT);
        s.validDate(c.effectiveFrom());
        return s.once(a, key, "standard-cost:update:" + id, c, () -> {
            var v = version(a, id);
            require("DRAFT".equals(v.get("status")), "Only a draft standard cost can be changed");
            require(c.itemId().equals(v.get("item_id")), "A draft keeps its item");
            require(c.kind().equals(v.get("kind")), "A draft keeps its kind");
            var summary = write(a, id, c);
            s.audit(a, "STANDARD_COST_UPDATED", str(v, "number"), summary);
            return query.standard(a, id);
        });
    }

    @Transactional
    public Map<String, Object> approve(Actor a, String id, String key) {
        a.allow(ACT);
        return s.once(a, key, "standard-cost:approve:" + id, Map.of(), () -> {
            var v = version(a, id);
            require("DRAFT".equals(v.get("status")), "Only a draft standard cost can be approved");
            LocalDate effective = LocalDate.parse(str(v, "effective_from"));
            var latest = s.list(
                    "SELECT number,effective_from FROM standard_cost_versions WHERE tenant_id=? AND item_id=? AND status='APPROVED' ORDER BY effective_from DESC LIMIT 1",
                    a.tenant(),
                    v.get("item_id"));
            require(
                    latest.isEmpty() || !effective.isBefore(LocalDate.parse(str(latest.getFirst(), "effective_from"))),
                    latest.isEmpty()
                            ? ""
                            : "Standard " + str(latest.getFirst(), "number") + " is effective from "
                                    + latest.getFirst().get("effective_from")
                                    + "; a new version must be effective on or after that date");
            var superseded = s.list(
                    "SELECT id,number FROM standard_cost_versions WHERE tenant_id=? AND item_id=? AND status='APPROVED' ORDER BY number",
                    a.tenant(),
                    v.get("item_id"));
            s.db().update(
                            "UPDATE standard_cost_versions SET status='APPROVED',approved_by=?,approved_at=now(),updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.id(),
                            a.tenant(),
                            id);
            s.db().update(
                            "UPDATE standard_cost_versions SET status='SUPERSEDED',superseded_by=?,superseded_at=now() WHERE tenant_id=? AND item_id=? AND status='APPROVED' AND id<>?",
                            id,
                            a.tenant(),
                            v.get("item_id"),
                            id);
            var sku =
                    str(s.one("SELECT sku FROM items WHERE tenant_id=? AND id=?", a.tenant(), v.get("item_id")), "sku");
            s.audit(
                    a,
                    "STANDARD_COST_APPROVED",
                    str(v, "number"),
                    sku + " Rs. " + plain(dec(v.get("unit_cost"))) + " per unit, effective " + effective
                            + (superseded.isEmpty()
                                    ? ""
                                    : "; supersedes "
                                            + String.join(
                                                    ", ",
                                                    superseded.stream()
                                                            .map(r -> str(r, "number"))
                                                            .toList())),
                    "STANDARD_COST",
                    id,
                    Map.of("status", str(v, "status")),
                    Store.values("status", "APPROVED", "unit_cost", v.get("unit_cost"), "effective_from", effective));
            return query.standard(a, id);
        });
    }

    @Transactional
    public Map<String, Object> cancel(Actor a, String id, CostingCommands.Reason c, String key) {
        a.allow(ACT);
        return s.once(a, key, "standard-cost:cancel:" + id, c, () -> {
            var v = version(a, id);
            require("DRAFT".equals(v.get("status")), "Only a draft standard cost can be discarded");
            s.db().update(
                            "UPDATE standard_cost_versions SET status='CANCELLED',cancelled_by=?,cancelled_at=now(),updated_by=?,updated_at=now() WHERE tenant_id=? AND id=?",
                            a.id(),
                            a.id(),
                            a.tenant(),
                            id);
            String reason = c.reason() == null || c.reason().isBlank()
                    ? ""
                    : ": " + c.reason().strip();
            s.audit(a, "STANDARD_COST_CANCELLED", str(v, "number"), "Draft discarded" + reason);
            return query.standard(a, id);
        });
    }

    @Transactional
    public Map<String, Object> rates(Actor a, String machineId, CostingCommands.Rates c, String key) {
        a.allow(ACT);
        return s.once(a, key, "costing-rates:" + machineId, c, () -> {
            var m = s.one("SELECT id,code FROM machines WHERE tenant_id=? AND id=?", a.tenant(), machineId);
            var previous = s.list(
                    "SELECT standard_rate,overhead_basis,overhead_rate FROM costing_work_center_rates WHERE tenant_id=? AND machine_id=?",
                    a.tenant(),
                    machineId);
            BigDecimal overhead = c.overheadRate() == null ? BigDecimal.ZERO : c.overheadRate();
            require(
                    !c.overheadBasis().equals("NONE") || overhead.signum() == 0,
                    "Choose an overhead basis before entering an overhead rate");
            require(
                    !c.overheadBasis().equals("PERCENT") || overhead.compareTo(BigDecimal.valueOf(1000)) <= 0,
                    "An overhead percentage cannot exceed 1000%");
            s.db().update("""
                            INSERT INTO costing_work_center_rates(tenant_id,machine_id,standard_rate,overhead_basis,overhead_rate,updated_by)
                            VALUES(?,?,?,?,?,?)
                            ON CONFLICT (tenant_id,machine_id) DO UPDATE SET standard_rate=EXCLUDED.standard_rate,
                              overhead_basis=EXCLUDED.overhead_basis,overhead_rate=EXCLUDED.overhead_rate,
                              updated_by=EXCLUDED.updated_by,updated_at=now()""", a.tenant(), machineId, c.standardRate(), c.overheadBasis(), overhead, a.id());
            s.audit(
                    a,
                    "COSTING_RATES_UPDATED",
                    str(m, "code"),
                    "Standard rate "
                            + (c.standardRate() == null ? "= hourly cost" : "Rs. " + plain(c.standardRate()) + "/h")
                            + "; overhead "
                            + switch (c.overheadBasis()) {
                                case "HOUR" -> "Rs. " + plain(overhead) + "/h";
                                case "PERCENT" -> plain(overhead) + "% of labour/machine";
                                default -> "none";
                            }
                            + " (new standards only; approved standards keep their rates)",
                    "MACHINE",
                    machineId,
                    previous.isEmpty() ? null : previous.getFirst(),
                    Store.values(
                            "standard_rate", c.standardRate(),
                            "overhead_basis", c.overheadBasis(),
                            "overhead_rate", overhead));
            return query.workCenter(a, machineId);
        });
    }

    /** Downloads of the variance register are audited (which filter), like the other exports. */
    @Transactional
    public void recordExport(Actor a, CostingQuery.Filter f) {
        a.allow(CostingQuery.READ);
        String period = (f.from() == null || f.from().isBlank() ? "all months" : f.from())
                + (f.to() == null || f.to().isBlank() ? "" : " to " + f.to());
        s.audit(
                a,
                "COST_VARIANCES_EXPORTED",
                "Cost variance register",
                "Scope " + (f.scope() == null ? "completed" : f.scope()) + ", " + period
                        + (CostingQuery.blank(f.productId()) == null ? "" : ", one product")
                        + (CostingQuery.blank(f.workCenterId()) == null ? "" : ", one work center")
                        + (CostingQuery.blank(f.type()) == null ? "" : ", type " + f.type())
                        + (f.unfavourable() ? ", unfavourable only" : ""));
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> version(Actor a, String id) {
        return s.one("SELECT * FROM standard_cost_versions WHERE tenant_id=? AND id=? FOR UPDATE", a.tenant(), id);
    }

    /** A BOM id that satisfies the MANUFACTURED shape before {@link #write} validates and replaces it. */
    private String placeholderBom(Actor a, String itemId, String bomId) {
        if (bomId != null && !bomId.isBlank()) {
            var rows = s.list("SELECT id FROM boms WHERE tenant_id=? AND id=?", a.tenant(), bomId);
            require(!rows.isEmpty(), "Choose an approved BOM revision of this item");
            return bomId;
        }
        var bom = calc.latestBom(a.tenant(), itemId);
        require(bom != null, "This item has no approved BOM revision to compute a standard from");
        return str(bom, "id");
    }

    /** Computes the draft from the request and stores its header values and lines; returns an audit summary. */
    private String write(Actor a, String id, CostingCommands.Standard c) {
        LocalDate on = LocalDate.parse(c.effectiveFrom());
        s.db().update("DELETE FROM standard_cost_lines WHERE tenant_id=? AND version_id=?", a.tenant(), id);
        String notes = c.notes() == null ? "" : c.notes().strip();
        if (c.kind().equals("PURCHASED")) {
            String source = c.priceSource() == null ? "MANUAL" : c.priceSource();
            BigDecimal price = switch (source) {
                case "LAST_PURCHASE" -> query.lastPurchasePrice(a.tenant(), c.itemId());
                case "AVERAGE" -> query.averageCost(a.tenant(), c.itemId());
                default -> c.unitCost();
            };
            require(
                    price != null,
                    switch (source) {
                        case "LAST_PURCHASE" -> "This item has no approved purchase price yet; enter the price";
                        case "AVERAGE" -> "This item has no stock to average; enter the price";
                        default -> "Enter the standard price per base unit";
                    });
            BigDecimal unit = StandardCostCalculator.scale(price);
            s.db().update("""
                            UPDATE standard_cost_versions SET effective_from=?::date,bom_id=NULL,bom_revision=NULL,routing_id=NULL,
                              routing_revision=NULL,lot_size=NULL,scrap_pct=0,price_source=?,material_cost=?,labour_cost=0,
                              overhead_cost=0,unit_cost=?,warnings='[]'::jsonb,notes=?,computed_at=now(),updated_by=?,updated_at=now()
                            WHERE tenant_id=? AND id=?""", c.effectiveFrom(), source, unit, unit, notes, a.id(), a.tenant(), id);
            return "purchased standard price Rs. " + plain(unit) + " ("
                    + source.toLowerCase().replace('_', ' ') + "), effective " + on;
        }
        require(
                c.unitCost() == null
                        && (c.priceSource() == null || c.priceSource().isBlank()),
                "A manufactured standard is computed from its BOM and routing; do not enter a price");
        var r = calc.manufactured(a.tenant(), c.itemId(), c.bomId(), c.routingId(), on, c.lotSize(), c.scrapPct());
        s.db().update(
                        """
                        UPDATE standard_cost_versions SET effective_from=?::date,bom_id=?,bom_revision=?,routing_id=?,routing_revision=?,
                          lot_size=?,scrap_pct=?,price_source=NULL,material_cost=?,labour_cost=?,overhead_cost=?,unit_cost=?,
                          warnings=?::jsonb,notes=?,computed_at=now(),updated_by=?,updated_at=now()
                        WHERE tenant_id=? AND id=?""",
                        c.effectiveFrom(),
                        r.bomId(),
                        r.bomRevision(),
                        r.routingId(),
                        r.routingRevision(),
                        r.lotSize(),
                        r.scrapPct(),
                        r.material(),
                        r.labour(),
                        r.overhead(),
                        r.unit(),
                        s.encode(r.warnings()),
                        notes,
                        a.id(),
                        a.tenant(),
                        id);
        int no = 0;
        for (var l : r.lines())
            s.db().update(
                            """
                            INSERT INTO standard_cost_lines(id,tenant_id,version_id,line_no,element,item_id,quantity,price,price_source,
                              source_version_id,operation_seq,operation_name,machine_id,minutes,rate,overhead_basis,overhead_rate,
                              overhead_per_hour,cost_per_unit,overhead_per_unit) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
                            id(),
                            a.tenant(),
                            id,
                            ++no,
                            l.element(),
                            l.itemId(),
                            l.quantity(),
                            l.price(),
                            l.priceSource(),
                            l.sourceVersionId(),
                            l.seq(),
                            l.operation(),
                            l.machineId(),
                            l.minutes(),
                            l.rate(),
                            l.overheadBasis(),
                            l.overheadRate(),
                            l.overheadPerHour(),
                            l.costPerUnit(),
                            l.overheadPerUnit());
        return "BOM " + r.bomRevision()
                + (r.routingRevision() == null ? ", no routing" : ", routing " + r.routingRevision())
                + ", lot " + plain(r.lotSize()) + ", scrap " + plain(r.scrapPct()) + "%: Rs. "
                + plain(r.unit()) + " per unit (material " + plain(r.material()) + ", labour/machine "
                + plain(r.labour()) + ", overhead " + plain(r.overhead()) + "), effective " + on;
    }

    static String plain(BigDecimal v) {
        return Objects.requireNonNull(v)
                .setScale(Math.min(Math.max(v.stripTrailingZeros().scale(), 2), 6), java.math.RoundingMode.HALF_UP)
                .toPlainString();
    }

    static List<String> roles() {
        return List.of(ACT);
    }
}
