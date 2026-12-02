package lk.dexlanka.erp.backup;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * V35: the server tool's command line (the parts that need no database; backup, restore, migrate and the checks were
 * exercised against a real PostgreSQL 17 cluster in the recorded restore drill).
 */
class ServerToolTest {
    @TempDir
    Path dir;

    record Run(int code, JsonNode json, String log) {}

    static Run run(String... args) throws Exception {
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        int code = ServerTool.run(
                args,
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Run(
                code,
                ServerTool.JSON.readTree(out.toString(StandardCharsets.UTF_8)),
                err.toString(StandardCharsets.UTF_8));
    }

    Path config() throws Exception {
        String root = dir.toString().replace('\\', '/');
        Path file = dir.resolve("dexlanka.json");
        Files.writeString(file, """
                {"dexlanka": {
                  "backup": {"dir": "%1$s/backups", "publicKeyFile": "%1$s/keys/backup-public.pem",
                             "statusFile": "%1$s/status/backup-status.json", "logFile": "%1$s/logs/backup.log",
                             "keepDaily": 2, "keepWeekly": 0}
                }}""".formatted(root));
        return file;
    }

    @Test
    void usageErrorsExitWithTwoAndExplain() throws Exception {
        assertThat(run().code()).isEqualTo(2);
        var unknown = run("explode");
        assertThat(unknown.code()).isEqualTo(2);
        assertThat(unknown.json().path("error").asText()).contains("Unknown command explode");
        assertThat(run("keygen", "--public-out").json().path("error").asText()).contains("needs a value");
        assertThat(run("verify", "stray").json().path("error").asText()).contains("Unexpected argument");
        assertThat(run("verify").json().path("error").asText()).contains("--file is required");
        assertThat(run("version").json().path("ok").asBoolean()).isTrue();
    }

    @Test
    void keygenWritesBothFilesOnceAndTheKeyIdsAgree() throws Exception {
        Path pass = dir.resolve("pass.txt");
        Files.writeString(pass, "a long enough drill passphrase\n");
        var r = run(
                "keygen",
                "--public-out",
                dir.resolve("k.pem").toString(),
                "--private-out",
                dir.resolve("k.json").toString(),
                "--passphrase-file",
                pass.toString(),
                "--bits",
                "3072");
        assertThat(r.code()).as(r.json().toString()).isZero();
        String keyId = r.json().path("keyId").asText();
        assertThat(keyId).hasSize(64);
        assertThat(run("key-id", "--public-key", dir.resolve("k.pem").toString())
                        .json()
                        .path("keyId")
                        .asText())
                .isEqualTo(keyId);
        assertThat(run(
                                "key-id",
                                "--private-key",
                                dir.resolve("k.json").toString(),
                                "--passphrase-file",
                                pass.toString())
                        .json()
                        .path("keyId")
                        .asText())
                .isEqualTo(keyId);
        // Never overwrites an existing key.
        var again = run(
                "keygen",
                "--public-out",
                dir.resolve("k.pem").toString(),
                "--private-out",
                dir.resolve("k2.json").toString(),
                "--passphrase-file",
                pass.toString());
        assertThat(again.code()).isEqualTo(1);
        assertThat(again.json().path("error").asText()).contains("Refusing to overwrite");
        // A short passphrase is refused before any key is generated.
        Files.writeString(pass, "short");
        assertThat(run(
                                "keygen",
                                "--public-out",
                                dir.resolve("x.pem").toString(),
                                "--private-out",
                                dir.resolve("x.json").toString(),
                                "--passphrase-file",
                                pass.toString())
                        .json()
                        .path("error")
                        .asText())
                .contains("at least 16");
        assertThat(dir.resolve("x.pem")).doesNotExist();
    }

    @Test
    void verifyRetentionAndStatusWorkFromTheCommandLine() throws Exception {
        Path config = config();
        var pair = BackupKeys.generate(3072);
        Path backups = dir.resolve("backups");
        Files.createDirectories(dir.resolve("keys"));
        Files.writeString(dir.resolve("keys/backup-public.pem"), BackupKeys.publicPem(pair.getPublic()));
        // Three nightly backups on three days, written and verified as the backup command does.
        Path newest = null;
        for (int day = 1; day <= 3; day++) {
            var source = new BackupFiles.Source(
                    Instant.parse("2026-11-0" + day + "T20:00:00Z"),
                    "daily",
                    "0.1.0",
                    "36",
                    "dexlanka",
                    "17.5",
                    Map.of("tenants", 1L));
            var pending = BackupFiles.write(
                    backups, source, pair.getPublic(), new ByteArrayInputStream(new byte[2048]), 1024);
            var m = pending.commit(Instant.now());
            var v = BackupFiles.verify(pending.target(), m, pair.getPublic(), null, null);
            m.withVerification(v).write(BackupManifest.manifestOf(pending.target()));
            newest = pending.target();
        }
        var verify = run(
                "verify",
                "--file",
                newest.toString(),
                "--public-key",
                dir.resolve("keys/backup-public.pem").toString());
        assertThat(verify.code()).as(verify.json().toString()).isZero();
        assertThat(verify.json().path("verification").path("level").asText())
                .isEqualTo(BackupFiles.CHECKSUM_AND_HEADER);

        var dry = run("retention", "--config", config.toString(), "--dry-run");
        assertThat(dry.json().path("deleted").size()).isEqualTo(1);
        try (var files = Files.list(backups)) {
            assertThat(files.count()).isEqualTo(6); // nothing deleted in a dry run
        }
        var real = run("retention", "--config", config.toString());
        assertThat(real.json().path("kept").size()).isEqualTo(2);
        assertThat(backups.resolve("dexlanka-20261101T200000Z-daily.dlbk")).doesNotExist();
        assertThat(BackupManifest.manifestOf(backups.resolve("dexlanka-20261101T200000Z-daily.dlbk")))
                .doesNotExist();
        assertThat(Files.readString(dir.resolve("logs/backup.log"))).contains("Retention removed");

        var schedule = run("status", "--config", config.toString(), "--action", "schedule", "--daily-at", "02:15");
        assertThat(schedule.json()
                        .path("status")
                        .path("schedule")
                        .path("dailyAt")
                        .asText())
                .isEqualTo("02:15");
        Path report = dir.resolve("drill-report.json");
        Files.writeString(report, """
                {"at":"2026-12-03T05:00:00Z","result":"PASSED","rpoSeconds":28,"rtoSeconds":15.2,"steps":[]}""");
        var drill =
                run("status", "--config", config.toString(), "--action", "record-drill", "--report", report.toString());
        assertThat(drill.json()
                        .path("status")
                        .path("lastPassedDrill")
                        .path("rtoSeconds")
                        .asDouble())
                .isEqualTo(15.2);
        Files.writeString(report, "{\"result\":\"MAYBE\"}");
        assertThat(run(
                                "status",
                                "--config",
                                config.toString(),
                                "--action",
                                "record-drill",
                                "--report",
                                report.toString())
                        .code())
                .isEqualTo(1);
        var shown = run("status", "--config", config.toString());
        assertThat(shown.json().path("status").path("retention").path("deleted").asInt())
                .isEqualTo(1);
    }
}
