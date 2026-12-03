package lk.dexlanka.erp.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;

/** V35: {@code GET /api/admin/backups} and the {@code backups} state key (administrators only). */
class BackupEndpointTest extends IntegrationTestBase {
    static final Instant NOW = Instant.parse("2026-12-03T06:00:00Z");

    @Autowired
    BackupMonitor monitor;

    @TempDir
    Path dir;

    @AfterEach
    void reset() {
        monitor.statusFile(null);
        monitor.clock(Clock.systemUTC());
        monitor.zone(ZoneId.systemDefault());
    }

    void use(Path file) {
        monitor.statusFile(file);
        monitor.clock(Clock.fixed(NOW, ZoneOffset.UTC));
        monitor.zone(ZoneId.of("Asia/Colombo"));
    }

    Path statusWith(Instant lastSuccess, Instant lastDrill) throws Exception {
        Path file = dir.resolve("backup-status.json");
        BackupStatusFile.update(file, s -> {
            s.putObject("schedule").put("dailyAt", "01:30");
            ObjectNode run = BackupStatusFile.run("SUCCESS", "daily");
            run.put("at", lastSuccess.toString());
            run.put("file", "C:/ProgramData/DexLankaERP/backups/x.dlbk");
            run.put("sizeBytes", 1234);
            BackupStatusFile.recordBackup(s, run);
            ObjectNode drill = BackupStatusFile.JSON.createObjectNode();
            drill.put("at", lastDrill.toString());
            drill.put("result", "PASSED");
            drill.put("rpoSeconds", 600);
            drill.put("rtoSeconds", 80);
            BackupStatusFile.recordDrill(s, drill);
        });
        return file;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> health(Map<String, Object> body) {
        return (Map<String, Object>) body.get("health");
    }

    @Test
    void onlyAdministratorsReadTheBackupStatus() throws Exception {
        var tenant = createTenant();
        for (String role : List.of("PLANNER", "FINANCE", "VIEWER", "WAREHOUSE", "OPERATOR"))
            query(createUser(tenant.id(), role), "/api/admin/backups").andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/backups")).andExpect(status().isUnauthorized());
        query(createUser(tenant.id(), "ADMIN"), "/api/admin/backups").andExpect(status().isOk());
    }

    @Test
    void withoutAStatusFileNothingIsConfiguredAndBothRulesAreDue() throws Exception {
        use(dir.resolve("missing.json"));
        var admin = createUser(createTenant().id(), "ADMIN");
        var body = json(query(admin, "/api/admin/backups").andExpect(status().isOk()));
        assertThat(body).containsEntry("configured", false).containsEntry("demo", false);
        assertThat(health(body))
                .containsEntry("backup_overdue", true)
                .containsEntry("drill_overdue", true)
                .containsEntry("last_success_at", null);
        assertThat((List<?>) body.get("history")).isEmpty();
    }

    @Test
    void aRecentBackupAndDrillNeedNoAttention() throws Exception {
        use(statusWith(NOW.minus(Duration.ofHours(4)), NOW.minus(Duration.ofDays(20))));
        var admin = createUser(createTenant().id(), "ADMIN");
        var body = json(query(admin, "/api/admin/backups").andExpect(status().isOk()));
        assertThat(body).containsEntry("configured", true).containsEntry("readError", null);
        assertThat(body.get("statusFile").toString()).endsWith("backup-status.json");
        assertThat(health(body))
                .containsEntry("backup_overdue", false)
                .containsEntry("drill_overdue", false)
                .containsEntry("last_failed", false)
                .containsEntry("next_backup_at", "2026-12-03T20:00:00Z");
        assertThat((List<?>) body.get("history")).hasSize(1);
        assertThat(body.get("lastPassedDrill").toString()).contains("rtoSeconds");
    }

    @Test
    void anOldBackupAndAnOldDrillRaiseBothFlagsInTheStateKey() throws Exception {
        use(statusWith(NOW.minus(Duration.ofHours(49)), NOW.minus(Duration.ofDays(91))));
        var tenant = createTenant();
        var admin = createUser(tenant.id(), "ADMIN");
        var state = json(query(admin, "/api/state?days=14").andExpect(status().isOk()));
        @SuppressWarnings("unchecked")
        var backups = (Map<String, Object>) state.get("backups");
        assertThat(backups)
                .containsEntry("configured", true)
                .containsEntry("backup_overdue", true)
                .containsEntry("drill_overdue", true)
                .containsEntry("max_age_hours", 48)
                .containsEntry("drill_max_age_days", 90);
        // Other roles never receive the key.
        var planner = createUser(tenant.id(), "PLANNER");
        assertThat(json(query(planner, "/api/state?days=14")).containsKey("backups"))
                .isFalse();
        var finance = createUser(tenant.id(), "FINANCE");
        assertThat(json(query(finance, "/api/state?days=14")).containsKey("backups"))
                .isFalse();
    }

    @Test
    void aDamagedStatusFileIsReportedAndCountsAsNoBackup() throws Exception {
        Path file = dir.resolve("backup-status.json");
        Files.writeString(file, "{\"format\":\"dexlanka-backup-status-1\",\"lastSuccess\":");
        use(file);
        var admin = createUser(createTenant().id(), "ADMIN");
        var body = json(query(admin, "/api/admin/backups").andExpect(status().isOk()));
        assertThat(body).containsEntry("configured", true);
        assertThat(body.get("readError").toString()).startsWith("The backup status file could not be read");
        assertThat(health(body)).containsEntry("backup_overdue", true);
    }

    @Test
    void theStatusIsReReadWhenTheScriptsReplaceTheFile() throws Exception {
        Path file = statusWith(NOW.minus(Duration.ofHours(60)), NOW.minus(Duration.ofDays(1)));
        use(file);
        var admin = createUser(createTenant().id(), "ADMIN");
        assertThat(health(json(query(admin, "/api/admin/backups")))).containsEntry("backup_overdue", true);
        BackupStatusFile.update(file, s -> {
            ObjectNode run = BackupStatusFile.run("SUCCESS", "daily");
            run.put("at", NOW.minus(Duration.ofMinutes(5)).toString());
            run.put("sizeBytes", 99_999_999L); // a different size, as a real new record would have
            BackupStatusFile.recordBackup(s, run);
        });
        Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.from(NOW));
        assertThat(health(json(query(admin, "/api/admin/backups")))).containsEntry("backup_overdue", false);
    }
}
