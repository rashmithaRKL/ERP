package lk.dexlanka.erp.backdating;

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

/**
 * {@code /api/backdating/**} (MB-27h, V102): the workspace's backdating window (ADMIN changes it) and the approval
 * requests (FINANCE, SALES and ADMIN ask; FINANCE and ADMIN other than the requester approve or reject).
 */
@RestController
@RequestMapping("/api/backdating")
class BackdatingController {
    private final BackdatingQuery query;
    private final BackdatingService service;

    BackdatingController(BackdatingQuery query, BackdatingService service) {
        this.query = query;
        this.service = service;
    }

    @GetMapping("/settings")
    Map<String, Object> settings(Authentication a) {
        return query.settings(Actor.of(a));
    }

    @PostMapping("/settings")
    Map<String, Object> updateSettings(
            Authentication a,
            @Valid @RequestBody BackdatingCommands.Settings c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.settings(Actor.of(a), c, k);
    }

    @GetMapping("/requests")
    Map<String, Object> requests(
            Authentication a,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean mine,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return query.requests(Actor.of(a), status, mine, limit, before);
    }

    @PostMapping("/requests")
    Map<String, Object> request(
            Authentication a,
            @Valid @RequestBody BackdatingCommands.Request c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.request(Actor.of(a), c, k);
    }

    @PostMapping("/requests/{id}/approve")
    Map<String, Object> approve(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return service.approve(Actor.of(a), id, k);
    }

    @PostMapping("/requests/{id}/reject")
    Map<String, Object> reject(
            Authentication a,
            @PathVariable String id,
            @Valid @RequestBody BackdatingCommands.Reject c,
            @RequestHeader("Idempotency-Key") String k) {
        return service.reject(Actor.of(a), id, c, k);
    }

    @PostMapping("/requests/{id}/cancel")
    Map<String, Object> cancel(Authentication a, @PathVariable String id, @RequestHeader("Idempotency-Key") String k) {
        return service.cancel(Actor.of(a), id, k);
    }
}
