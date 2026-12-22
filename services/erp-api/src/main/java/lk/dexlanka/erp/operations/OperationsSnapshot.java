package lk.dexlanka.erp.operations;

import com.zaxxer.hikari.HikariDataSource;
import java.lang.management.ManagementFactory;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import javax.sql.DataSource;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.outbox.OutboxDeliveryService;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * MB-14a: the operator metrics ({@code GET /api/operator/metrics}), assembled on request without any metrics library:
 * the build, request counters per workspace ({@link RequestMetrics}), the rate limit ({@link WorkspaceRateLimit}), the
 * connection pool (HikariCP's pool MXBean; the demo and test data sources are not pooled), readiness details with disk
 * free space ({@link Readiness}), background job queue depth and outbox backlog (two aggregate queries across
 * workspaces) and JVM memory. In-memory parts are per API process and start again at zero on every restart.
 *
 * <p>A Prometheus scrape endpoint would need {@code micrometer-registry-prometheus} and Spring Boot Actuator, which are
 * not dependencies of this build (owner approval).
 */
@Component
public class OperationsSnapshot {
    private final DataSource dataSource;
    private final RequestMetrics requests;
    private final WorkspaceRateLimit rateLimit;
    private final Readiness readiness;
    private final BackgroundJobQueue jobs;
    private final OutboxDeliveryService outbox;
    private final BuildVersion build;
    private final Instant started = Instant.now();

    OperationsSnapshot(
            DataSource dataSource,
            RequestMetrics requests,
            WorkspaceRateLimit rateLimit,
            Readiness readiness,
            BackgroundJobQueue jobs,
            OutboxDeliveryService outbox,
            BuildVersion build) {
        this.dataSource = dataSource;
        this.requests = requests;
        this.rateLimit = rateLimit;
        this.readiness = readiness;
        this.jobs = jobs;
        this.outbox = outbox;
        this.build = build;
    }

    public Map<String, Object> describe() {
        var out = new LinkedHashMap<String, Object>();
        out.put("generatedAt", Instant.now().toString());
        out.put("processStartedAt", started.toString());
        out.put("inMemoryCountersResetOnRestart", true);
        out.put("build", build.describe());
        out.put("requests", requests.snapshot());
        out.put("rateLimit", rateLimit.describe());
        out.put("connectionPool", pool());
        out.put("readiness", readiness.details());
        out.put("jobs", query(jobs::depth));
        out.put("outbox", query(outbox::backlog));
        out.put("jvm", jvm());
        return out;
    }

    Map<String, Object> pool() {
        var out = new LinkedHashMap<String, Object>();
        try {
            if (!dataSource.isWrapperFor(HikariDataSource.class)) {
                out.put("pooled", false);
                return out;
            }
            var hikari = dataSource.unwrap(HikariDataSource.class);
            out.put("pooled", true);
            out.put("maximum", hikari.getMaximumPoolSize());
            out.put("minimumIdle", hikari.getMinimumIdle());
            out.put("connectionTimeoutMillis", hikari.getConnectionTimeout());
            var pool = hikari.getHikariPoolMXBean();
            if (pool != null) {
                out.put("active", pool.getActiveConnections());
                out.put("idle", pool.getIdleConnections());
                out.put("total", pool.getTotalConnections());
                out.put("threadsWaiting", pool.getThreadsAwaitingConnection());
            }
        } catch (SQLException | RuntimeException e) {
            out.put("error", e.getClass().getSimpleName());
        }
        return out;
    }

    private static Map<String, Object> query(Supplier<Map<String, Object>> query) {
        try {
            var row = new LinkedHashMap<String, Object>();
            query.get()
                    .forEach((key, value) -> row.put(
                            camel(key),
                            value instanceof Timestamp t ? t.toInstant().toString() : value));
            return row;
        } catch (DataAccessException e) {
            var row = new LinkedHashMap<String, Object>();
            row.put("error", e.getClass().getSimpleName());
            return row;
        }
    }

    static String camel(String column) {
        var out = new StringBuilder();
        boolean upper = false;
        for (char c : column.toCharArray()) {
            if (c == '_') upper = true;
            else {
                out.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            }
        }
        return out.toString();
    }

    private static Map<String, Object> jvm() {
        var memory = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        var out = new LinkedHashMap<String, Object>();
        out.put("heapUsedMb", memory.getUsed() / (1024 * 1024));
        out.put("heapMaxMb", memory.getMax() < 0 ? null : memory.getMax() / (1024 * 1024));
        out.put("threads", ManagementFactory.getThreadMXBean().getThreadCount());
        out.put("availableProcessors", Runtime.getRuntime().availableProcessors());
        return out;
    }
}
