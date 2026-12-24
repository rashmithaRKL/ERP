package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.demo.DemoSeed;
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
 * V116 demo data (fictional), recorded through the real commands at "Front counter": two couriers and four cash-on-delivery
 * reservations of party supplies, one in each stage — planned, out with the courier, failed (awaiting a retry) and
 * delivered. The delivered one had a deposit; it sold on the COD tender in the cashier's open shift, the courier
 * collected the balance, and the cashier recorded the courier's remittance with a courier fee approved by the demo
 * administrator's supervisor PIN. Everything posted today reconciles: COD receivable and courier custody end at zero.
 *
 * <p>Idempotent: skipped once any {@code demo-v116-} key exists, when the demo tenant, the V104 retail items, the
 * cashier's open session at FRONT or three customers are missing, or today's period is closed; runs in its own
 * transaction after the V84 till, V104 retail and V115 cake seeds.
 */
@Component
@Order(DemoSeed.ORDER + 1070)
@SeedsWorkspace(DemoPersonas.TENANT)
public class CodDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(CodDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;
    private static final Actor ADMIN = DemoPersonas.ADMIN;
    private static final Actor CASHIER = DemoPersonas.CASHIER;

    private final Store s;
    private final PosPickupService pickups;
    private final PosSaleService sales;
    private final CodDeliveryService deliveries;
    private final CodRemittanceService remittances;
    private final PosOverrideService overrides;
    private final TransactionTemplate tx;
    private final boolean demo;

    CodDemoSeed(
            Store s,
            PosPickupService pickups,
            PosSaleService sales,
            CodDeliveryService deliveries,
            CodRemittanceService remittances,
            PosOverrideService overrides,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.pickups = pickups;
        this.sales = sales;
        this.deliveries = deliveries;
        this.remittances = remittances;
        this.overrides = overrides;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Cash on delivery demo data (V116) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v116-} command has run. */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v116-%' LIMIT 1", T)
                .isEmpty()) return;
        LocalDate today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        T,
                        today)
                .isEmpty()) return;
        var sessions = s.list("""
                SELECT x.id,x.register_id FROM pos_sessions x
                JOIN pos_registers r ON r.tenant_id=x.tenant_id AND r.id=x.register_id
                WHERE x.tenant_id=? AND x.cashier_id=? AND x.status='OPEN' AND x.business_date=? AND r.code='FRONT'
                """, T, CASHIER.id(), today);
        if (sessions.isEmpty()) return;
        var items = new HashMap<String, String>();
        for (String sku : List.of("TG-BALLOON", "TG-CANDLES", "TG-CARD")) {
            var rows = s.list("SELECT id FROM items WHERE tenant_id=? AND sku=? AND active", T, sku);
            if (rows.isEmpty()) return;
            items.put(sku, str(rows.getFirst(), "id"));
        }
        var customers = s.list(
                "SELECT id FROM partners WHERE tenant_id=? AND type='CUSTOMER' AND active ORDER BY name,id LIMIT 3", T);
        if (customers.size() < 3) return;
        String session = str(sessions.getFirst(), "id");
        String register = str(sessions.getFirst(), "register_id");
        String first = str(customers.get(0), "id");
        String second = str(customers.get(1), "id");
        String third = str(customers.get(2), "id");
        LocalDateTime tomorrow = today.plusDays(1).atStartOfDay();

        String swift = courier("Swift Lanka Couriers", "demo-v116-courier-swift");
        String riders = courier("Kandy Road Riders", "demo-v116-courier-riders");

        // Planned: candles for tomorrow afternoon, not yet with a courier.
        String candles =
                book(session, register, second, "0", "demo-v116-booking-candles", line(items.get("TG-CANDLES"), "2"));
        plan(
                candles,
                "Ruwan Jayasinghe",
                "0770000102",
                "45 Lake Drive, Nugegoda",
                "Leave with the security desk",
                tomorrow.plusHours(15),
                "demo-v116-plan-candles");

        // Out with the courier: balloons for tomorrow morning.
        String balloons =
                book(session, register, third, "0", "demo-v116-booking-balloons", line(items.get("TG-BALLOON"), "3"));
        String outForDelivery = plan(
                balloons,
                "Ishara Wickramasinghe",
                "0770000103",
                "8 Station Road, Dehiwala",
                null,
                tomorrow.plusHours(10),
                "demo-v116-plan-balloons");
        dispatch(outForDelivery, swift, "SLC-10421", "demo-v116-dispatch-balloons");

        // Failed: nobody was home; the courier still has the parcel for a retry.
        String gift = book(
                session,
                register,
                first,
                "0",
                "demo-v116-booking-gift",
                line(items.get("TG-CARD"), "1"),
                line(items.get("TG-CANDLES"), "1"));
        String failed = plan(
                gift,
                "Dilan Perera",
                "0770000101",
                "3/1 Temple Lane, Kotte",
                "Call before arriving",
                tomorrow.plusHours(12),
                "demo-v116-plan-gift");
        dispatch(failed, riders, "KRR-2207", "demo-v116-dispatch-gift");
        deliveries.outcome(
                ADMIN,
                failed,
                new CodDeliveryService.Outcome("FAILED", now(), "Customer not at home; will call to reschedule", null),
                "demo-v116-failed-gift");

        // Delivered: a deposit at booking, the balance on delivery, collected and remitted today.
        String party = book(
                session,
                register,
                first,
                "500",
                "demo-v116-booking-party",
                line(items.get("TG-BALLOON"), "4"),
                line(items.get("TG-CARD"), "2"));
        String delivered = plan(
                party,
                "Nadeesha Fernando",
                "0770000104",
                "21 Flower Road, Colombo 7",
                "Birthday surprise: do not ring the bell",
                now().plusHours(2).truncatedTo(ChronoUnit.MINUTES),
                "demo-v116-plan-party");
        dispatch(delivered, swift, "SLC-10398", "demo-v116-dispatch-party");
        var sold = deliveries.outcome(
                ADMIN,
                delivered,
                new CodDeliveryService.Outcome("DELIVERED", now(), null, "Signed by N. Fernando"),
                "demo-v116-delivered-party");
        BigDecimal due = dec(sold.get("codAmount"));
        var collection = deliveries.collect(
                ADMIN,
                delivered,
                new CodDeliveryService.Collection(now(), due, "Rider slip 3398"),
                "demo-v116-collect-party");

        BigDecimal fee = new BigDecimal("150.00").min(due);
        String reference = "SLC-RUN-" + today.getDayOfMonth();
        var approval = overrides.grant(
                CASHIER,
                new PosCommands.OverrideRequest(
                        register,
                        CodRemittanceService.APPROVAL,
                        swift + ":" + reference,
                        fee,
                        ADMIN.id(),
                        PosDemoSeed.DEMO_PIN),
                "demo-v116-remittance-approval");
        remittances.remit(
                CASHIER,
                new CodRemittanceService.Remittance(
                        session,
                        swift,
                        reference,
                        due.subtract(fee),
                        fee,
                        List.of(new CodRemittanceService.Allocation(str(collection, "id"), due)),
                        str(approval, "id"),
                        "Courier delivery fee per the agreed rate card"),
                "demo-v116-remittance");
    }

    private static LocalDateTime now() {
        return CodDeliveryService.now().truncatedTo(ChronoUnit.SECONDS);
    }

    private String courier(String name, String key) {
        return str(deliveries.courier(ADMIN, new CodDeliveryService.Courier(name), key), "id");
    }

    /** A reservation at the till for the quoted total, picked up tomorrow, with {@code advance} as its deposit. */
    private String book(
            String session, String register, String customer, String advance, String key, PosCommands.Line... lines) {
        var cart = new PosCommands.Cart(customer, List.of(lines), null, null, null);
        BigDecimal total = dec(sales.quote(CASHIER, register, cart).get("total_amount"));
        return str(
                pickups.create(
                        CASHIER,
                        new PosCommands.BookPickup(
                                session,
                                "RESERVATION",
                                Store.today().plusDays(1) + "T16:00",
                                "Home delivery, cash on delivery",
                                new BigDecimal(advance),
                                total,
                                cart),
                        key),
                "id");
    }

    private String plan(
            String pickup,
            String recipient,
            String phone,
            String address,
            String instructions,
            LocalDateTime promised,
            String key) {
        BigDecimal total = dec(s.one("SELECT quoted_total FROM pos_pickup_orders WHERE tenant_id=? AND id=?", T, pickup)
                .get("quoted_total"));
        return str(
                deliveries.plan(
                        ADMIN,
                        new CodDeliveryService.Plan(
                                pickup, recipient, phone, address, instructions, promised, BigDecimal.ZERO, total),
                        key),
                "id");
    }

    private void dispatch(String delivery, String courier, String tracking, String key) {
        deliveries.dispatch(ADMIN, delivery, new CodDeliveryService.Dispatch(courier, tracking, now()), key);
    }

    private static PosCommands.Line line(String item, String quantity) {
        return new PosCommands.Line(item, null, "pcs", new BigDecimal(quantity), null, null, null);
    }
}
