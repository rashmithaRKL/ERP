package lk.dexlanka.erp.costing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.RoutingTestBase;
import lk.dexlanka.erp.catalog.CatalogCommands;
import lk.dexlanka.erp.manufacturing.ManufacturingCommands;
import lk.dexlanka.erp.manufacturing.OperationCommands;
import lk.dexlanka.erp.manufacturing.OperationService;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V81 fixtures on top of the routing fixture (work centers BM-1, BM-2, PK-1 at Rs. 60/h; resin RES at Rs. 100/kg with
 * 500 kg opening stock; bottle BOT with the approved BOM B1 of 20 kg resin per 1,000).
 */
abstract class CostingTestBase extends RoutingTestBase {
    @Autowired
    protected StandardCostService standards;

    @Autowired
    protected CostingQuery costing;

    @Autowired
    protected OperationService operations;

    protected static final LocalDate EFFECTIVE = LocalDate.now().minusDays(10);

    protected static CostingCommands.Standard purchased(String item, String price, LocalDate from) {
        return new CostingCommands.Standard(
                item, "PURCHASED", from.toString(), null, null, null, null, "MANUAL", new BigDecimal(price), "");
    }

    protected static CostingCommands.Standard manufactured(
            String item, String bom, String routing, String lot, String scrap, LocalDate from) {
        return new CostingCommands.Standard(
                item,
                "MANUFACTURED",
                from.toString(),
                bom,
                routing,
                lot == null ? null : new BigDecimal(lot),
                scrap == null ? null : new BigDecimal(scrap),
                null,
                null,
                "");
    }

    /** Creates and approves a version; returns its id. */
    protected String approved(Actor actor, CostingCommands.Standard c) {
        String id = str(standards.create(actor, c, id()), "id");
        standards.approve(actor, id, id());
        return id;
    }

    protected String approvedBom(String product, String revision, String output, String yield, Object... lines) {
        var bomLines = new java.util.ArrayList<CatalogCommands.BomLine>();
        for (int i = 0; i < lines.length; i += 2)
            bomLines.add(new CatalogCommands.BomLine((String) lines[i], new BigDecimal((String) lines[i + 1])));
        String id = str(
                catalog.bom(
                        planner,
                        new CatalogCommands.Bom(
                                product, revision, new BigDecimal(output), new BigDecimal(yield), bomLines),
                        id()),
                "id");
        catalog.approveBom(admin, id, id());
        return id;
    }

    protected void rates(String machine, String standardRate, String basis, String overhead) {
        standards.rates(
                planner,
                machine,
                new CostingCommands.Rates(
                        standardRate == null ? null : new BigDecimal(standardRate),
                        basis,
                        overhead == null ? null : new BigDecimal(overhead)),
                id());
    }

    /** An order for {@code product} on {@code bomId}, approved, reserved and issued (RELEASED). */
    protected String released(String bomId, String machine, String quantity) {
        String id = str(
                mo.create(
                        planner,
                        new ManufacturingCommands.Manufacture(
                                bomId,
                                machine,
                                null,
                                new BigDecimal(quantity),
                                "NORMAL",
                                LocalDate.now().plusDays(5).toString()),
                        id()),
                "id");
        if ("DRAFT".equals(orderRow(id).get("status"))) mo.transition(otherPlanner, id, "approve", id());
        mo.transition(planner, id, "reserve", id());
        mo.transition(warehouse, id, "issue", id());
        return id;
    }

    protected String operation(String order, int seq) {
        return str(row("SELECT id FROM mo_operations WHERE tenant_id=? AND order_id=? AND seq=?", t, order, seq), "id");
    }

    /**
     * Closes the operation's open time log with an exact duration (the commands would stamp the transaction time). A
     * test-only shortcut: open logs may be updated, closed logs are immutable.
     */
    protected void closeLog(String operation, int startMinute, int minutes) {
        update("""
                UPDATE mo_operation_time_logs SET started_at=timestamptz '2026-01-05 08:00:00+05:30' + make_interval(mins => ?),
                  ended_at=timestamptz '2026-01-05 08:00:00+05:30' + make_interval(mins => ?), end_reason='PAUSED'
                WHERE tenant_id=? AND operation_id=? AND ended_at IS NULL""", startMinute, startMinute + minutes, t, operation);
    }

    /**
     * Runs a routed operation: {@code setup} minutes of setup (when positive), then {@code run} minutes of run, then
     * finishes it with the good and scrap quantities.
     */
    protected int runOperation(String op, int clock, int setup, int run, String good, String scrap) {
        if (setup > 0) {
            operations.start(operator, op, new OperationCommands.Start(null, "SETUP", null), id());
            closeLog(op, clock, setup);
            clock += setup;
            operations.pause(operator, op, new OperationCommands.Pause("Setup logged"), id());
            operations.resume(operator, op, new OperationCommands.Resume("RUN", null), id());
        } else operations.start(operator, op, new OperationCommands.Start(null, "RUN", null), id());
        closeLog(op, clock, run);
        clock += run;
        operations.finish(
                operator,
                op,
                new OperationCommands.Quantities(
                        new BigDecimal(good), new BigDecimal(scrap), "Scrap at this operation"),
                id());
        return clock;
    }

    protected void output(String order, String good, String scrap, String labour, String machine) {
        mo.complete(
                operator,
                order,
                new ManufacturingCommands.Complete(
                        new BigDecimal(good),
                        new BigDecimal(scrap),
                        new BigDecimal(labour),
                        new BigDecimal(machine),
                        "Start-up scrap"),
                id());
    }

    @SuppressWarnings("unchecked")
    protected static Map<String, Object> byType(Map<String, Object> analysis) {
        return (Map<String, Object>) analysis.get("by_type");
    }

    @SuppressWarnings("unchecked")
    protected static List<Map<String, Object>> list(Map<String, Object> m, String key) {
        return (List<Map<String, Object>>) m.get(key);
    }
}
