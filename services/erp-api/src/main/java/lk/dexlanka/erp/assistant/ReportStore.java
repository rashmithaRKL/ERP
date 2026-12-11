package lk.dexlanka.erp.assistant;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.stereotype.Component;

/**
 * Keeps each generated report for an hour so its PDF can be downloaded, for the user who asked for it only. Reports
 * are not stored in the database: asking again rebuilds one from current data.
 */
@Component
class ReportStore {
    static final Duration TTL = Duration.ofHours(1);
    private static final int CAPACITY = 300;

    private record Entry(String tenant, String user, Report report) {}

    private final Map<String, Entry> reports = new ConcurrentHashMap<>();

    void put(Actor owner, Report report) {
        evict();
        reports.put(report.id(), new Entry(owner.tenant(), owner.id(), report));
    }

    Optional<Report> get(Actor reader, String id) {
        var entry = reports.get(id);
        if (entry == null || expired(entry.report())) return Optional.empty();
        if (!entry.tenant().equals(reader.tenant()) || !entry.user().equals(reader.id())) return Optional.empty();
        return Optional.of(entry.report());
    }

    private void evict() {
        reports.values().removeIf(e -> expired(e.report()));
        while (reports.size() >= CAPACITY) {
            reports.entrySet().stream()
                    .min(Comparator.comparing(e -> e.getValue().report().generatedAt()))
                    .ifPresent(e -> reports.remove(e.getKey()));
        }
    }

    private static boolean expired(Report report) {
        return report.generatedAt().plus(TTL).isBefore(Instant.now());
    }
}
