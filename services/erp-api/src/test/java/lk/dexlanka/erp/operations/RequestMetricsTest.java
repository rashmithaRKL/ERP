package lk.dexlanka.erp.operations;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.operations.RequestMetrics.Caller;
import org.junit.jupiter.api.Test;

/** MB-14a: the in-memory request counters of the operator metrics; bounded per workspace. Plain unit test. */
class RequestMetricsTest {
    @Test
    void latencyBucketsAreUpperBoundsWithOneOpenBucket() {
        assertThat(RequestMetrics.bucketOf(0)).isZero();
        assertThat(RequestMetrics.bucketOf(50)).isZero();
        assertThat(RequestMetrics.bucketOf(51)).isEqualTo(1);
        assertThat(RequestMetrics.bucketOf(10_000)).isEqualTo(RequestMetrics.BOUNDS_MILLIS.length - 1);
        assertThat(RequestMetrics.bucketOf(10_001)).isEqualTo(RequestMetrics.BOUNDS_MILLIS.length);
        assertThat(RequestMetrics.bounds()).hasSize(RequestMetrics.BOUNDS_MILLIS.length + 1);
        assertThat(RequestMetrics.bounds()).startsWith("<=50").endsWith(">10000");
    }

    @Test
    @SuppressWarnings("unchecked")
    void countsRequestsErrorsAndThrottlingPerWorkspaceAndInTotal() {
        var metrics = new RequestMetrics(10);
        metrics.record(Caller.WORKSPACE, "w1", 200, 20);
        metrics.record(Caller.WORKSPACE, "w1", 404, 120);
        metrics.record(Caller.WORKSPACE, "w1", 429, 1);
        metrics.record(Caller.WORKSPACE, "w2", 500, 3000);
        metrics.record(Caller.SIGNED_OUT, null, 401, 5);
        metrics.record(Caller.PLATFORM, null, 200, 5);
        metrics.record(Caller.WORKSPACE, null, 200, -3); // a workspace call without its id counts as signed out

        var w1 = metrics.workspace("w1");
        assertThat(w1)
                .containsEntry("requests", 3L)
                .containsEntry("clientErrors", 2L)
                .containsEntry("serverErrors", 0L)
                .containsEntry("throttled", 1L)
                .containsEntry("averageMillis", 47L);
        assertThat((List<Long>) w1.get("latency")).containsExactly(2L, 0L, 1L, 0L, 0L, 0L, 0L, 0L, 0L);
        assertThat(metrics.workspace("w2")).containsEntry("serverErrors", 1L);
        assertThat(metrics.workspace("unknown")).isNull();

        var snapshot = metrics.snapshot();
        assertThat((Map<String, Object>) snapshot.get("all")).containsEntry("requests", 7L);
        assertThat((Map<String, Object>) snapshot.get("signedOut")).containsEntry("requests", 2L);
        assertThat((Map<String, Object>) snapshot.get("platformOperators")).containsEntry("requests", 1L);
        var workspaces = (List<Map<String, Object>>) snapshot.get("workspaces");
        assertThat(workspaces).extracting(row -> row.get("workspaceId")).containsExactly("w1", "w2");
        assertThat(snapshot).containsEntry("workspacesTracked", 2).containsEntry("workspacesCap", 10);
    }

    @Test
    @SuppressWarnings("unchecked")
    void workspacesBeyondTheCapAreCountedTogetherSoMemoryStaysBounded() {
        var metrics = new RequestMetrics(3);
        for (int i = 0; i < 50; i++) metrics.record(Caller.WORKSPACE, "w" + i, 200, 1);
        var snapshot = metrics.snapshot();
        assertThat((List<?>) snapshot.get("workspaces")).hasSize(3);
        assertThat(snapshot).containsEntry("workspacesTracked", 3);
        assertThat((Map<String, Object>) snapshot.get("otherWorkspaces")).containsEntry("requests", 47L);
        assertThat((Map<String, Object>) snapshot.get("all")).containsEntry("requests", 50L);
        // A tracked workspace keeps its own counters after the cap is reached.
        metrics.record(Caller.WORKSPACE, "w0", 200, 1);
        assertThat(metrics.workspace("w0")).containsEntry("requests", 2L);
    }
}
