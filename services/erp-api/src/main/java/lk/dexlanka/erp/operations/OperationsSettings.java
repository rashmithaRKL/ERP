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
 * @param rateLimit the per-user and per-workspace request limit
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
     * Token buckets: one per workspace ({@code burst} requests at once, refilled at {@code requestsPerMinute}) and,
     * checked first, one per signed-in user ({@code userBurst}, {@code userRequestsPerMinute}), so one user reaches
     * their own limit long before the workspace's. A session that is still finishing its sign-in (two-step code,
     * forced password change, two-step set-up) has a bucket of its own at the user rate and never draws on the
     * workspace's; with {@code perSession} (the hosted demo, where every visitor shares the demo workspace and its
     * personas) every session does. Health probes, {@code /api/auth/**}, signed-out requests and platform operators
     * are never limited.
     *
     * @param enabled off in the test profile (the rate-limit tests switch it on for themselves)
     * @param requestsPerMinute the sustained rate per workspace
     * @param burst the workspace bucket size (requests a workspace may send at once after a quiet spell)
     * @param userRequestsPerMinute the sustained rate per user (and per session where sessions are limited on their
     *     own); never more than the workspace's own rate
     * @param userBurst the user (or session) bucket size; never more than the workspace's bucket
     * @param perSession every session has its own bucket at the user rate and the workspace bucket is not used (the
     *     hosted demo)
     * @param maxWorkspaces workspace buckets kept in memory; idle (full) buckets are dropped first, and a workspace that
     *     finds no room is let through unlimited (fail open, logged once a minute)
     * @param maxSessions user buckets, and session buckets, kept in memory (each table on its own), with the same rule
     * @param auditInterval at most one {@code WORKSPACE_RATE_LIMITED} (or {@code USER_RATE_LIMITED}) record per
     *     workspace (or user) per interval
     * @param workspaces per-workspace overrides of {@code requestsPerMinute}, by workspace id (the workspace bucket and
     *     its users' buckets scale in proportion); a value of 0 exempts the workspace and its users
     */
    public record RateLimit(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("3000") int requestsPerMinute,
            @DefaultValue("600") int burst,
            @DefaultValue("600") int userRequestsPerMinute,
            @DefaultValue("200") int userBurst,
            @DefaultValue("false") boolean perSession,
            @DefaultValue("10000") int maxWorkspaces,
            @DefaultValue("50000") int maxSessions,
            @DefaultValue("10m") Duration auditInterval,
            @DefaultValue Map<String, Integer> workspaces) {
        public RateLimit {
            if (requestsPerMinute < 1 || burst < 1 || userRequestsPerMinute < 1 || userBurst < 1)
                throw new IllegalArgumentException(
                        "app.operations.rate-limit.requests-per-minute, burst, user-requests-per-minute and"
                                + " user-burst must be positive");
            if (maxWorkspaces < 1 || maxSessions < 1)
                throw new IllegalArgumentException(
                        "app.operations.rate-limit.max-workspaces and max-sessions must be positive");
            if (auditInterval == null || auditInterval.isNegative() || auditInterval.isZero())
                throw new IllegalArgumentException("app.operations.rate-limit.audit-interval must be positive");
            workspaces = workspaces == null ? Map.of() : Map.copyOf(workspaces);
            if (workspaces.values().stream().anyMatch(v -> v == null || v < 0))
                throw new IllegalArgumentException("app.operations.rate-limit.workspaces values must be 0 or more");
        }
    }

    /**
     * @param timeout the longest a readiness probe may take (connection, network reads and queries); a probe still
     *     running after three times this is abandoned and replaced
     * @param minFreeDiskMb the free space each disk path needs for the instance to be ready
     * @param diskPaths folders whose disk must keep {@code minFreeDiskMb} free (data, backups, uploads); empty: the
     *     temporary folder of the JVM ({@code java.io.tmpdir})
     * @param cache how long a finished probe answers {@code GET /api/health/ready} before the next request starts a new
     *     one (0 to 60 s)
     * @param answerWait the longest a request waits for a probe it started before it answers from the last known state
     *     (0 to 2 s; the test profile waits longer so the suite never sees a probe still running)
     */
    public record Readiness(
            @DefaultValue("2s") Duration timeout,
            @DefaultValue("512") long minFreeDiskMb,
            @DefaultValue List<String> diskPaths,
            @DefaultValue("3s") Duration cache,
            @DefaultValue("100ms") Duration answerWait) {
        public Readiness {
            if (timeout == null || timeout.isNegative() || timeout.isZero() || timeout.toSeconds() > 30)
                throw new IllegalArgumentException("app.operations.readiness.timeout must be from 1 ms to 30 s");
            if (minFreeDiskMb < 0)
                throw new IllegalArgumentException("app.operations.readiness.min-free-disk-mb must be 0 or more");
            if (cache == null || cache.isNegative() || cache.compareTo(Duration.ofSeconds(60)) > 0)
                throw new IllegalArgumentException("app.operations.readiness.cache must be from 0 to 60 s");
            if (answerWait == null || answerWait.isNegative() || answerWait.compareTo(Duration.ofSeconds(2)) > 0)
                throw new IllegalArgumentException("app.operations.readiness.answer-wait must be from 0 to 2 s");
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
                new RateLimit(true, 3000, 600, 600, 200, false, 10000, 50000, Duration.ofMinutes(10), Map.of()),
                new Readiness(Duration.ofSeconds(2), 512, List.of(), Duration.ofSeconds(3), Duration.ofMillis(100)),
                new Metrics(500),
                "");
    }
}
