package lk.dexlanka.erp.backup;

import static lk.dexlanka.erp.backup.ServerToolTest.run;
import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BackupCheckTest {
    @TempDir
    Path directory;

    private Path statusFile() {
        return directory.resolve("backup-status.json");
    }

    private void write(ObjectNode status) throws Exception {
        Files.writeString(statusFile(), BackupStatusFile.JSON.writeValueAsString(status));
    }

    private static ObjectNode runAt(Instant at, String result) {
        return BackupStatusFile.run(result, "daily")
                .put("at", at.toString())
                .put("file", "sensitive-archive-path")
                .put("message", "sensitive-message");
    }

    @Test
    void healthyStatusHonorsTheRecordedDatesAndDoesNotWrite() throws Exception {
        Instant now = Instant.now();
        Instant succeeded = now.minus(Duration.ofHours(12));
        Instant passed = now.minus(Duration.ofDays(20));
        ObjectNode status = BackupStatusFile.empty();
        BackupStatusFile.recordBackup(status, runAt(succeeded, "SUCCESS"));
        BackupStatusFile.recordDrill(status, runAt(passed, "PASSED"));
        write(status);
        String before = Files.readString(statusFile());

        var result = run("check-backups", "--status-file", statusFile().toString());
        assertThat(result.code()).isZero();
        assertThat(result.log()).isEmpty();
        assertThat(result.json().path("ok").asBoolean()).isTrue();
        assertThat(result.json().path("check").asText()).isEqualTo("backups");
        assertThat(result.json().path("maxAgeHours").asInt()).isEqualTo(48);
        assertThat(result.json().path("drillMaxAgeDays").asInt()).isEqualTo(90);
        assertThat(result.json().path("lastSuccessAt").asText()).isEqualTo(succeeded.toString());
        assertThat(result.json().path("lastPassedDrillAt").asText()).isEqualTo(passed.toString());
        assertThat(result.json().path("reasons").isEmpty()).isTrue();
        assertThat(Instant.parse(result.json().path("checkedAt").asText())).isAfterOrEqualTo(now);
        assertThat(result.json().toString()).doesNotContain("sensitive", directory.toString());
        assertThat(Files.readString(statusFile())).isEqualTo(before);
        assertThat(directory.resolve("backup-status.json.lock")).doesNotExist();
    }

    @Test
    void failedAttemptsAndStaleSuccessesAreReportedIndependently() throws Exception {
        Instant now = Instant.now();
        ObjectNode status = BackupStatusFile.empty();
        BackupStatusFile.recordBackup(status, runAt(now.minus(Duration.ofHours(30)), "SUCCESS"));
        BackupStatusFile.recordDrill(status, runAt(now.minus(Duration.ofDays(45)), "PASSED"));
        BackupStatusFile.recordBackup(status, runAt(now.minus(Duration.ofHours(1)), "FAILED"));
        BackupStatusFile.recordDrill(status, runAt(now.minus(Duration.ofHours(2)), "FAILED"));
        write(status);

        var defaults = run("check-backups", "--status-file", statusFile().toString());
        assertThat(defaults.code()).isEqualTo(1);
        assertThat(defaults.json().path("ok").asBoolean()).isFalse();
        assertThat(defaults.json().path("reasons"))
                .extracting(JsonNode::asText)
                .containsExactly("BACKUP_FAILED", "DRILL_FAILED");
        assertThat(defaults.json().toString()).doesNotContain("sensitive", directory.toString());
        assertThat(defaults.log()).isEmpty();

        var strict = run(
                "check-backups",
                "--status-file",
                statusFile().toString(),
                "--max-age-hours",
                "24",
                "--drill-max-age-days",
                "30");
        assertThat(strict.code()).isEqualTo(1);
        assertThat(strict.json().path("reasons"))
                .extracting(JsonNode::asText)
                .containsExactly("BACKUP_OVERDUE", "BACKUP_FAILED", "DRILL_OVERDUE", "DRILL_FAILED");
    }

    @Test
    void missingEmptyAndMalformedStatusNeverAppearHealthy() throws Exception {
        var missing = run("check-backups", "--status-file", statusFile().toString());
        assertThat(missing.code()).isEqualTo(1);
        assertThat(missing.json().path("reasons")).extracting(JsonNode::asText).containsExactly("STATUS_MISSING");
        assertThat(statusFile()).doesNotExist();

        write(BackupStatusFile.empty());
        var empty = run("check-backups", "--status-file", statusFile().toString());
        assertThat(empty.code()).isEqualTo(1);
        assertThat(empty.json().path("reasons"))
                .extracting(JsonNode::asText)
                .containsExactly("BACKUP_OVERDUE", "DRILL_OVERDUE");

        ObjectNode incomplete = BackupStatusFile.empty();
        incomplete.set("lastSuccess", runAt(Instant.now().minus(Duration.ofMinutes(1)), "SUCCESS"));
        write(incomplete);
        var missingAttempt = run("check-backups", "--status-file", statusFile().toString());
        assertThat(missingAttempt.code()).isEqualTo(1);
        assertThat(missingAttempt.json().path("reasons"))
                .extracting(JsonNode::asText)
                .containsExactly("STATUS_INVALID");

        ObjectNode future = BackupStatusFile.empty();
        BackupStatusFile.recordBackup(future, runAt(Instant.now().plus(Duration.ofHours(1)), "SUCCESS"));
        write(future);
        var invalid = run("check-backups", "--status-file", statusFile().toString());
        assertThat(invalid.code()).isEqualTo(1);
        assertThat(invalid.json().path("reasons")).extracting(JsonNode::asText).containsExactly("STATUS_INVALID");
    }

    @Test
    void unusableSnapshotsDoNotLeakPathsOrParserText() throws Exception {
        String prefix = BackupStatusFile.empty().toString();
        for (String contents : new String[] {"{sensitive-message", prefix + "{}", prefix + " ".repeat(1 << 20)}) {
            Files.writeString(statusFile(), contents);
            var unreadable = run("check-backups", "--status-file", statusFile().toString());
            assertThat(unreadable.code()).isEqualTo(1);
            assertThat(unreadable.json().path("reasons"))
                    .extracting(JsonNode::asText)
                    .containsExactly("STATUS_UNREADABLE");
            assertThat(unreadable.json().toString()).doesNotContain("sensitive", directory.toString());
            assertThat(unreadable.log()).isEmpty();
        }
        var nonFile = run("check-backups", "--status-file", directory.toString());
        assertThat(nonFile.code()).isEqualTo(1);
        assertThat(nonFile.json().path("reasons")).extracting(JsonNode::asText).containsExactly("STATUS_UNREADABLE");
    }

    @Test
    void configurationErrorsExitTwo() throws Exception {
        assertThat(run("check-backups").code()).isEqualTo(2);
        var invalid = run("check-backups", "--status-file", statusFile().toString(), "--max-age-hours", "0");
        assertThat(invalid.code()).isEqualTo(2);
        assertThat(invalid.json().path("error").asText()).contains("--max-age-hours must be a positive integer");
        assertThat(run("check-backups", "--status-file", statusFile().toString(), "--drill-max-age-days", "alpha")
                        .code())
                .isEqualTo(2);
        assertThat(run("check-backups", "--status-file", statusFile().toString(), "--dry-run")
                        .code())
                .isEqualTo(2);
    }
}
