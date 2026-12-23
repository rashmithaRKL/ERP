package lk.dexlanka.erp.operator;

import java.util.Map;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.WorkspaceTheme;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** V110 (MB-3a): the platform operator's way back to the default theme for a workspace. */
@RestController
class OperatorThemeController {
    private final WorkspaceTheme theme;

    OperatorThemeController(WorkspaceTheme theme) {
        this.theme = theme;
    }

    @PostMapping("/api/operator/workspaces/{id}/theme/reset")
    Map<String, Object> reset(
            Authentication auth, @PathVariable String id, @RequestHeader("Idempotency-Key") String key) {
        return theme.reset(Operator.of(auth), id, key);
    }
}
