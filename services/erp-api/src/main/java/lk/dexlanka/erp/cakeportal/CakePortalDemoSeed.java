package lk.dexlanka.erp.cakeportal;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.str;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Base64;
import java.util.List;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.notifications.NotificationCommands;
import lk.dexlanka.erp.notifications.NotificationEvent;
import lk.dexlanka.erp.notifications.NotificationService;
import lk.dexlanka.erp.payments.PaymentIntents;
import lk.dexlanka.erp.payments.PaymentNotifications;
import lk.dexlanka.erp.payments.PaymentsDemo;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V131 demo data (fictional) for the Choice Of Collection sample client, demo profile only: the owner turns on the
 * online cake page {@code /order/choice-of-collection} at the cake counter with four cakes (sizes, shapes, flavours,
 * fillings and icing colours, a 50 % deposit, PayHere in its simulated sandbox where V127 set it up, bank transfers
 * through the counter's verified bank method), and three customers send requests: one accepted and waiting for its
 * deposit, one whose deposit arrived through PayHere's notify path with a sandbox signature (now a cake order at the
 * counter), and a wedding cake with a sample reference photo for which the shop proposed a new price. The owner's and the
 * customers' messages are switched on (SMS, the owner also by e-mail) and go to the development inbox.
 *
 * <p>Idempotent: runs once ({@code demo-v131-} keys); skipped while the workspace, its cake counter, the cakes or an
 * open period for today are missing. One transaction, rolled back and logged on failure. No call to PayHere or a bank.
 */
@Component
@Profile("!hosted-demo")
@Order(DemoSeed.ORDER + 1310)
public class CakePortalDemoSeed implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(CakePortalDemoSeed.class);
    static final String K = "demo-v131-";
    static final String SLUG = "choice-of-collection";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Store s;
    private final WorkspaceLookup workspaces;
    private final CakePortalSetup setup;
    private final CakePortalRequests requests;
    private final PublicCakePortal pages;
    private final PaymentIntents intents;
    private final PaymentNotifications notifications;
    private final PaymentsDemo payments;
    private final NotificationService messages;
    private final TransactionTemplate tx;
    private final boolean demo;

    CakePortalDemoSeed(
            Store s,
            WorkspaceLookup workspaces,
            CakePortalSetup setup,
            CakePortalRequests requests,
            PublicCakePortal pages,
            PaymentIntents intents,
            PaymentNotifications notifications,
            PaymentsDemo payments,
            NotificationService messages,
            PlatformTransactionManager transactions,
            @Value("${app.demo:false}") boolean demo) {
        this.s = s;
        this.workspaces = workspaces;
        this.setup = setup;
        this.requests = requests;
        this.pages = pages;
        this.intents = intents;
        this.notifications = notifications;
        this.payments = payments;
        this.messages = messages;
        this.tx = new TransactionTemplate(transactions);
        this.demo = demo;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (demo) seed();
    }

    /** The portal and its requests, in the Choice Of Collection workspace. */
    public void seed() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant == null) return;
        try {
            TenantContext.run(tenant, () -> tx.executeWithoutResult(status -> data(tenant)));
        } catch (RuntimeException e) {
            log.warn("Choice Of Collection online cake demo data (V131) was not added: {}", e.getMessage());
        }
    }

    boolean data(String t) {
        if (!s.list("SELECT 1 FROM idempotency_keys WHERE tenant_id=? AND request_key=?", t, K + "settings")
                .isEmpty()) return false;
        var owner = actor(t, DemoAccounts.CLIENT_OWNER_EMAIL);
        if (owner == null) return false;
        LocalDate today = Store.today();
        if (!s.list(
                        "SELECT 1 FROM financial_periods WHERE tenant_id=? AND in_company(financial_periods.company_id) AND closed AND end_date>=?",
                        t,
                        today)
                .isEmpty()) return false;
        var registers = s.list("SELECT id FROM pos_registers WHERE tenant_id=? AND code='CAKE' AND active", t);
        if (registers.isEmpty()) return false;
        String register = str(registers.getFirst(), "id");
        String choc = item(t, "CK-CHOC-1KG");
        String velvet = item(t, "CK-RV-1KG");
        String ribbon = item(t, "CK-RIBBON-1KG");
        String tiered = item(t, "MT-TIERED");
        if (choc == null || velvet == null || ribbon == null || tiered == null) return false;
        var methods = s.list("""
                SELECT m.id FROM pos_payment_methods m
                JOIN pos_transfer_settings x ON x.tenant_id=m.tenant_id AND x.method_id=m.id AND x.enabled
                WHERE m.tenant_id=? AND m.code='BANK_QR'""", t);
        String transfer = methods.isEmpty() ? null : str(methods.getFirst(), "id");
        boolean payhere = payments.simulated() && intents.onlineReady(owner);
        if (transfer == null && !payhere) return false;

        String fudge = product(owner, "CHOC-FUDGE", "Chocolate fudge cake", choc, null, 1, """
                {"sizes":[{"code":"1KG","label":"1 kg (8–10 people)","price":5200,"quantity":1},
                          {"code":"1-5KG","label":"1.5 kg (12–15 people)","price":7600,"quantity":1.5},
                          {"code":"2KG","label":"2 kg (16–20 people)","price":9900,"quantity":2}],
                 "shapes":[{"code":"ROUND","label":"Round","extra":0},{"code":"SQUARE","label":"Square","extra":0},
                           {"code":"HEART","label":"Heart","extra":500}],
                 "fillings":[{"code":"GANACHE","label":"Chocolate ganache","extra":0},
                             {"code":"MOUSSE","label":"Chocolate mousse","extra":400}],
                 "icings":[{"code":"BROWN","label":"Chocolate","extra":0,"colour":"#5b3a29"},
                           {"code":"WHITE","label":"White","extra":0,"colour":"#ffffff"},
                           {"code":"PINK","label":"Pink","extra":300,"colour":"#f4a7b9"}]}""");
        product(owner, "RED-VELVET", "Red velvet cake", velvet, null, 2, """
                {"sizes":[{"code":"1KG","label":"1 kg (8–10 people)","price":5800,"quantity":1},
                          {"code":"2KG","label":"2 kg (16–20 people)","price":11200,"quantity":2}],
                 "shapes":[{"code":"ROUND","label":"Round","extra":0},{"code":"HEART","label":"Heart","extra":500}],
                 "fillings":[{"code":"CREAM-CHEESE","label":"Cream cheese","extra":0}],
                 "icings":[{"code":"WHITE","label":"Cream cheese white","extra":0,"colour":"#fdf6ec"},
                           {"code":"RED","label":"Velvet red","extra":200,"colour":"#b03a2e"}]}""");
        String ribbons = product(owner, "RIBBON", "Ribbon cake", ribbon, null, 3, """
                {"sizes":[{"code":"1KG","label":"1 kg (8–10 people)","price":3400,"quantity":1},
                          {"code":"2KG","label":"2 kg (16–20 people)","price":6600,"quantity":2}],
                 "flavours":[{"code":"VANILLA","label":"Vanilla","extra":0},{"code":"CHOC","label":"Chocolate","extra":200},
                             {"code":"COFFEE","label":"Coffee","extra":200}],
                 "icings":[{"code":"WHITE","label":"White buttercream","extra":0,"colour":"#ffffff"},
                           {"code":"YELLOW","label":"Yellow","extra":0,"colour":"#f7dc6f"},
                           {"code":"GREEN","label":"Mint green","extra":0,"colour":"#a9dfbf"},
                           {"code":"BLUE","label":"Baby blue","extra":0,"colour":"#aed6f1"}]}""");
        String wedding = product(owner, "WEDDING", "Tiered wedding cake", tiered, 7, 4, """
                {"sizes":[{"code":"2T-3KG","label":"2 tiers, 3 kg (40 people)","price":25500,"quantity":3},
                          {"code":"3T-5KG","label":"3 tiers, 5 kg (70 people)","price":42500,"quantity":5}],
                 "shapes":[{"code":"ROUND","label":"Round","extra":0},{"code":"SQUARE","label":"Square","extra":2000}],
                 "flavours":[{"code":"VANILLA","label":"Vanilla","extra":0},{"code":"CHOC","label":"Chocolate","extra":0},
                             {"code":"BUTTER","label":"Butter","extra":0}],
                 "fillings":[{"code":"BUTTERCREAM","label":"Buttercream","extra":0},
                             {"code":"GANACHE","label":"Chocolate ganache","extra":1500}],
                 "icings":[{"code":"IVORY","label":"Ivory fondant","extra":0,"colour":"#fffff0"},
                           {"code":"WHITE","label":"White fondant","extra":0,"colour":"#ffffff"},
                           {"code":"BLUSH","label":"Blush pink fondant","extra":0,"colour":"#f8d7da"}]}""");

        setup.save(
                owner,
                new CakePortalCommands.Settings(
                        true,
                        SLUG,
                        null,
                        "Design your cake, pick the pickup time and pay a 50% deposit to confirm it. Order 2 days"
                                + " ahead; wedding cakes 7 days.",
                        register,
                        2,
                        60,
                        "1234567",
                        "08:00",
                        "19:00",
                        30,
                        8,
                        20,
                        "PERCENT",
                        new BigDecimal("50"),
                        null,
                        40,
                        new BigDecimal("250"),
                        payhere,
                        transfer,
                        transfer == null
                                ? null
                                : "Pay to Choice Of Collection, Lanka Commercial Bank (demo) ··7788, with your request"
                                        + " number as the reference."),
                K + "settings");
        for (var event : List.of(
                NotificationEvent.CAKE_REQUEST_RECEIVED,
                NotificationEvent.CAKE_REQUEST_ACCEPTED,
                NotificationEvent.CAKE_REQUEST_CHANGED,
                NotificationEvent.CAKE_REQUEST_DECLINED))
            messages.saveEvent(
                    owner,
                    event.name(),
                    new NotificationCommands.SaveEvent(List.of("SMS")),
                    K + "notify-" + event.name().toLowerCase().replace('_', '-'));
        messages.saveEvent(
                owner,
                NotificationEvent.OWNER_CAKE_REQUEST.name(),
                new NotificationCommands.SaveEvent(List.of("SMS", "EMAIL")),
                K + "notify-owner");

        var shop = new CakePortalCommands.Shop(SLUG, null);
        // 1. Accepted, waiting for the deposit.
        String first = submit(
                t,
                shop,
                ribbons,
                "2KG",
                null,
                "CHOC",
                null,
                "YELLOW",
                "Happy 7th Birthday Senuli",
                "Please add a few sprinkles",
                day(t, today.plusDays(4)),
                "16:00",
                "Nimali Perera",
                "0771234501",
                null,
                "si",
                List.of(),
                "request-1");
        requests.accept(owner, first, new CakePortalCommands.Accept(null), K + "accept-1");

        // 2. Accepted and paid online: the deposit made it a cake order at the counter.
        String photo = photo("mt-cake.jpg");
        String second = submit(
                t,
                shop,
                fudge,
                "1-5KG",
                "HEART",
                null,
                "MOUSSE",
                "PINK",
                "Happy Anniversary Amma & Thaththa",
                "",
                day(t, today.plusDays(5)),
                "11:00",
                "Kasun Fernando",
                "0712345602",
                "kasun.f@example.lk",
                "en",
                photo == null ? List.of() : List.of(photo),
                "request-2");
        requests.accept(
                owner,
                second,
                new CakePortalCommands.Accept("Thank you! We will use your photo as the guide."),
                K + "accept-2");
        if (payhere) {
            var r = s.one(
                    "SELECT id,number,partner_id,deposit_amount FROM cake_portal_requests WHERE tenant_id=? AND id=?",
                    t,
                    second);
            var link = intents.portalDepositLink(
                    owner, second, str(r, "partner_id"), dec(r.get("deposit_amount")), str(r, "number"));
            requests.event(owner, second, "PAY_LINK", null, null, "Online payment " + link.get("number"), null);
            notifications.receive(payments.signed(
                    str(link, "id"), "320027150531", dec(link.get("amount")), str(link, "currency"), "2", "VISA"));
        }

        // 3. A wedding cake: the shop proposed a new price, the customer has not answered yet.
        String third = submit(
                t,
                shop,
                wedding,
                "2T-3KG",
                "ROUND",
                "VANILLA",
                "GANACHE",
                "IVORY",
                "",
                "Fresh flowers on top, we will bring them on the morning",
                day(t, today.plusDays(10)),
                "10:00",
                "Priya Shanmugam",
                "0761234503",
                null,
                "ta",
                List.of(),
                "request-3");
        BigDecimal quoted = dec(s.one("SELECT price FROM cake_portal_requests WHERE tenant_id=? AND id=?", t, third)
                .get("price"));
        requests.propose(
                owner,
                third,
                new CakePortalCommands.Propose(
                        quoted.add(new BigDecimal("2500")),
                        null,
                        null,
                        "Fresh flowers need a cake stand and extra support between the tiers; the new price includes them."),
                K + "propose-3");
        log.info("Added the Choice Of Collection online cake page with three sample requests");
        return true;
    }

    private String submit(
            String t,
            CakePortalCommands.Shop shop,
            String productId,
            String size,
            String shape,
            String flavour,
            String filling,
            String icing,
            String message,
            String notes,
            LocalDate day,
            String time,
            String name,
            String mobile,
            String email,
            String language,
            List<String> photos,
            String key) {
        var settings = setup.row(t);
        var product = s.one(
                "SELECT options::text AS options FROM cake_portal_products WHERE tenant_id=? AND id=?", t, productId);
        BigDecimal total = CakePricing.quote(
                        setup.parse(str(product, "options")),
                        new CakePricing.Choice(size, shape, flavour, filling, icing, message),
                        dec(settings.get("message_price")),
                        ((Number) settings.get("message_max")).intValue())
                .total();
        var result = pages.submitRequest(
                t,
                new CakePortalCommands.Submit(
                        shop,
                        "demo",
                        null,
                        productId,
                        size,
                        shape,
                        flavour,
                        filling,
                        icing,
                        message,
                        notes,
                        day.toString(),
                        time,
                        name,
                        mobile,
                        email,
                        language,
                        total,
                        photos,
                        K + key));
        return str(result, "id");
    }

    private String product(
            Actor owner, String code, String name, String itemId, Integer leadDays, int sort, String options) {
        JsonNode json;
        try {
            json = JSON.readTree(options);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return str(
                setup.createProduct(
                        owner,
                        new CakePortalCommands.Product(code, name, null, itemId, leadDays, json, true, sort),
                        K + "product-" + code.toLowerCase()),
                "id");
    }

    /** The first day from {@code from} that is not fully booked at the counter. */
    private LocalDate day(String t, LocalDate from) {
        var settings = setup.row(t);
        LocalDate d = from;
        while (requests.dayFull(t, settings, d, null) && d.isBefore(from.plusDays(30))) d = d.plusDays(1);
        return d;
    }

    private static String photo(String file) {
        try (InputStream in = new ClassPathResource("demo/cakerbakers/" + file).getInputStream()) {
            return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(in.readAllBytes());
        } catch (IOException e) {
            return null;
        }
    }

    private String item(String t, String sku) {
        var rows = s.list("SELECT id FROM items WHERE tenant_id=? AND sku=?", t, sku);
        return rows.isEmpty() ? null : str(rows.getFirst(), "id");
    }

    private Actor actor(String t, String email) {
        var rows =
                s.list("SELECT id,tenant_id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?", t, email);
        if (rows.size() != 1) return null;
        var u = rows.getFirst();
        return new Actor(str(u, "id"), str(u, "tenant_id"), str(u, "email"), str(u, "name"), str(u, "role"));
    }
}
