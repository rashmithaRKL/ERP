package lk.dexlanka.erp.backup;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The attention rules for backups (V35), evaluated from a status record:
 *
 * <ul>
 *   <li>{@code backupOverdue}: no successful backup within {@code maxAge} (48 hours by default), including "never" and
 *       "no status file";
 *   <li>{@code drillOverdue}: no passed restore drill within {@code drillMaxAge} (90 days by default);
 *   <li>{@code lastFailed}: the most recent backup attempt failed (even if an older one is still recent enough).
 * </ul>
 */
public record BackupHealth(
        boolean configured,
        Instant lastSuccessAt,
        Instant lastAttemptAt,
        String lastResult,
        String lastMessage,
        Instant lastDrillAt,
        String lastDrillResult,
        Instant lastPassedDrillAt,
        Instant nextBackupAt,
        boolean backupOverdue,
        boolean drillOverdue,
        boolean lastFailed) {

    static final int DEFAULT_MAX_AGE_HOURS = 48;
    static final int DEFAULT_DRILL_MAX_AGE_DAYS = 90;

    public static BackupHealth evaluate(
            JsonNode status, boolean configured, Instant now, Duration maxAge, Duration drillMaxAge, ZoneId zone) {
        Instant lastSuccess = instant(status.path("lastSuccess").path("at"));
        Instant lastAttempt = instant(status.path("lastBackup").path("at"));
        String lastResult = text(status.path("lastBackup").path("result"));
        Instant lastDrill = instant(status.path("lastDrill").path("at"));
        Instant lastPassedDrill = instant(status.path("lastPassedDrill").path("at"));
        boolean backupOverdue =
                lastSuccess == null || Duration.between(lastSuccess, now).compareTo(maxAge) > 0;
        boolean drillOverdue = lastPassedDrill == null
                || Duration.between(lastPassedDrill, now).compareTo(drillMaxAge) > 0;
        return new BackupHealth(
                configured,
                lastSuccess,
                lastAttempt,
                lastResult,
                text(status.path("lastBackup").path("message")),
                lastDrill,
                text(status.path("lastDrill").path("result")),
                lastPassedDrill,
                nextRun(text(status.path("schedule").path("dailyAt")), now, zone),
                backupOverdue,
                drillOverdue,
                "FAILED".equals(lastResult));
    }

    /** The next time a daily task at {@code dailyAt} (HH:mm, server-local) runs after {@code now}, or null. */
    static Instant nextRun(String dailyAt, Instant now, ZoneId zone) {
        if (dailyAt == null) return null;
        LocalTime at;
        try {
            at = LocalTime.parse(dailyAt);
        } catch (DateTimeParseException e) {
            return null;
        }
        LocalDateTime local = now.atZone(zone).toLocalDate().atTime(at);
        Instant next = local.atZone(zone).toInstant();
        return next.isAfter(now) ? next : local.plusDays(1).atZone(zone).toInstant();
    }

    /** The {@code backups} state key and the {@code health} object of {@code GET /api/admin/backups}. */
    public Map<String, Object> toMap(Duration maxAge, Duration drillMaxAge, boolean demo) {
        var m = new LinkedHashMap<String, Object>();
        m.put("configured", configured);
        m.put("demo", demo);
        m.put("last_success_at", str(lastSuccessAt));
        m.put("last_attempt_at", str(lastAttemptAt));
        m.put("last_result", lastResult);
        m.put("last_message", lastMessage);
        m.put("last_drill_at", str(lastDrillAt));
        m.put("last_drill_result", lastDrillResult);
        m.put("last_passed_drill_at", str(lastPassedDrillAt));
        m.put("next_backup_at", str(nextBackupAt));
        m.put("backup_overdue", backupOverdue);
        m.put("drill_overdue", drillOverdue);
        m.put("last_failed", lastFailed);
        m.put("max_age_hours", maxAge.toHours());
        m.put("drill_max_age_days", drillMaxAge.toDays());
        return m;
    }

    private static String str(Instant i) {
        return i == null ? null : i.toString();
    }

    private static String text(JsonNode n) {
        return n == null || n.isMissingNode() || n.isNull() ? null : n.asText();
    }

    static Instant instant(JsonNode n) {
        String t = text(n);
        if (t == null || t.isBlank()) return null;
        try {
            return Instant.parse(t);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
