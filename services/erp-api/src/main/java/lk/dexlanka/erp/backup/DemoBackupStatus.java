package lk.dexlanka.erp.backup;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

/**
 * The demo workspace's backup status (V35): sample values relative to today, marked {@code "demo": true}. Nothing is
 * backed up in the demo; the drill figures echo the real restore drill recorded in {@code docs/deployment/OPERATIONS.md}.
 */
final class DemoBackupStatus {
    static final String KEY_ID = "demo0000000000000000000000000000000000000000000000000000000000ab";
    static final LocalTime DAILY_AT = LocalTime.of(1, 30);

    private DemoBackupStatus() {}

    static ObjectNode build(Instant now, ZoneId zone) {
        ObjectNode status = BackupStatusFile.empty();
        status.put("demo", true);
        ObjectNode schedule = status.putObject("schedule");
        schedule.put("dailyAt", "01:30");
        schedule.put("taskName", "DexLanka ERP daily backup (demo)");
        ZonedDateTime today = now.atZone(zone).truncatedTo(ChronoUnit.DAYS).with(DAILY_AT);
        ZonedDateTime latest = today.toInstant().plus(10, ChronoUnit.MINUTES).isAfter(now) ? today.minusDays(1) : today;
        var history = status.putArray("history");
        for (int i = 0; i < 14; i++) {
            ZonedDateTime started = latest.minusDays(i);
            boolean failed = i == 9;
            ObjectNode run = BackupStatusFile.JSON.createObjectNode();
            run.put(
                    "at",
                    started.plusSeconds(failed ? 31 : 42 + i % 5).toInstant().toString());
            run.put("startedAt", started.toInstant().toString());
            run.put("result", failed ? "FAILED" : "SUCCESS");
            run.put("label", "daily");
            run.put("demo", true);
            if (failed) {
                run.put(
                        "message",
                        "Demo sample: the database service was stopped for maintenance; pg_dump could not connect.");
            } else {
                String name = "dexlanka-" + BackupFiles.STAMP.format(started.toInstant()) + "-daily.dlbk";
                run.put("file", "C:/ProgramData/DexLankaERP/backups/" + name);
                run.put("manifest", "C:/ProgramData/DexLankaERP/backups/" + name + BackupManifest.SUFFIX);
                run.put("sizeBytes", 3_870_000L - i * 21_000L);
                run.put("durationSeconds", 42 + i % 5);
                run.put("schemaVersion", "36");
                run.put("appVersion", "0.1.0");
                run.put("keyId", KEY_ID);
                run.put("verification", BackupFiles.CHECKSUM_AND_HEADER);
            }
            history.add(run);
        }
        status.set("lastBackup", history.get(0).deepCopy());
        status.set("lastSuccess", history.get(0).deepCopy());
        ObjectNode drill = BackupStatusFile.JSON.createObjectNode();
        ZonedDateTime drillAt = latest.minusDays(12).with(LocalTime.of(10, 15));
        drill.put("at", drillAt.toInstant().toString());
        drill.put("result", "PASSED");
        drill.put("backupFile", history.get(12).path("file").asText());
        drill.put("backupCreatedAt", history.get(12).path("startedAt").asText());
        drill.put("rpoSeconds", Duration.between(latest.minusDays(12), drillAt).toSeconds());
        drill.put("rtoSeconds", 15.2); // the RTO of the recorded drill (OPERATIONS.md)
        drill.put(
                "message",
                "Demo sample: restored into a new database, Flyway validated, row counts matched, API healthy.");
        drill.put("demo", true);
        status.set("lastDrill", drill.deepCopy());
        status.set("lastPassedDrill", drill);
        ObjectNode retention = status.putObject("retention");
        retention.put("keepDaily", 14);
        retention.put("keepWeekly", 8);
        retention.put("at", history.get(0).path("at").asText());
        retention.put("kept", 21);
        retention.put("deleted", 1);
        return status;
    }
}
