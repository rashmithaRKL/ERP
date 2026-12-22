package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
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
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;

/**
 * MB-14a: the logging context of a request ({@code requestId}, {@code route}, {@code tenantId}, {@code userId}), its
 * clean-up, the request counters and the 429 answer of the per-workspace limit, filter by filter. Plain unit test with
 * mock servlet objects.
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
    void aWorkspaceUserIsNamedInTheLoggingContextAndAdmittedByTheLimit() throws Exception {
        var limit = mock(WorkspaceRateLimit.class);
        when(limit.admit(anyString(), any())).thenReturn(0L);
        signIn(new ErpUser(actor, "unused"));
        var req = request("/api/orders");
        var seen = new AtomicReference<Map<String, String>>();

        new WorkspaceRequestContext(limit).doFilter(req, new MockHttpServletResponse(), capturing(seen));

        assertThat(seen.get())
                .containsEntry(LogContext.TENANT_ID, "tenant-1")
                .containsEntry(LogContext.USER_ID, "user-1");
        assertThat(seen.get().values()).doesNotContain(actor.email());
        assertThat(req.getAttribute(RequestCorrelation.CALLER)).isEqualTo(RequestMetrics.Caller.WORKSPACE);
        assertThat(req.getAttribute(RequestCorrelation.WORKSPACE)).isEqualTo("tenant-1");
        verify(limit).admit("tenant-1", actor);
    }

    @Test
    void overTheLimitTheRequestIsAnswered429WithRetryAfterAndNeverReachesTheChain() throws Exception {
        var limit = mock(WorkspaceRateLimit.class);
        when(limit.admit(anyString(), any())).thenReturn(7L);
        signIn(new ErpUser(actor, "unused"));
        var req = request("/api/orders");
        req.setAttribute(RequestCorrelation.ID, "edge-request-0002");
        var res = new MockHttpServletResponse();
        var reached = new AtomicBoolean();

        new WorkspaceRequestContext(limit).doFilter(req, res, (rq, rs) -> reached.set(true));

        assertThat(reached.get()).isFalse();
        assertThat(res.getStatus()).isEqualTo(429);
        assertThat(res.getHeader("Retry-After")).isEqualTo("7");
        assertThat(res.getContentType()).startsWith("application/problem+json");
        assertThat(res.getContentAsString())
                .contains("\"code\":\"" + WorkspaceRequestContext.CODE + "\"")
                .contains("\"status\":429")
                .contains("\"requestId\":\"edge-request-0002\"");
    }

    @Test
    void healthProbesOperatorsAndSignedOutRequestsAreNeverLimited() throws Exception {
        var limit = mock(WorkspaceRateLimit.class);
        when(limit.admit(anyString(), any())).thenReturn(7L);
        var seen = new AtomicReference<Map<String, String>>();

        signIn(new ErpUser(actor, "unused"));
        var probe = new MockHttpServletResponse();
        new WorkspaceRequestContext(limit).doFilter(request("/api/health/ready"), probe, capturing(seen));
        assertThat(probe.getStatus()).isEqualTo(200);

        var operator = new Operator("operator-1", "operator@example.test", "Platform operator");
        signIn(new OperatorUser(operator, "unused", 0));
        var operatorRequest = request("/api/operator/metrics");
        new WorkspaceRequestContext(limit).doFilter(operatorRequest, new MockHttpServletResponse(), capturing(seen));
        assertThat(seen.get()).containsEntry(LogContext.USER_ID, "operator-1").doesNotContainKey(LogContext.TENANT_ID);
        assertThat(operatorRequest.getAttribute(RequestCorrelation.CALLER)).isEqualTo(RequestMetrics.Caller.PLATFORM);

        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        SecurityContextHolder.setContext(context);
        var anonymous = request("/api/auth/config");
        new WorkspaceRequestContext(limit).doFilter(anonymous, new MockHttpServletResponse(), capturing(seen));
        assertThat(seen.get()).doesNotContainKeys(LogContext.USER_ID, LogContext.TENANT_ID);
        assertThat(anonymous.getAttribute(RequestCorrelation.CALLER)).isEqualTo(RequestMetrics.Caller.SIGNED_OUT);

        verify(limit, never()).admit(anyString(), any());
    }
}
