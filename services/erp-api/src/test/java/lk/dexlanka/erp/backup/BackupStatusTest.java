package lk.dexlanka.erp.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** V35: the backup status record and the attention rules evaluated from it. */
class BackupStatusTest {
    static final Duration HOURS_48 = Duration.ofHours(48);
    static final Duration DAYS_90 = Duration.ofDays(90);
    static final ZoneId COLOMBO = ZoneId.of("Asia/Colombo");
    static final Instant NOW = Instant.parse("2026-12-03T06:00:00Z"); // 11:30 in Colombo

    @TempDir
    Path dir;

    static ObjectNode run(String result, Instant at) {
        ObjectNode run = BackupStatusFile.run(result, "daily");
        run.put("at", at.toString());
        return run;
    }

    static ObjectNode drill(String result, Instant at) {
        ObjectNode d = BackupStatusFile.JSON.createObjectNode();
        d.put("at", at.toString());
        d.put("result", result);
        d.put("rpoSeconds", 3600);
        d.put("rtoSeconds", 75);
        return d;
    }

    static BackupHealth health(ObjectNode status) {
        return BackupHealth.evaluate(status, true, NOW, HOURS_48, DAYS_90, COLOMBO);
    }

    @Test
    void recordsRunsKeepsTheLastSuccessAndCapsTheHistory() throws IOException {
        Path file = dir.resolve("status").resolve("backup-status.json");
        for (int i = 0; i < 70; i++) {
            Instant at = NOW.minus(Duration.ofDays(70 - i));
            BackupStatusFile.update(file, s -> BackupStatusFile.recordBackup(s, run("SUCCESS", at)));
        }
        BackupStatusFile.update(file, s -> {
            ObjectNode failed = run("FAILED", NOW);
            failed.put("message", "pg_dump: error:\nconnection refused\r\n" + "x".repeat(900));
            BackupStatusFile.recordBackup(s, failed);
        });
        var status = BackupStatusFile.read(file);
        assertThat(status.path("format").asText()).isEqualTo(BackupStatusFile.FORMAT);
        assertThat(status.path("history").size()).isEqualTo(60);
        assertThat(status.path("history").get(0).path("result").asText()).isEqualTo("FAILED");
        assertThat(status.path("lastBackup").path("result").asText()).isEqualTo("FAILED");
        assertThat(status.path("lastSuccess").path("at").asText())
                .isEqualTo(NOW.minus(Duration.ofDays(1)).toString());
        String message = status.path("lastBackup").path("message").asText();
        assertThat(message)
                .startsWith("pg_dump: error: connection refused")
                .doesNotContain("\n")
                .hasSize(500);
        // No temporary or partial files are left behind; only the status and its lock file.
        try (var files = Files.list(file.getParent())) {
            assertThat(files.map(p -> p.getFileName().toString()))
                    .containsExactlyInAnyOrder("backup-status.json", "backup-status.json.lock");
        }
    }

    @Test
    void recordsDrillsAndKeepsTheLastPassedOne() throws IOException {
        Path file = dir.resolve("backup-status.json");
        BackupStatusFile.update(
                file, s -> BackupStatusFile.recordDrill(s, drill("PASSED", NOW.minus(Duration.ofDays(5)))));
        BackupStatusFile.update(file, s -> BackupStatusFile.recordDrill(s, drill("FAILED", NOW)));
        var status = BackupStatusFile.read(file);
        assertThat(status.path("lastDrill").path("result").asText()).isEqualTo("FAILED");
        assertThat(status.path("lastPassedDrill").path("at").asText())
                .isEqualTo(NOW.minus(Duration.ofDays(5)).toString());
        var h = health(status);
        assertThat(h.lastDrillResult()).isEqualTo("FAILED");
        assertThat(h.drillOverdue()).isFalse(); // the passed drill five days ago still counts
    }

    @Test
    void aForeignOrDamagedStatusFileIsRejected() throws IOException {
        Path file = dir.resolve("backup-status.json");
        Files.writeString(file, "{\"format\":\"something-else\"}");
        assertThatThrownBy(() -> BackupStatusFile.read(file)).hasMessageContaining("Not a DexLanka backup status file");
        Files.writeString(file, "{not json");
        assertThatThrownBy(() -> BackupStatusFile.read(file)).isInstanceOf(IOException.class);
    }

    @Test
    void noStatusOrNoSuccessfulBackupIsOverdue() {
        var never = health(BackupStatusFile.empty());
        assertThat(never.backupOverdue()).isTrue();
        assertThat(never.drillOverdue()).isTrue();
        assertThat(never.lastFailed()).isFalse();
        assertThat(BackupHealth.evaluate(BackupStatusFile.empty(), false, NOW, HOURS_48, DAYS_90, COLOMBO)
                        .toMap(HOURS_48, DAYS_90, false))
                .containsEntry("configured", false)
                .containsEntry("backup_overdue", true)
                .containsEntry("max_age_hours", 48L)
                .containsEntry("drill_max_age_days", 90L);
    }

    @Test
    void theBackupRuleTurnsOnAfterFortyEightHours() {
        ObjectNode s = BackupStatusFile.empty();
        BackupStatusFile.recordBackup(s, run("SUCCESS", NOW.minus(HOURS_48)));
        assertThat(health(s).backupOverdue()).isFalse(); // exactly 48 hours: still fine
        ObjectNode older = BackupStatusFile.empty();
        BackupStatusFile.recordBackup(older, run("SUCCESS", NOW.minus(HOURS_48).minusSeconds(1)));
        assertThat(health(older).backupOverdue()).isTrue();
    }

    @Test
    void aFailedLatestAttemptIsFlaggedEvenWhileTheLastSuccessIsRecent() {
        ObjectNode s = BackupStatusFile.empty();
        BackupStatusFile.recordBackup(s, run("SUCCESS", NOW.minus(Duration.ofHours(30))));
        ObjectNode failed = run("FAILED", NOW.minus(Duration.ofHours(6)));
        failed.put("message", "disk full");
        BackupStatusFile.recordBackup(s, failed);
        var h = health(s);
        assertThat(h.backupOverdue()).isFalse();
        assertThat(h.lastFailed()).isTrue();
        assertThat(h.lastMessage()).isEqualTo("disk full");
        assertThat(h.lastSuccessAt()).isEqualTo(NOW.minus(Duration.ofHours(30)));
    }

    @Test
    void theDrillRuleTurnsOnAfterNinetyDaysOrWithoutAPassedDrill() {
        ObjectNode s = BackupStatusFile.empty();
        BackupStatusFile.recordDrill(s, drill("PASSED", NOW.minus(DAYS_90)));
        assertThat(health(s).drillOverdue()).isFalse();
        BackupStatusFile.recordDrill(s, drill("PASSED", NOW.minus(DAYS_90).minusSeconds(60)));
        assertThat(health(s).drillOverdue()).isTrue();
        ObjectNode onlyFailed = BackupStatusFile.empty();
        BackupStatusFile.recordDrill(onlyFailed, drill("FAILED", NOW));
        assertThat(health(onlyFailed).drillOverdue()).isTrue();
    }

    @Test
    void unparseableTimesCountAsMissing() {
        ObjectNode s = BackupStatusFile.empty();
        s.putObject("lastSuccess").put("at", "yesterday");
        assertThat(health(s).backupOverdue()).isTrue();
        assertThat(health(s).lastSuccessAt()).isNull();
    }

    @Test
    void theNextBackupFollowsTheDailyScheduleInTheServerZone() {
        // 11:30 Colombo now: today's 01:30 has passed, so the next run is tomorrow 01:30 Colombo (20:00 UTC today).
        assertThat(BackupHealth.nextRun("01:30", NOW, COLOMBO)).isEqualTo(Instant.parse("2026-12-03T20:00:00Z"));
        assertThat(BackupHealth.nextRun("23:00", NOW, COLOMBO)).isEqualTo(Instant.parse("2026-12-03T17:30:00Z"));
        assertThat(BackupHealth.nextRun("25:99", NOW, COLOMBO)).isNull();
        assertThat(BackupHealth.nextRun(null, NOW, COLOMBO)).isNull();
    }

    @Test
    void theDemoStatusIsLabelledHealthyAndHasAFailedSampleInItsHistory() {
        var demo = DemoBackupStatus.build(NOW, COLOMBO);
        assertThat(demo.path("demo").asBoolean()).isTrue();
        var h = health(demo);
        assertThat(h.backupOverdue()).isFalse();
        assertThat(h.drillOverdue()).isFalse();
        assertThat(h.lastFailed()).isFalse();
        assertThat(demo.path("history").size()).isEqualTo(14);
        assertThat(demo.path("history").toString()).contains("\"FAILED\"").contains("Demo sample");
        assertThat(demo.path("lastSuccess").path("startedAt").asText()).isEqualTo("2026-12-02T20:00:00Z");
    }
}
