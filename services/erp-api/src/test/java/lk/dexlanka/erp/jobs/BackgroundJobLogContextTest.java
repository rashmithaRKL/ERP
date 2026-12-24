package lk.dexlanka.erp.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.operations.LogContext;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * MB-14a: every log line of a background job run carries the job (as its request id), the workspace and the kind; the
 * worker thread's logging context is restored afterwards, also when the job fails.
 */
class BackgroundJobLogContextTest extends IntegrationTestBase {
    @Autowired
    BackgroundJobQueue queue;

    @AfterEach
    void clear() {
        MDC.clear();
    }

    private static Map<String, String> logContext() {
        var copy = MDC.getCopyOfContextMap();
        return copy == null ? new HashMap<>() : new HashMap<>(copy);
    }

    private static BackgroundJobHandler handler(String kind, Runnable run) {
        return new BackgroundJobHandler() {
            @Override
            public String kind() {
                return kind;
            }

            @Override
            public void run(BackgroundJob job) {
                run.run();
            }
        };
    }

    @Test
    void aJobRunsWithItsIdWorkspaceAndKindInTheLoggingContext() {
        String tenant = createTenant().id();
        String kind = "TEST_JOB_LOG_CONTEXT";
        var job = TenantContext.call(
                tenant,
                () -> queue.enqueue(
                        tenant,
                        kind,
                        id(),
                        JsonNodeFactory.instance.objectNode().put("name", "log"),
                        Instant.EPOCH,
                        2));
        var seen = new AtomicReference<Map<String, String>>();
        MDC.put(LogContext.REQUEST_ID, "worker-thread-before");

        new BackgroundJobRunner(queue, List.of(handler(kind, () -> seen.set(logContext())))).poll();

        assertThat(seen.get())
                .containsEntry(LogContext.REQUEST_ID, "job-" + job + "-1")
                .containsEntry(LogContext.TENANT_ID, tenant)
                .containsEntry(LogContext.ROUTE, "JOB " + kind)
                .doesNotContainKey(LogContext.USER_ID);
        assertThat(MDC.get(LogContext.REQUEST_ID)).isEqualTo("worker-thread-before");
        assertThat(MDC.get(LogContext.TENANT_ID)).isNull();
    }

    @Test
    void aFailingJobAlsoRestoresTheLoggingContext() {
        String tenant = createTenant().id();
        String kind = "TEST_JOB_LOG_CONTEXT_FAIL";
        var job = TenantContext.call(
                tenant,
                () -> queue.enqueue(
                        tenant,
                        kind,
                        id(),
                        JsonNodeFactory.instance.objectNode().put("name", "fail"),
                        Instant.EPOCH,
                        1));
        var seen = new AtomicReference<Map<String, String>>();

        new BackgroundJobRunner(queue, List.of(handler(kind, () -> {
                    seen.set(logContext());
                    throw new IllegalStateException("job failure for the logging-context test");
                })))
                .poll();

        assertThat(seen.get()).containsEntry(LogContext.REQUEST_ID, "job-" + job + "-1");
        assertThat(logContext()).doesNotContainKeys(LogContext.REQUEST_ID, LogContext.TENANT_ID, LogContext.ROUTE);
        assertThat(row("SELECT status FROM background_jobs WHERE id=?", job)).containsEntry("status", "DEAD");
    }
}
