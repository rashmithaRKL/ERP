package lk.dexlanka.erp.cakeportal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.RequestCorrelation;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * V131 online cake orders. Signed in ({@code /api/pos/online-cakes/**}, the POS module): settings and products, the
 * requests and the owner's decisions, Finance's bank-transfer verification; writes need an {@code Idempotency-Key}.
 * Signed out ({@code SecurityConfig}): the order page and the customer's status page under {@code
 * /api/public/cake-portal/**}, all POST with the slug or token in the body (never in a URL) and a CSRF token.
 */
@RestController
@RequestMapping("/api")
class CakePortalController {
    private final CakePortalSetup setup;
    private final CakePortalRequests requests;
    private final PublicCakePortal pages;

    CakePortalController(CakePortalSetup setup, CakePortalRequests requests, PublicCakePortal pages) {
        this.setup = setup;
        this.requests = requests;
        this.pages = pages;
    }

    // ------------------------------------------------------------------ the shop

    @GetMapping("/pos/online-cakes/settings")
    Map<String, Object> settings(Authentication a) {
        return setup.view(Actor.of(a));
    }

    @PutMapping("/pos/online-cakes/settings")
    Map<String, Object> saveSettings(
            Authentication a,
            @Valid @RequestBody CakePortalCommands.Settings body,
            @RequestHeader("Idempotency-Key") String key) {
        return setup.save(Actor.of(a), body, key);
    }

    @PostMapping("/pos/online-cakes/settings/rotate-link")
    Map<String, Object> rotate(Authentication a, @RequestHeader("Idempotency-Key") String key) {
        return setup.rotate(Actor.of(a), key);
    }

    @GetMapping("/pos/online-cakes/products")
    Map<String, Object> products(Authentication a) {
        return setup.productList(Actor.of(a));
    }

    @PostMapping("/pos/online-cakes/products")
    Map<String, Object> createProduct(
            Authentication a,
            @Valid @RequestBody CakePortalCommands.Product body,
            @RequestHeader("Idempotency-Key") String key) {
        return setup.createProduct(Actor.of(a), body, key);
    }

    @PutMapping("/pos/online-cakes/products/{id}")
    Map<String, Object> updateProduct(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CakePortalCommands.Product body,
            @RequestHeader("Idempotency-Key") String key) {
        return setup.updateProduct(Actor.of(a), id, body, key);
    }

    @GetMapping("/pos/online-cakes/requests")
    Map<String, Object> requests(
            Authentication a,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String after,
            @RequestParam(defaultValue = "50") int limit) {
        return requests.list(Actor.of(a), status, q, after, limit);
    }

    @GetMapping("/pos/online-cakes/requests/{id}")
    Map<String, Object> request(Authentication a, @PathVariable String id) {
        return requests.detail(Actor.of(a), id);
    }

    @GetMapping("/pos/online-cakes/requests/{id}/statement-lines")
    Map<String, Object> statementLines(Authentication a, @PathVariable String id) {
        return requests.statementLines(Actor.of(a), id);
    }

    @PostMapping("/pos/online-cakes/requests/{id}/accept")
    Map<String, Object> accept(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CakePortalCommands.Accept body,
            @RequestHeader("Idempotency-Key") String key) {
        return requests.accept(Actor.of(a), id, body, key);
    }

    @PostMapping("/pos/online-cakes/requests/{id}/decline")
    Map<String, Object> decline(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CakePortalCommands.Decline body,
            @RequestHeader("Idempotency-Key") String key) {
        return requests.decline(Actor.of(a), id, body, key);
    }

    @PostMapping("/pos/online-cakes/requests/{id}/propose")
    Map<String, Object> propose(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CakePortalCommands.Propose body,
            @RequestHeader("Idempotency-Key") String key) {
        return requests.propose(Actor.of(a), id, body, key);
    }

    @PostMapping("/pos/online-cakes/requests/{id}/cancel")
    Map<String, Object> cancel(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CakePortalCommands.Cancel body,
            @RequestHeader("Idempotency-Key") String key) {
        return requests.cancel(Actor.of(a), id, body, key);
    }

    @PostMapping("/pos/online-cakes/requests/{id}/verify-transfer")
    Map<String, Object> verifyTransfer(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody CakePortalCommands.VerifyTransfer body,
            @RequestHeader("Idempotency-Key") String key) {
        return requests.verifyTransfer(Actor.of(a), id, body, key);
    }

    // ------------------------------------------------------------------ signed out

    @PostMapping("/public/cake-portal/shop")
    Map<String, Object> shop(@Valid @RequestBody CakePortalCommands.Shop c, HttpServletRequest req) {
        return pages.shop(c, RequestCorrelation.clientAddress(req));
    }

    @PostMapping("/public/cake-portal/quote")
    Map<String, Object> quote(@Valid @RequestBody CakePortalCommands.Quote c, HttpServletRequest req) {
        return pages.quote(c, RequestCorrelation.clientAddress(req));
    }

    @PostMapping("/public/cake-portal/requests")
    Map<String, Object> submit(@Valid @RequestBody CakePortalCommands.Submit c, HttpServletRequest req) {
        return pages.submit(c, RequestCorrelation.clientAddress(req));
    }

    @PostMapping("/public/cake-portal/status")
    Map<String, Object> status(@Valid @RequestBody CakePortalCommands.Status c, HttpServletRequest req) {
        return pages.status(c.token(), RequestCorrelation.clientAddress(req));
    }

    @PostMapping("/public/cake-portal/respond")
    Map<String, Object> respond(@Valid @RequestBody CakePortalCommands.Respond c, HttpServletRequest req) {
        return pages.respond(c, RequestCorrelation.clientAddress(req));
    }

    @PostMapping("/public/cake-portal/pay")
    Map<String, Object> pay(@Valid @RequestBody CakePortalCommands.Status c, HttpServletRequest req) {
        return pages.pay(c, RequestCorrelation.clientAddress(req));
    }

    @PostMapping("/public/cake-portal/transfer")
    Map<String, Object> transfer(@Valid @RequestBody CakePortalCommands.ReportTransfer c, HttpServletRequest req) {
        return pages.reportTransfer(c, RequestCorrelation.clientAddress(req));
    }
}
