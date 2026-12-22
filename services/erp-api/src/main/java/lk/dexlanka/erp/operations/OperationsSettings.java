package lk.dexlanka.erp.operations;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * MB-14a {@code app.operations.*} settings (application.yml documents the environment variables). Everything here is
 * in memory and per API process: a restart resets the counters and the buckets, and two API processes each apply the
 * limits on their own (a shared store is risk R13 of the multi-business plan).
 *
 * @param rateLimit the per-workspace request limit
 * @param readiness what {@code GET /api/health/ready} checks
 * @param metrics the request counters of {@code GET /api/operator/metrics}
 * @param buildCommit overrides the git commit recorded at build time ({@code APP_BUILD_COMMIT}), for images
 *     built without {@code -Dgit.commit}
 */
@ConfigurationProperties("app.operations")
public record OperationsSettings(
        @DefaultValue RateLimit rateLimit,
        @DefaultValue Readiness readiness,
        @DefaultValue Metrics metrics,
        @DefaultValue("") String buildCommit) {

    /**
     * A token bucket per workspace: {@code burst} requests at once, refilled at {@code requestsPerMinute}. Health probes
     * and signed-out requests are never limited; platform operators are not a workspace and are not limited either.
     *
     * @param enabled off in the test profile (the rate-limit tests switch it on for themselves)
     * @param requestsPerMinute the sustained rate per workspace
     * @param burst the bucket size (requests a workspace may send at once after a quiet spell)
     * @param maxWorkspaces buckets kept in memory; idle (full) buckets are dropped first, and a workspace that finds no
     *     room is let through unlimited (fail open, logged once a minute)
     * @param auditInterval at most one {@code WORKSPACE_RATE_LIMITED} platform audit entry per workspace per interval
     * @param workspaces per-workspace overrides of {@code requestsPerMinute}, by workspace id (the bucket size scales in
     *     proportion); a value of 0 exempts the workspace
     */
    public record RateLimit(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("3000") int requestsPerMinute,
            @DefaultValue("600") int burst,
            @DefaultValue("10000") int maxWorkspaces,
            @DefaultValue("10m") Duration auditInterval,
            @DefaultValue Map<String, Integer> workspaces) {
        public RateLimit {
            if (requestsPerMinute < 1 || burst < 1)
                throw new IllegalArgumentException(
                        "app.operations.rate-limit.requests-per-minute and burst must be positive");
            if (maxWorkspaces < 1)
                throw new IllegalArgumentException("app.operations.rate-limit.max-workspaces must be positive");
            if (auditInterval == null || auditInterval.isNegative() || auditInterval.isZero())
                throw new IllegalArgumentException("app.operations.rate-limit.audit-interval must be positive");
            workspaces = workspaces == null ? Map.of() : Map.copyOf(workspaces);
            if (workspaces.values().stream().anyMatch(v -> v == null || v < 0))
                throw new IllegalArgumentException("app.operations.rate-limit.workspaces values must be 0 or more");
        }
    }

    /**
     * @param timeout the longest a readiness probe waits for the database (connection and query)
     * @param minFreeDiskMb the free space each disk path needs for the instance to be ready
     * @param diskPaths folders whose disk must keep {@code minFreeDiskMb} free (data, backups, uploads); empty: the
     *     temporary folder of the JVM ({@code java.io.tmpdir})
     */
    public record Readiness(
            @DefaultValue("2s") Duration timeout,
            @DefaultValue("512") long minFreeDiskMb,
            @DefaultValue List<String> diskPaths) {
        public Readiness {
            if (timeout == null || timeout.isNegative() || timeout.isZero() || timeout.toSeconds() > 30)
                throw new IllegalArgumentException("app.operations.readiness.timeout must be from 1 ms to 30 s");
            if (minFreeDiskMb < 0)
                throw new IllegalArgumentException("app.operations.readiness.min-free-disk-mb must be 0 or more");
            diskPaths = diskPaths == null
                    ? List.of()
                    : diskPaths.stream()
                            .filter(p -> p != null && !p.isBlank())
                            .map(String::strip)
                            .toList();
        }
    }

    /** @param maxWorkspaces workspaces counted one by one; requests of further workspaces are counted as "other" */
    public record Metrics(@DefaultValue("500") int maxWorkspaces) {
        public Metrics {
            if (maxWorkspaces < 1)
                throw new IllegalArgumentException("app.operations.metrics.max-workspaces must be positive");
        }
    }

    /** The defaults of application.yml (unit tests construct variations of these). */
    public static OperationsSettings defaults() {
        return new OperationsSettings(
                new RateLimit(true, 3000, 600, 10000, Duration.ofMinutes(10), Map.of()),
                new Readiness(Duration.ofSeconds(2), 512, List.of()),
                new Metrics(500),
                "");
    }
}
