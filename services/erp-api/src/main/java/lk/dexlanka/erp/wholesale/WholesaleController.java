package lk.dexlanka.erp.wholesale;

import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * V132 wholesale ({@code /api/wholesale/**}, the Point of sale module): price lists with quantity breaks, wholesale
 * customers, standing orders, orders with the credit check and manager override, delivery notes, invoices and the
 * customer statement. Writes need an {@code Idempotency-Key}.
 */
@RestController
@RequestMapping("/api/wholesale")
class WholesaleController {
    private final WholesaleQuery query;
    private final WholesaleService wholesale;

    WholesaleController(WholesaleQuery query, WholesaleService wholesale) {
        this.query = query;
        this.wholesale = wholesale;
    }

    @GetMapping
    Map<String, Object> overview(Authentication a, @RequestParam(required = false) String date) {
        return query.overview(Actor.of(a), date);
    }

    @GetMapping("/price-lists")
    List<Map<String, Object>> priceLists(Authentication a) {
        return query.priceLists(Actor.of(a));
    }

    @PostMapping("/price-lists")
    Map<String, Object> createPriceList(
            Authentication a,
            @Valid @RequestBody WholesaleCommands.PriceList body,
            @RequestHeader("Idempotency-Key") String key) {
        return wholesale.createPriceList(Actor.of(a), body, key);
    }

    @PostMapping("/price-lists/{id}")
    Map<String, Object> updatePriceList(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WholesaleCommands.PriceList body,
            @RequestHeader("Idempotency-Key") String key) {
        return wholesale.updatePriceList(Actor.of(a), id, body, key);
    }

    @GetMapping("/customers")
    List<Map<String, Object>> customers(Authentication a) {
        return query.customers(Actor.of(a));
    }

    @PostMapping("/customers")
    Map<String, Object> saveCustomer(
            Authentication a,
            @Valid @RequestBody WholesaleCommands.Customer body,
            @RequestHeader("Idempotency-Key") String key) {
        return wholesale.saveCustomer(Actor.of(a), body, key);
    }

    @GetMapping("/customers/{id}/statement")
    Map<String, Object> statement(
            Authentication a,
            @PathVariable String id,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to) {
        return query.statement(Actor.of(a), id, from, to);
    }

    @GetMapping("/standing-orders")
    List<Map<String, Object>> standingOrders(Authentication a) {
        return query.standingOrders(Actor.of(a));
    }

    @PostMapping("/standing-orders")
    Map<String, Object> createStandingOrder(
            Authentication a,
            @Valid @RequestBody WholesaleCommands.StandingOrder body,
            @RequestHeader("Idempotency-Key") String key) {
        return wholesale.createStandingOrder(Actor.of(a), body, key);
    }

    @PostMapping("/standing-orders/{id}")
    Map<String, Object> updateStandingOrder(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WholesaleCommands.StandingOrder body,
            @RequestHeader("Idempotency-Key") String key) {
        return wholesale.updateStandingOrder(Actor.of(a), id, body, key);
    }

    @PostMapping("/standing-orders/run")
    Map<String, Object> run(
            Authentication a,
            @Valid @RequestBody WholesaleCommands.Run body,
            @RequestHeader("Idempotency-Key") String key) {
        return wholesale.run(Actor.of(a), body, key);
    }

    @GetMapping("/orders")
    List<Map<String, Object>> orders(
            Authentication a,
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String customerId) {
        LocalDate day = date == null || date.isBlank() ? null : LocalDate.parse(date);
        return query.orders(Actor.of(a), day, customerId);
    }

    @PostMapping("/orders")
    Map<String, Object> order(
            Authentication a,
            @Valid @RequestBody WholesaleCommands.Order body,
            @RequestHeader("Idempotency-Key") String key) {
        return wholesale.order(Actor.of(a), body, key);
    }

    @GetMapping("/orders/{id}")
    Map<String, Object> orderDetail(Authentication a, @PathVariable String id) {
        return query.order(Actor.of(a), id);
    }

    @PostMapping("/orders/{id}/override")
    Map<String, Object> override(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WholesaleCommands.Override body,
            @RequestHeader("Idempotency-Key") String key) {
        return wholesale.override(Actor.of(a), id, body, key);
    }

    @PostMapping("/orders/{id}/confirm")
    Map<String, Object> confirm(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String key) {
        return wholesale.confirm(Actor.of(a), id, key);
    }

    @PostMapping("/orders/{id}/deliver")
    Map<String, Object> deliver(
            Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String key) {
        return wholesale.deliver(Actor.of(a), id, key);
    }

    @PostMapping("/orders/{id}/invoice")
    Map<String, Object> invoice(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WholesaleCommands.Invoice body,
            @RequestHeader("Idempotency-Key") String key) {
        return wholesale.invoice(Actor.of(a), id, body, key);
    }

    @PostMapping("/orders/{id}/cancel")
    Map<String, Object> cancel(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody WholesaleCommands.Cancel body,
            @RequestHeader("Idempotency-Key") String key) {
        return wholesale.cancel(Actor.of(a), id, body, key);
    }
}
