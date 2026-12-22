package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lk.dexlanka.erp.operations.LogContext;
import lk.dexlanka.erp.operations.RequestMetrics;
import lk.dexlanka.erp.operations.WorkspaceRateLimit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * MB-14a: the logging context of a request ({@code requestId}, {@code route}, {@code tenantId}, {@code userId}), its
 * clean-up, the request counters and the request limit's filter ({@link RequestRateLimit}: which bucket is asked, the
 * 429 answer, what is never limited), filter by filter. Plain unit test with mock servlet objects.
 */
class RequestLogContextTest {
    private final Actor actor = new Actor("user-1", "tenant-1", "planner@example.test", "Planner", "PLANNER");

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        MDC.clear();
    }

    private static void signIn(UserDetails principal) {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
    }

    private static MockHttpServletRequest request(String path) {
        var req = new MockHttpServletRequest("GET", path);
        req.setRequestURI(path);
        return req;
    }

    /** The logging context now (an empty map when there is none). */
    private static Map<String, String> logContext() {
        var copy = MDC.getCopyOfContextMap();
        return copy == null ? new HashMap<>() : new HashMap<>(copy);
    }

    /** A chain that records the logging context it ran with. */
    private static FilterChain capturing(AtomicReference<Map<String, String>> seen) {
        return (req, res) -> seen.set(logContext());
    }

    @Test
    void theCorrelationFilterSetsRequestIdAndRouteWithoutTheQueryStringAndClearsThemAfterwards() throws Exception {
        var metrics = mock(RequestMetrics.class);
        var filter = new RequestCorrelation(new TrustedProxies("127.0.0.0/8,::1"), metrics);
        var req = request("/api/inventory/lots/42");
        req.setQueryString("token=secret-value");
        req.addHeader(RequestCorrelation.HEADER, "edge-request-0001");
        var res = new MockHttpServletResponse();
        var seen = new AtomicReference<Map<String, String>>();

        filter.doFilter(req, res, (rq, rs) -> {
            RequestCorrelation.identify((HttpServletRequest) rq, RequestMetrics.Caller.WORKSPACE, "tenant-1", "user-1");
            seen.set(logContext());
        });

        assertThat(seen.get())
                .containsEntry(LogContext.REQUEST_ID, "edge-request-0001")
                .containsEntry(LogContext.ROUTE, "GET /api/inventory/lots/42")
                .containsEntry(LogContext.TENANT_ID, "tenant-1")
                .containsEntry(LogContext.USER_ID, "user-1");
        assertThat(seen.get().toString()).doesNotContain("secret-value");
        assertThat(res.getHeader(RequestCorrelation.HEADER)).isEqualTo("edge-request-0001");
        for (String key :
                new String[] {LogContext.REQUEST_ID, LogContext.ROUTE, LogContext.TENANT_ID, LogContext.USER_ID})
            assertThat(MDC.get(key)).as(key + " after the request").isNull();
        verify(metrics).record(eq(RequestMetrics.Caller.WORKSPACE), eq("tenant-1"), eq(200), anyLong());
    }

    @Test
    void healthProbesAreNotCountedAndLongPathsAreCut() throws Exception {
        var metrics = mock(RequestMetrics.class);
        var filter = new RequestCorrelation(new TrustedProxies("127.0.0.0/8,::1"), metrics);
        for (String probe : new String[] {"/api/health", "/api/health/live", "/api/health/ready"})
            filter.doFilter(request(probe), new MockHttpServletResponse(), (rq, rs) -> {});
        verify(metrics, never()).record(any(), any(), anyInt(), anyLong());

        var seen = new AtomicReference<Map<String, String>>();
        filter.doFilter(request("/api/" + "x".repeat(400)), new MockHttpServletResponse(), capturing(seen));
        assertThat(seen.get().get(LogContext.ROUTE))
                .startsWith("GET /api/x")
                .endsWith("...")
                .hasSize("GET ".length() + RequestCorrelation.ROUTE_PATH_MAX + 3);
        verify(metrics).record(eq(RequestMetrics.Caller.SIGNED_OUT), isNull(), eq(200), anyLong());
        assertThat(RequestCorrelation.isHealthProbe("/api/healthy")).isFalse();
    }

    @Test
    void anInboundIdWithALineBreakOrOverlongOrFromAnUntrustedClientIsReplaced() throws Exception {
        var filter = new RequestCorrelation(new TrustedProxies("127.0.0.0/8,::1"), mock(RequestMetrics.class));
        for (String bad : new String[] {
            "edge-request-0003\r\nX-Injected: yes",
            "edge-request-0003\n",
            "edge-request-0003\r",
            "a" + "b".repeat(128),
            "x".repeat(10_000)
        }) {
            var req = request("/api/orders");
            req.addHeader(RequestCorrelation.HEADER, bad);
            var res = new MockHttpServletResponse();
            var seen = new AtomicReference<Map<String, String>>();
            filter.doFilter(req, res, capturing(seen));
            String id = res.getHeader(RequestCorrelation.HEADER);
            assertThat(id)
                    .as("replaced: " + bad.length() + " characters")
                    .isNotEqualTo(bad)
                    .matches("[0-9a-f-]{36}");
            assertThat(seen.get()).containsEntry(LogContext.REQUEST_ID, id);
            assertThat(RequestCorrelation.requestId(req)).isEqualTo(id);
        }

        // A well-formed id sent straight from a client (not through a trusted proxy) is replaced too.
        var direct = request("/api/orders");
        direct.setRemoteAddr("203.0.113.7");
        direct.addHeader(RequestCorrelation.HEADER, "client-chosen-0001");
        var res = new MockHttpServletResponse();
        filter.doFilter(direct, res, (rq, rs) -> {});
        assertThat(res.getHeader(RequestCorrelation.HEADER))
                .isNotEqualTo("client-chosen-0001")
                .matches("[0-9a-f-]{36}");

        // Through a trusted proxy it is kept; with no trusted proxy configured it never is.
        var proxied = request("/api/orders");
        proxied.setRemoteAddr("127.0.0.1");
        proxied.addHeader(RequestCorrelation.HEADER, "edge-request-0004");
        var kept = new MockHttpServletResponse();
        filter.doFilter(proxied, kept, (rq, rs) -> {});
        assertThat(kept.getHeader(RequestCorrelation.HEADER)).isEqualTo("edge-request-0004");
        var untrusting = new RequestCorrelation(new TrustedProxies(""), mock(RequestMetrics.class));
        assertThat(untrusting.inboundId("edge-request-0004", "127.0.0.1")).isNotEqualTo("edge-request-0004");
    }

    @Test
    void theLoggingContextIsClearedWhenTheFilterChainThrows() throws Exception {
        var filter = new RequestCorrelation(new TrustedProxies("127.0.0.0/8,::1"), mock(RequestMetrics.class));
        FilterChain failing = (rq, rs) -> {
            RequestCorrelation.identify((HttpServletRequest) rq, RequestMetrics.Caller.WORKSPACE, "tenant-1", "user-1");
            throw new IllegalStateException("chain failure (test)");
        };

        // Not committed yet: answered as a 500 problem carrying the id, and the context is gone afterwards.
        var res = new MockHttpServletResponse();
        filter.doFilter(request("/api/orders"), res, failing);
        assertThat(res.getStatus()).isEqualTo(500);
        assertThat(res.getContentAsString()).contains("\"requestId\":\"" + res.getHeader(RequestCorrelation.HEADER));
        assertNoLoggingContext();

        // Already committed: the exception goes on to the container, and the context is still cleared.
        var committed = new MockHttpServletResponse();
        committed.setCommitted(true);
        assertThatThrownBy(() -> filter.doFilter(request("/api/orders"), committed, failing))
                .isInstanceOf(IllegalStateException.class);
        assertNoLoggingContext();
    }

    private static void assertNoLoggingContext() {
        for (String key :
                new String[] {LogContext.REQUEST_ID, LogContext.ROUTE, LogContext.TENANT_ID, LogContext.USER_ID})
            assertThat(MDC.get(key)).as(key + " after the request").isNull();
    }

    @Test
    void aWorkspaceUserIsNamedInTheLoggingContext() throws Exception {
        signIn(new ErpUser(actor, "unused"));
        var req = request("/api/orders");
        var seen = new AtomicReference<Map<String, String>>();

        new WorkspaceRequestContext().doFilter(req, new MockHttpServletResponse(), capturing(seen));

        assertThat(seen.get())
                .containsEntry(LogContext.TENANT_ID, "tenant-1")
                .containsEntry(LogContext.USER_ID, "user-1");
        assertThat(seen.get().values()).doesNotContain(actor.email());
        assertThat(req.getAttribute(RequestCorrelation.CALLER)).isEqualTo(RequestMetrics.Caller.WORKSPACE);
        assertThat(req.getAttribute(RequestCorrelation.WORKSPACE)).isEqualTo("tenant-1");
    }

    @Test
    void operatorsAndSignedOutRequestsAreIdentifiedWithoutAWorkspace() throws Exception {
        var seen = new AtomicReference<Map<String, String>>();
        var operator = new Operator("operator-1", "operator@example.test", "Platform operator");
        signIn(new OperatorUser(operator, "unused", 0));
        var operatorRequest = request("/api/operator/metrics");
        new WorkspaceRequestContext().doFilter(operatorRequest, new MockHttpServletResponse(), capturing(seen));
        assertThat(seen.get()).containsEntry(LogContext.USER_ID, "operator-1").doesNotContainKey(LogContext.TENANT_ID);
        assertThat(operatorRequest.getAttribute(RequestCorrelation.CALLER)).isEqualTo(RequestMetrics.Caller.PLATFORM);

        signInAnonymously();
        var anonymous = request("/api/auth/config");
        new WorkspaceRequestContext().doFilter(anonymous, new MockHttpServletResponse(), capturing(seen));
        assertThat(seen.get()).doesNotContainKeys(LogContext.USER_ID, LogContext.TENANT_ID);
        assertThat(anonymous.getAttribute(RequestCorrelation.CALLER)).isEqualTo(RequestMetrics.Caller.SIGNED_OUT);
    }

    private static void signInAnonymously() {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        SecurityContextHolder.setContext(context);
    }

    private static WorkspaceRateLimit enabledLimit() {
        var limit = mock(WorkspaceRateLimit.class);
        when(limit.enabled()).thenReturn(true);
        return limit;
    }

    @Test
    void aSignedInUserIsAdmittedByTheirOwnAndTheWorkspaceBucket() throws Exception {
        var limit = enabledLimit();
        when(limit.admitUser(any(), any())).thenReturn(new WorkspaceRateLimit.Decision(0, null));
        signIn(new ErpUser(actor, "unused"));
        var req = request("/api/orders");
        var session = new MockHttpSession();
        req.setSession(session);
        var reached = new AtomicBoolean();

        new RequestRateLimit(limit).doFilter(req, new MockHttpServletResponse(), (rq, rs) -> reached.set(true));

        assertThat(reached.get()).isTrue();
        verify(limit).admitUser(actor, session.getId());
        verify(limit, never()).admitSession(any(), any());
    }

    @Test
    void overTheUserLimitTheRequestIsAnswered429WithRetryAfterAndNeverReachesTheChain() throws Exception {
        var limit = enabledLimit();
        when(limit.admitUser(any(), any()))
                .thenReturn(new WorkspaceRateLimit.Decision(7, WorkspaceRateLimit.Scope.USER));
        signIn(new ErpUser(actor, "unused"));
        var req = request("/api/orders");
        req.setAttribute(RequestCorrelation.ID, "edge-request-0002");
        var res = new MockHttpServletResponse();
        var reached = new AtomicBoolean();

        new RequestRateLimit(limit).doFilter(req, res, (rq, rs) -> reached.set(true));

        assertThat(reached.get()).isFalse();
        assertThat(res.getStatus()).isEqualTo(429);
        assertThat(res.getHeader("Retry-After")).isEqualTo("7");
        assertThat(res.getContentType()).startsWith("application/problem+json");
        assertThat(res.getContentAsString())
                .contains("\"code\":\"" + RequestRateLimit.USER_CODE + "\"")
                .contains("\"message\":\"" + RequestRateLimit.USER_MESSAGE + "\"")
                .contains("\"status\":429")
                .contains("\"requestId\":\"edge-request-0002\"");
        // Counted as the workspace's throttled request.
        assertThat(req.getAttribute(RequestCorrelation.CALLER)).isEqualTo(RequestMetrics.Caller.WORKSPACE);
        assertThat(req.getAttribute(RequestCorrelation.WORKSPACE)).isEqualTo("tenant-1");
    }

    @Test
    void overTheWorkspaceLimitTheBodyNamesTheWorkspace() throws Exception {
        var limit = enabledLimit();
        when(limit.admitUser(any(), any()))
                .thenReturn(new WorkspaceRateLimit.Decision(3, WorkspaceRateLimit.Scope.WORKSPACE));
        signIn(new ErpUser(actor, "unused"));
        var res = new MockHttpServletResponse();

        new RequestRateLimit(limit).doFilter(request("/api/orders"), res, (rq, rs) -> {});

        assertThat(res.getStatus()).isEqualTo(429);
        assertThat(res.getHeader("Retry-After")).isEqualTo("3");
        assertThat(res.getContentAsString())
                .contains("\"code\":\"" + RequestRateLimit.WORKSPACE_CODE + "\"")
                .doesNotContain("requestId");
    }

    @Test
    void aSessionStillFinishingItsSignInIsLimitedOnItsOwn() throws Exception {
        var limit = enabledLimit();
        when(limit.admitSession(any(), any())).thenReturn(new WorkspaceRateLimit.Decision(0, null));
        signIn(new ErpUser(actor, "unused"));

        var pending = new MockHttpSession();
        pending.setAttribute(MfaService.PENDING, System.currentTimeMillis());
        var req = request("/api/orders");
        req.setSession(pending);
        new RequestRateLimit(limit).doFilter(req, new MockHttpServletResponse(), (rq, rs) -> {});
        verify(limit).admitSession(actor, pending.getId());

        var passwordChange = new MockHttpSession();
        RequestRateLimit.markSessionScoped(passwordChange, true);
        var second = request("/api/orders");
        second.setSession(passwordChange);
        new RequestRateLimit(limit).doFilter(second, new MockHttpServletResponse(), (rq, rs) -> {});
        verify(limit).admitSession(actor, passwordChange.getId());
        verify(limit, never()).admitUser(any(), any());

        // The mark goes once the gate is gone.
        RequestRateLimit.markSessionScoped(passwordChange, false);
        assertThat(passwordChange.getAttribute(RequestRateLimit.SESSION_SCOPED)).isNull();
    }

    @Test
    void healthProbesTheAccountRoutesOperatorsAndSignedOutRequestsAreNeverLimited() throws Exception {
        var limit = enabledLimit();
        when(limit.admitUser(any(), any()))
                .thenReturn(new WorkspaceRateLimit.Decision(7, WorkspaceRateLimit.Scope.USER));
        when(limit.admitSession(any(), any()))
                .thenReturn(new WorkspaceRateLimit.Decision(7, WorkspaceRateLimit.Scope.SESSION));

        signIn(new ErpUser(actor, "unused"));
        for (String path : new String[] {
            "/api/health",
            "/api/health/live",
            "/api/health/ready",
            "/api/auth/me",
            "/api/auth/csrf",
            "/api/auth/logout",
            "/api/auth/password",
            "/api/auth/mfa/verify"
        }) {
            var res = new MockHttpServletResponse();
            var reached = new AtomicBoolean();
            new RequestRateLimit(limit).doFilter(request(path), res, (rq, rs) -> reached.set(true));
            assertThat(reached.get()).as(path).isTrue();
            assertThat(res.getStatus()).as(path).isEqualTo(200);
        }
        assertThat(RequestRateLimit.exempt("/api/authority")).isFalse();
        assertThat(RequestRateLimit.exempt("/api/auth")).isTrue();

        var operator = new Operator("operator-1", "operator@example.test", "Platform operator");
        signIn(new OperatorUser(operator, "unused", 0));
        var operatorResponse = new MockHttpServletResponse();
        new RequestRateLimit(limit).doFilter(request("/api/operator/metrics"), operatorResponse, (rq, rs) -> {});
        assertThat(operatorResponse.getStatus()).isEqualTo(200);

        signInAnonymously();
        var anonymousResponse = new MockHttpServletResponse();
        new RequestRateLimit(limit).doFilter(request("/api/orders"), anonymousResponse, (rq, rs) -> {});
        assertThat(anonymousResponse.getStatus()).isEqualTo(200);

        verify(limit, never()).admitUser(any(), any());
        verify(limit, never()).admitSession(any(), any());
    }

    @Test
    void aSwitchedOffLimitIsNeverAsked() throws Exception {
        var limit = mock(WorkspaceRateLimit.class);
        when(limit.enabled()).thenReturn(false);
        signIn(new ErpUser(actor, "unused"));
        new RequestRateLimit(limit).doFilter(request("/api/orders"), new MockHttpServletResponse(), (rq, rs) -> {});
        verify(limit, never()).admitUser(any(), any());
    }
}
