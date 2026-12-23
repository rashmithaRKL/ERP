package lk.dexlanka.erp.pos;

import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/pos")
@ConditionalOnProperty(name = "app.pos.cod-operations", havingValue = "true")
class CodDeliveryController {
    private final CodDeliveryService commands;
    private final CodDeliveryQuery query;

    CodDeliveryController(CodDeliveryService commands, CodDeliveryQuery query) {
        this.commands = commands;
        this.query = query;
    }

    @GetMapping("/cod-couriers")
    Map<String, Object> couriers(Authentication a, @RequestParam(defaultValue = "") String after,
            @RequestParam(defaultValue = "30") int limit) {
        return query.couriers(Actor.of(a), after, limit);
    }

    @GetMapping("/deliveries/{id}")
    Map<String, Object> detail(Authentication a, @PathVariable String id) {
        return query.detail(Actor.of(a), id);
    }

    @GetMapping("/deliveries/outstanding")
    Map<String, Object> outstanding(Authentication a,
            @RequestParam(required = false) String registerId,
            @RequestParam(required = false) String courierId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to,
            @RequestParam(required = false) String after,
            @RequestParam(defaultValue = "30") int limit) {
        return query.outstanding(Actor.of(a), registerId, courierId, status, from, to, after, limit);
    }

    @PostMapping("/cod-couriers")
    Map<String, Object> courier(Authentication a, @Valid @RequestBody CodDeliveryService.Courier c,
            @RequestHeader("Idempotency-Key") String key) {
        return commands.courier(Actor.of(a), c, key);
    }

    @PostMapping("/deliveries")
    Map<String, Object> plan(Authentication a, @Valid @RequestBody CodDeliveryService.Plan c,
            @RequestHeader("Idempotency-Key") String key) {
        return commands.plan(Actor.of(a), c, key);
    }

    @PostMapping("/deliveries/{id}/dispatch")
    Map<String, Object> dispatch(Authentication a, @PathVariable String id, @Valid @RequestBody CodDeliveryService.Dispatch c,
            @RequestHeader("Idempotency-Key") String key) {
        return commands.dispatch(Actor.of(a), id, c, key);
    }

    @PostMapping("/deliveries/{id}/outcomes")
    Map<String, Object> outcome(Authentication a, @PathVariable String id, @Valid @RequestBody CodDeliveryService.Outcome c,
            @RequestHeader("Idempotency-Key") String key) {
        return commands.outcome(Actor.of(a), id, c, key);
    }

    @PostMapping("/deliveries/{id}/cancel")
    Map<String, Object> cancel(Authentication a, @PathVariable String id, @Valid @RequestBody CodDeliveryService.Cancel c,
            @RequestHeader("Idempotency-Key") String key) {
        return commands.cancel(Actor.of(a), id, c, key);
    }

    @PostMapping("/deliveries/{id}/returns")
    Map<String, Object> handback(Authentication a, @PathVariable String id, @Valid @RequestBody CodDeliveryService.Handback c,
            @RequestHeader("Idempotency-Key") String key) {
        return commands.handback(Actor.of(a), id, c, key);
    }
}
