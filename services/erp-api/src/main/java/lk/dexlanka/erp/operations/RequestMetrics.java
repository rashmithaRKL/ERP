package lk.dexlanka.erp.operations;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * MB-14a: request counters for the operator metrics ({@code GET /api/operator/metrics}), in memory, per API process,
 * reset on restart. One set of counters for all requests and one per workspace, capped at {@code
 * app.operations.metrics.max-workspaces} (500): further workspaces are counted together as {@value #OTHER}, so memory
 * stays bounded however many workspaces call. Signed-out requests count as {@value #SIGNED_OUT} and platform operators
 * as {@value #PLATFORM}. Health probes are not counted. Each set holds the request count, latency buckets (upper bounds
 * in {@link #BOUNDS_MILLIS}, then one open bucket), 4xx, 5xx and 429 counts. Nothing identifies a user or a record.
 */
@Component
public class RequestMetrics {
    static final long[] BOUNDS_MILLIS = {50, 100, 250, 500, 1000, 2500, 5000, 10000};
    static final String OTHER = "other";
    static final String SIGNED_OUT = "signed-out";
    static final String PLATFORM = "platform";

    private final Counters all = new Counters();
    private final Map<String, Counters> workspaces = new ConcurrentHashMap<>();
    private final Counters other = new Counters();
    private final Counters signedOut = new Counters();
    private final Counters platform = new Counters();
    private final int maxWorkspaces;
    private final Instant since = Instant.now();

    @Autowired
    RequestMetrics(OperationsSettings settings) {
        this(settings.metrics().maxWorkspaces());
    }

    RequestMetrics(int maxWorkspaces) {
        this.maxWorkspaces = maxWorkspaces;
    }

    /** Who made a request, for the counters. */
    public enum Caller {
        WORKSPACE,
        PLATFORM,
        SIGNED_OUT
    }

    /**
     * Counts one finished request.
     *
     * @param caller who called; {@code workspace} is the workspace id for {@link Caller#WORKSPACE}
     * @param status the HTTP status answered
     * @param millis the time from the first filter to the answer
     */
    public void record(Caller caller, String workspace, int status, long millis) {
        all.record(status, millis);
        bucket(caller, workspace).record(status, millis);
    }

    private Counters bucket(Caller caller, String workspace) {
        if (caller == Caller.PLATFORM) return platform;
        if (caller == Caller.SIGNED_OUT || workspace == null) return signedOut;
        var existing = workspaces.get(workspace);
        if (existing != null) return existing;
        if (workspaces.size() >= maxWorkspaces) return other;
        // Several threads may pass the size check at once; the cap is then exceeded by at most the thread count.
        return workspaces.computeIfAbsent(workspace, k -> new Counters());
    }

    /** The counters as JSON-ready maps; workspaces ordered by request count, most first. */
    public Map<String, Object> snapshot() {
        var out = new LinkedHashMap<String, Object>();
        out.put("since", since.toString());
        out.put("latencyBucketsMillis", bounds());
        out.put("all", all.describe());
        out.put("signedOut", signedOut.describe());
        out.put("platformOperators", platform.describe());
        var list = new ArrayList<Map<String, Object>>();
        workspaces.entrySet().stream()
                .sorted(Comparator.comparingLong(
                                (Map.Entry<String, Counters> e) -> e.getValue().requests.sum())
                        .reversed())
                .forEach(e -> {
                    var row = new LinkedHashMap<String, Object>();
                    row.put("workspaceId", e.getKey());
                    row.putAll(e.getValue().describe());
                    list.add(row);
                });
        out.put("workspaces", list);
        out.put("workspacesTracked", workspaces.size());
        out.put("workspacesCap", maxWorkspaces);
        out.put("otherWorkspaces", other.describe());
        return out;
    }

    /** One workspace's counters, or null when none were recorded for it (tests and the rate-limit audit detail). */
    Map<String, Object> workspace(String id) {
        var c = workspaces.get(id);
        return c == null ? null : c.describe();
    }

    static List<String> bounds() {
        var labels = new ArrayList<String>();
        for (long b : BOUNDS_MILLIS) labels.add("<=" + b);
        labels.add(">" + BOUNDS_MILLIS[BOUNDS_MILLIS.length - 1]);
        return labels;
    }

    static int bucketOf(long millis) {
        for (int i = 0; i < BOUNDS_MILLIS.length; i++) if (millis <= BOUNDS_MILLIS[i]) return i;
        return BOUNDS_MILLIS.length;
    }

    private static final class Counters {
        final LongAdder requests = new LongAdder();
        final LongAdder clientErrors = new LongAdder();
        final LongAdder serverErrors = new LongAdder();
        final LongAdder throttled = new LongAdder();
        final LongAdder totalMillis = new LongAdder();
        final LongAdder[] latency = new LongAdder[BOUNDS_MILLIS.length + 1];

        Counters() {
            for (int i = 0; i < latency.length; i++) latency[i] = new LongAdder();
        }

        void record(int status, long millis) {
            long ms = Math.max(0, millis);
            requests.increment();
            totalMillis.add(ms);
            latency[bucketOf(ms)].increment();
            if (status == 429) throttled.increment();
            if (status >= 400 && status < 500) clientErrors.increment();
            else if (status >= 500) serverErrors.increment();
        }

        Map<String, Object> describe() {
            var out = new LinkedHashMap<String, Object>();
            long n = requests.sum();
            out.put("requests", n);
            out.put("clientErrors", clientErrors.sum());
            out.put("serverErrors", serverErrors.sum());
            out.put("throttled", throttled.sum());
            out.put("averageMillis", n == 0 ? 0 : totalMillis.sum() / n);
            var buckets = new ArrayList<Long>();
            for (LongAdder l : latency) buckets.add(l.sum());
            out.put("latency", buckets);
            return out;
        }
    }
}
