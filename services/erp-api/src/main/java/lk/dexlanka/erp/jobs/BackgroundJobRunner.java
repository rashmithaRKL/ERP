package lk.dexlanka.erp.jobs;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.operations.LogContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class BackgroundJobRunner {
    private static final Logger log = LoggerFactory.getLogger(BackgroundJobRunner.class);
    private static final int MAX_JOBS_PER_POLL = 12;

    private final BackgroundJobQueue queue;
    private final Map<String, BackgroundJobHandler> handlers;

    BackgroundJobRunner(BackgroundJobQueue queue, List<BackgroundJobHandler> handlers) {
        this.queue = queue;
        var byKind = new HashMap<String, BackgroundJobHandler>();
        for (BackgroundJobHandler handler : handlers) {
            String kind = handler.kind();
            BackgroundJobQueue.requireKind(kind);
            if (byKind.putIfAbsent(kind, handler) != null)
                throw new IllegalStateException("Duplicate job handler: " + kind);
        }
        this.handlers = Map.copyOf(byKind);
    }

    @Scheduled(initialDelayString = "PT15S", fixedDelayString = "${app.jobs.poll-interval:PT5S}")
    void poll() {
        if (handlers.isEmpty()) return;
        for (int i = 0; i < MAX_JOBS_PER_POLL; i++) {
            var claimed = queue.claim(handlers.keySet());
            if (claimed.isEmpty()) return;
            var lease = claimed.get();
            // MB-14a: every log line of the run carries the job (as its request id), the workspace and the kind.
            try (var context = LogContext.open(
                    "job-" + lease.id() + "-" + lease.attempt(), lease.tenantId(), null, "JOB " + lease.kind())) {
                try {
                    queue.run(lease, handlers.get(lease.kind()));
                } catch (RuntimeException failure) {
                    queue.failed(lease);
                    log.warn(
                            "Background job {} ({}) failed on attempt {} [{}]",
                            lease.id(),
                            lease.kind(),
                            lease.attempt(),
                            failure.getClass().getSimpleName());
                }
            }
        }
    }
}
