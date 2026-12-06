package lk.dexlanka.erp.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Set;

/** Read-only CLI check of a site's recorded backup and restore-drill health. */
final class BackupCheck {
    private BackupCheck() {}

    static ObjectNode check(Path file, Duration maxAge, Duration drillMaxAge) {
        ObjectNode result = ServerTool.JSON.createObjectNode();
        result.put("check", "backups");
        result.put("maxAgeHours", maxAge.toHours());
        result.put("drillMaxAgeDays", drillMaxAge.toDays());
        ArrayNode reasons = result.putArray("reasons");
        try {
            ObjectNode status = BackupStatusFile.readSnapshot(file);
            Instant now = Instant.now();
            if (validRuns(status, now)) {
                var health = BackupHealth.evaluate(status, true, now, maxAge, drillMaxAge, ZoneId.systemDefault());
                timestamp(result, "lastSuccessAt", health.lastSuccessAt());
                timestamp(result, "lastAttemptAt", health.lastAttemptAt());
                timestamp(result, "lastPassedDrillAt", health.lastPassedDrillAt());
                timestamp(result, "lastDrillAt", health.lastDrillAt());
                if (health.backupOverdue()) reasons.add("BACKUP_OVERDUE");
                if (health.lastFailed()) reasons.add("BACKUP_FAILED");
                if (health.drillOverdue()) reasons.add("DRILL_OVERDUE");
                if ("FAILED".equals(health.lastDrillResult())) reasons.add("DRILL_FAILED");
            } else {
                reasons.add("STATUS_INVALID");
            }
        } catch (NoSuchFileException e) {
            reasons.add("STATUS_MISSING");
        } catch (IOException | SecurityException e) {
            // Paths, parser messages and recorded details can contain installation information.
            reasons.add("STATUS_UNREADABLE");
        }
        result.put("checkedAt", Instant.now().toString());
        result.put("ok", reasons.isEmpty());
        return result;
    }

    private static boolean validRuns(JsonNode status, Instant now) {
        if ((status.hasNonNull("lastSuccess") && !status.hasNonNull("lastBackup"))
                || (status.hasNonNull("lastPassedDrill") && !status.hasNonNull("lastDrill"))) return false;
        return validRun(status.path("lastSuccess"), now, Set.of("SUCCESS"))
                && validRun(status.path("lastBackup"), now, Set.of("SUCCESS", "FAILED"))
                && validRun(status.path("lastPassedDrill"), now, Set.of("PASSED"))
                && validRun(status.path("lastDrill"), now, Set.of("PASSED", "FAILED"));
    }

    private static boolean validRun(JsonNode run, Instant now, Set<String> results) {
        if (run.isMissingNode() || run.isNull()) return true;
        Instant at = BackupHealth.instant(run.path("at"));
        return at != null
                && !at.isAfter(now)
                && results.contains(run.path("result").asText());
    }

    private static void timestamp(ObjectNode result, String field, Instant at) {
        result.put(field, at == null ? null : at.toString());
    }
}
