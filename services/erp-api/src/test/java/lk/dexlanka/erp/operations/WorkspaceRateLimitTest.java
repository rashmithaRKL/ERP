package lk.dexlanka.erp.operations;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
import lk.dexlanka.erp.platform.ErpUser;
import lk.dexlanka.erp.platform.RequestCorrelation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.ResultActions;

/**
 * MB-14a: the request limit (token buckets per user, per workspace and per session) through the real security filter
 * chain. The test profile switches the limit off for every other class; each test here switches it on with its own
 * small numbers and a controlled clock, and restores the settings afterwards (the bean is shared by the cached
 * context).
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

    /** Workspace and user buckets alike: a lone user reaches their own limit first. */
    private static OperationsSettings.RateLimit rate(int perMinute, int burst, Map<String, Integer> workspaces) {
        return rate(perMinute, burst, perMinute, burst, false, workspaces);
    }

    private static OperationsSettings.RateLimit rate(
            int perMinute,
            int burst,
            int userPerMinute,
            int userBurst,
            boolean perSession,
            Map<String, Integer> workspaces) {
        return new OperationsSettings.RateLimit(
                true,
                perMinute,
                burst,
                userPerMinute,
                userBurst,
                perSession,
                10_000,
                10_000,
                Duration.ofMinutes(10),
                workspaces);
    }

    private ResultActions version(Actor actor) throws Exception {
        return mvc.perform(get("/api/version").with(as(actor)));
    }

    private ResultActions version(MockHttpSession session) throws Exception {
        return mvc.perform(get("/api/version").session(session));
    }

    private void advance(long nanos) {
        now.addAndGet(nanos);
    }

    /** A signed-in session of {@code actor}, as the session store keeps it after a password sign-in. */
    private static MockHttpSession session(Actor actor) {
        var principal = new ErpUser(actor, "unused");
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        return session;
    }

    @Test
    void aWorkspaceOverItsBurstIsAnswered429WithRetryAfterAndOtherWorkspacesAreUnaffected() throws Exception {
        limit.settings(rate(60, 3, 60, 2, false, Map.of()));
        String tenant = createTenant().id();
        var first = createUser(tenant, "ADMIN");
        var second = createUser(tenant, "PLANNER");
        var quiet = createUser(createTenant().id(), "PLANNER");
        version(first).andExpect(status().isOk());
        version(first).andExpect(status().isOk());
        version(second).andExpect(status().isOk());

        // The second user still has a token of their own, but the workspace has none left.
        var refused = version(second)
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
        // Health probes are never limited, also for the throttled workspace's users.
        for (String probe : new String[] {"/api/health", "/api/health/live", "/api/health/ready"})
            mvc.perform(get(probe).with(as(second))).andExpect(status().isOk());

        // One token a second: waiting the Retry-After is always enough (the refused request took nothing, not even
        // the second user's own token).
        advance(SECOND);
        version(second).andExpect(status().isOk());
        version(second).andExpect(status().isTooManyRequests());
    }

    @Test
    void oneUserReachesTheirOwnLimitFirstAndCannotStarveTheirColleagues() throws Exception {
        limit.settings(rate(60, 10, 60, 3, false, Map.of()));
        String tenant = createTenant().id();
        var busy = createUser(tenant, "PLANNER");
        var colleague = createUser(tenant, "WAREHOUSE");
        for (int i = 0; i < 3; i++) version(busy).andExpect(status().isOk());
        for (int i = 0; i < 5; i++)
            version(busy)
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("USER_RATE_LIMITED"))
                    .andExpect(header().string("Retry-After", "1"));

        // The busy user's refused requests took nothing from the workspace: 7 of its 10 tokens are left.
        for (int i = 0; i < 3; i++) version(colleague).andExpect(status().isOk());
        version(colleague).andExpect(jsonPath("$.code").value("USER_RATE_LIMITED"));

        // Recorded once per user in the workspace audit trail, naming the user; not in the platform audit.
        var recorded = rows(
                "SELECT actor_id, reference, detail FROM audit_events WHERE tenant_id=? AND action='USER_RATE_LIMITED'",
                tenant);
        assertThat(recorded)
                .extracting(row -> row.get("actor_id"))
                .containsExactlyInAnyOrder(busy.id(), colleague.id());
        assertThat(recorded).allSatisfy(row -> {
            assertThat(row).containsEntry("reference", "Request limit");
            assertThat(str(row, "detail")).contains("from one user");
        });
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action IN ('USER_RATE_LIMITED','WORKSPACE_RATE_LIMITED')",
                        tenant))
                .isZero();
    }

    @Test
    void theAccountRoutesAreNeverLimitedSoIdentityAndTheCodeStepAlwaysAnswer() throws Exception {
        limit.settings(rate(60, 1, Map.of()));
        var user = createUser(createTenant().id(), "PLANNER");
        var session = session(user);
        version(session).andExpect(status().isOk());
        version(session).andExpect(status().isTooManyRequests());

        for (int i = 0; i < 5; i++) {
            mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk());
            mvc.perform(get("/api/auth/csrf").session(session)).andExpect(status().isOk());
        }
        int verify = mvc.perform(post("/api/auth/mfa/verify")
                        .session(session)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"000000\"}"))
                .andReturn()
                .getResponse()
                .getStatus();
        assertThat(verify).as("the two-step code route is not rate limited").isNotEqualTo(429);
        version(session).andExpect(status().isTooManyRequests());
    }

    @Test
    void aSessionThatMustChangeItsPasswordIsLimitedOnItsOwnNotByItsWorkspace() throws Exception {
        limit.settings(rate(60, 4, 60, 3, false, Map.of()));
        String tenant = createTenant().id();
        var temporary = createUser(tenant, "PLANNER");
        var colleague = createUser(tenant, "PLANNER");
        update("UPDATE users SET must_change_password=true WHERE id=?", temporary.id());
        var session = session(temporary);

        // The first request finds the gate (one workspace token); from then on the session has its own bucket.
        version(session)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        for (int i = 0; i < 3; i++) version(session).andExpect(status().isForbidden());
        for (int i = 0; i < 10; i++)
            version(session)
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("USER_RATE_LIMITED"));
        // The password-change route itself still answers.
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk());

        // Three of the workspace's four tokens are left for the colleague.
        for (int i = 0; i < 3; i++) version(colleague).andExpect(status().isOk());
    }

    @Test
    void inTheHostedDemoEverySessionHasItsOwnBucketEvenForTheSamePersona() throws Exception {
        limit.settings(rate(60, 2, 60, 2, true, Map.of()));
        var persona = createUser(createTenant().id(), "ADMIN");
        var visitor = session(persona);
        var other = session(persona);
        version(visitor).andExpect(status().isOk());
        version(visitor).andExpect(status().isOk());
        version(visitor)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("USER_RATE_LIMITED"));
        // Same user, same workspace, another session: unaffected.
        version(other).andExpect(status().isOk());
        version(other).andExpect(status().isOk());
        assertThat((Long) limit.describe().get("refusedSessionsSinceStart")).isPositive();
        assertThat(limit.describe()).containsEntry("perSession", true);
    }

    @Test
    void theLimitIsRecordedOncePerIntervalInTheWorkspaceAuditTrailAndThePlatformAudit() throws Exception {
        limit.settings(rate(60, 1, 60, 1, false, Map.of()));
        var tenant = createTenant().id();
        var first = createUser(tenant, "PLANNER");
        version(first).andExpect(status().isOk());
        // The workspace's only token is gone; every other user of it is refused by the workspace bucket.
        for (int i = 0; i < 4; i++)
            version(createUser(tenant, "PLANNER"))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value("WORKSPACE_RATE_LIMITED"));

        assertThat(rows(
                        "SELECT reference, detail FROM audit_events WHERE tenant_id=? AND action='WORKSPACE_RATE_LIMITED'",
                        tenant))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row).containsEntry("reference", "Request limit");
                    assertThat(str(row, "detail")).contains("More than 60 requests a minute");
                });
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action='WORKSPACE_RATE_LIMITED' AND operator_id IS NULL",
                        tenant))
                .isEqualTo(1);

        // After the audit interval (10 minutes) the next refusal is recorded again.
        advance(TimeUnit.MINUTES.toNanos(10) + SECOND);
        var late = createUser(tenant, "PLANNER");
        version(late).andExpect(status().isOk());
        version(createUser(tenant, "PLANNER")).andExpect(status().isTooManyRequests());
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
    void perWorkspaceOverridesScaleTheBucketsAndZeroExemptsAWorkspaceAndItsUsers() throws Exception {
        var exempt = createUser(createTenant().id(), "ADMIN");
        var faster = createUser(createTenant().id(), "ADMIN");
        limit.settings(rate(60, 1, Map.of(exempt.tenant(), 0, faster.tenant(), 120)));
        for (int i = 0; i < 10; i++) version(exempt).andExpect(status().isOk());
        // 120 a minute against the default 60 with a burst of 1: buckets of 2 (the user's scales too).
        version(faster).andExpect(status().isOk());
        version(faster).andExpect(status().isOk());
        version(faster).andExpect(status().isTooManyRequests());
    }

    @Test
    void signedOutRequestsAndAWorkspaceWithTheLimitSwitchedOffAreNotLimited() throws Exception {
        limit.settings(rate(60, 1, Map.of()));
        for (int i = 0; i < 5; i++) mvc.perform(get("/api/auth/config")).andExpect(status().isOk());
        assertThat(limit.admit(null)).isZero();
        assertThat(limit.admitUser(null, null).admitted()).isTrue();

        limit.settings(new OperationsSettings.RateLimit(
                false, 60, 1, 60, 1, false, 10_000, 10_000, Duration.ofMinutes(10), Map.of()));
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
    void aUserTokenIsGivenBackWhenTheWorkspaceRefusesAndUsersAreIsolated() {
        // The workspace refills ten times faster than a user: 10 a second against 1, buckets of 2 each.
        limit.settings(rate(600, 2, 60, 2, false, Map.of()));
        String tenant = createTenant().id();
        var a = new Actor(id(), tenant, "a@example.test", "A", "PLANNER");
        var b = new Actor(id(), tenant, "b@example.test", "B", "PLANNER");
        assertThat(limit.admitUser(a, null).admitted()).isTrue();
        assertThat(limit.admitUser(b, null).admitted()).isTrue();
        // The workspace is empty; a still has a token of its own, which the refusal must not take.
        var refused = limit.admitUser(a, null);
        assertThat(refused.scope()).isEqualTo(WorkspaceRateLimit.Scope.WORKSPACE);
        assertThat(refused.retryAfter()).isEqualTo(1);
        // 200 ms: the workspace is full again (2), each user gained a fifth of a token.
        advance(SECOND / 5);
        assertThat(limit.admitUser(a, null).admitted())
                .as("a's token was given back (1.2 now, not 0.2)")
                .isTrue();
        assertThat(limit.admitUser(a, null).scope())
                .as("a is out of tokens of its own while the workspace still has one")
                .isEqualTo(WorkspaceRateLimit.Scope.USER);
        assertThat(limit.admitUser(b, null).admitted())
                .as("b is unaffected by a")
                .isTrue();

        // Session buckets never touch the workspace's.
        String other = createTenant().id();
        var c = new Actor(id(), other, "c@example.test", "C", "PLANNER");
        assertThat(limit.admitSession(c, "session-1").admitted()).isTrue();
        assertThat(limit.admitSession(c, "session-1").admitted()).isTrue();
        assertThat(limit.admitSession(c, "session-1").scope()).isEqualTo(WorkspaceRateLimit.Scope.SESSION);
        assertThat(limit.admitSession(c, "session-2").admitted()).isTrue();
        assertThat(limit.admit(other)).isZero();
        assertThat(limit.admit(other)).isZero();
    }

    @Test
    void theBucketTablesAreBoundedAndFailOpenUntilIdleBucketsAreDropped() {
        limit.settings(
                new OperationsSettings.RateLimit(true, 60, 1, 60, 1, false, 2, 2, Duration.ofMinutes(10), Map.of()));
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

        // Session buckets are bounded the same way.
        var actor = new Actor(id(), createTenant().id(), "s@example.test", "S", "PLANNER");
        assertThat(limit.admitSession(actor, "s1").admitted()).isTrue();
        assertThat(limit.admitSession(actor, "s2").admitted()).isTrue();
        assertThat(limit.admitSession(actor, "s3").admitted()).isTrue();
        assertThat(limit.admitSession(actor, "s3").admitted())
                .as("no room: let through")
                .isTrue();
        assertThat(limit.describe()).containsEntry("sessionBucketsTracked", 2);

        // Once the busy buckets have refilled (idle), they are dropped and the third workspace is limited normally.
        advance(2 * SECOND);
        assertThat(limit.admit(third)).isZero();
        assertThat(limit.admit(third)).isEqualTo(1);
    }
}
