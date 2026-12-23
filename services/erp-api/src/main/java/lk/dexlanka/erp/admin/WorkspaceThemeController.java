package lk.dexlanka.erp.admin;

import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.WorkspaceTheme;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** V110 (MB-3a): the workspace's theme tokens; every member receives the stored tokens through /api/auth/me. */
@RestController
class WorkspaceThemeController {
    private final WorkspaceTheme theme;

    WorkspaceThemeController(WorkspaceTheme theme) {
        this.theme = theme;
    }

    @GetMapping("/api/admin/workspace-theme")
    Map<String, Object> read(Authentication auth) {
        return theme.read(Actor.of(auth));
    }

    @PostMapping("/api/admin/workspace-theme")
    Map<String, Object> save(
            Authentication auth,
            @RequestBody WorkspaceTheme.Update update,
            @RequestHeader("Idempotency-Key") String key) {
        return theme.save(Actor.of(auth), update, key);
    }
}
