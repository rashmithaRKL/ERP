package lk.dexlanka.erp.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.RequestCorrelation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * MB-14a: the per-workspace request limit (token bucket) through the real security filter chain. The test profile
 * switches the limit off for every other class; each test here switches it on with its own small numbers and a
 * controlled clock, and restores the settings afterwards (the bean is shared by the cached context).
 */
class WorkspaceRateLimitTest extends IntegrationTestBase {
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);

    @Autowired
    WorkspaceRateLimit limit;

    private OperationsSettings.RateLimit original;
    private final AtomicLong now = new AtomicLong(1_000 * SECOND);

    @BeforeEach
    void controlTheClock() {
        original = limit.settings();
        limit.clock(now::get);
    }

    @AfterEach
    void restore() {
        limit.settings(original);
        limit.clock(null);
    }

    private static OperationsSettings.RateLimit rate(int perMinute, int burst, Map<String, Integer> workspaces) {
        return new OperationsSettings.RateLimit(true, perMinute, burst, 10_000, Duration.ofMinutes(10), workspaces);
    }

    private ResultActions version(Actor actor) throws Exception {
        return mvc.perform(get("/api/version").with(as(actor)));
    }

    private void advance(long nanos) {
        now.addAndGet(nanos);
    }

    @Test
    void aWorkspaceOverItsBurstIsAnswered429WithRetryAfterAndOtherWorkspacesAreUnaffected() throws Exception {
        limit.settings(rate(60, 3, Map.of()));
        var busy = createUser(createTenant().id(), "ADMIN");
        var quiet = createUser(createTenant().id(), "PLANNER");
        for (int i = 0; i < 3; i++) version(busy).andExpect(status().isOk());

        var refused = version(busy)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.code").value("WORKSPACE_RATE_LIMITED"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andReturn();
        // The problem carries the same correlation id as the response header, like every ApiErrors problem.
        String id = refused.getResponse().getHeader(RequestCorrelation.HEADER);
        assertThat(id).isNotBlank();
        assertThat(s.decode(refused.getResponse().getContentAsString())).containsEntry("requestId", id);

        version(quiet).andExpect(status().isOk());
        // Health probes are never limited, also for the throttled workspace's session.
        for (String probe : new String[] {"/api/health", "/api/health/live", "/api/health/ready"})
            mvc.perform(get(probe).with(as(busy))).andExpect(status().isOk());

        // One token a second: waiting the Retry-After is always enough (a refused request took nothing).
        advance(SECOND);
        version(busy).andExpect(status().isOk());
        version(busy).andExpect(status().isTooManyRequests());
    }

    @Test
    void theLimitIsRecordedOncePerIntervalInTheWorkspaceAuditTrailAndThePlatformAudit() throws Exception {
        limit.settings(rate(60, 1, Map.of()));
        var tenant = createTenant().id();
        var user = createUser(tenant, "PLANNER");
        version(user).andExpect(status().isOk());
        for (int i = 0; i < 4; i++) version(user).andExpect(status().isTooManyRequests());

        assertThat(rows(
                        "SELECT actor_id, reference, detail FROM audit_events WHERE tenant_id=? AND action='WORKSPACE_RATE_LIMITED'",
                        tenant))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row).containsEntry("actor_id", user.id()).containsEntry("reference", "Request limit");
                    assertThat(str(row, "detail")).contains("More than 60 requests a minute");
                });
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action='WORKSPACE_RATE_LIMITED' AND operator_id IS NULL",
                        tenant))
                .isEqualTo(1);

        // After the audit interval (10 minutes) the next refusal is recorded again.
        advance(TimeUnit.MINUTES.toNanos(10) + SECOND);
        version(user).andExpect(status().isOk());
        version(user).andExpect(status().isTooManyRequests());
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action='WORKSPACE_RATE_LIMITED'",
                        tenant))
                .isEqualTo(2);
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action='WORKSPACE_RATE_LIMITED'",
                        tenant))
                .isEqualTo(2);
    }

    @Test
    void perWorkspaceOverridesScaleTheBucketAndZeroExemptsAWorkspace() throws Exception {
        var exempt = createUser(createTenant().id(), "ADMIN");
        var faster = createUser(createTenant().id(), "ADMIN");
        limit.settings(rate(60, 1, Map.of(exempt.tenant(), 0, faster.tenant(), 120)));
        for (int i = 0; i < 10; i++) version(exempt).andExpect(status().isOk());
        // 120 a minute against the default 60 with a burst of 1: a bucket of 2.
        version(faster).andExpect(status().isOk());
        version(faster).andExpect(status().isOk());
        version(faster).andExpect(status().isTooManyRequests());
    }

    @Test
    void signedOutRequestsAndAWorkspaceWithTheLimitSwitchedOffAreNotLimited() throws Exception {
        limit.settings(rate(60, 1, Map.of()));
        for (int i = 0; i < 5; i++) mvc.perform(get("/api/auth/config")).andExpect(status().isOk());
        assertThat(limit.admit(null)).isZero();

        limit.settings(new OperationsSettings.RateLimit(false, 60, 1, 10_000, Duration.ofMinutes(10), Map.of()));
        var user = createUser(createTenant().id(), "ADMIN");
        for (int i = 0; i < 5; i++) version(user).andExpect(status().isOk());
        assertThat(limit.enabled()).isFalse();
    }

    @Test
    void theBucketRefillsContinuouslyAndARefusedRequestTakesNothing() {
        limit.settings(rate(60, 2, Map.of()));
        String workspace = createTenant().id();
        long refused = (Long) limit.describe().get("refusedSinceStart");
        assertThat(limit.admit(workspace)).isZero();
        assertThat(limit.admit(workspace)).isZero();
        assertThat(limit.admit(workspace)).isEqualTo(1);
        advance(SECOND / 2);
        assertThat(limit.admit(workspace))
                .as("half a token is not enough; Retry-After rounds up")
                .isEqualTo(1);
        assertThat(limit.admit(workspace)).isEqualTo(1);
        advance(SECOND / 2);
        assertThat(limit.admit(workspace)).isZero();
        assertThat(limit.admit(workspace)).isEqualTo(1);
        // A long pause refills the bucket to its size, never beyond it.
        advance(TimeUnit.HOURS.toNanos(1));
        assertThat(limit.admit(workspace)).isZero();
        assertThat(limit.admit(workspace)).isZero();
        assertThat(limit.admit(workspace)).isEqualTo(1);
        assertThat((Long) limit.describe().get("refusedSinceStart")).isEqualTo(refused + 5);
    }

    @Test
    void theBucketTableIsBoundedAndFailsOpenUntilIdleBucketsAreDropped() {
        limit.settings(new OperationsSettings.RateLimit(true, 60, 1, 2, Duration.ofMinutes(10), Map.of()));
        String first = createTenant().id();
        String second = createTenant().id();
        String third = createTenant().id();
        long untracked = (Long) limit.describe().get("untrackedSinceStart");
        assertThat(limit.admit(first)).isZero();
        assertThat(limit.admit(second)).isZero();
        // The table is full of busy buckets: the third workspace is let through, never locked out by the others.
        assertThat(limit.admit(third)).isZero();
        assertThat(limit.admit(third)).isZero();
        assertThat((Long) limit.describe().get("untrackedSinceStart")).isEqualTo(untracked + 2);
        assertThat(limit.describe()).containsEntry("bucketsTracked", 2).containsEntry("bucketsCap", 2);

        // Once the busy buckets have refilled (idle), they are dropped and the third workspace is limited normally.
        advance(2 * SECOND);
        assertThat(limit.admit(third)).isZero();
        assertThat(limit.admit(third)).isEqualTo(1);
    }
}
