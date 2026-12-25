package lk.dexlanka.erp.payments;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.RequestCorrelation;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * V127 payments (Phase B4). Signed in: {@code /api/payments/**} (settings, links, the log, refunds, payouts) and the
 * till's {@code /api/pos/lankaqr} and {@code /api/pos/card-settlements}. Signed out ({@code SecurityConfig}): the
 * customer's page {@code /api/public/payments/view}, the demo's {@code /api/public/payments/simulate} and PayHere's
 * notify URL {@code /api/public/payments/payhere/notify} (form-encoded, no CSRF token, signature checked). Writes of
 * signed-in users need an {@code Idempotency-Key}.
 */
@RestController
@RequestMapping("/api")
class PaymentsController {
    private final PaymentSettings settings;
    private final PaymentIntents intents;
    private final PaymentsQuery query;
    private final CardSettlements cards;
    private final PaymentNotifications notifications;
    private final PublicPayments pages;

    PaymentsController(
            PaymentSettings settings,
            PaymentIntents intents,
            PaymentsQuery query,
            CardSettlements cards,
            PaymentNotifications notifications,
            PublicPayments pages) {
        this.settings = settings;
        this.intents = intents;
        this.query = query;
        this.cards = cards;
        this.notifications = notifications;
        this.pages = pages;
    }

    // ------------------------------------------------------------------ settings

    @GetMapping("/payments/settings")
    Map<String, Object> settings(Authentication a) {
        return settings.view(Actor.of(a));
    }

    @PostMapping("/payments/settings")
    Map<String, Object> saveSettings(
            Authentication a,
            @Valid @RequestBody PaymentsCommands.Settings c,
            @RequestHeader("Idempotency-Key") String k) {
        return settings.save(Actor.of(a), c, k);
    }

    @PostMapping("/payments/registers/{registerId}/methods")
    Map<String, Object> registerMethods(
            Authentication a,
            @PathVariable String registerId,
            @Valid @RequestBody PaymentsCommands.RegisterMethods c,
            @RequestHeader("Idempotency-Key") String k) {
        return settings.registerMethods(Actor.of(a), registerId, c, k);
    }

    // ------------------------------------------------------------------ intents

    @GetMapping("/payments/intents")
    Map<String, Object> list(
            Authentication a,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String provider,
            @RequestParam(required = false) String purpose,
            @RequestParam(defaultValue = "false") boolean attention,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer limit) {
        return query.list(Actor.of(a), status, provider, purpose, attention, from, to, q, limit);
    }

    @GetMapping("/payments/intents/{id}")
    Map<String, Object> get(Authentication a, @PathVariable String id) {
        return query.get(Actor.of(a), id);
    }

    @PostMapping("/payments/deposit-links")
    Map<String, Object> depositLink(
            Authentication a,
            @Valid @RequestBody PaymentsCommands.DepositLink c,
            @RequestHeader("Idempotency-Key") String k) {
        return intents.depositLink(Actor.of(a), c, k);
    }

    @PostMapping("/payments/invoice-links")
    Map<String, Object> invoiceLink(
            Authentication a,
            @Valid @RequestBody PaymentsCommands.InvoiceLink c,
            @RequestHeader("Idempotency-Key") String k) {
        return intents.invoiceLink(Actor.of(a), c, k);
    }

    @PostMapping("/payments/intents/{id}/renew")
    Map<String, Object> renew(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return intents.renew(Actor.of(a), id, k);
    }

    @PostMapping("/payments/intents/{id}/cancel")
    Map<String, Object> cancel(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PaymentsCommands.CancelLink c,
            @RequestHeader("Idempotency-Key") String k) {
        return intents.cancel(Actor.of(a), id, c, k);
    }

    @PostMapping("/payments/intents/{id}/refund")
    Map<String, Object> refund(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PaymentsCommands.Refund c,
            @RequestHeader("Idempotency-Key") String k) {
        return intents.refund(Actor.of(a), id, c, k);
    }

    @GetMapping("/payments/payouts")
    Map<String, Object> payouts(Authentication a) {
        return query.payouts(Actor.of(a));
    }

    @PostMapping("/payments/payouts")
    Map<String, Object> payout(
            Authentication a,
            @Valid @RequestBody PaymentsCommands.Payout c,
            @RequestHeader("Idempotency-Key") String k) {
        return intents.payout(Actor.of(a), c, k);
    }

    // ------------------------------------------------------------------ the till

    @GetMapping("/pos/lankaqr")
    Map<String, Object> lankaqr(
            Authentication a,
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) BigDecimal amount,
            @RequestParam(required = false) String reference) {
        return query.lankaqr(Actor.of(a), sessionId, amount, reference);
    }

    @GetMapping("/pos/card-settlements")
    Map<String, Object> cardSettlements(
            Authentication a,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String registerId) {
        return cards.list(Actor.of(a), from, to, registerId);
    }

    @GetMapping("/pos/card-settlements/preview")
    Map<String, Object> cardPreview(
            Authentication a, @RequestParam String registerId, @RequestParam String businessDate) {
        return cards.preview(Actor.of(a), registerId, businessDate);
    }

    @PostMapping("/pos/card-settlements")
    Map<String, Object> recordCardSettlement(
            Authentication a,
            @Valid @RequestBody PaymentsCommands.CardSettlement c,
            @RequestHeader("Idempotency-Key") String k) {
        return cards.record(Actor.of(a), c, k);
    }

    // ------------------------------------------------------------------ signed out

    @PostMapping("/public/payments/view")
    Map<String, Object> view(@Valid @RequestBody PaymentsCommands.PublicToken c, HttpServletRequest req) {
        return pages.view(c.token(), RequestCorrelation.clientAddress(req));
    }

    @PostMapping("/public/payments/simulate")
    Map<String, Object> simulate(@Valid @RequestBody PaymentsCommands.Simulate c, HttpServletRequest req) {
        return pages.simulate(c.token(), c.outcome(), RequestCorrelation.clientAddress(req));
    }

    @PostMapping(value = "/public/payments/payhere/notify", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    Map<String, Object> notify(@RequestParam MultiValueMap<String, String> form) {
        return notifications.receive(form.toSingleValueMap());
    }
}
