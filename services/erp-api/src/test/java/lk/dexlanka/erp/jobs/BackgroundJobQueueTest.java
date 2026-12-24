package lk.dexlanka.erp.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class BackgroundJobQueueTest extends IntegrationTestBase {
    @Autowired
    BackgroundJobQueue queue;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void queuesEachWorkspaceIndependentlyAndRetainsTheFirstRequestOnReplay() {
        var tenant = createTenant().id();
        var other = createTenant().id();
        String kind = "TEST_JOB_DEDUP";
        UUID original = enqueue(tenant, kind, "same-key", "first", Instant.EPOCH, 2);
        assertThat(enqueue(tenant, kind, "same-key", "second", Instant.EPOCH, 2))
                .isEqualTo(original);
        UUID independent = enqueue(other, kind, "same-key", "other", Instant.EPOCH, 2);
        UUID future = enqueue(tenant, kind, "future", "later", Instant.now().plusSeconds(3600), 2);
        UUID unknown = enqueue(tenant, "TEST_JOB_UNREGISTERED", "same-key", "unknown", Instant.EPOCH, 2);

        var handled = new ArrayList<BackgroundJob>();
        worker(kind, handled::add).poll();

        assertThat(handled)
                .extracting(job -> List.of(
                        job.id(), job.tenantId(), job.payload().path("name").asText()))
                .containsExactlyInAnyOrder(List.of(original, tenant, "first"), List.of(independent, other, "other"));
        assertThat(job(original)).containsEntry("status", "SUCCEEDED").containsEntry("attempts", 1);
        assertThat(job(independent)).containsEntry("status", "SUCCEEDED");
        assertThat(job(future)).containsEntry("status", "QUEUED").containsEntry("attempts", 0);
        assertThat(job(unknown)).containsEntry("status", "QUEUED").containsEntry("attempts", 0);
    }

    @Test
    void enqueuesInTheCallingTransaction() {
        String tenant = createTenant().id();
        String kind = "TEST_JOB_TRANSACTION";
        var tx = new TransactionTemplate(transactions);

        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                    enqueue(tenant, kind, "rollback", "example", Instant.EPOCH, 2);
                    throw new IllegalStateException("Rollback the calling transaction");
                }))
                .isInstanceOf(IllegalStateException.class);

        assertThat(count("SELECT COUNT(*) FROM background_jobs WHERE tenant_id=? AND kind=?", tenant, kind))
                .isZero();
    }

    @Test
    void competingWorkersOnlyRunTheSharedJobOnce() throws Exception {
        String kind = "TEST_JOB_CONCURRENT";
        UUID job = enqueue(createTenant().id(), kind, "concurrent", "test", Instant.EPOCH, 2);
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var executions = new AtomicInteger();
        BackgroundJobRunner first = worker(kind, ignored -> {
            executions.incrementAndGet();
            started.countDown();
            waitFor(finish);
        });
        BackgroundJobRunner second = worker(kind, ignored -> executions.incrementAndGet());

        try (var executor = Executors.newFixedThreadPool(2)) {
            var firstRun = executor.submit(first::poll);
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                executor.submit(second::poll).get(5, TimeUnit.SECONDS);
            } finally {
                finish.countDown();
            }
            firstRun.get(5, TimeUnit.SECONDS);
        }
        assertThat(executions.get()).isEqualTo(1);
        assertThat(job(job)).containsEntry("status", "SUCCEEDED");
        assertThat(outcomes(job)).containsExactly("SUCCEEDED");
    }

    @Test
    void recoversAnExpiredAttemptAndFencesThePreviousWorker() {
        String kind = "TEST_JOB_RECOVERY";
        UUID job = enqueue(createTenant().id(), kind, "recover", "test", Instant.EPOCH, 2);
        var old = queue.claim(Set.of(kind)).orElseThrow();
        makeDue(job);
        var handled = new ArrayList<BackgroundJob>();
        var handler = handler(kind, handled::add);

        queue.run(old, handler);
        var replacement = queue.claim(Set.of(kind)).orElseThrow();
        assertThat(replacement.id()).isEqualTo(old.id());
        assertThat(replacement.attempt()).isEqualTo(old.attempt() + 1);
        assertThat(replacement.token()).isNotEqualTo(old.token());
        queue.failed(old);
        queue.run(old, handler);
        queue.run(replacement, handler);

        assertThat(handled).singleElement().extracting(BackgroundJob::attempt).isEqualTo(2);
        assertThat(outcomes(job)).containsExactly("ABANDONED", "SUCCEEDED");
        assertThat(job(job)).containsEntry("status", "SUCCEEDED");
    }

    @Test
    void backsOffAndDeadLettersFailuresWithNoCommittedHandlerChanges() {
        String kind = "TEST_JOB_FAILURE";
        var tenant = createTenant("Original name");
        UUID job = enqueue(tenant.id(), kind, "fail", "before", Instant.EPOCH, 2);
        var attempts = new AtomicInteger();
        var runner = worker(kind, request -> {
            update("UPDATE tenants SET name='Uncommitted handler change' WHERE id=?", request.tenantId());
            attempts.incrementAndGet();
            throw new IllegalStateException("Example failure detail that must not be persisted");
        });

        runner.poll();
        assertThat(job(job)).containsEntry("status", "QUEUED").containsEntry("attempts", 1);
        assertThat(count("SELECT COUNT(*) FROM background_jobs WHERE id=? AND next_action_at > now()", job))
                .isEqualTo(1);
        runner.poll();
        assertThat(attempts.get()).isEqualTo(1);
        makeDue(job);
        runner.poll();

        assertThat(job(job)).containsEntry("status", "DEAD").containsEntry("attempts", 2);
        assertThat(outcomes(job)).containsExactly("FAILED", "FAILED");
        assertThat(rows("SELECT failure_code FROM background_job_runs WHERE job_id=?", job))
                .extracting(row -> row.get("failure_code"))
                .containsExactly("HANDLER_FAILED", "HANDLER_FAILED");
        assertThat(row("SELECT name FROM tenants WHERE id=?", tenant.id())).containsEntry("name", "Original name");
    }

    @Test
    void deadLettersAnExpiredLastAttemptWithoutRunningTheHandlerAgain() {
        String kind = "TEST_JOB_EXPIRED";
        UUID job = enqueue(createTenant().id(), kind, "expired", "test", Instant.EPOCH, 1);
        assertThat(queue.claim(Set.of(kind))).isPresent();
        makeDue(job);

        var handled = new ArrayList<BackgroundJob>();
        worker(kind, handled::add).poll();

        assertThat(handled).isEmpty();
        assertThat(job(job)).containsEntry("status", "DEAD").containsEntry("attempts", 1);
        assertThat(outcomes(job)).containsExactly("ABANDONED");
        assertThat(row("SELECT failure_code FROM background_job_runs WHERE job_id=?", job))
                .containsEntry("failure_code", "LEASE_EXPIRED");
    }

    /** In the workspace's context (MB-1c), as a command of that workspace enqueues. */
    private UUID enqueue(String tenant, String kind, String key, String label, Instant dueAt, int attempts) {
        return TenantContext.call(
                tenant,
                () -> queue.enqueue(
                        tenant, kind, key, JsonNodeFactory.instance.objectNode().put("name", label), dueAt, attempts));
    }

    private Map<String, Object> job(UUID id) {
        return row("SELECT status, attempts FROM background_jobs WHERE id=?", id);
    }

    private List<Object> outcomes(UUID id) {
        return rows("SELECT outcome FROM background_job_runs WHERE job_id=? ORDER BY attempt", id).stream()
                .map(row -> row.get("outcome"))
                .toList();
    }

    private void makeDue(UUID id) {
        update("UPDATE background_jobs SET next_action_at=now() - interval '1 minute' WHERE id=?", id);
    }

    private BackgroundJobRunner worker(String kind, Consumer<BackgroundJob> run) {
        return new BackgroundJobRunner(queue, List.of(handler(kind, run)));
    }

    private static BackgroundJobHandler handler(String kind, Consumer<BackgroundJob> run) {
        return new BackgroundJobHandler() {
            @Override
            public String kind() {
                return kind;
            }

            @Override
            public void run(BackgroundJob job) {
                run.accept(job);
            }
        };
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Worker was not released");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Worker interrupted", e);
        }
    }
}
