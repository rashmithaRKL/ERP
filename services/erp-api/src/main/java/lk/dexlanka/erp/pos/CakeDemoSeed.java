package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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
import org.springframework.web.server.ResponseStatusException;

/**
 * V115 demo data (fictional), recorded through the real commands on the demo cashier's open session at "Front counter":
 * three custom cakes on the production calendar (in production with a deposit, ready and fully prepaid, awaiting
 * production and unpaid) and two reservations of party supplies, one partly collected with its deposit applied and one
 * with an expiry deadline.
 *
 * <p>Idempotent: skipped once any {@code demo-v115-} key exists, when the demo tenant, the V104 retail items, the
 * cashier's open session dated today (an earlier-day one needs recovery first) or the store-credit method is
 * missing, or today's period is closed; runs in its own transaction after the V84 till and V104 retail seeds.
 */
@Component
@Order(DemoSeed.ORDER + 1060)
@SeedsWorkspace(DemoPersonas.TENANT)
public class CakeDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(CakeDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;
    private static final Actor ADMIN = DemoPersonas.ADMIN;
    private static final Actor CASHIER = DemoPersonas.CASHIER;

    private final Store s;
    private final PosPickupService pickups;
    private final PosCakeProduction cakes;
    private final PosSaleService sales;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final boolean demo;

    CakeDemoSeed(
            Store s,
            PosPickupService pickups,
            PosCakeProduction cakes,
            PosSaleService sales,
            ObjectMapper json,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.pickups = pickups;
        this.cakes = cakes;
        this.sales = sales;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Cake order demo data (V115) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v115-} command has run. */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v115-%' LIMIT 1", T)
                .isEmpty()) return;
        LocalDate today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        T,
                        today)
                .isEmpty()) return;
        var sessions = s.list("""
                SELECT x.id,x.register_id,r.warehouse_id FROM pos_sessions x
                JOIN pos_registers r ON r.tenant_id=x.tenant_id AND r.id=x.register_id
                WHERE x.tenant_id=? AND x.cashier_id=? AND x.status='OPEN' AND r.code='FRONT' AND x.business_date=?
                """, T, CASHIER.id(), today);
        if (sessions.isEmpty()) return;
        if (s.list("SELECT 1 FROM pos_payment_methods WHERE tenant_id=? AND type='STORE_CREDIT' AND active", T)
                .isEmpty()) return;
        var skus = List.of("MT-CAKE", "SV-DECOR", "TG-BALLOON", "TG-CANDLES", "TG-CARD");
        var items = new java.util.HashMap<String, String>();
        for (String sku : skus) {
            var rows = s.list("SELECT id FROM items WHERE tenant_id=? AND sku=? AND active", T, sku);
            if (rows.isEmpty()) return;
            items.put(sku, str(rows.getFirst(), "id"));
        }
        var customers = s.list(
                "SELECT id FROM partners WHERE tenant_id=? AND type='CUSTOMER' AND active ORDER BY name,id LIMIT 3", T);
        if (customers.isEmpty()) return;
        String session = str(sessions.getFirst(), "id");
        String register = str(sessions.getFirst(), "register_id");
        String warehouse = str(sessions.getFirst(), "warehouse_id");
        String maker = maker(warehouse);
        String first = str(customers.getFirst(), "id");
        String second = str(customers.get(Math.min(1, customers.size() - 1)), "id");
        String third = str(customers.get(Math.min(2, customers.size() - 1)), "id");
        String tomorrow = today.plusDays(1).toString();
        String later = today.plusDays(3).toString();

        // A birthday cake in production tomorrow morning, half paid.
        var birthday = cart(first, line(items.get("MT-CAKE"), "kg", "1.5"), line(items.get("SV-DECOR"), "pcs", "1"));
        String inProduction = book(
                session,
                register,
                "CAKE",
                tomorrow + "T16:00",
                "Chocolate sponge, pink buttercream, write \"Happy 7th Birthday Sanuli\"",
                "5000",
                birthday,
                "BDAY-SANULI",
                new PosCommands.CakeDetails(
                        "7th birthday",
                        tomorrow + "T09:00",
                        "Unicorn, pink and gold",
                        "Chocolate",
                        "1.5 kg",
                        "Nuts",
                        maker),
                null,
                "demo-v115-cake-birthday");
        stage(inProduction, 0, "IN_PRODUCTION", "Sponges baked", "demo-v115-cake-birthday-start");

        // An anniversary cake, ready and paid in full.
        var anniversary = cart(second, line(items.get("MT-CAKE"), "kg", "1"));
        String ready = book(
                session,
                register,
                "CAKE",
                tomorrow + "T11:00",
                "Red velvet, white roses, \"25 years\"",
                null,
                anniversary,
                "ANNIV-25",
                new PosCommands.CakeDetails(
                        "Silver anniversary", tomorrow + "T07:30", "White roses", "Red velvet", "1 kg", null, maker),
                null,
                "demo-v115-cake-anniversary");
        stage(ready, 0, "IN_PRODUCTION", "Iced", "demo-v115-cake-anniversary-start");
        stage(ready, 1, "READY", "Boxed in the chiller", "demo-v115-cake-anniversary-ready");

        // A wedding cake later in the week, not scheduled yet and unpaid.
        book(
                session,
                register,
                "CAKE",
                later + "T15:00",
                "Three tiers, ivory fondant, fresh flowers supplied by the customer",
                "0",
                cart(third, line(items.get("MT-CAKE"), "kg", "4")),
                "WED-PERERA",
                new PosCommands.CakeDetails(
                        "Wedding", null, "Ivory fondant, three tiers", "Butter", "4 kg", "Egg", null),
                null,
                "demo-v115-cake-wedding");

        // Party supplies reserved with a deposit; two balloons collected today, the rest held.
        var party = cart(
                first,
                line(items.get("TG-BALLOON"), "pcs", "6"),
                line(items.get("TG-CANDLES"), "pcs", "2"),
                line(items.get("TG-CARD"), "pcs", "1"));
        String reservation = book(
                session,
                register,
                "RESERVATION",
                tomorrow + "T16:00",
                "Collect with the birthday cake",
                "500",
                party,
                "BDAY-SANULI",
                null,
                later + "T18:00",
                "demo-v115-reservation-party");
        var lines = List.of(new PosCommands.PickupLine(1, new BigDecimal("2")));
        var quote = sales.quote(CASHIER, register, party, reservation, lines);
        BigDecimal due = dec(quote.get("balance_due"));
        String cash = str(s.one("SELECT id FROM pos_payment_methods WHERE tenant_id=? AND code='CASH'", T), "id");
        var receipt = sales.complete(
                CASHIER,
                new PosCommands.Complete(
                        session,
                        party,
                        due.signum() == 0 ? List.of() : List.of(new PosCommands.Tender(cash, due, null, null, null)),
                        dec(quote.get("total_amount")),
                        null,
                        null,
                        reservation,
                        lines,
                        0),
                "demo-v115-reservation-party-collect-1");
        @SuppressWarnings("unchecked")
        String sale = str((Map<String, Object>) receipt.get("sale"), "id");
        sales.receiptPrint(
                CASHIER, sale, new PosCommands.ReceiptPrint("PRINT", null), "demo-v115-reservation-party-print");
        sales.receiptPrint(
                CASHIER, sale, new PosCommands.ReceiptPrint("PRINTED", null), "demo-v115-reservation-party-printed");

        // Candles held until tomorrow evening, no deposit.
        book(
                session,
                register,
                "RESERVATION",
                tomorrow + "T10:00",
                "",
                "0",
                cart(second, line(items.get("TG-CANDLES"), "pcs", "4")),
                null,
                null,
                tomorrow + "T19:00",
                "demo-v115-reservation-candles");
    }

    /** Books at the till for the quoted total; {@code advance} null pays the whole total as the deposit. */
    private String book(
            String session,
            String register,
            String kind,
            String pickupAt,
            String instructions,
            String advance,
            PosCommands.Cart cart,
            String reference,
            PosCommands.CakeDetails cake,
            String expiresAt,
            String key) {
        BigDecimal total = dec(sales.quote(CASHIER, register, cart).get("total_amount"));
        return str(
                pickups.create(
                        CASHIER,
                        new PosCommands.BookPickup(
                                session,
                                kind,
                                pickupAt,
                                instructions,
                                advance == null ? total : new BigDecimal(advance),
                                total,
                                cart,
                                reference,
                                cake,
                                expiresAt),
                        key),
                "id");
    }

    private void stage(String pickup, int version, String stage, String reason, String key) {
        var command = json.createObjectNode();
        command.put("expectedVersion", version);
        command.put("fulfilmentStatus", stage);
        command.put("reason", reason);
        cakes.update(ADMIN, pickup, command, key);
    }

    /** A demo user who may make cakes for the shop warehouse, or none. */
    private String maker(String warehouse) {
        for (var candidate : List.of(DemoPersonas.OPERATOR.id(), DemoPersonas.PLANNER.id()))
            try {
                return cakes.validMaker(ADMIN, warehouse, candidate);
            } catch (ResponseStatusException e) {
                // try the next one
            }
        return null;
    }

    private static PosCommands.Cart cart(String customer, PosCommands.Line... lines) {
        return new PosCommands.Cart(customer, List.of(lines), null, null, null);
    }

    private static PosCommands.Line line(String item, String unit, String quantity) {
        return new PosCommands.Line(item, null, unit, new BigDecimal(quantity), null, null, null);
    }
}
