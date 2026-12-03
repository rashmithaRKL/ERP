package lk.dexlanka.erp.sites;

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
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/site-access")
class SiteAccessController {
    private final SiteAccessService access;

    SiteAccessController(SiteAccessService access) {
        this.access = access;
    }

    @GetMapping
    Map<String, Object> metadata(Authentication auth) {
        return access.metadata(Actor.of(auth));
    }

    @GetMapping("/users/{id}")
    Map<String, Object> userAccess(Authentication auth, @PathVariable String id) {
        return access.userAccess(Actor.of(auth), id);
    }

    @PostMapping("/users/{id}")
    Map<String, Object> updateUserAccess(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody SiteAccessCommands.ScopeUpdate c,
            @RequestHeader("Idempotency-Key") String key) {
        return access.updateUserAccess(Actor.of(auth), id, c, key);
    }

    @PostMapping("/sites/{id}")
    Map<String, Object> updateSite(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody SiteAccessCommands.SiteUpdate c,
            @RequestHeader("Idempotency-Key") String key) {
        return access.updateSite(Actor.of(auth), id, c, key);
    }
}
