package lk.dexlanka.erp.backup;

import java.util.List;
import lk.dexlanka.erp.reporting.StateContributor;
import lk.dexlanka.erp.reporting.StateSection;
import org.springframework.stereotype.Component;

/** {@code /api/state} key {@code backups} (V35, order 2800, ADMIN only): backup and restore-drill attention flags. */
@Component
class BackupStateSections implements StateContributor {
    private final BackupMonitor monitor;

    BackupStateSections(BackupMonitor monitor) {
        this.monitor = monitor;
    }

    @Override
    public List<StateSection> sections() {
        return List.of(StateSection.of("backups", 2800, r -> monitor.summary()).visibleToRoles("ADMIN"));
    }
}
