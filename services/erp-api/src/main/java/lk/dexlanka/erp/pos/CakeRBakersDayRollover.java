package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.inventory.AdjustmentService;
import lk.dexlanka.erp.inventory.InventoryCommands;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantScope;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import lk.dexlanka.erp.traceability.RecallHolds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Demo day rollover of the Choice Of Collection sample client ({@link CakeRBakersDemoSeed}), demo profile only: on startup and
 * at 00:01 Asia/Colombo, so the shared demo till works on every new day.
 *
 * <p>Shifts still open (or waiting for a recovery review) from an earlier business date are recovered through the real
 * commands with the expected count, so nothing is over or short. The registers ask for a second person, and the only
 * sign-in of the shared demo is the owner, so two system users of the workspace count and review them (POS managers
 * with no known password, active only inside the rollover's transaction). Then, unless a shift was already opened today, a demo morning bake tops the shelves up
 * through a stock adjustment, the cashier and the owner open today's shifts with a float, a handful of cash and card
 * sales are rung up, overdue cake orders are finished and collected, and new cake orders are booked for tomorrow and the
 * day after.
 *
 * <p>Idempotent per day: every command uses a {@code demo-cakerbakers-day-<date>-} key and the day is skipped once one
 * exists, so a restart on the same day changes nothing. A shift a visitor opened today is left alone. Only the demo
 * workspace is touched; one transaction, rolled back and logged on failure.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1220)
public class CakeRBakersDayRollover implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(CakeRBakersDayRollover.class);
    static final String K = "demo-cakerbakers-day-";
    static final String CLOSER_EMAIL = "day-close@choiceofcollection.demo";
    static final String REVIEWER_EMAIL = "day-review@choiceofcollection.demo";

    /** What one run did. */
    enum Outcome {
        NOT_SEEDED,
        PERIOD_CLOSED,
        ALREADY_ROLLED,
        SHIFT_OPEN_TODAY,
        ROLLED
    }

    /** Shelf level the morning bake tops each product up to (a full bake stays below the default Rs. 50,000 policy). */
    private static final Map<String, Integer> PAR = new LinkedHashMap<>();

    static {
        PAR.put("CK-CHOC-1KG", 2);
        PAR.put("CK-RV-1KG", 2);
        PAR.put("CK-BF-1KG", 2);
        PAR.put("CK-RIBBON-1KG", 2);
        PAR.put("CK-BUTTER-500", 4);
        PAR.put("CK-CHOC-SLC", 10);
        PAR.put("CK-CHEESE-SLC", 8);
        PAR.put("CC-VAN", 12);
        PAR.put("CC-CHOC", 12);
        PAR.put("CC-RV", 12);
        PAR.put("BR-SANDWICH", 10);
        PAR.put("BR-BROWN", 8);
        PAR.put("BR-TEABUN", 8);
        PAR.put("BR-ROLLS", 6);
        PAR.put("BR-BAGUETTE", 5);
        PAR.put("PS-FISHBUN", 15);
        PAR.put("PS-CHKROLL", 15);
        PAR.put("PS-SAUSAGE", 12);
        PAR.put("PS-CROISSANT", 10);
        PAR.put("PS-DANISH", 8);
        PAR.put("PS-ECLAIR", 10);
        PAR.put("PK-BOX-1KG", 20);
        PAR.put("PK-CUPBOX6", 10);
        PAR.put("TG-CANDLES", 10);
        PAR.put("TG-NUMCANDLE", 6);
        PAR.put("TG-CARD", 6);
    }

    /** The front counter's baskets (sku, quantity, ...); four a day, rotating. */
    private static final String[][] FRONT = {
        {"PS-FISHBUN", "4", "PS-CHKROLL", "2", "BR-SANDWICH", "1"},
        {"CK-CHOC-SLC", "2", "CK-CHEESE-SLC", "2", "CC-VAN", "4", "PK-CUPBOX6", "1"},
        {"BR-TEABUN", "2", "BR-BROWN", "1", "PS-CROISSANT", "3"},
        {"CK-RIBBON-1KG", "1", "PK-BOX-1KG", "1", "TG-CANDLES", "1"},
        {"PS-DANISH", "2", "PS-ECLAIR", "4", "BR-BAGUETTE", "1"}
    };

    /** The cake counter's baskets. */
    private static final String[][] CAKE = {
        {"CK-BF-1KG", "1", "PK-BOX-1KG", "1", "TG-NUMCANDLE", "2"},
        {"CC-RV", "6", "PK-CUPBOX6", "1", "TG-CARD", "1"}
    };

    /** event, design, flavour, allergens, message. */
    private static final String[][] CAKES = {
        {"Birthday", "Rainbow sprinkles, pastel buttercream", "Vanilla", "Egg", "Happy Birthday Dinuli"},
        {"Engagement", "White roses and gold leaf", "Red velvet", null, "Congratulations Amaya & Ravi"},
        {"Office party", "Company colours, blue and white", "Chocolate", "Nuts", "Well done team"},
        {"Graduation", "Mortarboard topper, navy and gold", "Coffee", null, "Congratulations Graduate"},
        {"Anniversary", "Heart shape, red and white", "Butter", "Egg", "Happy 10th Anniversary"}
    };

    private final Store s;
    private final PasswordEncoder passwords;
    private final WorkspaceLookup workspaces;
    private final PosSessionService sessions;
    private final PosSaleService sales;
    private final PosPickupService pickups;
    private final PosCakeProduction cakes;
    private final AdjustmentService adjustments;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final boolean demo;

    CakeRBakersDayRollover(
            Store s,
            PasswordEncoder passwords,
            WorkspaceLookup workspaces,
            PosSessionService sessions,
            PosSaleService sales,
            PosPickupService pickups,
            PosCakeProduction cakes,
            AdjustmentService adjustments,
            ObjectMapper json,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.passwords = passwords;
        this.workspaces = workspaces;
        this.sessions = sessions;
        this.sales = sales;
        this.pickups = pickups;
        this.cakes = cakes;
        this.adjustments = adjustments;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (demo) rollover();
    }

    /** Just after midnight, while the demo runs. */
    @Scheduled(cron = "0 1 0 * * *", zone = "Asia/Colombo")
    void midnight() {
        if (demo) rollover();
    }

    /** Rolls the Choice Of Collection demo over to today; null when the workspace is missing or the run failed (logged). */
    public synchronized Outcome rollover() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) return null;
        // tenants has no row-level security; only a demo workspace is ever rolled over.
        var demoTenant = s.list("SELECT 1 FROM tenants WHERE id=? AND demo AND name=?", tenant, DemoAccounts.CLIENT);
        if (demoTenant.isEmpty()) return null;
        try {
            Outcome outcome = TenantScope.call(
                    tenant, "Demo day rollover", () -> tx.execute(status -> day(tenant, Store.today())));
            if (outcome == Outcome.ROLLED) log.info("Choice Of Collection demo rolled over to {}", Store.today());
            return outcome;
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection demo day rollover did not run: {}", e.getMessage());
            return null;
        }
    }

    private record Day(String tenant, LocalDate today, String key, Actor owner, Actor cashier) {}

    Outcome day(String tenant, LocalDate today) {
        Actor owner = person(tenant, DemoAccounts.CLIENT_OWNER_EMAIL);
        Actor cashier = person(tenant, DemoAccounts.CLIENT_CASHIER_EMAIL);
        String front = register(tenant, "FRONT");
        String counter = register(tenant, "CAKE");
        if (owner == null || cashier == null || front == null || counter == null) return Outcome.NOT_SEEDED;
        String key = K + today;
        if (!s.list(
                        "SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE ? LIMIT 1",
                        tenant,
                        key + "-%")
                .isEmpty()) return Outcome.ALREADY_ROLLED;
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        tenant,
                        today)
                .isEmpty()) return Outcome.PERIOD_CLOSED;
        var d = new Day(tenant, today, key, owner, cashier);

        closeEarlierShifts(d);
        if (!s.list("SELECT 1 FROM pos_sessions WHERE tenant_id=? AND business_date=? LIMIT 1", tenant, today)
                .isEmpty()) return Outcome.SHIFT_OPEN_TODAY;

        String shop = str(
                s.one("SELECT warehouse_id FROM pos_registers WHERE tenant_id=? AND id=?", tenant, front),
                "warehouse_id");
        var ids = new LinkedHashMap<String, String>();
        for (var row : s.list("SELECT id,sku FROM items WHERE tenant_id=? AND active", tenant))
            ids.put(str(row, "sku"), str(row, "id"));
        bake(d, shop, ids);

        String frontShift = open(d, cashier, front, "5000.00", "shift-front");
        String cakeShift = open(d, owner, counter, "3000.00", "shift-cake");
        String cash = method(tenant, "CASH");
        String card = method(tenant, "CARD");
        int n = today.getDayOfYear();
        for (int i = 0; i < 4; i++) {
            var basket = FRONT[(n + i) % FRONT.length];
            Tenders tenders = switch (i) {
                case 1 -> cardTenders(card, d, i);
                case 3 -> splitTenders(cash, card, d, i);
                default -> cashTenders(cash);
            };
            sale(d, cashier, frontShift, front, shop, ids, tenders, "front-sale-" + (i + 1), basket);
        }
        sale(d, owner, cakeShift, counter, shop, ids, cashTenders(cash), "cake-sale-1", CAKE[n % CAKE.length]);
        sale(
                d,
                owner,
                cakeShift,
                counter,
                shop,
                ids,
                cardTenders(card, d, 9),
                "cake-sale-2",
                CAKE[(n + 1) % CAKE.length]);

        collectOverdueCakes(d, cakeShift, counter, cash);
        bookCakes(d, cakeShift, counter, ids);
        return Outcome.ROLLED;
    }

    // ------------------------------------------------------------------ earlier-day shifts

    /**
     * Recovers every shift still open from an earlier business date with its expected count (the system closer counts,
     * the system reviewer approves), and reviews earlier-day shifts still waiting for a review. The two system users are
     * active only inside this transaction, so they never sign in and never take a seat.
     */
    private void closeEarlierShifts(Day d) {
        var stale = s.list(
                "SELECT * FROM pos_sessions WHERE tenant_id=? AND status IN ('OPEN','REVIEW') AND business_date<? ORDER BY business_date,number",
                d.tenant(),
                d.today());
        if (stale.isEmpty()) return;
        Actor closer = system(d.tenant(), CLOSER_EMAIL, "Demo day close (system)");
        Actor reviewer = system(d.tenant(), REVIEWER_EMAIL, "Demo day review (system)");
        var methods = s.list(
                "SELECT * FROM pos_payment_methods WHERE tenant_id=? AND type IN ('CASH','CARD','BANK') ORDER BY sort_order,code",
                d.tenant());
        active(d.tenant(), true, closer, reviewer);
        for (var session : stale) {
            String id = str(session, "id");
            String number = str(session, "number");
            String status = str(session, "status");
            if (status.equals("OPEN")) {
                var counts = new ArrayList<PosCommands.Count>();
                for (var m : methods)
                    counts.add(new PosCommands.Count(str(m, "id"), sessions.expected(closer, session, m), null));
                var counted = sessions.recover(
                        closer,
                        id,
                        new PosCommands.CloseSession(
                                counts,
                                null,
                                "Demo day rollover: shift of " + session.get("business_date")
                                        + " closed with the expected count"),
                        d.key() + "-recover-" + number);
                status = str(counted, "status");
            }
            if (status.equals("REVIEW")) {
                var row = s.one(
                        "SELECT cashier_id,counted_by FROM pos_sessions WHERE tenant_id=? AND id=?", d.tenant(), id);
                Actor by = differs(reviewer, row) ? reviewer : closer;
                sessions.review(
                        by,
                        id,
                        new PosCommands.ReviewSession("Demo day rollover: count accepted", null),
                        d.key() + "-review-" + number);
            }
        }
        active(d.tenant(), false, closer, reviewer);
    }

    private void active(String tenant, boolean active, Actor... users) {
        for (var u : users)
            s.db().update(
                            "UPDATE users SET active=?,deactivated_at=CASE WHEN ? THEN NULL ELSE now() END WHERE tenant_id=? AND id=?",
                            active,
                            active,
                            tenant,
                            u.id());
    }

    private static boolean differs(Actor a, Map<String, Object> session) {
        return !a.id().equals(session.get("cashier_id")) && !a.id().equals(session.get("counted_by"));
    }

    /** A POS manager of the workspace with no known password, added once and inactive outside the rollover. */
    private Actor system(String tenant, String email, String name) {
        var rows = s.list("SELECT id FROM users WHERE tenant_id=? AND lower(email)=?", tenant, email);
        String id;
        if (rows.isEmpty()) {
            id = Store.id();
            s.db().update(
                            "INSERT INTO users(id,tenant_id,email,name,password_hash,role,active,deactivated_at) VALUES(?,?,?,?,?,'SALES',false,now())",
                            id,
                            tenant,
                            email,
                            name,
                            passwords.encode(Store.id() + Store.id()));
        } else id = str(rows.getFirst(), "id");
        return new Actor(id, tenant, email, name, "SALES");
    }

    // ------------------------------------------------------------------ the new day

    /** The demo morning bake: one stock adjustment that tops every product up to its shelf level. */
    private void bake(Day d, String shop, Map<String, String> ids) {
        var lines = new ArrayList<InventoryCommands.AdjustmentLine>();
        for (var e : PAR.entrySet()) {
            String item = ids.get(e.getKey());
            if (item == null) continue;
            BigDecimal missing = BigDecimal.valueOf(e.getValue()).subtract(available(d, item, shop));
            if (missing.signum() <= 0) continue;
            var cost = s.list(
                    "SELECT unit_cost FROM lots WHERE tenant_id=? AND in_company(lots.company_id) AND item_id=? AND unit_cost IS NOT NULL ORDER BY created_at DESC,id LIMIT 1",
                    d.tenant(),
                    item);
            BigDecimal unitCost =
                    cost.isEmpty() ? BigDecimal.ZERO : dec(cost.getFirst().get("unit_cost"));
            lines.add(new InventoryCommands.AdjustmentLine("FOUND", null, item, shop, missing, unitCost, null));
        }
        if (lines.isEmpty()) return;
        String id = str(
                adjustments.create(
                        d.owner(),
                        new InventoryCommands.Adjustment(
                                "OTHER",
                                "Demo morning bake for " + d.today() + ": fresh stock for the shop counter",
                                lines),
                        d.key() + "-bake"),
                "id");
        var posted = adjustments.post(d.owner(), id, d.key() + "-bake-post");
        // A visitor may have lowered the approval threshold; the till then sells what is left on the shelves.
        if (!"POSTED".equals(posted.get("status"))) adjustments.cancel(d.owner(), id, d.key() + "-bake-cancel");
    }

    /** Free stock the till can sell today (released, not expired, not on a recall hold, not reserved). */
    private BigDecimal available(Day d, String item, String warehouse) {
        return dec(s.db().queryForObject(
                        "SELECT COALESCE(SUM(b.quantity-b.reserved),0) FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND in_company(l.company_id) AND b.lot_id=l.id"
                                + " WHERE l.tenant_id=? AND l.item_id=? AND l.warehouse_id=? AND l.status='RELEASED'"
                                + " AND (l.expiry_date IS NULL OR l.expiry_date>=?) AND b.quantity-b.reserved>0 AND "
                                + RecallHolds.free("l"),
                        BigDecimal.class,
                        d.tenant(),
                        item,
                        warehouse,
                        d.today()));
    }

    private String open(Day d, Actor actor, String register, String openingFloat, String key) {
        return str(
                sessions.open(
                        actor,
                        new PosCommands.OpenSession(register, new BigDecimal(openingFloat), null),
                        d.key() + "-" + key),
                "id");
    }

    private interface Tenders {
        List<PosCommands.Tender> of(BigDecimal total);
    }

    /** Cash rounded up to the next Rs. 100 (change given). */
    private static Tenders cashTenders(String cash) {
        return total -> List.of(new PosCommands.Tender(
                cash,
                total.divide(new BigDecimal("100"), 0, RoundingMode.CEILING).multiply(new BigDecimal("100")),
                null,
                null,
                null));
    }

    private static Tenders cardTenders(String card, Day d, int i) {
        return total -> List.of(card(card, d, i, total));
    }

    /** Rs. 1,000 in cash and the rest by card (all cash when the total is smaller). */
    private static Tenders splitTenders(String cash, String card, Day d, int i) {
        BigDecimal part = new BigDecimal("1000.00");
        return total -> total.compareTo(part) <= 0
                ? cashTenders(cash).of(total)
                : List.of(new PosCommands.Tender(cash, part, null, null, null), card(card, d, i, total.subtract(part)));
    }

    private static PosCommands.Tender card(String card, Day d, int i, BigDecimal amount) {
        int n = d.today().getDayOfYear();
        return new PosCommands.Tender(
                card,
                amount,
                "TID " + (2210 + i),
                String.format("%04d", (n * 37 + i * 911) % 10000),
                "R"
                        + String.format(
                                "%02d%02d", d.today().getMonthValue(), d.today().getDayOfMonth()) + i);
    }

    /** Rings up the basket's products that are on the shelf, then prints the receipt. */
    private void sale(
            Day d,
            Actor actor,
            String session,
            String register,
            String shop,
            Map<String, String> ids,
            Tenders tenders,
            String key,
            String[] basket) {
        var lines = new ArrayList<PosCommands.Line>();
        for (int i = 0; i < basket.length; i += 2) {
            String item = ids.get(basket[i]);
            BigDecimal quantity = new BigDecimal(basket[i + 1]);
            if (item != null && available(d, item, shop).compareTo(quantity) >= 0)
                lines.add(new PosCommands.Line(item, null, "pcs", quantity, null, null, null));
        }
        if (lines.isEmpty()) return;
        var cart = new PosCommands.Cart(null, lines, null, null, null);
        BigDecimal total = dec(sales.quote(actor, register, cart).get("total_amount"));
        var receipt = sales.complete(
                actor,
                new PosCommands.Complete(session, cart, tenders.of(total), total, null, null),
                d.key() + "-" + key);
        printed(actor, saleId(receipt), d.key() + "-" + key);
    }

    @SuppressWarnings("unchecked")
    private static String saleId(Map<String, Object> receipt) {
        return str((Map<String, Object>) receipt.get("sale"), "id");
    }

    private void printed(Actor actor, String sale, String key) {
        sales.receiptPrint(actor, sale, new PosCommands.ReceiptPrint("PRINT", null), key + "-print");
        sales.receiptPrint(actor, sale, new PosCommands.ReceiptPrint("PRINTED", null), key + "-printed");
    }

    // ------------------------------------------------------------------ cake orders

    /** Cake orders whose pickup day has passed are finished and collected at the cake counter, the balance in cash. */
    private void collectOverdueCakes(Day d, String session, String register, String cash) {
        var overdue = s.list("""
                SELECT p.id,p.number FROM pos_pickup_orders p JOIN pos_registers r ON r.tenant_id=p.tenant_id AND r.id=?
                WHERE p.tenant_id=? AND p.kind='CAKE' AND p.status='OPEN' AND p.cod_delivery_id IS NULL
                  AND p.cake_details IS NOT NULL AND p.warehouse_id=r.warehouse_id AND p.pickup_at<?
                ORDER BY p.pickup_at,p.number""", register, d.tenant(), d.today().atStartOfDay());
        for (var order : overdue) {
            String id = str(order, "id");
            String number = str(order, "number");
            for (String stage : List.of("IN_PRODUCTION", "READY")) {
                var row = s.one(
                        "SELECT COALESCE(cake_stage,'AWAITING_PRODUCTION') AS cake_stage,version FROM pos_pickup_orders WHERE tenant_id=? AND id=?",
                        d.tenant(),
                        id);
                if (stage.equals("IN_PRODUCTION") && !"AWAITING_PRODUCTION".equals(row.get("cake_stage"))) continue;
                if (stage.equals("READY") && "READY".equals(row.get("cake_stage"))) continue;
                stage(
                        d,
                        id,
                        ((Number) row.get("version")).intValue(),
                        stage,
                        "Demo day rollover",
                        "stage-" + number + "-" + stage);
            }
            PosCommands.Cart cart;
            try {
                cart = json.readValue(
                        str(
                                s.one("SELECT cart FROM pos_pickup_orders WHERE tenant_id=? AND id=?", d.tenant(), id),
                                "cart"),
                        PosCommands.Cart.class);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("Could not read the cart of cake order " + number, e);
            }
            var quote = sales.quote(d.owner(), register, cart, id);
            BigDecimal due = dec(quote.get("balance_due"));
            var receipt = sales.complete(
                    d.owner(),
                    new PosCommands.Complete(
                            session,
                            cart,
                            due.signum() == 0 ? List.of() : cashTenders(cash).of(due),
                            dec(quote.get("total_amount")),
                            null,
                            null,
                            id),
                    d.key() + "-collect-" + number);
            printed(d.owner(), saleId(receipt), d.key() + "-collect-" + number);
        }
    }

    /** Two new custom cakes: one for tomorrow (in production) and one for the day after (awaiting production). */
    private void bookCakes(Day d, String session, String register, Map<String, String> ids) {
        String cake = ids.get("MT-CAKE");
        String message = ids.get("SV-MESSAGE");
        if (cake == null || message == null) return;
        var customers = s.list(
                "SELECT id FROM partners WHERE tenant_id=? AND type='CUSTOMER' AND active ORDER BY name,id",
                d.tenant());
        if (customers.isEmpty()) return;
        int n = d.today().getDayOfYear();
        for (int i = 0; i < 2; i++) {
            LocalDate pickupDay = d.today().plusDays(i + 1);
            var c = CAKES[(n + i) % CAKES.length];
            String size = i == 0 ? "1" : "1.5";
            var cart = new PosCommands.Cart(
                    str(customers.get((n + i) % customers.size()), "id"),
                    List.of(
                            new PosCommands.Line(cake, null, "kg", new BigDecimal(size), null, null, null),
                            new PosCommands.Line(message, null, "pcs", BigDecimal.ONE, null, null, null)),
                    null,
                    null,
                    null);
            BigDecimal total = dec(sales.quote(d.owner(), register, cart).get("total_amount"));
            BigDecimal advance = total.divide(new BigDecimal("2"), 0, RoundingMode.DOWN);
            String id = str(
                    pickups.create(
                            d.owner(),
                            new PosCommands.BookPickup(
                                    session,
                                    "CAKE",
                                    pickupDay + (i == 0 ? "T16:00" : "T11:00"),
                                    c[1] + ", write \"" + c[4] + "\"",
                                    advance,
                                    total,
                                    cart,
                                    null,
                                    new PosCommands.CakeDetails(
                                            c[0],
                                            pickupDay + "T08:00",
                                            c[1],
                                            c[2],
                                            size + " kg",
                                            c[3],
                                            d.owner().id()),
                                    null),
                            d.key() + "-cake-" + (i + 1)),
                    "id");
            if (i == 0) stage(d, id, 0, "IN_PRODUCTION", "Sponges baked", "cake-" + (i + 1) + "-start");
        }
    }

    private void stage(Day d, String pickup, int version, String stage, String reason, String key) {
        var command = json.createObjectNode();
        command.put("expectedVersion", version);
        command.put("fulfilmentStatus", stage);
        command.put("reason", reason);
        cakes.update(d.owner(), pickup, command, d.key() + "-" + key);
    }

    // ------------------------------------------------------------------ lookups

    private Actor person(String tenant, String email) {
        var rows = s.list(
                "SELECT id,tenant_id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?", tenant, email);
        if (rows.size() != 1) return null;
        var u = rows.getFirst();
        return new Actor(str(u, "id"), str(u, "tenant_id"), str(u, "email"), str(u, "name"), str(u, "role"));
    }

    private String register(String tenant, String code) {
        var rows = s.list("SELECT id FROM pos_registers WHERE tenant_id=? AND code=? AND active", tenant, code);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }

    private String method(String tenant, String code) {
        return str(s.one("SELECT id FROM pos_payment_methods WHERE tenant_id=? AND code=?", tenant, code), "id");
    }
}
