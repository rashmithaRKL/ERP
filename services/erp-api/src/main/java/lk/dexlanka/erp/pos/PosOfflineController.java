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

/** V123 (Phase A) offline till: the pack and receipt blocks a till keeps, the import of its sales, the sync review. */
@RestController
@RequestMapping("/api/pos/offline")
class PosOfflineController {
    private final PosOfflineService offline;

    PosOfflineController(PosOfflineService offline) {
        this.offline = offline;
    }

    @GetMapping("/pack")
    Map<String, Object> pack(Authentication a, @RequestParam String registerId, @RequestParam String deviceId) {
        return offline.pack(Actor.of(a), registerId, deviceId);
    }

    @PostMapping("/blocks")
    Map<String, Object> reserve(
            Authentication a,
            @Valid @RequestBody PosOfflineCommands.Block c,
            @RequestHeader("Idempotency-Key") String k) {
        return offline.reserve(Actor.of(a), c, k);
    }

    @PostMapping("/status")
    Map<String, Object> status(
            Authentication a,
            @Valid @RequestBody PosOfflineCommands.Status c,
            @RequestHeader("Idempotency-Key") String k) {
        return offline.status(Actor.of(a), c, k);
    }

    @PostMapping("/sales")
    Map<String, Object> receive(
            Authentication a,
            @Valid @RequestBody PosOfflineCommands.Sale c,
            @RequestHeader("Idempotency-Key") String k) {
        return offline.receive(Actor.of(a), c, k);
    }

    @GetMapping("/sales")
    Map<String, Object> review(
            Authentication a,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String registerId,
            @RequestParam(defaultValue = "100") int limit) {
        return offline.review(Actor.of(a), status, registerId, limit);
    }

    @PostMapping("/sales/{id}/post")
    Map<String, Object> post(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosOfflineCommands.Post c,
            @RequestHeader("Idempotency-Key") String k) {
        return offline.post(Actor.of(a), id, c, k);
    }

    @PostMapping("/sales/{id}/resolve")
    Map<String, Object> resolve(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody PosOfflineCommands.Resolve c,
            @RequestHeader("Idempotency-Key") String k) {
        return offline.resolve(Actor.of(a), id, c, k);
    }
}
