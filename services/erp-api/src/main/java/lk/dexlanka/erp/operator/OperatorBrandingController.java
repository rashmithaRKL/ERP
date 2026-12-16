package lk.dexlanka.erp.operator;

import jakarta.validation.Valid;
import java.util.Map;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.WorkspaceBranding;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/operator/workspaces/{id}/branding")
class OperatorBrandingController {
    private final WorkspaceBranding branding;

    OperatorBrandingController(WorkspaceBranding branding) {
        this.branding = branding;
    }

    @GetMapping
    WorkspaceBranding.Appearance read(Authentication auth, @PathVariable String id) {
        Operator.of(auth);
        return branding.read(id);
    }

    @PostMapping
    Map<String, Object> save(
            Authentication auth,
            @PathVariable String id,
            @Valid @RequestBody WorkspaceBranding.Appearance appearance,
            @RequestHeader("Idempotency-Key") String key) {
        return branding.save(Operator.of(auth), id, appearance, key);
    }
}
