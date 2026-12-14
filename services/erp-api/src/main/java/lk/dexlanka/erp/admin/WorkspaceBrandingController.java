package lk.dexlanka.erp.admin;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.WorkspaceBranding;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class WorkspaceBrandingController {
    private final WorkspaceBranding branding;

    WorkspaceBrandingController(WorkspaceBranding branding) {
        this.branding = branding;
    }

    @PostMapping("/api/admin/workspace-branding")
    Map<String, Object> save(
            Authentication auth,
            @Valid @RequestBody WorkspaceBranding.Appearance appearance,
            @RequestHeader("Idempotency-Key") String key) {
        return branding.save(Actor.of(auth), appearance, key);
    }
}
