package lk.dexlanka.erp.pos;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V84 demo data (fictional), recorded through the real commands: the cashier persona ({@code demo.cashier@dexlanka.test},
 * created here), register "Front counter" (FC) on the finished-goods warehouse with the default payment methods, a price
 * book with the four finished goods and an open-price "Delivery charge", quick keys, and the administrator's
 * supervisor PIN ({@value #DEMO_PIN}, demo only). The cashier works one session that is closed today (cash, card,
 * split and on-account sales, a return to the drawer and a Rs. 20 shortage, under the review threshold) and opens a
 * second one holding a parked sale.
 *
 * <p>Finished-goods stock for the till comes from the demo production; when the shop warehouse holds too little, a
 * small opening lot is added (Dr finished-goods inventory / Cr opening equity), like the base demo opening stock.
 *
 * <p>The floats come from CASH, the default float source. The demo books start with no cash, so the seed records an
 * opening cash balance of one float (Dr CASH / Cr opening equity) before the first shift; without it the second float
 * left cash on hand at Rs. -3,836 (bakery POS audit F02). This is demo data only: production float funding and opening
 * balances are the owner's and accountant's decision.
 *
 * <p>Idempotent: skipped once any {@code demo-v84-} key exists, when the demo tenant is missing or today's period is
 * closed; runs in its own transaction.
 */
@Component
@Order(DemoSeed.ORDER + 840)
@SeedsWorkspace(DemoPersonas.TENANT)
public class PosDemoSeed implements ApplicationRunner {
    /** The demo administrator's supervisor PIN (demo tenant only; documented in ACCEPTANCE.md). */
    public static final String DEMO_PIN = "482916";

    private static final Logger log = LoggerFactory.getLogger(PosDemoSeed.class);
    private static final String T = DemoPersonas.TENANT;
    private static final Actor ADMIN = DemoPersonas.ADMIN;
    private static final Actor CASHIER = DemoPersonas.CASHIER;
    private static final String[][] PRICES = {
        {"bottle", "32.00"}, {"container", "58.00"}, {"cap", "7.50"}, {"food", "45.00"}
    };

    private final Store s;
    private final PasswordEncoder passwords;
    private final PosSetupService setup;
    private final PosSessionService sessions;
    private final PosSaleService sales;
    private final PosReturnService returns;
    private final PosOverrideService overrides;
    private final PosLedger ledger;
    private final TransactionTemplate tx;
    private final boolean demo;

    PosDemoSeed(
            Store s,
            PasswordEncoder passwords,
            PosSetupService setup,
            PosSessionService sessions,
            PosSaleService sales,
            PosReturnService returns,
            PosOverrideService overrides,
            PosLedger ledger,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.passwords = passwords;
        this.setup = setup;
        this.sessions = sessions;
        this.sales = sales;
        this.returns = returns;
        this.overrides = overrides;
        this.ledger = ledger;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!demo || s.list("SELECT 1 FROM tenants WHERE id=?", T).isEmpty()) return;
        try {
            tx.executeWithoutResult(status -> seed());
        } catch (RuntimeException e) {
            log.warn("Point-of-sale demo data (V84) was not added: {}", e.getMessage());
        }
    }

    /** Idempotent: does nothing once a {@code demo-v84-} command has run. */
    public void seed() {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v84-%' LIMIT 1", T)
                .isEmpty()) return;
        var today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        T,
                        today)
                .isEmpty()) return;
        String warehouse = T + "-finished";
        if (s.list("SELECT 1 FROM warehouses WHERE tenant_id=? AND id=? AND active", T, warehouse)
                .isEmpty()) return;
        for (var p : PRICES)
            if (s.list("SELECT 1 FROM items WHERE tenant_id=? AND id=?", T, p[0])
                    .isEmpty()) return;

        if (s.list("SELECT 1 FROM users WHERE id=?", CASHIER.id()).isEmpty())
            s.db().update(
                            "INSERT INTO users(id,tenant_id,email,name,password_hash,role) VALUES(?,?,?,?,?,?)",
                            CASHIER.id(),
                            T,
                            CASHIER.email(),
                            CASHIER.name(),
                            passwords.encode(Store.id() + Store.id()),
                            CASHIER.role());
        stock(warehouse);

        String register = str(
                setup.createRegister(
                        ADMIN,
                        new PosCommands.Register(
                                "FRONT",
                                "Front counter",
                                warehouse,
                                "FC",
                                "80",
                                "Lanka Precision Packaging · Factory shop\nHomagama · VAT reg. 000000000-7000 (demo)",
                                "Goods sold are returnable within 14 days with this receipt. Thank you!",
                                true,
                                new BigDecimal("10"),
                                true,
                                new BigDecimal("500"),
                                new BigDecimal("10000"),
                                true),
                        "demo-v84-register"),
                "id");
        setup.cashiers(
                ADMIN, register, new PosCommands.Cashiers(List.of(CASHIER.id(), ADMIN.id())), "demo-v84-cashiers");
        String vat = code("VAT-STD");
        String from = today.minusDays(30).toString();
        for (var p : PRICES)
            setup.createPrice(
                    ADMIN,
                    new PosCommands.PriceEntry(
                            "ITEM",
                            p[0],
                            "pcs",
                            null,
                            null,
                            null,
                            new BigDecimal(p[1]),
                            false,
                            null,
                            null,
                            vat,
                            null,
                            from,
                            null),
                    "demo-v84-price-" + p[0]);
        setup.createPrice(
                ADMIN,
                new PosCommands.PriceEntry(
                        "CHARGE",
                        null,
                        null,
                        "DELIVERY",
                        "Delivery charge",
                        null,
                        new BigDecimal("500.00"),
                        true,
                        new BigDecimal("250.00"),
                        new BigDecimal("2500.00"),
                        vat,
                        "SALES_REVENUE",
                        from,
                        null),
                "demo-v84-price-delivery");
        String[][] keys = {
            {"Bottles", "1", "500ml bottle", "bottle"},
            {"Bottles", "2", "28mm cap", "cap"},
            {"Food", "1", "1L container", "container"},
            {"Food", "2", "750ml box", "food"}
        };
        for (var k : keys)
            setup.createQuickKey(
                    ADMIN,
                    new PosCommands.QuickKey(null, k[0], Integer.valueOf(k[1]), k[2], k[3], "pcs", null),
                    "demo-v84-key-" + k[3]);
        setup.createQuickKey(
                ADMIN,
                new PosCommands.QuickKey(null, "Services", 1, "Delivery", null, null, "DELIVERY"),
                "demo-v84-key-delivery");
        overrides.setPin(ADMIN, new PosCommands.Pin(DEMO_PIN), "demo-v84-admin-pin");

        String cash = method("CASH");
        String card = method("CARD");
        String onAccount = method("ON_ACCOUNT");

        s.journal(
                ADMIN,
                "POS-OPENING-CASH",
                "Demonstration shop opening cash",
                "CASH",
                "OPENING_EQUITY",
                new BigDecimal("5000.00"));

        // Session 1: a full day, closed with a small shortage.
        String first = str(
                sessions.open(
                        CASHIER,
                        new PosCommands.OpenSession(register, new BigDecimal("5000.00"), null),
                        "demo-v84-session-1"),
                "id");
        var cashSale = sale(
                first,
                register,
                null,
                List.of(line("bottle", "24"), line("cap", "24")),
                total -> List.of(new PosCommands.Tender(cash, roundUp(total), null, null, null)),
                "demo-v84-sale-cash");
        sale(
                first,
                register,
                null,
                List.of(line("container", "12")),
                total -> List.of(new PosCommands.Tender(card, total, "TID 0042", "4242", "A7K29Q")),
                "demo-v84-sale-card");
        sale(
                first,
                register,
                null,
                List.of(line("food", "10"), line("cap", "40")),
                total -> List.of(
                        new PosCommands.Tender(cash, new BigDecimal("300.00"), null, null, null),
                        new PosCommands.Tender(
                                card, total.subtract(new BigDecimal("300.00")), "TID 0043", "1881", "B3M11X")),
                "demo-v84-sale-split");
        String customer = customer();
        if (customer != null)
            sale(
                    first,
                    register,
                    customer,
                    List.of(
                            line("bottle", "120"),
                            new PosCommands.Line(
                                    null, "DELIVERY", null, BigDecimal.ONE, new BigDecimal("750.00"), null, null)),
                    total -> List.of(new PosCommands.Tender(onAccount, total, "PO 7714", null, null)),
                    "demo-v84-sale-account");
        // Two bottles of the cash sale come back unopened: back into their lot, cash out of the drawer.
        var bottleLine = s.one(
                "SELECT id,quantity,amount FROM pos_sale_lines WHERE tenant_id=? AND sale_id=? AND item_id='bottle'",
                T,
                cashSale);
        BigDecimal refund = Store.money(dec(bottleLine.get("amount"))
                        .multiply(new BigDecimal("2"))
                        .divide(dec(bottleLine.get("quantity")), 2, java.math.RoundingMode.HALF_UP))
                .setScale(2, java.math.RoundingMode.HALF_UP);
        var lines = List.of(new PosCommands.ReturnLine(
                str(bottleLine, "id"), null, null, null, new BigDecimal("2"), null, "ORIGINAL_LOT"));
        var requirement = (PosOverrideService.Requirement)
                returns.quote(CASHIER, new PosCommands.ReturnQuote(first, cashSale, null, lines))
                        .get("approval");
        var approved = overrides.grant(
                CASHIER,
                new PosCommands.OverrideRequest(
                        register,
                        requirement.action(),
                        requirement.subject(),
                        requirement.amount(),
                        ADMIN.id(),
                        DEMO_PIN),
                "demo-v84-return-1-approval");
        returns.create(
                CASHIER,
                new PosCommands.Return(
                        first,
                        cashSale,
                        null,
                        "Customer bought two too many",
                        str(approved, "id"),
                        lines,
                        List.of(new PosCommands.Refund(cash, refund, null))),
                "demo-v84-return-1");
        BigDecimal expected = ledger.drawer(CASHIER, first);
        BigDecimal cardTotal = dec(s.db().queryForObject(
                        "SELECT COALESCE(SUM(t.amount-t.refunded_amount),0) FROM pos_sale_tenders t JOIN pos_sales p ON p.tenant_id=t.tenant_id AND p.id=t.sale_id WHERE t.tenant_id=? AND p.session_id=? AND t.type='CARD'",
                        BigDecimal.class,
                        T,
                        first));
        var counts = new ArrayList<PosCommands.Count>();
        counts.add(new PosCommands.Count(cash, expected.subtract(new BigDecimal("20.00")), null));
        counts.add(new PosCommands.Count(card, cardTotal, null));
        sessions.close(
                CASHIER,
                first,
                new PosCommands.CloseSession(counts, null, "Rs. 20 short; probably change given twice"),
                "demo-v84-session-1-close");

        // Session 2: open now, with a parked cart waiting for the customer.
        String second = str(
                sessions.open(
                        CASHIER,
                        new PosCommands.OpenSession(register, new BigDecimal("5000.00"), null),
                        "demo-v84-session-2"),
                "id");
        sales.park(
                CASHIER,
                new PosCommands.Park(
                        second,
                        "Customer fetching the van",
                        new PosCommands.Cart(
                                null, List.of(line("container", "30"), line("cap", "30")), null, null, null)),
                "demo-v84-park-1");
    }

    private interface Tenders {
        List<PosCommands.Tender> of(BigDecimal total);
    }

    /** Quotes the cart as the cashier saw it, completes it and prints its receipt (V103); returns the sale ID. */
    private String sale(
            String session,
            String register,
            String customer,
            List<PosCommands.Line> lines,
            Tenders tenders,
            String key) {
        var cart = new PosCommands.Cart(customer, lines, null, null, null);
        BigDecimal total = dec(sales.quote(CASHIER, register, cart).get("total_amount"));
        var receipt = sales.complete(
                CASHIER, new PosCommands.Complete(session, cart, tenders.of(total), total, null, null), key);
        @SuppressWarnings("unchecked")
        var sale = (java.util.Map<String, Object>) receipt.get("sale");
        String id = str(sale, "id");
        sales.receiptPrint(CASHIER, id, new PosCommands.ReceiptPrint("PRINT", null), key + "-print");
        sales.receiptPrint(CASHIER, id, new PosCommands.ReceiptPrint("PRINTED", null), key + "-printed");
        return id;
    }

    private static PosCommands.Line line(String item, String quantity) {
        return new PosCommands.Line(item, null, "pcs", new BigDecimal(quantity), null, null, null);
    }

    /** What a customer hands over for a cash total: the next Rs. 100 (or the total when it is a round hundred). */
    private static BigDecimal roundUp(BigDecimal total) {
        return total.divide(new BigDecimal("100"), 0, java.math.RoundingMode.CEILING)
                .multiply(new BigDecimal("100"));
    }

    private String method(String code) {
        return str(s.one("SELECT id FROM pos_payment_methods WHERE tenant_id=? AND code=?", T, code), "id");
    }

    private String code(String code) {
        var rows = s.list("SELECT id FROM tax_codes WHERE tenant_id=? AND code=? AND active", T, code);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }

    /** A demo customer without a credit limit or an active dunning hold, for the on-account sale (or null). */
    private String customer() {
        for (String id : List.of("island", "ceylon", "serendib"))
            if (!s.list("""
                            SELECT 1 FROM partners p WHERE p.tenant_id=? AND p.id=? AND p.type='CUSTOMER' AND p.active AND p.credit_limit IS NULL
                              AND NOT EXISTS (SELECT 1 FROM dunning_holds h WHERE h.tenant_id=p.tenant_id AND in_company(h.company_id) AND h.customer_id=p.id AND h.lifted_at IS NULL)""", T, id).isEmpty()) return id;
        return null;
    }

    /** Tops up released stock in the shop warehouse so the demo sales can be issued. */
    private void stock(String warehouse) {
        for (var p : PRICES) {
            BigDecimal available = dec(s.db().queryForObject("""
                    SELECT COALESCE(SUM(b.quantity-b.reserved),0) FROM lots l JOIN stock_balances b ON b.tenant_id=l.tenant_id AND in_company(b.company_id) AND b.lot_id=l.id
                    WHERE l.tenant_id=? AND in_company(l.company_id) AND l.item_id=? AND l.warehouse_id=? AND l.status='RELEASED'""", BigDecimal.class, T, p[0], warehouse));
            if (available.compareTo(new BigDecimal("400")) >= 0) continue;
            var item = s.one("SELECT sku,standard_cost FROM items WHERE tenant_id=? AND id=?", T, p[0]);
            String lot = "pos-opening-" + p[0];
            s.db().update(
                            "INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost) VALUES(?,?,?,?,?,'RELEASED','OPENING','POS-OPENING',?)",
                            lot,
                            T,
                            "FG-POS-" + str(item, "sku").toUpperCase(Locale.ROOT),
                            p[0],
                            warehouse,
                            item.get("standard_cost"));
            BigDecimal value = s.ledger(ADMIN, lot, new BigDecimal("1000"), "POS-OPENING", "DEMO_OPENING_STOCK");
            s.journal(
                    ADMIN, "POS-OPENING", "Demonstration shop opening stock", "FG_INVENTORY", "OPENING_EQUITY", value);
        }
    }
}
