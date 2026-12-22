package lk.dexlanka.erp.operations;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.ToIntFunction;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.PlatformAudit;
import lk.dexlanka.erp.platform.Store;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * MB-14a: the request limit, token buckets in memory ({@code app.operations.rate-limit}). Over a limit the platform
 * filter answers 429 with {@code Retry-After} ({@code RequestRateLimit} in the security chain, which runs before the
 * session revalidation query, so a throttled principal costs no database work). Per process and reset on restart,
 * like the sign-in limits; two API processes each allow the full rate.
 *
 * <ul>
 *   <li><b>User, then workspace</b> ({@link #admitUser}): a signed-in user's request takes a token from the user's own
 *       bucket first ({@code user-burst} at once, {@code user-requests-per-minute} sustained), then from the
 *       workspace's ({@code burst}, {@code requests-per-minute}). One user therefore reaches their own limit
 *       ({@link Scope#USER}) long before the workspace's ({@link Scope#WORKSPACE}), and cannot starve their colleagues.
 *       When the workspace bucket refuses, the user's token is given back: a refused request takes nothing, so waiting
 *       the {@code Retry-After} is always enough.
 *   <li><b>Session</b> ({@link #admitSession}): a session still finishing its sign-in (two-step code, forced password
 *       change, two-step set-up), and in the hosted demo ({@code per-session}) every session, has a bucket of its own
 *       at the user rate and never draws on the workspace's ({@link Scope#SESSION}).
 * </ul>
 *
 * <p>A workspace override ({@code workspaces.<id>}) scales the workspace bucket and its users' buckets in proportion;
 * 0 exempts the workspace and its users. A user bucket never exceeds its workspace's.
 *
 * <p>Memory is bounded: at most {@code max-workspaces} workspace buckets and {@code max-sessions} user and session
 * buckets (each table on its own). When a table is full, idle buckets (refilled to capacity, which is the same as
 * having none) are dropped, and a key that still finds no room is let through (fail open, logged at most once a minute),
 * so the limit can never lock anyone out because of others. The record of who was throttled when is bounded the same
 * way (entries older than {@code audit-interval} are dropped; when it is still full, nothing more is recorded).
 *
 * <p>A throttled workspace is recorded once per {@code audit-interval} (10 minutes), not per refused request, as the
 * rate-limited security event {@code WORKSPACE_RATE_LIMITED}: an entry in the workspace's own audit trail (its
 * administrators see it under Administration → Audit, with the user whose request hit the limit), a platform audit
 * entry (operator console) and a WARN log line. A throttled user is recorded the same way as {@code USER_RATE_LIMITED}
 * in the workspace's audit trail and the log (not the platform audit: it is the workspace's own matter); a throttled
 * session only in the log (never with its session id). The sign-in history ({@code security_events}) is not used: its
 * event kinds are fixed by a database constraint, and a new kind needs a migration.
 */
@Component
public class WorkspaceRateLimit {
    static final String AUDIT_ACTION = "WORKSPACE_RATE_LIMITED";
    static final String USER_AUDIT_ACTION = "USER_RATE_LIMITED";
    private static final Logger log = LoggerFactory.getLogger(WorkspaceRateLimit.class);
    private static final long NANOS_PER_MINUTE = TimeUnit.MINUTES.toNanos(1);
    private static final long PRUNE_EVERY_NANOS = TimeUnit.SECONDS.toNanos(1);
    private static final long FULL_WARNING_EVERY_NANOS = TimeUnit.MINUTES.toNanos(1);

    /** Which bucket refused a request. */
    public enum Scope {
        WORKSPACE,
        USER,
        SESSION
    }

    /**
     * One admission: {@code retryAfter} 0 when the request may go on, otherwise the whole seconds (at least 1) until a
     * token is available again, and the bucket that refused.
     */
    public record Decision(long retryAfter, Scope scope) {
        static final Decision ADMITTED = new Decision(0, null);

        public boolean admitted() {
            return retryAfter == 0;
        }
    }

    private final PlatformAudit audit;
    private final Store store;
    private final Table workspaces =
            new Table("workspace", "max-workspaces", OperationsSettings.RateLimit::maxWorkspaces);
    private final Table users = new Table("user", "max-sessions", OperationsSettings.RateLimit::maxSessions);
    private final Table sessions = new Table("session", "max-sessions", OperationsSettings.RateLimit::maxSessions);
    private final Map<String, Long> audited = new ConcurrentHashMap<>();
    private final AtomicLong refused = new AtomicLong();
    private final AtomicLong refusedUsers = new AtomicLong();
    private final AtomicLong refusedSessions = new AtomicLong();
    private volatile OperationsSettings.RateLimit settings;
    private volatile LongSupplier clock = System::nanoTime;
    private volatile long auditPrunedAt;

    @Autowired
    WorkspaceRateLimit(OperationsSettings settings, PlatformAudit audit, Store store) {
        this(settings.rateLimit(), audit, store);
    }

    WorkspaceRateLimit(OperationsSettings.RateLimit settings, PlatformAudit audit, Store store) {
        this.settings = settings;
        this.audit = audit;
        this.store = store;
        resetTimers(clock.getAsLong());
    }

    /** Whether the limit applies at all ({@code app.operations.rate-limit.enabled}). */
    public boolean enabled() {
        return settings.enabled();
    }

    /** Whether every session is limited on its own instead of by user and workspace (the hosted demo). */
    public boolean perSession() {
        return settings.perSession();
    }

    /**
     * Takes one token from {@code workspace}'s bucket alone. Returns 0 when the request may go on, otherwise the whole
     * seconds (at least 1) until a token is available again, for {@code Retry-After}. A refused request takes nothing.
     */
    public long admit(String workspace) {
        var current = settings;
        if (!current.enabled() || workspace == null) return 0;
        int perMinute = workspaceRate(current, workspace);
        if (perMinute == 0) return 0;
        long now = clock.getAsLong();
        var bucket = workspaces.bucket(workspace, perMinute, workspaceCapacity(current, perMinute), current, now);
        if (bucket == null) return 0;
        long wait = bucket.take(now);
        if (wait == 0) return 0;
        refused.incrementAndGet();
        throttledWorkspace(workspace, null, current, perMinute, now);
        return seconds(wait);
    }

    /**
     * A fully signed-in workspace user's request: the user's bucket first, then the workspace's. With
     * {@code per-session} on and a {@code session} id, the session's bucket replaces both ({@link #admitSession}).
     */
    public Decision admitUser(Actor actor, String session) {
        var current = settings;
        if (!current.enabled() || actor == null || actor.tenant() == null) return Decision.ADMITTED;
        if (current.perSession() && session != null) return admitSession(actor, session);
        String workspace = actor.tenant();
        int perMinute = workspaceRate(current, workspace);
        if (perMinute == 0) return Decision.ADMITTED;
        long now = clock.getAsLong();
        int userRate = userRate(current, perMinute);
        long userCapacity = userCapacity(current, perMinute);
        var user = users.bucket(workspace + "/" + actor.id(), userRate, userCapacity, current, now);
        if (user != null) {
            long wait = user.take(now);
            if (wait > 0) {
                refusedUsers.incrementAndGet();
                throttledUser(actor, current, userRate, userCapacity, now);
                return new Decision(seconds(wait), Scope.USER);
            }
        }
        var bucket = workspaces.bucket(workspace, perMinute, workspaceCapacity(current, perMinute), current, now);
        if (bucket == null) return Decision.ADMITTED;
        long wait = bucket.take(now);
        if (wait == 0) return Decision.ADMITTED;
        if (user != null) user.giveBack();
        refused.incrementAndGet();
        throttledWorkspace(workspace, actor, current, perMinute, now);
        return new Decision(seconds(wait), Scope.WORKSPACE);
    }

    /**
     * A session limited on its own (still finishing its sign-in, or any session of the hosted demo): one bucket per
     * {@code session} id at the user rate; the workspace bucket is not touched.
     */
    public Decision admitSession(Actor actor, String session) {
        var current = settings;
        if (!current.enabled() || actor == null || actor.tenant() == null || session == null) return Decision.ADMITTED;
        int perMinute = workspaceRate(current, actor.tenant());
        if (perMinute == 0) return Decision.ADMITTED;
        long now = clock.getAsLong();
        int rate = userRate(current, perMinute);
        long capacity = userCapacity(current, perMinute);
        var bucket = sessions.bucket(session, rate, capacity, current, now);
        if (bucket == null) return Decision.ADMITTED;
        long wait = bucket.take(now);
        if (wait == 0) return Decision.ADMITTED;
        refusedSessions.incrementAndGet();
        throttledSession(actor, session, current, rate, capacity, now);
        return new Decision(seconds(wait), Scope.SESSION);
    }

    private static int workspaceRate(OperationsSettings.RateLimit current, String workspace) {
        return current.workspaces().getOrDefault(workspace, current.requestsPerMinute());
    }

    private static long workspaceCapacity(OperationsSettings.RateLimit current, int perMinute) {
        return Math.max(1, Math.round((double) current.burst() * perMinute / current.requestsPerMinute()));
    }

    /** The user (and session) rate, scaled like the workspace's override and never above the workspace's own rate. */
    private static int userRate(OperationsSettings.RateLimit current, int workspacePerMinute) {
        long scaled =
                Math.round((double) current.userRequestsPerMinute() * workspacePerMinute / current.requestsPerMinute());
        return (int) Math.min(workspacePerMinute, Math.max(1, scaled));
    }

    private static long userCapacity(OperationsSettings.RateLimit current, int workspacePerMinute) {
        long scaled = Math.max(
                1, Math.round((double) current.userBurst() * workspacePerMinute / current.requestsPerMinute()));
        return Math.min(workspaceCapacity(current, workspacePerMinute), scaled);
    }

    private static long seconds(long waitNanos) {
        return Math.max(1, TimeUnit.NANOSECONDS.toSeconds(waitNanos + TimeUnit.SECONDS.toNanos(1) - 1));
    }

    /**
     * Claims the right to record {@code key} now: true at most once per audit interval per key. Bounded: old entries
     * are dropped first, and when the record is still full nothing more is recorded (the refusal itself still counts).
     */
    private boolean firstInInterval(String key, OperationsSettings.RateLimit current, long now) {
        long interval = current.auditInterval().toNanos();
        var last = audited.get(key);
        if (last != null && now - last < interval) return false;
        if (last == null) {
            int cap = current.maxWorkspaces() + 2 * current.maxSessions();
            if (audited.size() >= cap) {
                pruneAudited(now, current, true);
                if (audited.size() >= cap) return false;
            }
            if (audited.putIfAbsent(key, now) != null) return false; // another request records it
        } else if (!audited.replace(key, last, now)) return false;
        pruneAudited(now, current, false);
        return true;
    }

    private void pruneAudited(long now, OperationsSettings.RateLimit current, boolean force) {
        if (!force && now - auditPrunedAt < PRUNE_EVERY_NANOS && now >= auditPrunedAt) return;
        auditPrunedAt = now;
        long horizon = current.auditInterval().toNanos();
        audited.entrySet().removeIf(e -> now - e.getValue() >= horizon);
    }

    private void throttledWorkspace(
            String workspace, Actor actor, OperationsSettings.RateLimit current, int perMinute, long now) {
        if (!firstInInterval("w:" + workspace, current, now)) return;
        String detail = "More than " + perMinute + " requests a minute (burst " + workspaceCapacity(current, perMinute)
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

    private void throttledUser(
            Actor actor, OperationsSettings.RateLimit current, int perMinute, long capacity, long now) {
        if (!firstInInterval("u:" + actor.tenant() + "/" + actor.id(), current, now)) return;
        String detail = "More than " + perMinute + " requests a minute (burst " + capacity
                + ") from one user: their further requests were answered 429 until they slowed down; the rest of"
                + " the workspace was not limited.";
        log.warn("User {} of workspace {} is rate limited: {}", actor.id(), actor.tenant(), detail);
        if (store == null) return;
        try {
            // The literal code (not USER_AUDIT_ACTION) keeps AuditLabelCoverageTest's check of the web label working.
            store.audit(actor, "USER_RATE_LIMITED", "Request limit", detail);
        } catch (DataAccessException e) {
            log.warn(
                    "Could not record the rate limit of user {} in the audit trail of workspace {}",
                    actor.id(),
                    actor.tenant(),
                    e);
        }
    }

    private void throttledSession(
            Actor actor, String session, OperationsSettings.RateLimit current, int perMinute, long capacity, long now) {
        if (!firstInInterval("s:" + session, current, now)) return;
        log.warn(
                "A session of user {} in workspace {} is rate limited: more than {} requests a minute (burst {});"
                        + " only that session was answered 429",
                actor.id(),
                actor.tenant(),
                perMinute,
                capacity);
    }

    /** For the operator metrics: settings and counters (no workspace names, user or session ids). */
    public Map<String, Object> describe() {
        var current = settings;
        var out = new LinkedHashMap<String, Object>();
        out.put("enabled", current.enabled());
        out.put("perSession", current.perSession());
        out.put("requestsPerMinute", current.requestsPerMinute());
        out.put("burst", current.burst());
        out.put("userRequestsPerMinute", current.userRequestsPerMinute());
        out.put("userBurst", current.userBurst());
        out.put("workspaceOverrides", current.workspaces().size());
        out.put("bucketsTracked", workspaces.buckets.size());
        out.put("bucketsCap", current.maxWorkspaces());
        out.put("userBucketsTracked", users.buckets.size());
        out.put("sessionBucketsTracked", sessions.buckets.size());
        out.put("userAndSessionBucketsCap", current.maxSessions());
        out.put("refusedSinceStart", refused.get());
        out.put("refusedUsersSinceStart", refusedUsers.get());
        out.put("refusedSessionsSinceStart", refusedSessions.get());
        out.put("untrackedSinceStart", workspaces.untracked.get());
        out.put("untrackedUsersAndSessionsSinceStart", users.untracked.get() + sessions.untracked.get());
        return out;
    }

    // ------------------------------------------------------------------ tests only

    /** Tests only: replaces the settings and forgets every bucket and audit time ({@code null} is not allowed). */
    void settings(OperationsSettings.RateLimit replacement) {
        this.settings = Objects.requireNonNull(replacement);
        workspaces.buckets.clear();
        users.buckets.clear();
        sessions.buckets.clear();
        audited.clear();
    }

    /** Tests only: the current settings, to restore them. */
    OperationsSettings.RateLimit settings() {
        return settings;
    }

    /** Tests only: a controllable monotonic clock in nanoseconds ({@code null} restores {@link System#nanoTime}). */
    void clock(LongSupplier nanos) {
        this.clock = nanos == null ? System::nanoTime : nanos;
        resetTimers(clock.getAsLong());
    }

    private void resetTimers(long now) {
        auditPrunedAt = now - PRUNE_EVERY_NANOS;
        workspaces.resetTimers(now);
        users.resetTimers(now);
        sessions.resetTimers(now);
    }

    /** One bounded table of buckets (workspaces, users or sessions). */
    private static final class Table {
        final String kind;
        final String capSetting;
        final ToIntFunction<OperationsSettings.RateLimit> cap;
        final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
        final AtomicLong untracked = new AtomicLong();
        private volatile long prunedAt;
        private volatile long warnedFullAt;

        Table(String kind, String capSetting, ToIntFunction<OperationsSettings.RateLimit> cap) {
            this.kind = kind;
            this.capSetting = capSetting;
            this.cap = cap;
        }

        void resetTimers(long now) {
            prunedAt = now - PRUNE_EVERY_NANOS;
            warnedFullAt = now - FULL_WARNING_EVERY_NANOS;
        }

        /** The key's bucket at this rate, a new full one, or null when the table is full (the request is let through). */
        Bucket bucket(String key, int perMinute, long capacity, OperationsSettings.RateLimit current, long now) {
            int max = cap.applyAsInt(current);
            var existing = buckets.get(key);
            if (existing != null && existing.perMinute == perMinute && existing.capacity == capacity) return existing;
            if (existing == null && buckets.size() >= max) {
                prune(now);
                if (buckets.size() >= max) {
                    untracked.incrementAndGet();
                    if (now - warnedFullAt >= FULL_WARNING_EVERY_NANOS || now < warnedFullAt) {
                        warnedFullAt = now;
                        log.warn(
                                "Rate limit table of {} buckets is full ({}); new ones are not limited until buckets"
                                        + " go idle (app.operations.rate-limit.{})",
                                kind,
                                max,
                                capSetting);
                    }
                    return null;
                }
            }
            var fresh = new Bucket(perMinute, capacity, now);
            if (existing == null) {
                var raced = buckets.putIfAbsent(key, fresh);
                return raced == null ? fresh : raced;
            }
            // The rate changed (settings reloaded in a test): start a fresh, full bucket.
            buckets.put(key, fresh);
            return fresh;
        }

        /** Drops buckets that are full again (idle keys); at most once a second. */
        private void prune(long now) {
            if (now - prunedAt < PRUNE_EVERY_NANOS && now >= prunedAt) return;
            prunedAt = now;
            buckets.entrySet().removeIf(e -> e.getValue().idle(now));
        }
    }

    /** One token bucket; refills continuously at {@code perMinute}. */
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

        /** Returns a token taken by a request that a later bucket refused. */
        synchronized void giveBack() {
            tokens = Math.min(capacity, tokens + 1);
        }

        synchronized boolean idle(long now) {
            refill(now);
            return tokens >= capacity;
        }
    }
}
