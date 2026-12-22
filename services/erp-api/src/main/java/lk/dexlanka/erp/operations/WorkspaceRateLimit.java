package lk.dexlanka.erp.operations;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.PlatformAudit;
import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * MB-14a: the per-workspace request limit, a token bucket per workspace in memory ({@code app.operations.rate-limit}):
 * a workspace may send {@code burst} requests at once and {@code requests-per-minute} on average; over it the platform
 * filter answers 429 with {@code Retry-After} (the {@code WorkspaceRequestContext} filter of the security chain, after
 * the session is revalidated). Health probes, signed-out requests and platform operators are never limited. Per
 * process and reset on restart, like the sign-in limits; two API processes each allow the full rate.
 *
 * <p>Memory is bounded: at most {@code max-workspaces} buckets; when the table is full, idle buckets (refilled to
 * capacity, which is the same as having none) are dropped, and a workspace that still finds no room is let through
 * (fail open, logged at most once a minute), so the limit can never lock a workspace out because of others.
 *
 * <p>A throttled workspace is recorded once per {@code audit-interval} (10 minutes), not per refused request, as the
 * rate-limited security event {@code WORKSPACE_RATE_LIMITED}: an entry in the workspace's own audit trail (its
 * administrators see it under Administration → Audit, with the user whose request hit the limit), a platform audit
 * entry (operator console) and a WARN log line. The sign-in history ({@code security_events}) is not used: its event
 * kinds are fixed by a database constraint, and a new kind needs a migration.
 */
@Component
public class WorkspaceRateLimit {
    static final String AUDIT_ACTION = "WORKSPACE_RATE_LIMITED";
    private static final Logger log = LoggerFactory.getLogger(WorkspaceRateLimit.class);
    private static final long NANOS_PER_MINUTE = TimeUnit.MINUTES.toNanos(1);
    private static final long PRUNE_EVERY_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final long FULL_WARNING_EVERY_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final PlatformAudit audit;
    private final Store store;
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final Map<String, Long> audited = new ConcurrentHashMap<>();
    private final AtomicLong refused = new AtomicLong();
    private final AtomicLong untracked = new AtomicLong();
    private volatile OperationsSettings.RateLimit settings;
    private volatile LongSupplier clock = System::nanoTime;
    private volatile long prunedAt;
    private volatile long warnedFullAt;

    @Autowired
    WorkspaceRateLimit(OperationsSettings settings, PlatformAudit audit, Store store) {
        this(settings.rateLimit(), audit, store);
    }

    WorkspaceRateLimit(OperationsSettings.RateLimit settings, PlatformAudit audit, Store store) {
        this.settings = settings;
        this.audit = audit;
        this.store = store;
        long now = clock.getAsLong();
        this.prunedAt = now - PRUNE_EVERY_NANOS;
        this.warnedFullAt = now - FULL_WARNING_EVERY_NANOS;
    }

    /** Whether the limit applies at all ({@code app.operations.rate-limit.enabled}). */
    public boolean enabled() {
        return settings.enabled();
    }

    /**
     * Takes one token from {@code workspace}'s bucket. Returns 0 when the request may go on, otherwise the whole
     * seconds (at least 1) until a token is available again, for {@code Retry-After}. A refused request takes nothing,
     * so waiting is always enough.
     */
    public long admit(String workspace) {
        return admit(workspace, null);
    }

    /**
     * {@link #admit(String)} for a signed-in workspace user's request: {@code actor} (may be null) is named in the
     * workspace audit entry when this request is the one that records the limit.
     */
    public long admit(String workspace, Actor actor) {
        var current = settings;
        if (!current.enabled() || workspace == null) return 0;
        int perMinute = current.workspaces().getOrDefault(workspace, current.requestsPerMinute());
        if (perMinute == 0) return 0;
        long now = clock.getAsLong();
        var bucket = bucket(workspace, current, perMinute, now);
        if (bucket == null) return 0;
        long waitNanos = bucket.take(now);
        if (waitNanos == 0) return 0;
        refused.incrementAndGet();
        throttled(workspace, actor, current, perMinute, now);
        return Math.max(1, TimeUnit.NANOSECONDS.toSeconds(waitNanos + TimeUnit.SECONDS.toNanos(1) - 1));
    }

    private Bucket bucket(String workspace, OperationsSettings.RateLimit current, int perMinute, long now) {
        var existing = buckets.get(workspace);
        if (existing != null && existing.perMinute == perMinute) return existing;
        if (existing == null && buckets.size() >= current.maxWorkspaces()) {
            prune(now);
            if (buckets.size() >= current.maxWorkspaces()) {
                untracked.incrementAndGet();
                if (now - warnedFullAt >= FULL_WARNING_EVERY_NANOS || now < warnedFullAt) {
                    warnedFullAt = now;
                    log.warn(
                            "Workspace rate limit table is full ({} workspaces); new workspaces are not limited until"
                                    + " buckets go idle (app.operations.rate-limit.max-workspaces)",
                            current.maxWorkspaces());
                }
                return null;
            }
        }
        long capacity = Math.max(1, Math.round((double) current.burst() * perMinute / current.requestsPerMinute()));
        var fresh = new Bucket(perMinute, capacity, now);
        if (existing == null) {
            var raced = buckets.putIfAbsent(workspace, fresh);
            return raced == null ? fresh : raced;
        }
        // The workspace's rate changed (settings reloaded in a test): start a fresh, full bucket.
        buckets.put(workspace, fresh);
        return fresh;
    }

    /** Drops buckets that are full again (idle workspaces); at most once a second. */
    private void prune(long now) {
        if (now - prunedAt < PRUNE_EVERY_NANOS && now >= prunedAt) return;
        prunedAt = now;
        buckets.entrySet().removeIf(e -> e.getValue().idle(now));
        long horizon = settings.auditInterval().toNanos();
        audited.entrySet().removeIf(e -> now - e.getValue() >= horizon);
    }

    private void throttled(
            String workspace, Actor actor, OperationsSettings.RateLimit current, int perMinute, long now) {
        long interval = current.auditInterval().toNanos();
        var last = audited.get(workspace);
        if (last != null && now - last < interval) return;
        if (last == null ? audited.putIfAbsent(workspace, now) != null : !audited.replace(workspace, last, now))
            return; // another request of the same workspace records it
        if (audited.size() > current.maxWorkspaces()) prune(now);
        String detail = "More than " + perMinute + " requests a minute (burst "
                + Math.max(1, Math.round((double) current.burst() * perMinute / current.requestsPerMinute()))
                + "): further requests were answered 429 until the workspace slowed down.";
        log.warn("Workspace {} is rate limited: {}", workspace, detail);
        try {
            audit.log(null, AUDIT_ACTION, workspace, "", detail);
        } catch (DataAccessException e) {
            log.warn("Could not record the rate limit of workspace {} in the platform audit", workspace, e);
        }
        if (actor == null || store == null || !workspace.equals(actor.tenant())) return;
        try {
            // The literal code (not AUDIT_ACTION) keeps AuditLabelCoverageTest's check of the web label working.
            store.audit(actor, "WORKSPACE_RATE_LIMITED", "Request limit", detail);
        } catch (DataAccessException e) {
            log.warn("Could not record the rate limit of workspace {} in its audit trail", workspace, e);
        }
    }

    /** For the operator metrics: settings and counters (no workspace names). */
    public Map<String, Object> describe() {
        var current = settings;
        var out = new LinkedHashMap<String, Object>();
        out.put("enabled", current.enabled());
        out.put("requestsPerMinute", current.requestsPerMinute());
        out.put("burst", current.burst());
        out.put("workspaceOverrides", current.workspaces().size());
        out.put("bucketsTracked", buckets.size());
        out.put("bucketsCap", current.maxWorkspaces());
        out.put("refusedSinceStart", refused.get());
        out.put("untrackedSinceStart", untracked.get());
        return out;
    }

    // ------------------------------------------------------------------ tests only

    /** Tests only: replaces the settings and forgets every bucket and audit time ({@code null} is not allowed). */
    void settings(OperationsSettings.RateLimit replacement) {
        this.settings = Objects.requireNonNull(replacement);
        buckets.clear();
        audited.clear();
    }

    /** Tests only: the current settings, to restore them. */
    OperationsSettings.RateLimit settings() {
        return settings;
    }

    /** Tests only: a controllable monotonic clock in nanoseconds ({@code null} restores {@link System#nanoTime}). */
    void clock(LongSupplier nanos) {
        this.clock = nanos == null ? System::nanoTime : nanos;
        long now = clock.getAsLong();
        prunedAt = now - PRUNE_EVERY_NANOS;
        warnedFullAt = now - FULL_WARNING_EVERY_NANOS;
    }

    /** One workspace's token bucket; refills continuously at {@code perMinute}. */
    private static final class Bucket {
        final int perMinute;
        final long capacity;
        private double tokens;
        private long updated;

        Bucket(int perMinute, long capacity, long now) {
            this.perMinute = perMinute;
            this.capacity = capacity;
            this.tokens = capacity;
            this.updated = now;
        }

        private void refill(long now) {
            long elapsed = now - updated;
            if (elapsed <= 0) return;
            tokens = Math.min(capacity, tokens + (double) elapsed * perMinute / NANOS_PER_MINUTE);
            updated = now;
        }

        /** 0 when a token was taken, otherwise the nanoseconds until one is available. */
        synchronized long take(long now) {
            refill(now);
            if (tokens >= 1) {
                tokens -= 1;
                return 0;
            }
            return (long) Math.ceil((1 - tokens) * NANOS_PER_MINUTE / perMinute);
        }

        synchronized boolean idle(long now) {
            refill(now);
            return tokens >= capacity;
        }
    }
}
