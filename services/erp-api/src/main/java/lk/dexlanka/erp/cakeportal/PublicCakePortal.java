package lk.dexlanka.erp.cakeportal;

import static lk.dexlanka.erp.platform.Store.dec;
import static lk.dexlanka.erp.platform.Store.id;
import static lk.dexlanka.erp.platform.Store.require;
import static lk.dexlanka.erp.platform.Store.str;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import lk.dexlanka.erp.notifications.Addresses;
import lk.dexlanka.erp.payments.PaymentIntents;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * V131 the shop's public cake order page ({@code /order/<slug>} or {@code /order#<share token>}) and the customer's
 * status page ({@code /cake-order#<token>}), no sign-in. The slug or token is resolved to a workspace only through the
 * reviewed definers {@code workspace_of_cake_portal} (an enabled portal only) and {@code workspace_of_cake_request},
 * which return the workspace id alone; everything else is read inside that workspace's row-level security. An unknown
 * or retired address is one 404 whatever the reason, so a slug of one shop never says anything about another.
 *
 * <p>Spam guard without a CAPTCHA: per-address limits before the database is asked ({@value #READS_PER_MINUTE} reads
 * and {@value #WRITES_PER_MINUTE} answers a minute, {@value #SUBMITS_PER_HOUR} requests an hour), the shop's own hourly
 * cap, a hidden field people never fill, and a signed form ticket that must be a few seconds to two hours old. The work
 * runs without the caller's sign-in (a signed-in browser's session plays no part), as the customer of that workspace.
 */
@Component
public class PublicCakePortal {
    static final int READS_PER_MINUTE = 60;
    static final int WRITES_PER_MINUTE = 10;
    static final int SUBMITS_PER_HOUR = 5;

    private final Store s;
    private final JdbcTemplate db;
    private final CakePortalLinks links;
    private final CakePortalSetup setup;
    private final CakePortalRequests requests;
    private final PaymentIntents intents;
    private final TransactionTemplate read;
    private final TransactionTemplate write;
    private final long minFormSeconds;
    private final Limiter reads = new Limiter(READS_PER_MINUTE, 60_000);
    private final Limiter writes = new Limiter(WRITES_PER_MINUTE, 60_000);
    private final Limiter submits = new Limiter(SUBMITS_PER_HOUR, 3_600_000);

    PublicCakePortal(
            Store s,
            JdbcTemplate db,
            CakePortalLinks links,
            CakePortalSetup setup,
            CakePortalRequests requests,
            PaymentIntents intents,
            PlatformTransactionManager transactions,
            @Value("${app.cake-portal.min-form-seconds:4}") long minFormSeconds) {
        this.s = s;
        this.db = db;
        this.links = links;
        this.setup = setup;
        this.requests = requests;
        this.intents = intents;
        this.read = new TransactionTemplate(transactions);
        this.read.setReadOnly(true);
        this.write = new TransactionTemplate(transactions);
        this.minFormSeconds = minFormSeconds;
    }

    // ------------------------------------------------------------------ the order page

    public Map<String, Object> shop(CakePortalCommands.Shop ref, String address) {
        reads.admit(address);
        String workspace = shopWorkspace(ref);
        return scoped(workspace, read, () -> shopPage(workspace));
    }

    public Map<String, Object> quote(CakePortalCommands.Quote c, String address) {
        reads.admit(address);
        String workspace = shopWorkspace(c.shop());
        return scoped(workspace, read, () -> {
            var settings = setup.row(workspace);
            var product = product(workspace, c.productId());
            var quote = CakePricing.quote(
                    setup.parse(str(product, "options")),
                    new CakePricing.Choice(c.size(), c.shape(), c.flavour(), c.filling(), c.icing(), c.message()),
                    dec(settings.get("message_price")),
                    ((Number) settings.get("message_max")).intValue());
            var out = new LinkedHashMap<String, Object>(quote.toMap());
            out.put("deposit", CakePortalRequests.deposit(settings, quote.total()));
            return out;
        });
    }

    public Map<String, Object> submit(CakePortalCommands.Submit c, String address) {
        reads.admit(address);
        submits.admit(address);
        String workspace = shopWorkspace(c.shop());
        // The hidden field: people never see it, form-filling scripts do.
        if (c.website() != null && !c.website().isBlank())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Your request could not be sent");
        if (!links.validTicket(workspace, c.ticket(), System.currentTimeMillis(), minFormSeconds))
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "This page is out of date. Reload it and send your request again");
        var result = scoped(workspace, write, () -> submitRequest(workspace, c));
        var out = new LinkedHashMap<String, Object>(result);
        out.put("token", links.statusToken(str(result, "id")));
        out.put("status_url", links.statusUrl(str(result, "id")));
        return out;
    }

    // ------------------------------------------------------------------ the status page

    public Map<String, Object> status(String token, String address) {
        reads.admit(address);
        String workspace = requestWorkspace(token);
        return scoped(workspace, read, () -> statusPage(workspace, token));
    }

    /** The customer accepts or turns down the shop's proposed change. */
    public Map<String, Object> respond(CakePortalCommands.Respond c, String address) {
        writes.admit(address);
        String workspace = requestWorkspace(c.token());
        return scoped(workspace, write, () -> {
            var customer = customer(workspace);
            s.lock(customer);
            var r = requests.locked(customer, byToken(workspace, c.token()));
            CakePortalRequests.requireStatus(r, Set.of("CHANGE_PROPOSED"), "answer a change to");
            String id = str(r, "id");
            if (Boolean.TRUE.equals(c.accept())) {
                BigDecimal price = r.get("proposed_price") == null ? dec(r.get("price")) : dec(r.get("proposed_price"));
                LocalDateTime pickup = r.get("proposed_pickup_at") == null
                        ? CakePortalRequests.localTime(r.get("pickup_at"))
                        : CakePortalRequests.localTime(r.get("proposed_pickup_at"));
                require(
                        pickup.isAfter(CakePortalRequests.now()),
                        "The proposed pickup time has passed. Ask the shop for a new date");
                var settings = requests.settings(customer);
                // The shop proposed it: the user who did acts for the acceptance (partner, payment links).
                var shop = acting(workspace, str(r, "proposed_by"));
                BigDecimal deposit = CakePortalRequests.deposit(settings, price);
                String partner = requests.partner(shop, r);
                s.db().update("""
                                UPDATE cake_portal_requests SET status='AWAITING_DEPOSIT',price=?,pickup_at=?,accepted_by=?,
                                    accepted_at=now(),partner_id=?,deposit_amount=?,version=version+1
                                WHERE tenant_id=? AND id=?""", price, pickup, r.get("proposed_by"), partner, deposit, workspace, id);
                requests.event(customer, id, "PROPOSAL_ACCEPTED", "CHANGE_PROPOSED", "AWAITING_DEPOSIT", null, null);
                s.audit(
                        customer,
                        "CAKE_REQUEST_CHANGE_ACCEPTED",
                        str(r, "number"),
                        "Rs. " + CakePortalRequests.rs(price) + " · pickup "
                                + pickup.toString().replace('T', ' ') + " · deposit Rs. "
                                + CakePortalRequests.rs(deposit),
                        "CAKE_PORTAL_REQUEST",
                        id);
                return Map.<String, Object>of("status", "AWAITING_DEPOSIT");
            }
            String reason = "The customer turned down the proposed change";
            s.db().update("""
                            UPDATE cake_portal_requests SET status='CANCELLED',decision_note=?,decided_at=now(),version=version+1
                            WHERE tenant_id=? AND id=?""", reason, workspace, id);
            requests.event(customer, id, "PROPOSAL_REJECTED", "CHANGE_PROPOSED", "CANCELLED", null, null);
            s.audit(customer, "CAKE_REQUEST_CHANGE_REJECTED", str(r, "number"), reason, "CAKE_PORTAL_REQUEST", id);
            return Map.<String, Object>of("status", "CANCELLED");
        });
    }

    /** "Pay the deposit online": the request's PayHere link (an open one again), for the existing payment page. */
    public Map<String, Object> pay(CakePortalCommands.Status c, String address) {
        writes.admit(address);
        String workspace = requestWorkspace(c.token());
        return scoped(workspace, write, () -> {
            var customer = customer(workspace);
            s.lock(customer);
            var r = requests.locked(customer, byToken(workspace, c.token()));
            CakePortalRequests.requireStatus(r, Set.of("AWAITING_DEPOSIT"), "pay the deposit of");
            require(
                    CakePortalRequests.localTime(r.get("pickup_at")).isAfter(CakePortalRequests.now()),
                    "The pickup time has passed; contact the shop");
            var settings = requests.settings(customer);
            var shop = acting(workspace, str(r, "accepted_by"));
            require(
                    Boolean.TRUE.equals(settings.get("payhere")) && intents.onlineReady(shop),
                    "This shop does not take online payments now; pay by bank transfer or contact the shop");
            String id = str(r, "id");
            boolean open = !s.list(
                            "SELECT 1 FROM payment_intents WHERE tenant_id=? AND portal_request_id=? AND status IN ('CREATED','PENDING','FAILED')"
                                    + " AND expires_at>clock_timestamp()",
                            workspace,
                            id)
                    .isEmpty();
            var link = intents.portalDepositLink(
                    shop, id, str(r, "partner_id"), dec(r.get("deposit_amount")), str(r, "number"));
            if (!open)
                requests.event(customer, id, "PAY_LINK", null, null, "Online payment " + link.get("number"), null);
            var out = new LinkedHashMap<String, Object>();
            out.put("link", link.get("link"));
            out.put("amount", link.get("amount"));
            out.put("sandbox", link.get("sandbox"));
            return out;
        });
    }

    /** "I have transferred the deposit": the shop's Finance then verifies it against the bank statement. */
    public Map<String, Object> reportTransfer(CakePortalCommands.ReportTransfer c, String address) {
        writes.admit(address);
        String workspace = requestWorkspace(c.token());
        return scoped(workspace, write, () -> {
            var customer = customer(workspace);
            s.lock(customer);
            var r = requests.locked(customer, byToken(workspace, c.token()));
            CakePortalRequests.requireStatus(r, Set.of("AWAITING_DEPOSIT"), "report a transfer for");
            var settings = requests.settings(customer);
            require(settings.get("transfer_method_id") != null, "This shop does not take bank transfers");
            String reference = c.reference() == null || c.reference().isBlank()
                    ? null
                    : c.reference().strip();
            s.db().update(
                            "UPDATE cake_portal_requests SET transfer_reported_at=now(),transfer_reference=?,version=version+1 WHERE tenant_id=? AND id=?",
                            reference,
                            workspace,
                            r.get("id"));
            requests.event(
                    customer,
                    str(r, "id"),
                    "TRANSFER_REPORTED",
                    null,
                    null,
                    reference == null ? null : "Bank reference " + reference,
                    null);
            s.audit(
                    customer,
                    "CAKE_REQUEST_TRANSFER_REPORTED",
                    str(r, "number"),
                    "The customer reported a bank transfer" + (reference == null ? "" : " (" + reference + ")"),
                    "CAKE_PORTAL_REQUEST",
                    str(r, "id"));
            return Map.<String, Object>of("transfer_reported", true);
        });
    }

    // ------------------------------------------------------------------ content

    private Map<String, Object> shopPage(String workspace) {
        var settings = setup.row(workspace);
        var tenant = s.one("SELECT name,brand_logo,brand_color,currency FROM tenants WHERE id=?", workspace);
        var rules = CakeDates.Rules.of(settings);
        LocalDateTime now = CakePortalRequests.now();
        var out = new LinkedHashMap<String, Object>();
        out.put("shop", shopInfo(settings, tenant));
        var products = new ArrayList<Map<String, Object>>();
        for (var p : setup.products(workspace, true)) {
            var m = new LinkedHashMap<String, Object>();
            m.put("id", p.get("id"));
            m.put("code", p.get("code"));
            m.put("name", p.get("name"));
            m.put("description", p.get("description"));
            m.put("lead_days", p.get("lead_days") == null ? rules.leadDays() : p.get("lead_days"));
            m.put("options", p.get("options"));
            Integer lead = p.get("lead_days") == null ? null : ((Number) p.get("lead_days")).intValue();
            var earliest = CakeDates.earliest(rules, lead, now);
            m.put("earliest", earliest == null ? null : earliest.toString());
            m.put("image", Boolean.TRUE.equals(p.get("has_image")) ? thumbnail(workspace, str(p, "item_id")) : null);
            products.add(m);
        }
        out.put("products", products);
        var r = new LinkedHashMap<String, Object>();
        r.put("today", now.toLocalDate().toString());
        r.put("now", now.withSecond(0).withNano(0).toString());
        r.put("lead_days", rules.leadDays());
        r.put("max_days_ahead", rules.maxDaysAhead());
        r.put("open_days", rules.openDays());
        r.put("opens_at", rules.opens().toString());
        r.put("closes_at", rules.closes().toString());
        r.put("slot_minutes", rules.slotMinutes());
        r.put("min_hours", CakeDates.MIN_HOURS);
        r.put("full_days", fullDays(workspace, settings, now.toLocalDate(), rules.maxDaysAhead()));
        out.put("rules", r);
        out.put("message", Map.of("max", settings.get("message_max"), "price", settings.get("message_price")));
        var deposit = new LinkedHashMap<String, Object>();
        deposit.put("kind", settings.get("deposit_kind"));
        deposit.put("percent", settings.get("deposit_percent"));
        deposit.put("fixed", settings.get("deposit_fixed"));
        out.put("deposit", deposit);
        out.put("payments", payments(workspace, settings, null));
        out.put("ticket", links.ticket(workspace, System.currentTimeMillis()));
        out.put("currency", tenant.get("currency"));
        return out;
    }

    /** The request itself, in the workspace's context and a transaction (the demo seed calls it directly). */
    Map<String, Object> submitRequest(String workspace, CakePortalCommands.Submit c) {
        var customer = customer(workspace);
        var settings = setup.row(workspace);
        int recent = s.one(
                                        "SELECT COUNT(*) AS n FROM cake_portal_requests WHERE tenant_id=? AND created_at>now()-interval '1 hour'",
                                        workspace)
                                .get("n")
                        instanceof Number n
                ? n.intValue()
                : 0;
        if (recent >= ((Number) settings.get("hourly_limit")).intValue())
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS, "The shop is receiving many requests. Try again in an hour");
        return s.once(customer, c.key(), "cake-request", c, () -> {
            var product = product(workspace, c.productId());
            var quote = CakePricing.quote(
                    setup.parse(str(product, "options")),
                    new CakePricing.Choice(c.size(), c.shape(), c.flavour(), c.filling(), c.icing(), c.message()),
                    dec(settings.get("message_price")),
                    ((Number) settings.get("message_max")).intValue());
            require(
                    quote.total().compareTo(CakePricing.money(c.expectedTotal())) == 0,
                    "The price changed to Rs. " + CakePortalRequests.rs(quote.total())
                            + ". Check your cake and send it again");
            LocalDateTime pickup = LocalDateTime.of(LocalDate.parse(c.pickupDate()), LocalTime.parse(c.pickupTime()));
            Integer lead = product.get("lead_days") == null ? null : ((Number) product.get("lead_days")).intValue();
            String refusal = CakeDates.refusal(CakeDates.Rules.of(settings), lead, CakePortalRequests.now(), pickup);
            require(refusal == null, refusal);
            require(
                    !requests.dayFull(workspace, settings, pickup.toLocalDate(), null),
                    "That day is fully booked. Choose another date");
            String mobile = Addresses.mobile(c.mobile());
            String email = c.email() == null || c.email().isBlank() ? null : Addresses.requireEmail(c.email());
            var photos = new ArrayList<CakePhotos.Photo>();
            if (c.photos() != null) {
                require(c.photos().size() <= CakePhotos.MAX_PHOTOS, "Add at most 3 photos");
                for (String p : c.photos()) photos.add(CakePhotos.decode(p));
            }
            String id = id();
            String number = number(customer);
            String message = c.message() == null ? "" : c.message().strip();
            var selection = new LinkedHashMap<String, Object>(quote.toMap());
            s.db().update(
                            """
                            INSERT INTO cake_portal_requests(id,tenant_id,number,product_id,product_code,product_name,selection,
                                message,notes,pickup_at,customer_name,customer_phone,customer_email,language,quoted_total,price,
                                status_token_hash)
                            VALUES(?,?,?,?,?,?,?::jsonb,?,?,?,?,?,?,?,?,?,?)""",
                            id,
                            workspace,
                            number,
                            product.get("id"),
                            product.get("code"),
                            product.get("name"),
                            s.encode(selection),
                            message,
                            c.notes() == null ? "" : c.notes().strip(),
                            pickup,
                            c.name().strip(),
                            mobile,
                            email,
                            c.language() == null ? "en" : c.language(),
                            quote.total(),
                            quote.total(),
                            CakePortalLinks.hash(links.statusToken(id)));
            int position = 1;
            for (var p : photos)
                s.db().update(
                                "INSERT INTO cake_portal_photos(id,tenant_id,request_id,position,content_type,image,width,height,sha256) VALUES(?,?,?,?,?,?,?,?,?)",
                                id(),
                                workspace,
                                id,
                                position++,
                                p.type(),
                                p.bytes(),
                                p.width(),
                                p.height(),
                                p.sha256());
            requests.event(customer, id, "SUBMITTED", null, "REQUESTED", null, null);
            s.audit(
                    customer,
                    "CAKE_REQUEST_RECEIVED",
                    number,
                    product.get("name") + " for " + pickup.toString().replace('T', ' ') + " · Rs. "
                            + CakePortalRequests.rs(quote.total())
                            + (photos.isEmpty() ? "" : " · " + photos.size() + " photo(s)"),
                    "CAKE_PORTAL_REQUEST",
                    id);
            return Map.of("id", id, "number", number);
        });
    }

    private Map<String, Object> statusPage(String workspace, String token) {
        var r = s.one(
                "SELECT r.*," + CakePortalRequests.EFFECTIVE + " AS effective_status,"
                        + "TO_CHAR(r.pickup_at,'YYYY-MM-DD\"T\"HH24:MI') AS pickup_local,"
                        + "TO_CHAR(r.proposed_pickup_at,'YYYY-MM-DD\"T\"HH24:MI') AS proposed_local"
                        + " FROM cake_portal_requests r WHERE r.tenant_id=? AND r.status_token_hash=?",
                workspace,
                CakePortalLinks.hash(token));
        var settings = setup.row(workspace);
        var tenant = s.one("SELECT name,brand_logo,brand_color,currency FROM tenants WHERE id=?", workspace);
        String status = str(r, "effective_status");
        var out = new LinkedHashMap<String, Object>();
        out.put("shop", shopInfo(settings, tenant));
        out.put("currency", tenant.get("currency"));
        out.put("number", r.get("number"));
        out.put("status", status);
        out.put("product_name", r.get("product_name"));
        out.put("selection", setup.parse(r.get("selection").toString()));
        out.put("message", r.get("message"));
        out.put("notes", r.get("notes"));
        out.put("pickup_at", r.get("pickup_local"));
        out.put("customer_name", r.get("customer_name"));
        out.put("customer_mobile", Addresses.mask(str(r, "customer_phone")));
        out.put("language", r.get("language"));
        BigDecimal price = dec(r.get("price"));
        out.put("price", price);
        out.put("deposit_amount", r.get("deposit_amount"));
        BigDecimal paid = BigDecimal.ZERO.setScale(2);
        if (r.get("pickup_id") != null) {
            var order = s.one("""
                    SELECT p.number,p.status,COALESCE(p.cake_stage,'AWAITING_PRODUCTION') AS cake_stage,p.advance_amount
                    FROM pos_pickup_orders p WHERE p.tenant_id=? AND p.id=?""", workspace, r.get("pickup_id"));
            paid = CakePricing.money(dec(order.get("advance_amount")));
            out.put(
                    "order",
                    Map.of(
                            "number", order.get("number"),
                            "status", order.get("status"),
                            "stage", order.get("cake_stage")));
        } else out.put("order", null);
        out.put("paid", paid);
        out.put("balance", CakePricing.money(price.subtract(paid).max(BigDecimal.ZERO)));
        if ("CHANGE_PROPOSED".equals(status)) {
            var proposal = new LinkedHashMap<String, Object>();
            proposal.put("price", r.get("proposed_price"));
            proposal.put("pickup_at", r.get("proposed_local"));
            proposal.put("note", r.get("proposal_note"));
            out.put("proposal", proposal);
        } else out.put("proposal", null);
        out.put("decision_note", Set.of("DECLINED", "CANCELLED").contains(status) ? r.get("decision_note") : null);
        out.put("payments", "AWAITING_DEPOSIT".equals(status) ? payments(workspace, settings, r) : null);
        out.put("timeline", s.list("""
                SELECT kind,note,created_at FROM cake_portal_events
                WHERE tenant_id=? AND request_id=? ORDER BY created_at,id""", workspace, r.get("id")));
        out.put("photos", requests.photos(workspace, str(r, "id")));
        return out;
    }

    /** How the deposit can be paid: PayHere when on and configured, a bank transfer with the shop's instructions. */
    private Map<String, Object> payments(String workspace, Map<String, Object> settings, Map<String, Object> r) {
        var out = new LinkedHashMap<String, Object>();
        var probe = new Actor(null, workspace, "", "Online customer", Store.SYSTEM, null);
        out.put("payhere", Boolean.TRUE.equals(settings.get("payhere")) && intents.onlineReady(probe));
        if (settings.get("transfer_method_id") != null) {
            var bank = s.one("""
                    SELECT b.bank_name,b.account_last4 FROM pos_transfer_settings t
                    JOIN bank_accounts b ON b.tenant_id=t.tenant_id AND b.id=t.bank_account_id
                    WHERE t.tenant_id=? AND t.method_id=? AND t.enabled""", workspace, settings.get("transfer_method_id"));
            var transfer = new LinkedHashMap<String, Object>();
            transfer.put("bank", bank.get("bank_name") + " ··" + bank.get("account_last4"));
            transfer.put("instructions", settings.get("bank_instructions"));
            if (r != null) {
                transfer.put("reference", r.get("number"));
                transfer.put("reported_at", r.get("transfer_reported_at"));
            }
            out.put("bank_transfer", transfer);
        } else out.put("bank_transfer", null);
        return out;
    }

    private static Map<String, Object> shopInfo(Map<String, Object> settings, Map<String, Object> tenant) {
        var shop = new LinkedHashMap<String, Object>();
        shop.put("name", settings.get("shop_name") != null ? settings.get("shop_name") : tenant.get("name"));
        shop.put("intro", settings.get("intro"));
        shop.put("logo", tenant.get("brand_logo"));
        shop.put("color", tenant.get("brand_color"));
        return shop;
    }

    private List<String> fullDays(String workspace, Map<String, Object> settings, LocalDate today, int ahead) {
        if (settings.get("daily_limit") == null) return List.of();
        int limit = ((Number) settings.get("daily_limit")).intValue();
        var out = new ArrayList<String>();
        requests.booked(workspace, str(settings, "register_id"), today, today.plusDays(ahead), null)
                .forEach((day, n) -> {
                    if (n >= limit) out.add(day.toString());
                });
        out.sort(String::compareTo);
        return out;
    }

    private String thumbnail(String workspace, String itemId) {
        var rows = s.list(
                "SELECT thumbnail_type,thumbnail FROM item_images WHERE tenant_id=? AND item_id=? AND thumbnail IS NOT NULL",
                workspace,
                itemId);
        if (rows.isEmpty()) return null;
        return CakePhotos.dataUrl(
                str(rows.getFirst(), "thumbnail_type"), (byte[]) rows.getFirst().get("thumbnail"));
    }

    private Map<String, Object> product(String workspace, String id) {
        var rows = s.list(
                "SELECT id,code,name,lead_days,options::text AS options FROM cake_portal_products WHERE tenant_id=? AND id=? AND active",
                workspace,
                id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That cake is no longer offered");
        return rows.getFirst();
    }

    private String byToken(String workspace, String token) {
        return str(
                s.one(
                        "SELECT id FROM cake_portal_requests WHERE tenant_id=? AND status_token_hash=?",
                        workspace,
                        CakePortalLinks.hash(token)),
                "id");
    }

    private String number(Actor a) {
        for (int attempt = 0; attempt < 5; attempt++) {
            String candidate = s.number(a, "CRQ");
            if (s.list("SELECT 1 FROM cake_portal_requests WHERE tenant_id=? AND number=?", a.tenant(), candidate)
                    .isEmpty()) return candidate;
        }
        throw new IllegalStateException("Could not allocate a cake request number");
    }

    /** The customer acting on the page: no user, the workspace's primary company. */
    private static Actor customer(String workspace) {
        return new Actor(null, workspace, "", "Online customer", Store.SYSTEM, null);
    }

    /** The shop user an action of the customer is recorded for (who accepted or proposed), as the system role. */
    private static Actor acting(String workspace, String userId) {
        return new Actor(userId, workspace, "", "Online customer", Store.SYSTEM, null);
    }

    private String shopWorkspace(CakePortalCommands.Shop ref) {
        boolean slug = ref != null && ref.slug() != null && !ref.slug().isBlank();
        boolean token = ref != null && ref.token() != null && !ref.token().isBlank();
        if (slug == token) throw notFound();
        String workspace = slug
                ? db.queryForObject("SELECT workspace_of_cake_portal(?,NULL)", String.class, ref.slug())
                : db.queryForObject(
                        "SELECT workspace_of_cake_portal(NULL,?)", String.class, CakePortalLinks.hash(ref.token()));
        if (workspace == null) throw notFound();
        return workspace;
    }

    private String requestWorkspace(String token) {
        if (token == null || !token.matches(CakePortalLinks.TOKEN)) throw notFound();
        String workspace =
                db.queryForObject("SELECT workspace_of_cake_request(?)", String.class, CakePortalLinks.hash(token));
        if (workspace == null) throw notFound();
        return workspace;
    }

    /** Runs {@code work} in the workspace, in a transaction, without the caller's sign-in. */
    private <T> T scoped(String workspace, TransactionTemplate tx, Supplier<T> work) {
        var signedIn = SecurityContextHolder.getContext();
        SecurityContextHolder.setContext(SecurityContextHolder.createEmptyContext());
        try {
            return TenantContext.call(workspace, () -> tx.execute(status -> work.get()));
        } finally {
            SecurityContextHolder.setContext(signedIn);
        }
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "This order page is not available");
    }

    /** A sliding-window count per client address. */
    static final class Limiter {
        private final int max;
        private final long window;
        private final Map<String, ArrayDeque<Long>> seen = new ConcurrentHashMap<>();

        Limiter(int max, long window) {
            this.max = max;
            this.window = window;
        }

        void admit(String address) {
            admit(address, System.currentTimeMillis());
        }

        void admit(String address, long now) {
            String key = address == null ? "unknown" : address;
            var q = seen.computeIfAbsent(key, k -> new ArrayDeque<>());
            synchronized (q) {
                while (!q.isEmpty() && now - q.peekFirst() >= window) q.pollFirst();
                if (q.size() >= max)
                    throw new ResponseStatusException(
                            HttpStatus.TOO_MANY_REQUESTS, "Too many requests. Try again a little later.");
                q.addLast(now);
            }
            if (seen.size() > 10_000)
                seen.entrySet().removeIf(e -> {
                    synchronized (e.getValue()) {
                        return e.getValue().isEmpty() || now - e.getValue().peekLast() >= window;
                    }
                });
        }
    }
}
