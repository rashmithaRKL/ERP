package lk.dexlanka.erp.assistant;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lk.dexlanka.erp.platform.Actor;
import org.springframework.stereotype.Component;

/**
 * Keeps each generated report for an hour so its PDF can be downloaded, for the user who asked for it only. Reports
 * are not stored in the database: asking again rebuilds one from current data.
 *
 * <p>Security hardening review, 22 December 2026 (L5): the memory is shared fairly. A user keeps at most {@value
 * #PER_USER} reports and a workspace {@value #PER_TENANT} (a new report replaces that user's or workspace's oldest), and
 * when all {@value #CAPACITY} places are taken the oldest report of the workspace holding the most goes, so one user
 * cannot push other users' or other workspaces' reports out.
 */
@Component
class ReportStore {
    static final Duration TTL = Duration.ofHours(1);
    static final int CAPACITY = 300;
    static final int PER_TENANT = 60;
    static final int PER_USER = 20;

    private record Entry(String tenant, String user, Report report) {}

    private final Map<String, Entry> reports = new HashMap<>();

    synchronized void put(Actor owner, Report report) {
        reports.values().removeIf(e -> expired(e.report()));
        trim(e -> e.tenant().equals(owner.tenant()) && e.user().equals(owner.id()), PER_USER);
        trim(e -> e.tenant().equals(owner.tenant()), PER_TENANT);
        while (reports.size() >= CAPACITY) {
            var sizes = reports.values().stream().collect(Collectors.groupingBy(Entry::tenant, Collectors.counting()));
            long largest = sizes.values().stream().max(Long::compare).orElse(0L);
            removeOldest(e -> sizes.get(e.tenant()) == largest);
        }
        reports.put(report.id(), new Entry(owner.tenant(), owner.id(), report));
    }

    synchronized Optional<Report> get(Actor reader, String id) {
        var entry = reports.get(id);
        if (entry == null || expired(entry.report())) return Optional.empty();
        if (!entry.tenant().equals(reader.tenant()) || !entry.user().equals(reader.id())) return Optional.empty();
        return Optional.of(entry.report());
    }

    /** Removes the oldest reports in {@code scope} until a new one fits within {@code limit}. */
    private void trim(Predicate<Entry> scope, int limit) {
        while (reports.values().stream().filter(scope).count() >= limit) removeOldest(scope);
    }

    private void removeOldest(Predicate<Entry> scope) {
        reports.entrySet().stream()
                .filter(e -> scope.test(e.getValue()))
                .min(Comparator.comparing(e -> e.getValue().report().generatedAt()))
                .ifPresent(e -> reports.remove(e.getKey()));
    }

    private static boolean expired(Report report) {
        return report.generatedAt().plus(TTL).isBefore(Instant.now());
    }
}
