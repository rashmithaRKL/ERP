package lk.dexlanka.erp.costing;

import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.manufacturing.ManufacturingCommands;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.manufacturing.OperationCommands;
import lk.dexlanka.erp.manufacturing.OperationService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.SeedsWorkspace;
import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V81 demo data (fictional), seeded once after the earlier feature seeds, in two transactions:
 *
 * <ol>
 *   <li>Standards: work-center standard rates and overhead (BM-01/BM-02 Rs. 1,200/h plus Rs. 150/h overhead, PK-01 Rs.
 *       600/h plus 20 %, IM-01/IM-02 at their hourly cost plus Rs. 200/h); approved standard prices for the resins,
 *       colour, cartons and labels (entered, proposed from the last purchase, or from the average cost) a little off
 *       the actual prices, so the 13 closed FG-001 orders show favourable and unfavourable price, usage, yield, lot
 *       size and rate variances; approved standards for FG-001, FG-003, the SF-001 preform and the FG-101 PET bottle
 *       (rolled up over the preform's own standard), effective from before the oldest demo order; and one FG-002 draft
 *       awaiting approval (FG-004 stays without a standard).
 *   <li>A timed order: one SF-001 preform order run through its routing with logged setup and run time (setup over
 *       standard, the moulding run faster and the check slower than standard) and completed, so the register also
 *       shows setup and run efficiency. Skipped when no injection moulder is free or stock is short.
 * </ol>
 *
 * Posted through the public commands as {@link DemoPersonas} with fixed {@code demo-v51-} keys; each part is skipped
 * once its first key exists. Like the routing seed, only the time logs' start and end times are set directly
 * (historical demo observation). A failure is logged and rolled back without stopping the application.
 */
@Component
@Order(DemoSeed.ORDER + 510)
@SeedsWorkspace(DemoPersonas.TENANT)
public class CostingDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(CostingDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;
    private static final Actor PLANNER = DemoPersonas.PLANNER;
    private static final Actor FINANCE = DemoPersonas.FINANCE;
    private static final Actor ADMIN = DemoPersonas.ADMIN;
    private static final Actor WAREHOUSE = DemoPersonas.WAREHOUSE;
    private static final Actor OPERATOR = DemoPersonas.OPERATOR;

    private final Store s;
    private final StandardCostService standards;
    private final ManufacturingService mo;
    private final OperationService operations;
    private final TransactionTemplate tx;
    private final boolean demo;

    CostingDemoSeed(
            Store s,
            StandardCostService standards,
            ManufacturingService mo,
            OperationService operations,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.standards = standards;
        this.mo = mo;
        this.operations = operations;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo) return;
        try {
            tx.executeWithoutResult(status -> seedStandards());
        } catch (RuntimeException e) {
            log.warn("Standard cost demo data (V81) was not seeded: {}", e.getMessage());
            return;
        }
        try {
            tx.executeWithoutResult(status -> seedTimedOrder());
        } catch (RuntimeException e) {
            log.warn("Timed variance demo order (V81) was not seeded: {}", e.getMessage());
        }
    }

    private boolean done(String prefix) {
        return !s.list(
                        "SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE ? LIMIT 1",
                        T,
                        prefix + "%")
                .isEmpty();
    }

    /** Idempotent: does nothing once a {@code demo-v51-std-} command has run or the base demo data is missing. */
    public void seedStandards() {
        if (s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        if (done("demo-v51-std-")) return;
        var machines =
                s.list("SELECT id FROM machines WHERE tenant_id=? AND id IN ('bm01','bm02','im01','im02','pk01')", T);
        var items = s.list(
                "SELECT id FROM items WHERE tenant_id=? AND id IN ('hdpe','pet','color','carton','label','bottle','container','cap')",
                T);
        if (machines.size() < 5 || items.size() < 8) return; // the base demo data was changed

        // Effective from before the oldest demo order started, so every seeded order has a standard.
        var oldest = s.one(
                "SELECT MIN((COALESCE(started_at,created_at) AT TIME ZONE 'Asia/Colombo')::date) AS d FROM manufacturing_orders WHERE tenant_id=? AND in_company(manufacturing_orders.company_id)",
                T);
        LocalDate from = Store.today().minusDays(60);
        if (oldest.get("d") instanceof Date d && d.toLocalDate().isBefore(from)) from = d.toLocalDate();
        from = from.withDayOfMonth(1);

        rates("bm01", "1200", "HOUR", "150");
        rates("bm02", "1200", "HOUR", "150");
        rates("pk01", "600", "PERCENT", "20");
        rates("im01", null, "HOUR", "200");
        rates("im02", null, "HOUR", "200");

        purchased("hdpe", "MANUAL", "470", from, "Contract price for the year; the spot price runs above it.");
        purchased("pet", "LAST_PURCHASE", null, from, "Proposed from the last approved purchase.");
        purchased("color", "MANUAL", "1900", from, "Budget price for blue masterbatch.");
        purchased("carton", "AVERAGE", null, from, "Proposed from the current average cost.");
        purchased("label", "MANUAL", "2.6", from, "Printer's quoted price per label.");

        manufactured("bottle", "9000", "0.5", from, "Standard lot of 9,000 with 0.5 % start-up rejects.");
        manufactured("cap", null, "1", from, "One BOM lot with 1 % rejects.");
        var preform = s.list("SELECT id FROM items WHERE tenant_id=? AND sku='SF-001'", T);
        if (!preform.isEmpty()) manufactured(str(preform.getFirst(), "id"), "5000", "1", from, "Preform lot of 5,000.");
        var pet = s.list("SELECT id FROM items WHERE tenant_id=? AND sku='FG-101'", T);
        if (!preform.isEmpty() && !pet.isEmpty())
            manufactured(str(pet.getFirst(), "id"), "10000", "1", from, "Rolled up over the preform's own standard.");

        // One draft awaiting approval.
        standards.create(
                PLANNER,
                new CostingCommands.Standard(
                        "container",
                        "MANUFACTURED",
                        Store.today().withDayOfMonth(1).toString(),
                        null,
                        null,
                        new BigDecimal("6000"),
                        new BigDecimal("2"),
                        null,
                        null,
                        "First standard for the 1 L container · awaiting approval."),
                "demo-v51-std-container");
    }

    /**
     * Idempotent: does nothing once a {@code demo-v51-mo-} command has run. One SF-001 preform order of 3,000 on a free
     * injection moulder: setup 75 min (standard 60), moulding 40 min (standard 45), check 18 min (standard 15); 2,950
     * good and 50 scrap.
     */
    public void seedTimedOrder() {
        if (done("demo-v51-mo-") || !done("demo-v51-std-")) return;
        var preform = s.list("SELECT id FROM items WHERE tenant_id=? AND sku='SF-001'", T);
        if (preform.isEmpty()) return;
        var bom = s.list(
                "SELECT id FROM boms WHERE tenant_id=? AND product_id=? AND status='APPROVED' ORDER BY created_at DESC,revision DESC LIMIT 1",
                T,
                str(preform.getFirst(), "id"));
        if (bom.isEmpty()) return;
        String machine = null;
        for (String m : List.of("im01", "im02"))
            if (s.list(
                            "SELECT 1 FROM mo_operation_time_logs WHERE tenant_id=? AND in_company(mo_operation_time_logs.company_id) AND machine_id=? AND ended_at IS NULL",
                            T,
                            m)
                    .isEmpty()) {
                machine = m;
                break;
            }
        if (machine == null) {
            log.info("Timed variance demo order (V81) skipped: both injection moulders are running");
            return;
        }
        String order = str(
                mo.create(
                        PLANNER,
                        new ManufacturingCommands.Manufacture(
                                str(bom.getFirst(), "id"),
                                machine,
                                null,
                                new BigDecimal("3000"),
                                "NORMAL",
                                Store.today().plusDays(2).toString()),
                        "demo-v51-mo-order"),
                "id");
        mo.transition(ADMIN, order, "approve", "demo-v51-mo-approve");
        mo.transition(WAREHOUSE, order, "reserve", "demo-v51-mo-reserve");
        mo.transition(WAREHOUSE, order, "issue", "demo-v51-mo-issue");
        String start = machine.equals("im01") ? null : machine;
        String mould = operation(order, 10);
        operations.start(OPERATOR, mould, new OperationCommands.Start(start, "SETUP", null), "demo-v51-mo-10-setup");
        logged(mould, 360, 75);
        operations.pause(OPERATOR, mould, new OperationCommands.Pause("Mould change done"), "demo-v51-mo-10-pause");
        operations.resume(OPERATOR, mould, new OperationCommands.Resume("RUN", null), "demo-v51-mo-10-run");
        logged(mould, 285, 40);
        operations.finish(
                OPERATOR,
                mould,
                new OperationCommands.Quantities(
                        new BigDecimal("2950"), new BigDecimal("50"), "Short shots while the mould warmed up (demo)"),
                "demo-v51-mo-10-finish");
        String check = operation(order, 20);
        operations.start(OPERATOR, check, new OperationCommands.Start(start, "RUN", null), "demo-v51-mo-20-start");
        logged(check, 245, 18);
        operations.finish(
                OPERATOR,
                check,
                new OperationCommands.Quantities(new BigDecimal("2950"), BigDecimal.ZERO, ""),
                "demo-v51-mo-20-finish");
        mo.complete(
                OPERATOR,
                order,
                new ManufacturingCommands.Complete(
                        new BigDecimal("2950"),
                        new BigDecimal("50"),
                        new BigDecimal("1800"),
                        new BigDecimal("2400"),
                        "Preform run for the costing demo: short shots at start-up"),
                "demo-v51-mo-complete");
    }

    /** Historical demo observation: the open time log ran {@code minutes} from {@code minutesAgo} before seeding. */
    private void logged(String operation, int minutesAgo, int minutes) {
        s.db().update(
                        "UPDATE mo_operation_time_logs SET started_at=now()-make_interval(mins => ?),ended_at=now()-make_interval(mins => ?),end_reason='PAUSED' WHERE tenant_id=? AND operation_id=? AND ended_at IS NULL",
                        minutesAgo,
                        minutesAgo - minutes,
                        T,
                        operation);
    }

    /** The accountant persona (V24) approves; the administrator when that persona is missing. */
    private Actor approver() {
        return s.list("SELECT 1 FROM users WHERE tenant_id=? AND id=?", T, FINANCE.id())
                        .isEmpty()
                ? ADMIN
                : FINANCE;
    }

    private String operation(String order, int seq) {
        return str(
                s.one(
                        "SELECT id FROM mo_operations WHERE tenant_id=? AND in_company(mo_operations.company_id) AND order_id=? AND seq=?",
                        T,
                        order,
                        seq),
                "id");
    }

    private void rates(String machine, String rate, String basis, String overhead) {
        standards.rates(
                approver(),
                machine,
                new CostingCommands.Rates(rate == null ? null : new BigDecimal(rate), basis, new BigDecimal(overhead)),
                "demo-v51-std-rates-" + machine);
    }

    private void purchased(String item, String source, String price, LocalDate from, String notes) {
        Map<String, Object> v = standards.create(
                PLANNER,
                new CostingCommands.Standard(
                        item,
                        "PURCHASED",
                        from.toString(),
                        null,
                        null,
                        null,
                        null,
                        source,
                        price == null ? null : new BigDecimal(price),
                        notes),
                "demo-v51-std-" + item);
        standards.approve(approver(), str(v, "id"), "demo-v51-std-" + item + "-approve");
    }

    private void manufactured(String item, String lot, String scrap, LocalDate from, String notes) {
        Map<String, Object> v = standards.create(
                PLANNER,
                new CostingCommands.Standard(
                        item,
                        "MANUFACTURED",
                        from.toString(),
                        null,
                        null,
                        lot == null ? null : new BigDecimal(lot),
                        new BigDecimal(scrap),
                        null,
                        null,
                        notes),
                "demo-v51-std-" + item.toLowerCase());
        standards.approve(approver(), str(v, "id"), "demo-v51-std-" + item.toLowerCase() + "-approve");
    }
}
