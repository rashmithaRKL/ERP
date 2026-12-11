package lk.dexlanka.erp.admin;

import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** EP-1b: {@code GET /api/admin/security-events}, the workspace's sign-in history (ADMIN; {@link SecurityEventQuery}). */
@RestController
@RequestMapping("/api/admin")
class SecurityEventController {
    private final SecurityEventQuery events;

    SecurityEventController(SecurityEventQuery events) {
        this.events = events;
    }

    @GetMapping("/security-events")
    Map<String, Object> page(
            Authentication a,
            @RequestParam(required = false) String event,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) String before) {
        return events.page(Actor.of(a), event, q, from, to, limit, before);
    }
}
