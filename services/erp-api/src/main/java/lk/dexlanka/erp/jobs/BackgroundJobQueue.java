package lk.dexlanka.erp.jobs;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lk.dexlanka.erp.platform.TenantScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Persists jobs, leases and attempts. No request can supply a handler or execute a job directly. */
@Service
public class BackgroundJobQueue {
    private static final Pattern KIND = Pattern.compile("[A-Z][A-Z0-9_]{0,79}");
    private static final int LEASE_SECONDS = 120;
    private static final int MAX_EXPIRED_PER_CLAIM = 10;
    private static final int MAX_PAYLOAD_BYTES = 64 * 1024;
    private static final int MAX_WORKSPACES_PER_CLAIM = 10;

    private final JdbcTemplate db;
    private final NamedParameterJdbcTemplate named;
    private final ObjectMapper json;
    private final TransactionTemplate claims;

    BackgroundJobQueue(JdbcTemplate db, ObjectMapper json, PlatformTransactionManager transactions) {
        this.db = db;
        this.named = new NamedParameterJdbcTemplate(db);
        this.json = json;
        this.claims = new TransactionTemplate(transactions);
        this.claims.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Adds a job in the caller's transaction. A replay of the same workspace/kind/key keeps the first request. */
    @Transactional
    public UUID enqueue(
            String tenantId, String kind, String deduplicationKey, JsonNode payload, Instant dueAt, int maxAttempts) {
        requireKind(kind);
        if (deduplicationKey == null || deduplicationKey.isBlank() || deduplicationKey.length() > 200)
            throw new IllegalArgumentException("Choose a job deduplication key of up to 200 characters");
        if (payload == null || !payload.isObject())
            throw new IllegalArgumentException("A job payload must be an object");
        String encoded = payload.toString();
        if (encoded.getBytes(StandardCharsets.UTF_8).length > MAX_PAYLOAD_BYTES)
            throw new IllegalArgumentException("Job payload exceeds 64 KiB");
        if (maxAttempts < 1 || maxAttempts > 10) throw new IllegalArgumentException("Choose 1 to 10 job attempts");

        var inserted = db.query(
                """
                INSERT INTO background_jobs(id, tenant_id, kind, deduplication_key, payload, next_action_at, max_attempts)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, ?)
                ON CONFLICT (tenant_id, kind, deduplication_key) DO NOTHING
                RETURNING id
                """,
                (rs, row) -> rs.getObject(1, UUID.class),
                UUID.randomUUID(),
                tenantId,
                kind,
                deduplicationKey,
                encoded,
                Objects.requireNonNull(dueAt).atOffset(ZoneOffset.UTC),
                maxAttempts);
        if (!inserted.isEmpty()) return inserted.getFirst();
        return db.queryForObject(
                "SELECT id FROM background_jobs WHERE tenant_id=? AND kind=? AND deduplication_key=?",
                UUID.class,
                tenantId,
                kind,
                deduplicationKey);
    }

    static void requireKind(String kind) {
        if (kind == null || !KIND.matcher(kind).matches()) throw new IllegalArgumentException("Invalid job kind");
    }

    /** A claimed attempt. MB-14a: {@code tenantId} is only for the logging context of the run. */
    record Lease(UUID id, String tenantId, String kind, int attempt, UUID token) {}

    private record Candidate(UUID id, String tenantId, String kind, String status, int attempts, int maxAttempts) {}

    /**
     * MB-1c: the workspaces with a due job come from V120's {@code platform_job_workspaces} (the most overdue first);
     * each claim attempt is its own transaction under that workspace's row-level security context (MB-1e: a
     * {@link TenantScope}).
     */
    Optional<Lease> claim(Set<String> kinds) {
        if (kinds.isEmpty()) return Optional.empty();
        var workspaces = db.queryForList(
                "SELECT * FROM platform_job_workspaces(string_to_array(?, ','), ?)",
                String.class,
                String.join(",", kinds),
                MAX_WORKSPACES_PER_CLAIM);
        for (String workspace : workspaces) {
            var lease = TenantScope.call(workspace, "Job worker", () -> claims.execute(status -> claimIn(kinds)));
            if (lease != null && lease.isPresent()) return lease;
        }
        return Optional.empty();
    }

    private Optional<Lease> claimIn(Set<String> kinds) {
        for (int expired = 0; expired < MAX_EXPIRED_PER_CLAIM; expired++) {
            var candidates = named.query(
                    """
                    SELECT id, tenant_id, kind, status, attempts, max_attempts FROM background_jobs
                    WHERE kind IN (:kinds) AND status IN ('QUEUED', 'RUNNING')
                      AND next_action_at <= statement_timestamp()
                    ORDER BY next_action_at, id
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                    """,
                    Map.of("kinds", kinds),
                    (rs, row) -> new Candidate(
                            rs.getObject("id", UUID.class),
                            rs.getString("tenant_id"),
                            rs.getString("kind"),
                            rs.getString("status"),
                            rs.getInt("attempts"),
                            rs.getInt("max_attempts")));
            if (candidates.isEmpty()) return Optional.empty();
            Candidate job = candidates.getFirst();
            if ("RUNNING".equals(job.status())) finishRun(job.id(), job.attempts(), "ABANDONED", "LEASE_EXPIRED");
            if (job.attempts() == job.maxAttempts()) {
                release(job.id(), "DEAD", 0);
                continue;
            }
            return Optional.of(startRun(job));
        }
        return Optional.empty();
    }

    private Lease startRun(Candidate job) {
        var lease = new Lease(job.id(), job.tenantId(), job.kind(), job.attempts() + 1, UUID.randomUUID());
        db.update("""
                UPDATE background_jobs SET status='RUNNING', attempts=?, lease_token=?,
                  next_action_at=clock_timestamp() + ? * interval '1 second' WHERE id=?
                """, lease.attempt(), lease.token(), LEASE_SECONDS, lease.id());
        db.update(
                "INSERT INTO background_job_runs(job_id, attempt, outcome) VALUES(?, ?, 'RUNNING')",
                lease.id(),
                lease.attempt());
        return lease;
    }

    /**
     * Keeps the job row locked while the handler and completion record commit together. Runs in the job's workspace
     * (MB-1c), so the handler's own statements do too; MB-1e: a {@link TenantScope} bound to it, so the handler cannot
     * act for another workspace.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void run(Lease lease, BackgroundJobHandler handler) {
        TenantScope.run(lease.tenantId(), "JOB " + lease.kind(), () -> runIn(lease, handler));
    }

    private void runIn(Lease lease, BackgroundJobHandler handler) {
        var jobs = db.query(
                """
                SELECT tenant_id, kind, payload FROM background_jobs
                WHERE id=? AND lease_token=? AND next_action_at > statement_timestamp() FOR UPDATE
                """,
                (rs, row) -> new BackgroundJob(
                        lease.id(),
                        rs.getString("tenant_id"),
                        rs.getString("kind"),
                        decode(rs.getString("payload")),
                        lease.attempt()),
                lease.id(),
                lease.token());
        if (jobs.isEmpty()) return;
        handler.run(jobs.getFirst());
        finishRun(lease.id(), lease.attempt(), "SUCCEEDED", null);
        release(lease.id(), "SUCCEEDED", 0);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void failed(Lease lease) {
        TenantScope.run(lease.tenantId(), "JOB " + lease.kind(), () -> failedIn(lease));
    }

    private void failedIn(Lease lease) {
        var limits = db.query(
                "SELECT max_attempts FROM background_jobs WHERE id=? AND lease_token=? FOR UPDATE",
                (rs, row) -> rs.getInt(1),
                lease.id(),
                lease.token());
        if (limits.isEmpty()) return;
        finishRun(lease.id(), lease.attempt(), "FAILED", "HANDLER_FAILED");
        if (lease.attempt() == limits.getFirst()) release(lease.id(), "DEAD", 0);
        else release(lease.id(), "QUEUED", Math.min(900, 15 * (1 << (lease.attempt() - 1))));
    }

    /**
     * MB-14a, operator metrics: jobs across every workspace that are queued (and of those, due now, with the oldest
     * due time), running, and dead (retries exhausted). Never a payload or a workspace name. MB-1c: counted by V120's
     * {@code platform_job_depth}, which alone sees every workspace.
     */
    public Map<String, Object> depth() {
        return db.queryForMap("SELECT queued, due, oldest_due_at, running, dead FROM platform_job_depth()");
    }

    private void finishRun(UUID id, int attempt, String outcome, String code) {
        db.update("""
                UPDATE background_job_runs SET outcome=?, finished_at=clock_timestamp(), failure_code=?
                WHERE job_id=? AND attempt=?
                """, outcome, code, id, attempt);
    }

    private void release(UUID id, String status, int delaySeconds) {
        db.update("""
                UPDATE background_jobs SET status=?, lease_token=NULL,
                  next_action_at=clock_timestamp() + ? * interval '1 second' WHERE id=?
                """, status, delaySeconds, id);
    }

    private JsonNode decode(String value) {
        try {
            return json.readTree(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Queued JSON could not be decoded", e);
        }
    }
}
