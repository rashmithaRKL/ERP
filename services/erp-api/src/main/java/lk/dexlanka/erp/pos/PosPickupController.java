package lk.dexlanka.erp.pos;

import jakarta.validation.Valid;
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

@RestController
@RequestMapping("/api/pos/pickups")
class PosPickupController {
    private final PosPickupService pickups;

    PosPickupController(PosPickupService pickups) {
        this.pickups = pickups;
    }

    @GetMapping("/monitor")
    Map<String, Object> monitor(
            Authentication a,
            @RequestParam(defaultValue = "OPEN") String status,
            @RequestParam(defaultValue = "") String registerId,
            @RequestParam(defaultValue = "") String kind,
            @RequestParam(defaultValue = "") String q,
            @RequestParam(defaultValue = "") String after,
            @RequestParam(defaultValue = "30") int limit) {
        return pickups.monitor(Actor.of(a), status, registerId, kind, q, after, limit);
    }

    @GetMapping
    Map<String, Object> list(
            Authentication a,
            @RequestParam String registerId,
            @RequestParam(defaultValue = "true") boolean openOnly,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String kind) {
        return pickups.list(Actor.of(a), registerId, openOnly, q, kind);
    }

    @GetMapping("/{id}")
    Map<String, Object> load(Authentication a, @PathVariable String id, @RequestParam String registerId) {
        return pickups.load(Actor.of(a), registerId, id);
    }

    @PostMapping
    Map<String, Object> create(
            Authentication a,
            @Valid @RequestBody PosCommands.BookPickup c,
            @RequestHeader("Idempotency-Key") String key) {
        return pickups.create(Actor.of(a), c, key);
    }

    @PostMapping("/{id}/cancel")
    Map<String, Object> cancel(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosCommands.CancelPickup c,
            @RequestHeader("Idempotency-Key") String key) {
        return pickups.cancel(Actor.of(a), id, c, key);
    }
}
