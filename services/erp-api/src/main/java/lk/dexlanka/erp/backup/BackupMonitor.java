package lk.dexlanka.erp.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Read side of the backup status (V35): reads the status record the Windows scripts write ({@code app.backup.status-file})
 * and evaluates the attention rules. Administrators only. With {@code app.demo=true} it shows a clearly labelled demo
 * status instead (no backup runs in the demo).
 */
@Service
public class BackupMonitor {
    static final long MAX_STATUS_BYTES = 1 << 20;
    private final boolean demo;
    private final Duration maxAge;
    private final Duration drillMaxAge;
    private volatile Path statusFile;
    private volatile Clock clock = Clock.systemUTC();
    private volatile ZoneId zone = ZoneId.systemDefault();
    private volatile Cached cache;

    private record Cached(Path file, FileTime modified, long size, JsonNode status) {}

    /** What was read: the status record (empty when missing), whether it exists, and a read error if any. */
    record Snapshot(JsonNode status, boolean configured, String readError) {}

    BackupMonitor(
            @Value("${app.demo:false}") boolean demo,
            @Value("${app.backup.status-file:}") String statusFile,
            @Value("${app.backup.max-age-hours:48}") int maxAgeHours,
            @Value("${app.backup.drill-max-age-days:90}") int drillMaxAgeDays) {
        if (maxAgeHours < 1 || drillMaxAgeDays < 1)
            throw new IllegalStateException("app.backup.max-age-hours and drill-max-age-days must be positive");
        this.demo = demo;
        this.statusFile = statusFile.isBlank() ? null : Path.of(statusFile);
        this.maxAge = Duration.ofHours(maxAgeHours);
        this.drillMaxAge = Duration.ofDays(drillMaxAgeDays);
    }

    // ------------------------------------------------------------------ test hooks (package-private)

    void statusFile(Path file) {
        this.statusFile = file;
        this.cache = null;
    }

    void clock(Clock clock) {
        this.clock = clock;
    }

    void zone(ZoneId zone) {
        this.zone = zone;
    }

    // ------------------------------------------------------------------ API

    /** {@code GET /api/admin/backups}: the whole status for the Administration → Backups section. */
    public Map<String, Object> overview(Actor a) {
        a.allow(); // administrators only
        Instant now = clock.instant();
        Snapshot snap = snapshot(now);
        var health = BackupHealth.evaluate(snap.status(), snap.configured(), now, maxAge, drillMaxAge, zone);
        var out = new LinkedHashMap<String, Object>();
        out.put("demo", demo);
        out.put("configured", snap.configured());
        out.put("statusFile", demo || statusFile == null ? null : statusFile.toString());
        out.put("readError", snap.readError());
        out.put("checkedAt", now.toString());
        out.put("health", health.toMap(maxAge, drillMaxAge, demo));
        for (String key : new String[] {
            "schedule", "lastBackup", "lastSuccess", "lastDrill", "lastPassedDrill", "retention", "updatedAt"
        })
            out.put(
                    key,
                    snap.status().path(key).isMissingNode()
                            ? null
                            : snap.status().get(key));
        out.put(
                "history",
                snap.status().path("history").isArray() ? snap.status().get("history") : List.of());
        return out;
    }

    /** The {@code backups} state key (administrators only): the health flags the attention center needs. */
    public Map<String, Object> summary() {
        Instant now = clock.instant();
        Snapshot snap = snapshot(now);
        return BackupHealth.evaluate(snap.status(), snap.configured(), now, maxAge, drillMaxAge, zone)
                .toMap(maxAge, drillMaxAge, demo);
    }

    Snapshot snapshot(Instant now) {
        if (demo) return new Snapshot(DemoBackupStatus.build(now, zone), true, null);
        Path file = statusFile;
        if (file == null || !Files.exists(file)) return new Snapshot(BackupStatusFile.empty(), false, null);
        try {
            FileTime modified = Files.getLastModifiedTime(file);
            long size = Files.size(file);
            Cached c = cache;
            if (c != null && c.file().equals(file) && c.modified().equals(modified) && c.size() == size)
                return new Snapshot(c.status(), true, null);
            if (size > MAX_STATUS_BYTES) throw new IOException("the status file is larger than 1 MiB");
            ObjectNode status = BackupStatusFile.read(file);
            cache = new Cached(file, modified, size, status);
            return new Snapshot(status, true, null);
        } catch (IOException | RuntimeException e) {
            return new Snapshot(
                    BackupStatusFile.empty(),
                    true,
                    "The backup status file could not be read: "
                            + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
    }
}
