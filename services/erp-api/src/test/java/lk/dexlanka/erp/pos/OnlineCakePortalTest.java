package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import javax.imageio.ImageIO;
import lk.dexlanka.erp.bakery.BakeryCommands;
import lk.dexlanka.erp.banking.BankingCommands;
import lk.dexlanka.erp.cakeportal.CakePortalCommands;
import lk.dexlanka.erp.cakeportal.CakePortalTestSupport;
import lk.dexlanka.erp.payments.PaymentsCommands;
import lk.dexlanka.erp.payments.PaymentsDemo;
import lk.dexlanka.erp.payments.PaymentsFixture;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.util.LinkedMultiValueMap;

/**
 * V131 the customer cake design portal through HTTP, PayHere in its sandbox with made-up test credentials (no call to
 * PayHere or a bank): the owner's page and price list; the signed-out order page (the server's price, notice and opening
 * rules, the daily cake limit, the spam guard and per-address limits); the owner's accept, decline and proposed change
 * and the customer's answer on the status page; the deposit by PayHere's signed notify path and by a bank transfer that
 * Finance verifies, each making the request a cake order with the deposit as its advance; roles, state and another
 * workspace, whose slug, tokens and signed-in users never reach this shop's data.
 */
class OnlineCakePortalTest extends PosTestSupport {
    private static final String BASE = "/api/pos/online-cakes";
    private static final String NOTIFY = "/api/public/payments/payhere/notify";
    private static final BankingCommands.Mapping SIGNED =
            new BankingCommands.Mapping(1, "yyyy-MM-dd", 0, 1, 2, "SIGNED", 3, null, null, null, ".");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String OPTIONS = """
            {"sizes":[{"code":"1KG","label":"1 kg","price":5000},{"code":"2KG","label":"2 kg","price":9000}],
             "shapes":[{"code":"ROUND","label":"Round","extra":0},{"code":"HEART","label":"Heart","extra":500}],
             "icings":[{"code":"WHITE","label":"White","extra":0,"colour":"#ffffff"},
                       {"code":"PINK","label":"Pink","extra":300,"colour":"#f4a7b9"}]}""";

    @Autowired
    PaymentsDemo payments;

    @Autowired
    ApplicationContext context;

    LocalDate today;
    String slug;
    String product;

    @BeforeEach
    void portal() throws Exception {
        PaymentsFixture.sandbox(payments);
        today = Store.today();
        slug = "shop-" + t.id().substring(0, 8).toLowerCase();
        ok(
                admin,
                "/api/payments/settings",
                new PaymentsCommands.Settings(
                        false, null, null, null, null, null, null, null, false, true, bd("50"), 72));
        product = str(ok(manager, BASE + "/products", productCommand("BDAY", "Birthday cake", null)), "id");
    }

    @AfterEach
    void payhereOff() {
        PaymentsFixture.off(payments);
    }

    // ------------------------------------------------------------------ helpers

    CakePortalCommands.Product productCommand(String code, String name, Integer leadDays) throws Exception {
        return new CakePortalCommands.Product(
                code, name, "Sponge with buttercream", null, leadDays, JSON.readTree(OPTIONS), true, 1);
    }

    CakePortalCommands.Settings settings(String slugValue, boolean payhere, String transferMethod, Integer dailyLimit) {
        return settings(slugValue, payhere, transferMethod, dailyLimit, register);
    }

    CakePortalCommands.Settings settings(
            String slugValue, boolean payhere, String transferMethod, Integer dailyLimit, String registerId) {
        return new CakePortalCommands.Settings(
                true,
                slugValue,
                null,
                "Order 2 days ahead",
                registerId,
                2,
                60,
                "1234567",
                "08:00",
                "19:00",
                30,
                dailyLimit,
                20,
                "PERCENT",
                bd("50"),
                null,
                40,
                bd("250"),
                payhere,
                transferMethod,
                transferMethod == null ? null : "Pay to Lanka Test Bank ··9012 with your request number");
    }

    void enable() throws Exception {
        ok(manager, BASE + "/settings", settings(slug, true, null, null));
    }

    static String address() {
        var r = ThreadLocalRandom.current();
        return "10.131." + r.nextInt(256) + "." + r.nextInt(1, 255);
    }

    ResultActions pub(String path, Object body) throws Exception {
        return pub(address(), path, body);
    }

    ResultActions pub(String from, String path, Object body) throws Exception {
        return mvc.perform(MockMvcRequestBuilders.post("/api/public/cake-portal/" + path)
                .with(csrf())
                .with(request -> {
                    request.setRemoteAddr(from);
                    return request;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content(toJson(body)));
    }

    Map<String, Object> pubOk(String path, Object body) throws Exception {
        return json(pub(path, body).andExpect(status().isOk()));
    }

    Map<String, Object> shopRef() {
        return Map.of("slug", slug);
    }

    /** A request body as the order page sends it: a 2 kg heart cake, white icing, a message (Rs. 9,750.00). */
    Map<String, Object> request(LocalDate day, String time) {
        var m = new LinkedHashMap<String, Object>();
        m.put("shop", shopRef());
        m.put("ticket", CakePortalTestSupport.ticket(context, t.id(), 30));
        m.put("website", "");
        m.put("productId", product);
        m.put("size", "2KG");
        m.put("shape", "HEART");
        m.put("icing", "WHITE");
        m.put("message", "Happy birthday Amaya");
        m.put("notes", "No nuts please");
        m.put("pickupDate", day.toString());
        m.put("pickupTime", time);
        m.put("name", "Amaya Silva");
        m.put("mobile", "077 123 4567");
        m.put("email", "");
        m.put("language", "si");
        m.put("expectedTotal", "9750.00");
        m.put("photos", List.of());
        m.put("key", "cake-" + id());
        return m;
    }

    Map<String, Object> submit(Map<String, Object> body) throws Exception {
        return pubOk("requests", body);
    }

    Map<String, Object> submitted() throws Exception {
        return submit(request(today.plusDays(3), "15:00"));
    }

    Map<String, Object> statusPage(String token) throws Exception {
        return pubOk("status", Map.of("token", token));
    }

    Map<String, Object> request(String id) {
        return row("SELECT * FROM cake_portal_requests WHERE tenant_id=? AND id=?", t.id(), id);
    }

    Map<String, Object> accept(String id) throws Exception {
        return ok(manager, BASE + "/requests/" + id + "/accept", new CakePortalCommands.Accept(null));
    }

    static String png(int width, int height) throws Exception {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return "data:image/png;base64," + Base64.getEncoder().encodeToString(out.toByteArray());
    }

    ResultActions notify(Map<String, String> form) throws Exception {
        var params = new LinkedMultiValueMap<String, String>();
        form.forEach(params::add);
        return mvc.perform(MockMvcRequestBuilders.post(NOTIFY)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .params(params));
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Map<String, Object> body, String key) {
        return (Map<String, Object>) body.get(key);
    }

    // ------------------------------------------------------------------ the order page

    @Test
    void theOrderPageShowsTheShopAndTheServerPricesEveryRequest() throws Exception {
        // Off until the owner turns it on: an unknown and a switched-off page look the same.
        pub("shop", Map.of("slug", slug)).andExpect(status().isNotFound());
        assertThat(get(manager, BASE + "/settings")).containsEntry("configured", false);
        // Turning it on needs the register, a way to pay and a cake.
        var noPayment = settings(slug, false, null, null);
        post(manager, BASE + "/settings", noPayment).andExpect(status().isConflict());
        enable();
        var view = get(manager, BASE + "/settings");
        assertThat(view).containsEntry("configured", true).containsEntry("online_payments_ready", true);
        assertThat(str(view, "slug_url")).endsWith("/order/" + slug);
        assertThat(str(view, "share_url")).contains("/order#");
        // The online cake charge: open price, no tax, so a cake books at exactly its price.
        assertThat(row(
                        "SELECT kind,open_price,tax_code_id,income_account FROM pos_price_entries WHERE tenant_id=? AND charge_code='ONLINE_CAKE'",
                        t.id()))
                .containsEntry("kind", "CHARGE")
                .containsEntry("open_price", true)
                .containsEntry("tax_code_id", null)
                .containsEntry("income_account", "SALES_REVENUE");
        // A cashier cannot read the requests or change the settings.
        query(cashier, BASE + "/requests").andExpect(status().isForbidden());
        post(cashier, BASE + "/settings", settings(slug, true, null, null)).andExpect(status().isForbidden());

        var page = pubOk("shop", Map.of("slug", slug));
        assertThat(map(page, "shop")).containsEntry("name", "POS fixture");
        assertThat(list(page, "products"))
                .singleElement()
                .satisfies(p -> assertThat(p)
                        .containsEntry("id", product)
                        .containsEntry("name", "Birthday cake")
                        .containsEntry("earliest", today.plusDays(2).toString()));
        assertThat(map(page, "rules")).containsEntry("lead_days", 2).containsEntry("slot_minutes", 30);
        assertThat(map(page, "payments")).containsEntry("payhere", true).containsEntry("bank_transfer", null);
        assertThat(str(page, "ticket")).contains(".");
        // The share link finds the same shop; a nonsense one is the same 404.
        String share = CakePortalTestSupport.shareToken(context, t.id(), 1);
        assertThat(map(pubOk("shop", Map.of("token", share)), "shop")).containsEntry("name", "POS fixture");
        pub("shop", Map.of("token", "x".repeat(43))).andExpect(status().isNotFound());
        pub("shop", Map.of("slug", "no-such-shop")).andExpect(status().isNotFound());
        pub("shop", Map.of()).andExpect(status().isNotFound());

        // The quote is the server's: size, shape, icing and the message.
        var quote = pubOk(
                "quote",
                Map.of(
                        "shop",
                        shopRef(),
                        "productId",
                        product,
                        "size",
                        "2kg",
                        "shape",
                        "HEART",
                        "icing",
                        "PINK",
                        "message",
                        "Happy birthday"));
        assertThat(dec(quote.get("total"))).isEqualByComparingTo("10050.00");
        assertThat(dec(quote.get("deposit"))).isEqualByComparingTo("5025.00");

        // A price the page showed that the server does not compute is refused; so is a code not on the list.
        var cheap = request(today.plusDays(3), "15:00");
        cheap.put("expectedTotal", "100.00");
        assertThat(str(json(pub("requests", cheap).andExpect(status().isConflict())), "detail"))
                .contains("price changed to Rs. 9,750.00");
        var unknown = request(today.plusDays(3), "15:00");
        unknown.put("size", "5KG");
        pub("requests", unknown).andExpect(status().isConflict());

        var body = request(today.plusDays(3), "15:00");
        body.put("photos", List.of(png(40, 30)));
        body.put("email", "Amaya@Example.LK");
        var sent = submit(body);
        String id = str(sent, "id");
        String token = str(sent, "token");
        assertThat(str(sent, "number")).startsWith("CRQ-");
        assertThat(token).matches("^[A-Za-z0-9_-]{43}$");
        assertThat(str(sent, "status_url")).endsWith("/cake-order#" + token);
        var r = request(id);
        assertThat(r)
                .containsEntry("status", "REQUESTED")
                .containsEntry("customer_phone", "+94771234567")
                .containsEntry("customer_email", "Amaya@example.lk")
                .containsEntry("language", "si")
                .containsEntry("status_token_hash", Store.sha256(token));
        assertThat(dec(r.get("price"))).isEqualByComparingTo("9750.00");
        assertThat(dec(r.get("quoted_total"))).isEqualByComparingTo("9750.00");
        assertThat(row(
                        "SELECT position,content_type,width,height FROM cake_portal_photos WHERE tenant_id=? AND request_id=?",
                        t.id(),
                        id))
                .containsEntry("position", 1)
                .containsEntry("content_type", "image/png")
                .containsEntry("width", 40)
                .containsEntry("height", 30);
        // The token is never kept: not in the idempotency record, the audit trail or the outbox.
        assertThat(count(
                        "SELECT count(*) FROM idempotency_keys WHERE tenant_id=? AND response::text LIKE ?",
                        t.id(),
                        "%" + token + "%"))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND detail LIKE ?",
                        t.id(),
                        "%" + token + "%"))
                .isZero();
        assertThat(count(
                        "SELECT count(*) FROM outbox_events WHERE tenant_id=? AND event_type='CAKE_REQUEST_RECEIVED'",
                        t.id()))
                .isEqualTo(1);
        // The browser's retry with the same key gets the same request back.
        assertThat(str(submit(body), "id")).isEqualTo(id);
        assertThat(count("SELECT count(*) FROM cake_portal_requests WHERE tenant_id=?", t.id()))
                .isEqualTo(1);

        var status = statusPage(token);
        assertThat(status)
                .containsEntry("number", sent.get("number"))
                .containsEntry("status", "REQUESTED")
                .containsEntry("product_name", "Birthday cake")
                .containsEntry("message", "Happy birthday Amaya")
                .containsEntry("pickup_at", today.plusDays(3) + "T15:00")
                .containsEntry("customer_mobile", "+9477•••567")
                .containsEntry("payments", null);
        assertThat(list(status, "photos")).hasSize(1);
        pub("status", Map.of("token", "y".repeat(43))).andExpect(status().isNotFound());

        // The shop's list, its detail and the attention state.
        var listed = get(manager, BASE + "/requests?status=REQUESTED");
        assertThat(list(listed, "items"))
                .singleElement()
                .satisfies(i -> assertThat(i).containsEntry("id", id));
        var detail = get(manager, BASE + "/requests/" + id);
        assertThat(list(detail, "photos")).hasSize(1);
        assertThat(str(detail, "status_url")).endsWith("#" + token);
        assertThat(map(get(manager, "/api/state?days=14"), "cake_portal"))
                .containsEntry("enabled", true)
                .containsEntry("requested", 1);
        trialBalanceBalances();
    }

    @Test
    void pickupDatesTheDailyLimitAndTheSpamGuardAreEnforced() throws Exception {
        ok(manager, BASE + "/settings", settings(slug, true, null, 1));
        // Too soon for the notice, off the slot grid, too far ahead.
        assertThat(str(
                        json(pub("requests", request(today.plusDays(1), "15:00"))
                                .andExpect(status().isConflict())),
                        "detail"))
                .contains("2 days notice");
        pub("requests", request(today.plusDays(3), "15:10")).andExpect(status().isConflict());
        pub("requests", request(today.plusDays(61), "15:00")).andExpect(status().isConflict());
        // A product's own notice wins.
        String wedding = str(ok(manager, BASE + "/products", productCommand("WED", "Wedding cake", 7)), "id");
        var early = request(today.plusDays(3), "15:00");
        early.put("productId", wedding);
        assertThat(str(json(pub("requests", early).andExpect(status().isConflict())), "detail"))
                .contains("7 days notice");

        // The hidden field and a form sent faster than a person types.
        var bot = request(today.plusDays(3), "15:00");
        bot.put("website", "http://spam.example");
        pub("requests", bot).andExpect(status().isBadRequest());
        var fast = request(today.plusDays(3), "15:00");
        fast.put("ticket", CakePortalTestSupport.ticket(context, t.id(), 0));
        pub("requests", fast).andExpect(status().isConflict());
        // Another shop's ticket does not open this one.
        var foreign = request(today.plusDays(3), "15:00");
        foreign.put("ticket", CakePortalTestSupport.ticket(context, id(), 30));
        pub("requests", foreign).andExpect(status().isConflict());

        // The daily limit (1): an accepted request awaiting its deposit fills the day.
        String first = str(submitted(), "id");
        accept(first);
        var page = pubOk("shop", shopRef());
        assertThat(map(page, "rules").get("full_days").toString())
                .contains(today.plusDays(3).toString());
        assertThat(str(
                        json(pub("requests", request(today.plusDays(3), "16:00"))
                                .andExpect(status().isConflict())),
                        "detail"))
                .contains("fully booked");
        // Another day is fine; accepting a second request on the full day is refused.
        String second = str(submit(request(today.plusDays(4), "10:00")), "id");
        update(
                "UPDATE cake_portal_requests SET pickup_at=? WHERE tenant_id=? AND id=?",
                java.sql.Timestamp.valueOf(today.plusDays(3).atTime(17, 0)),
                t.id(),
                second);
        assertThat(str(
                        json(post(
                                        manager,
                                        BASE + "/requests/" + second + "/accept",
                                        new CakePortalCommands.Accept(null))
                                .andExpect(status().isConflict())),
                        "detail"))
                .contains("already has its 1 cakes");

        // Per address: five requests an hour (counted before anything else is checked).
        String from = "192.0.2." + ThreadLocalRandom.current().nextInt(1, 255);
        var stale = request(today.plusDays(5), "15:00");
        stale.put("ticket", "1.invalid");
        for (int i = 0; i < CakePortalTestSupport.submitsPerHour(); i++)
            pub(from, "requests", stale).andExpect(status().isConflict());
        pub(from, "requests", stale).andExpect(status().isTooManyRequests());
        // The shop's own hourly cap.
        ok(
                manager,
                BASE + "/settings",
                new CakePortalCommands.Settings(
                        true, slug, null, null, register, 2, 60, "1234567", "08:00", "19:00", 30, null, 2, "PERCENT",
                        bd("50"), null, 40, bd("250"), true, null, null));
        pub("requests", request(today.plusDays(6), "15:00")).andExpect(status().isTooManyRequests());
    }

    // ------------------------------------------------------------------ the owner's decisions

    @Test
    void theOwnerDeclinesOrProposesAChangeAndTheCustomerAnswers() throws Exception {
        enable();
        // Declined with a reason: the customer sees it; nothing more can happen.
        var a = submitted();
        ok(
                manager,
                BASE + "/requests/" + a.get("id") + "/decline",
                new CakePortalCommands.Decline("Fully booked that weekend"));
        assertThat(statusPage(str(a, "token")))
                .containsEntry("status", "DECLINED")
                .containsEntry("decision_note", "Fully booked that weekend");
        post(manager, BASE + "/requests/" + a.get("id") + "/accept", new CakePortalCommands.Accept(null))
                .andExpect(status().isConflict());
        pub("respond", Map.of("token", a.get("token"), "accept", true)).andExpect(status().isConflict());

        // A new price: the customer accepts, the deposit follows the new price.
        var b = submitted();
        String bid = str(b, "id");
        post(
                        manager,
                        BASE + "/requests/" + bid + "/propose",
                        new CakePortalCommands.Propose(bd("9750.00"), null, null, "Same"))
                .andExpect(status().isConflict());
        ok(
                manager,
                BASE + "/requests/" + bid + "/propose",
                new CakePortalCommands.Propose(bd("11000"), null, null, "Two-tier heart needs a support board"));
        var proposed = statusPage(str(b, "token"));
        assertThat(proposed).containsEntry("status", "CHANGE_PROPOSED");
        assertThat(dec(map(proposed, "proposal").get("price"))).isEqualByComparingTo("11000.00");
        assertThat(pubOk("respond", Map.of("token", b.get("token"), "accept", true)))
                .containsEntry("status", "AWAITING_DEPOSIT");
        var accepted = request(bid);
        assertThat(accepted).containsEntry("status", "AWAITING_DEPOSIT").containsEntry("accepted_by", manager.id());
        assertThat(dec(accepted.get("price"))).isEqualByComparingTo("11000.00");
        assertThat(dec(accepted.get("deposit_amount"))).isEqualByComparingTo("5500.00");
        assertThat(dec(accepted.get("quoted_total"))).isEqualByComparingTo("9750.00");
        // The customer became a partner (found again by the mobile number next time).
        assertThat(row(
                        "SELECT name,phone,type FROM partners WHERE tenant_id=? AND id=?",
                        t.id(),
                        accepted.get("partner_id")))
                .containsEntry("name", "Amaya Silva")
                .containsEntry("type", "CUSTOMER");
        var page = statusPage(str(b, "token"));
        assertThat(dec(page.get("balance"))).isEqualByComparingTo("11000.00");
        assertThat(map(page, "payments")).containsEntry("payhere", true);
        // The owner may cancel it while the deposit is unpaid.
        ok(manager, BASE + "/requests/" + bid + "/cancel", new CakePortalCommands.Cancel("Customer called to cancel"));
        assertThat(request(bid)).containsEntry("status", "CANCELLED");

        // A new date: the customer turns it down.
        var c = submitted();
        String later = today.plusDays(5).toString();
        ok(
                manager,
                BASE + "/requests/" + c.get("id") + "/propose",
                new CakePortalCommands.Propose(null, later, "11:00", "Our oven is booked on the 3rd"));
        assertThat(pubOk("respond", Map.of("token", c.get("token"), "accept", false)))
                .containsEntry("status", "CANCELLED");
        assertThat(statusPage(str(c, "token")))
                .containsEntry("status", "CANCELLED")
                .containsEntry("decision_note", "The customer turned down the proposed change");
        assertThat(rows(
                        "SELECT kind FROM cake_portal_events WHERE tenant_id=? AND request_id=? ORDER BY created_at,id",
                        t.id(),
                        c.get("id")))
                .extracting(e -> e.get("kind"))
                .containsExactly("SUBMITTED", "PROPOSED", "PROPOSAL_REJECTED");
        // The rows are append-only history.
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action LIKE 'CAKE_REQUEST_%'", t.id()))
                .isGreaterThanOrEqualTo(9);
    }

    // ------------------------------------------------------------------ deposits

    @Test
    void aPayHereDepositMakesTheRequestACakeOrder() throws Exception {
        enable();
        var sent = submitted();
        String id = str(sent, "id");
        String token = str(sent, "token");
        // No payment before the shop accepts.
        pub("pay", Map.of("token", token)).andExpect(status().isConflict());
        assertThat(dec(accept(id).get("deposit_amount"))).isEqualByComparingTo("4875.00");

        var link = pubOk("pay", Map.of("token", token));
        assertThat(dec(link.get("amount"))).isEqualByComparingTo("4875.00");
        assertThat(str(link, "link")).contains("/pay#");
        // Asked again: the same open link.
        assertThat(pubOk("pay", Map.of("token", token)).get("link")).isEqualTo(link.get("link"));
        var intent = row("SELECT * FROM payment_intents WHERE tenant_id=? AND portal_request_id=?", t.id(), id);
        assertThat(intent)
                .containsEntry("purpose", "PORTAL_DEPOSIT")
                .containsEntry("status", "CREATED")
                .containsEntry("customer_id", request(id).get("partner_id"))
                .containsEntry("created_by", manager.id());

        notify(PaymentsFixture.notification(str(intent, "id"), "320027150531", "4875.00", "LKR", "2"))
                .andExpect(status().isOk());
        var r = request(id);
        assertThat(r).containsEntry("status", "CONFIRMED").containsEntry("paid_via", "PAYHERE");
        var order = row("SELECT * FROM pos_pickup_orders WHERE tenant_id=? AND id=?", t.id(), r.get("pickup_id"));
        assertThat(order)
                .containsEntry("kind", "CAKE")
                .containsEntry("status", "OPEN")
                .containsEntry("customer_id", r.get("partner_id"))
                .containsEntry("customer_reference", r.get("number"))
                .containsEntry("advance_receipt_id", r.get("receipt_id"));
        assertThat(dec(order.get("quoted_total"))).isEqualByComparingTo("9750.00");
        assertThat(dec(order.get("advance_amount"))).isEqualByComparingTo("4875.00");
        assertThat(row("SELECT status FROM payment_intents WHERE tenant_id=? AND id=?", t.id(), intent.get("id")))
                .containsEntry("status", "SUCCEEDED");
        // Dr online-payment clearing / Cr customer advances, the deposit.
        assertThat(balance("ONLINE_PAYMENT_CLEARING")).isEqualByComparingTo("4875.00");
        assertThat(balance("CUSTOMER_ADVANCES")).isEqualByComparingTo("-4875.00");
        trialBalanceBalances();

        var page = statusPage(token);
        assertThat(page).containsEntry("status", "CONFIRMED").containsEntry("payments", null);
        assertThat(dec(page.get("paid"))).isEqualByComparingTo("4875.00");
        assertThat(dec(page.get("balance"))).isEqualByComparingTo("4875.00");
        assertThat(map(page, "order"))
                .containsEntry("number", order.get("number"))
                .containsEntry("stage", "AWAITING_PRODUCTION");
        // The cake counter sees the order with the online request's design.
        assertThat(str(order, "instructions"))
                .contains("Birthday cake")
                .contains("2 kg")
                .contains("Happy birthday Amaya");
        // A repeated notification changes nothing.
        notify(PaymentsFixture.notification(str(intent, "id"), "320027150531", "4875.00", "LKR", "2"))
                .andExpect(status().isOk());
        assertThat(count(
                        "SELECT count(*) FROM pos_pickup_orders WHERE tenant_id=? AND customer_reference=?",
                        t.id(),
                        r.get("number")))
                .isEqualTo(1);
        pub("pay", Map.of("token", token)).andExpect(status().isConflict());
    }

    @Test
    void aPaidOnlineCakeCountsInTheNextDaysBakePlanAsItsItemAndSize() throws Exception {
        // A 1 kg cake on the bake plan (a planned recipe); the portal's birthday cake is linked to it, its 2 kg size is
        // two of them, and it needs no notice.
        Actor planner = createUser(t.id(), "PLANNER");
        String flour = item("RM-FLOUR-131", "Wheat flour", "RAW_MATERIAL", "kg", "240");
        String cake = item("CK-BDAY-1KG", "Birthday cake 1 kg", "FINISHED_GOOD", "pcs", "900");
        ok(
                planner,
                "/api/bakery/recipes",
                new BakeryCommands.Recipe(
                        cake,
                        bd("4"),
                        bd("1"),
                        bd("0"),
                        bd("0"),
                        3,
                        "Cakes",
                        true,
                        null,
                        List.of(new BakeryCommands.RecipeLine(flour, bd("1"))),
                        null));
        var sized = JSON.readTree(OPTIONS.replace("\"price\":9000}", "\"price\":9000,\"quantity\":2}"));
        String linked = str(
                ok(
                        manager,
                        BASE + "/products",
                        new CakePortalCommands.Product(
                                "BDAY-1KG", "Birthday cake 1 kg", "Sponge", cake, 0, sized, true, 2)),
                "id");
        enable();
        LocalDate tomorrow = today.plusDays(1);
        var body = request(tomorrow, "10:00");
        body.put("productId", linked);
        var sent = submit(body);
        String id = str(sent, "id");
        String token = str(sent, "token");
        // The owner's quantity stays off the customer's pages.
        assertThat(map(statusPage(token), "selection")).doesNotContainKey("quantity");
        var page = pubOk("shop", shopRef());
        assertThat(list(page, "products").stream()
                        .filter(p -> linked.equals(p.get("id")))
                        .findFirst()
                        .orElseThrow()
                        .toString())
                .doesNotContain("quantity");

        String plan = "/api/bakery/plan?date=" + tomorrow;
        assertThat(dec(planLine(get(manager, plan), cake).get("orders_quantity")))
                .isZero();
        accept(id);
        // Accepted but unpaid: not an order yet.
        assertThat(dec(planLine(get(manager, plan), cake).get("orders_quantity")))
                .isZero();
        pubOk("pay", Map.of("token", token));
        var intent = row("SELECT id FROM payment_intents WHERE tenant_id=? AND portal_request_id=?", t.id(), id);
        notify(PaymentsFixture.notification(str(intent, "id"), "320027150531", "4875.00", "LKR", "2"))
                .andExpect(status().isOk());
        var r = request(id);
        assertThat(r).containsEntry("status", "CONFIRMED");
        // Paid: two 1 kg cakes for tomorrow, as a counter cake order of two would show; not on the day after.
        var line = planLine(get(manager, plan), cake);
        assertThat(dec(line.get("orders_quantity"))).isEqualByComparingTo("2");
        assertThat(str(line, "reason")).contains("orders 2").doesNotContain("cake orders");
        assertThat(list(line, "other_orders")).isEmpty();
        assertThat(dec(planLine(get(manager, "/api/bakery/plan?date=" + tomorrow.plusDays(1)), cake)
                        .get("orders_quantity")))
                .isZero();

        // Collected: no longer an order, and the day's results count it as two cakes sold.
        String pickup = str(r, "pickup_id");
        String production = "/api/pos/pickups/" + pickup + "/production";
        int version = ((Number) row("SELECT version FROM pos_pickup_orders WHERE tenant_id=? AND id=?", t.id(), pickup)
                        .get("version"))
                .intValue();
        ok(manager, production, Map.of("expectedVersion", version, "fulfilmentStatus", "IN_PRODUCTION"));
        ok(manager, production, Map.of("expectedVersion", version + 1, "fulfilmentStatus", "READY"));
        var cart = new PosCommands.Cart(
                str(r, "partner_id"),
                List.of(new PosCommands.Line(
                        null, OnlineCakeOrders.CHARGE, null, BigDecimal.ONE, bd("9750.00"), null, null)),
                null,
                null,
                null);
        String sale = str(
                sale(ok(
                        cashier,
                        "/api/pos/sales",
                        new PosCommands.Complete(
                                session, cart, List.of(cash("4875.00")), bd("9750.00"), null, null, pickup))),
                "id");
        assertThat(dec(planLine(get(manager, plan), cake).get("orders_quantity")))
                .isZero();
        LocalDate yesterday = today.minusDays(1);
        withTriggersOff(db ->
                db.update("UPDATE pos_sales SET business_date=? WHERE tenant_id=? AND id=?", yesterday, t.id(), sale));
        ok(
                manager,
                "/api/bakery/plans",
                new BakeryCommands.ConfirmPlan(
                        yesterday.toString(),
                        null,
                        "Online cake",
                        List.of(new BakeryCommands.PlanLine(cake, bd("2"))),
                        null));
        var past = list(get(manager, "/api/bakery/results"), "plans").getFirst();
        var sold = list(past, "lines").stream()
                .filter(l -> cake.equals(l.get("item_id")))
                .findFirst()
                .orElseThrow();
        assertThat(dec(sold.get("sold_quantity"))).isEqualByComparingTo("2");
        assertThat(dec(sold.get("leftover_quantity"))).isZero();
    }

    @Test
    void aSuppliedShopsCakesAreOnTheCentralBakePlanAndNotOnItsOwn() throws Exception {
        // V132: the default branch is the central bakery and Maharagama, with its own till, is supplied by it.
        Actor planner = createUser(t.id(), "PLANNER");
        String flour = item("RM-FLOUR-132", "Wheat flour", "RAW_MATERIAL", "kg", "240");
        String cake = item("CK-SHOP-1KG", "Birthday cake 1 kg", "FINISHED_GOOD", "pcs", "900");
        price(cake, "pcs", "5000.00");
        ok(
                planner,
                "/api/bakery/recipes",
                new BakeryCommands.Recipe(
                        cake,
                        bd("4"),
                        bd("1"),
                        bd("0"),
                        bd("0"),
                        3,
                        "Cakes",
                        true,
                        null,
                        List.of(new BakeryCommands.RecipeLine(flour, bd("1"))),
                        null));
        String central = str(list(get(admin, "/api/branches"), "branches").getFirst(), "id");
        ok(
                admin,
                "/api/branches/" + central,
                new lk.dexlanka.erp.branches.BranchCommands.BranchUpdate(
                        "CENTRAL", "Central bakery", "CENTRAL", null, null, null, null, null, null, true));
        var shop = ok(
                admin,
                "/api/branches",
                new lk.dexlanka.erp.branches.BranchCommands.Branch(
                        "MAHARAGAMA", "Maharagama shop", "SHOP", null, null, null, "MH", central));
        String shopWarehouse = str(shop, "stockWarehouseId");
        String till = str(
                ok(
                        manager,
                        "/api/pos/registers",
                        new PosCommands.Register(
                                "MH-CAKES",
                                "Maharagama cakes",
                                shopWarehouse,
                                "MH1",
                                "80",
                                "Header",
                                "Footer",
                                true,
                                bd("10"),
                                false,
                                bd("500"),
                                bd("10000"),
                                true)),
                "id");
        Actor shopCashier = createUser(t.id(), "CASHIER");
        ok(manager, "/api/pos/registers/" + till + "/cashiers", new PosCommands.Cashiers(List.of(shopCashier.id())));
        LocalDate tomorrow = today.plusDays(1);
        String customer = id();
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Office','CUSTOMER')", customer, t.id());

        // For tomorrow: an online cake of two 1 kg and three counter cakes at Maharagama, one at the central's counter.
        var sized = JSON.readTree(OPTIONS.replace("\"price\":9000}", "\"price\":9000,\"quantity\":2}"));
        String linked = str(
                ok(
                        manager,
                        BASE + "/products",
                        new CakePortalCommands.Product(
                                "BDAY-1KG", "Birthday cake 1 kg", "Sponge", cake, 0, sized, true, 2)),
                "id");
        ok(manager, BASE + "/settings", settings(slug, true, null, null, till));
        var body = request(tomorrow, "10:00");
        body.put("productId", linked);
        assertThat(paid(submit(body))).containsEntry("status", "CONFIRMED");
        var order = cart(customer, line(cake, "3"));
        ok(
                shopCashier,
                "/api/pos/pickups",
                new PosCommands.BookPickup(
                        open(shopCashier, till),
                        "CAKE",
                        tomorrow + "T11:00",
                        "Shop birthday",
                        bd("50"),
                        dec(ok(shopCashier, "/api/pos/registers/" + till + "/quote", order)
                                .get("total_amount")),
                        order));
        var own = cart(customer, line(cake, "1"));
        ok(
                cashier,
                "/api/pos/pickups",
                new PosCommands.BookPickup(
                        session, "CAKE", tomorrow + "T12:00", "Own birthday", bd("50"), quote(cashier, own), own));

        String plan = "/api/bakery/plan?date=" + tomorrow;
        var atCentral = planLine(get(manager, plan), cake);
        assertThat(dec(atCentral.get("orders_quantity"))).isEqualByComparingTo("6");
        assertThat(list(atCentral, "other_orders"))
                .extracting(o -> o.get("label") + " "
                        + dec(o.get("quantity")).stripTrailingZeros().toPlainString())
                .containsExactly("Maharagama shop cake orders 5");
        assertThat(str(atCentral, "reason")).contains("orders 6 (Maharagama shop cake orders 5)");

        var atShop = planLine(get(manager, plan + "&warehouseId=" + shopWarehouse), cake);
        assertThat(dec(atShop.get("orders_quantity"))).isZero();
        assertThat(list(atShop, "other_orders")).isEmpty();
    }

    static Map<String, Object> planLine(Map<String, Object> plan, String item) {
        return list(plan, "suggestions").stream()
                .filter(l -> item.equals(l.get("item_id")))
                .findFirst()
                .orElseThrow();
    }

    /** Accepts a submitted request and pays its deposit through PayHere: the request as it then stands. */
    Map<String, Object> paid(Map<String, Object> sent) throws Exception {
        String id = str(sent, "id");
        accept(id);
        pubOk("pay", Map.of("token", str(sent, "token")));
        var intent = row("SELECT id FROM payment_intents WHERE tenant_id=? AND portal_request_id=?", t.id(), id);
        notify(PaymentsFixture.notification(str(intent, "id"), "3200" + id.substring(0, 8), "4875.00", "LKR", "2"))
                .andExpect(status().isOk());
        return request(id);
    }

    String bookedBranch(Map<String, Object> request) {
        return str(
                row(
                        "SELECT branch_of_warehouse(tenant_id,warehouse_id) AS branch,register_id FROM pos_pickup_orders WHERE tenant_id=? AND id=?",
                        t.id(),
                        request.get("pickup_id")),
                "branch");
    }

    @Test
    void anOnlineCakeBooksAtTheBranchOfTheRegisterThePortalUses() throws Exception {
        // V132: a single-shop workspace books online cakes at its one default branch, as before.
        enable();
        var branches = list(get(admin, "/api/branches"), "branches");
        String main = str(branches.getFirst(), "id");
        var first = paid(submitted());
        assertThat(first).containsEntry("status", "CONFIRMED");
        assertThat(bookedBranch(first)).isEqualTo(main);

        // A second shop with its own till: chosen as the portal's register, its cakes book there and are collected
        // from its stock room; the default branch keeps the cakes booked before.
        var created = ok(
                admin,
                "/api/branches",
                new lk.dexlanka.erp.branches.BranchCommands.Branch(
                        "MAHARAGAMA",
                        "Maharagama shop",
                        "SHOP",
                        "52 High Level Road",
                        "011 000 0050",
                        Map.of("mon", new lk.dexlanka.erp.branches.BranchCommands.Hours("07:00", "20:00")),
                        "MH",
                        null));
        String shop = str(created, "id");
        String till = str(
                ok(
                        manager,
                        "/api/pos/registers",
                        new PosCommands.Register(
                                "MH-CAKES",
                                "Maharagama cakes",
                                str(created, "stockWarehouseId"),
                                "MH1",
                                "80",
                                "Header",
                                "Footer",
                                true,
                                bd("10"),
                                false,
                                bd("500"),
                                bd("10000"),
                                true)),
                "id");
        ok(manager, BASE + "/settings", settings(slug, true, null, null, till));
        var second = paid(submit(request(today.plusDays(4), "11:00")));
        assertThat(second).containsEntry("status", "CONFIRMED");
        assertThat(bookedBranch(second)).isEqualTo(shop);
        assertThat(row(
                        "SELECT register_id,warehouse_id FROM pos_pickup_orders WHERE tenant_id=? AND id=?",
                        t.id(),
                        second.get("pickup_id")))
                .containsEntry("register_id", till)
                .containsEntry("warehouse_id", created.get("stockWarehouseId"));
        assertThat(bookedBranch(request(str(first, "id")))).isEqualTo(main);
    }

    @Test
    void aBankTransferVerifiedByFinanceMakesTheRequestACakeOrder() throws Exception {
        String gl = str(row("SELECT id FROM gl_accounts WHERE tenant_id=? AND code='BANK'", t.id()), "id");
        String bank = str(
                ok(
                        finance,
                        "/api/banking/accounts",
                        new BankingCommands.Account(
                                gl,
                                "Lanka Test Bank",
                                "1234 5678 9012",
                                today.minusDays(30).toString(),
                                bd("0"))),
                "id");
        String method = methods.get("BANK_QR");
        ok(
                finance,
                "/api/banking/pos-transfer-settings/" + method,
                new PosTransferCommands.Settings(true, bank, null, "Pay to Lanka Test Bank", bd("0"), 3, 7, null));
        ok(manager, BASE + "/settings", settings(slug, false, method, null));
        assertThat(map(pubOk("shop", shopRef()), "payments")).containsEntry("payhere", false);

        var sent = submitted();
        String id = str(sent, "id");
        String token = str(sent, "token");
        accept(id);
        var page = statusPage(token);
        assertThat(map(map(page, "payments"), "bank_transfer"))
                .containsEntry("reference", sent.get("number"))
                .containsEntry("bank", "Lanka Test Bank ··9012");
        pub("pay", Map.of("token", token)).andExpect(status().isConflict());
        pubOk("transfer", Map.of("token", token, "reference", "SMP 12345"));
        assertThat(request(id).get("transfer_reported_at")).isNotNull();
        assertThat(map(get(finance, "/api/state?days=14"), "cake_portal")).containsEntry("transfers_reported", 1);

        // The bank statement shows the credit with the request number.
        var rows = new ArrayList<List<String>>();
        rows.add(List.of("Date", "Description", "Reference", "Amount"));
        rows.add(List.of(today.toString(), "CEFT " + sent.get("number") + " A SILVA", "", "4875.00"));
        rows.add(List.of(today.toString(), "CEFT unrelated", "", "4875.00"));
        ok(
                finance,
                "/api/banking/accounts/" + bank + "/imports",
                new BankingCommands.Import("statement.csv", SIGNED, rows, null, null, false));
        var candidates = list(get(finance, BASE + "/requests/" + id + "/statement-lines"), "items");
        assertThat(candidates).hasSize(2);
        assertThat(candidates.getFirst())
                .containsEntry("reference_matched", true)
                .containsEntry("within_tolerance", true);
        String line = str(candidates.getFirst(), "id");
        String other = str(candidates.get(1), "id");

        // Only Finance verifies; an unmatched reference needs a note; the amount must be the deposit.
        post(manager, BASE + "/requests/" + id + "/verify-transfer", new CakePortalCommands.VerifyTransfer(line, null))
                .andExpect(status().isForbidden());
        post(finance, BASE + "/requests/" + id + "/verify-transfer", new CakePortalCommands.VerifyTransfer(other, null))
                .andExpect(status().isConflict());
        var verified = ok(
                finance,
                BASE + "/requests/" + id + "/verify-transfer",
                new CakePortalCommands.VerifyTransfer(line, null));
        assertThat(verified).containsEntry("status", "CONFIRMED");
        var r = request(id);
        assertThat(r)
                .containsEntry("status", "CONFIRMED")
                .containsEntry("paid_via", "BANK_TRANSFER")
                .containsEntry("statement_line_id", line);
        var order = row("SELECT * FROM pos_pickup_orders WHERE tenant_id=? AND id=?", t.id(), r.get("pickup_id"));
        assertThat(order).containsEntry("kind", "CAKE").containsEntry("advance_receipt_id", r.get("receipt_id"));
        assertThat(dec(order.get("advance_amount"))).isEqualByComparingTo("4875.00");
        assertThat(row("SELECT match_id FROM bank_statement_lines WHERE tenant_id=? AND id=?", t.id(), line)
                        .get("match_id"))
                .isNotNull();
        assertThat(balance("BANK")).isEqualByComparingTo("4875.00");
        assertThat(balance("CUSTOMER_ADVANCES")).isEqualByComparingTo("-4875.00");
        trialBalanceBalances();
        assertThat(map(pubOk("status", Map.of("token", token)), "order")).containsEntry("number", order.get("number"));

        // The same bank credit cannot verify a second request.
        String next = str(submitted(), "id");
        accept(next);
        post(
                        finance,
                        BASE + "/requests/" + next + "/verify-transfer",
                        new CakePortalCommands.VerifyTransfer(line, "same"))
                .andExpect(status().isConflict());
    }

    // ------------------------------------------------------------------ another workspace

    @Test
    void anotherShopsSlugTokensAndUsersNeverReachThisShop() throws Exception {
        enable();
        var mine = submitted();

        var other = createTenant("Other cake shop");
        var otherManager = createUser(other.id(), "SALES");
        String otherRegister = str(
                ok(
                        otherManager,
                        "/api/pos/registers",
                        new PosCommands.Register(
                                "OT",
                                "Other counter",
                                other.finishedWarehouse(),
                                "OT",
                                "80",
                                "H",
                                "F",
                                true,
                                bd("10"),
                                false,
                                bd("500"),
                                bd("10000"),
                                true)),
                "id");
        ok(
                admin(other),
                "/api/payments/settings",
                new PaymentsCommands.Settings(
                        false, null, null, null, null, null, null, null, false, true, bd("50"), 72));
        var otherProduct = new CakePortalCommands.Product(
                "SECRET", "Other shop's cake", null, null, null, JSON.readTree(OPTIONS), true, 1);
        ok(otherManager, BASE + "/products", otherProduct);
        String otherSlug = "other-" + other.id().substring(0, 8).toLowerCase();
        var otherSettings = new CakePortalCommands.Settings(
                true,
                otherSlug,
                null,
                null,
                otherRegister,
                2,
                60,
                "1234567",
                "08:00",
                "19:00",
                30,
                null,
                20,
                "PERCENT",
                bd("50"),
                null,
                40,
                bd("250"),
                true,
                null,
                null);
        ok(otherManager, BASE + "/settings", otherSettings);
        // A slug is one shop's: the other workspace cannot take this one.
        var taken = new CakePortalCommands.Settings(
                true,
                slug,
                null,
                null,
                otherRegister,
                2,
                60,
                "1234567",
                "08:00",
                "19:00",
                30,
                null,
                20,
                "PERCENT",
                bd("50"),
                null,
                40,
                bd("250"),
                true,
                null,
                null);
        assertThat(str(json(post(otherManager, BASE + "/settings", taken).andExpect(status().isConflict())), "detail"))
                .contains("Another shop already uses");

        // Each slug shows its own shop only.
        var page = pubOk("shop", shopRef());
        assertThat(map(page, "shop")).containsEntry("name", "POS fixture");
        assertThat(list(page, "products")).extracting(p -> p.get("name")).containsExactly("Birthday cake");
        var theirs = pubOk("shop", Map.of("slug", otherSlug));
        assertThat(map(theirs, "shop")).containsEntry("name", "Other cake shop");
        assertThat(list(theirs, "products")).extracting(p -> p.get("name")).containsExactly("Other shop's cake");
        // This shop's product through the other shop's slug: not found.
        var crossed = request(today.plusDays(3), "15:00");
        crossed.put("shop", Map.of("slug", otherSlug));
        crossed.put("ticket", CakePortalTestSupport.ticket(context, other.id(), 30));
        pub("requests", crossed).andExpect(status().isNotFound());
        // This shop's ticket on the other shop's page: refused.
        var ticketed = request(today.plusDays(3), "15:00");
        ticketed.put("shop", Map.of("slug", otherSlug));
        pub("requests", ticketed).andExpect(status().isConflict());

        // A browser signed in to the other workspace still sees this shop's page and status (as a customer).
        var signedIn = mvc.perform(MockMvcRequestBuilders.post("/api/public/cake-portal/status")
                        .with(csrf())
                        .with(as(otherManager))
                        .with(request -> {
                            request.setRemoteAddr(address());
                            return request;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("token", mine.get("token")))))
                .andExpect(status().isOk());
        assertThat(json(signedIn)).containsEntry("number", mine.get("number"));
        // Its staff cannot read or decide this shop's request.
        query(otherManager, BASE + "/requests/" + mine.get("id")).andExpect(status().isNotFound());
        post(otherManager, BASE + "/requests/" + mine.get("id") + "/accept", new CakePortalCommands.Accept(null))
                .andExpect(status().isNotFound());
        assertThat(list(get(otherManager, BASE + "/requests"), "items")).isEmpty();
        // Turning a page off retires its slug: the same 404 as an unknown one.
        ok(
                otherManager,
                BASE + "/settings",
                new CakePortalCommands.Settings(
                        false,
                        otherSlug,
                        null,
                        null,
                        otherRegister,
                        2,
                        60,
                        "1234567",
                        "08:00",
                        "19:00",
                        30,
                        null,
                        20,
                        "PERCENT",
                        bd("50"),
                        null,
                        40,
                        bd("250"),
                        true,
                        null,
                        null));
        pub("shop", Map.of("slug", otherSlug)).andExpect(status().isNotFound());

        // Rotating the share link retires the old one.
        String share = CakePortalTestSupport.shareToken(context, t.id(), 1);
        ok(manager, BASE + "/settings/rotate-link", null);
        pub("shop", Map.of("token", share)).andExpect(status().isNotFound());
        assertThat(map(pubOk("shop", Map.of("token", CakePortalTestSupport.shareToken(context, t.id(), 2))), "shop"))
                .containsEntry("name", "POS fixture");
    }

    private Actor admin(TestTenant other) {
        return createUser(other.id(), "ADMIN");
    }
}
