package lk.dexlanka.erp.backup;

import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * V35 backup status for administrators: {@code GET /api/admin/backups}. Backups, restores and drills run outside the API
 * (Windows scripts, see {@code deploy/windows}); there is deliberately no endpoint that starts a restore.
 */
@RestController
@RequestMapping("/api/admin")
class BackupController {
    private final BackupMonitor monitor;

    BackupController(BackupMonitor monitor) {
        this.monitor = monitor;
    }

    @GetMapping("/backups")
    Map<String, Object> backups(Authentication a) {
        return monitor.overview(Actor.of(a));
    }
}
