package lk.dexlanka.erp.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import lk.dexlanka.erp.operations.RequestMetrics;
import lk.dexlanka.erp.operations.WorkspaceRateLimit;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * MB-14a: the request limit ({@link WorkspaceRateLimit}) of signed-in workspace users, in the security filter chain
 * right before {@link SessionGuard}. Over a limit the request is answered here with 429 (problem+json {@code detail} and
 * {@code message}, {@code code} {@value #WORKSPACE_CODE} or {@value #USER_CODE}, {@code requestId}, {@code Retry-After}
 * in seconds) and never reaches the session revalidation query or a controller.
 *
 * <p>Why before {@link SessionGuard} is safe: the principal is the one the server stored in the session (a client
 * cannot choose it), and the limit needs nothing the revalidation could change (no role, name or entitlement). A
 * revoked session spends at most one token of its own on the request where {@link SessionGuard} ends it; afterwards it
 * is signed out, and signed-out requests are never limited. In exchange, a principal over its limit costs no database
 * work at all.
 *
 * <ul>
 *   <li>A fully signed-in user: the user's bucket, then the workspace's ({@link WorkspaceRateLimit#admitUser}).
 *   <li>A session still finishing its sign-in (two-step code pending, or marked by {@link SessionGuard} while a password
 *       change or two-step set-up is required), and every session in the hosted demo: a bucket per session
 *       ({@link WorkspaceRateLimit#admitSession}), never the workspace's.
 *   <li>Never limited: health probes, {@code /api/auth/**} (so identity, sign-out, the two-step code and password
 *       change always answer; those routes have their own attempt limits), signed-out requests and platform operators.
 * </ul>
 *
 * <p>Added to the chain by {@link SecurityConfig}; deliberately not a Spring bean (like the other limit filters), so it
 * is not also registered as a servlet filter.
 */
class RequestRateLimit extends OncePerRequestFilter {
    static final String WORKSPACE_CODE = "WORKSPACE_RATE_LIMITED";
    static final String USER_CODE = "USER_RATE_LIMITED";
    static final String WORKSPACE_MESSAGE = "Your workspace is sending too many requests. Wait a moment and try again.";
    static final String USER_MESSAGE = "You are sending too many requests. Wait a moment and try again.";

    /**
     * Session attribute set by {@link SessionGuard} while the session may only use the password-change or two-step
     * set-up routes: such a session is limited on its own, like one whose two-step code is pending.
     */
    static final String SESSION_SCOPED = "dex.rateLimit.sessionScoped";

    private final WorkspaceRateLimit limit;

    RequestRateLimit(WorkspaceRateLimit limit) {
        this.limit = limit;
    }

    /** Health probes and the account routes, never limited. */
    static boolean exempt(String path) {
        return RequestCorrelation.isHealthProbe(path) || path.equals("/api/auth") || path.startsWith("/api/auth/");
    }

    /** Called by {@link SessionGuard} with the gates it found for this session's user. */
    static void markSessionScoped(HttpSession session, boolean scoped) {
        boolean marked = session.getAttribute(SESSION_SCOPED) != null;
        if (scoped && !marked) session.setAttribute(SESSION_SCOPED, Boolean.TRUE);
        else if (!scoped && marked) session.removeAttribute(SESSION_SCOPED);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        if (limit == null || !limit.enabled()) {
            chain.doFilter(req, res);
            return;
        }
        var auth = SecurityContextHolder.getContext().getAuthentication();
        String path = req.getRequestURI().substring(req.getContextPath().length());
        if (auth == null || !(auth.getPrincipal() instanceof ErpUser user) || exempt(path)) {
            chain.doFilter(req, res);
            return;
        }
        var actor = user.actor();
        WorkspaceRateLimit.Decision decision;
        try {
            var session = req.getSession(false);
            if (session != null
                    && (session.getAttribute(MfaService.PENDING) != null
                            || session.getAttribute(SESSION_SCOPED) != null)) {
                decision = limit.admitSession(actor, session.getId());
            } else {
                decision = limit.admitUser(actor, session == null ? null : session.getId());
            }
        } catch (IllegalStateException invalidated) {
            // The session ended under this request: SessionGuard treats it as signed out.
            chain.doFilter(req, res);
            return;
        }
        if (decision.admitted()) {
            chain.doFilter(req, res);
            return;
        }
        // Counted as the workspace's throttled request; SessionGuard has not run, so this identity is the session's.
        RequestCorrelation.identify(req, RequestMetrics.Caller.WORKSPACE, actor.tenant(), actor.id());
        boolean workspace = decision.scope() == WorkspaceRateLimit.Scope.WORKSPACE;
        res.setStatus(429);
        res.setHeader("Retry-After", String.valueOf(decision.retryAfter()));
        res.setContentType("application/problem+json");
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.getWriter()
                .write(body(
                        workspace ? WORKSPACE_MESSAGE : USER_MESSAGE,
                        workspace ? WORKSPACE_CODE : USER_CODE,
                        RequestCorrelation.requestId(req)));
    }

    /** The 429 body with the request's correlation id, like every other problem ({@link ApiErrors}). */
    static String body(String message, String code, String requestId) {
        String body = "{\"type\":\"about:blank\",\"title\":\"Too Many Requests\",\"status\":429,\"detail\":\"" + message
                + "\",\"message\":\"" + message + "\",\"code\":\"" + code + "\"";
        // The id was validated by RequestCorrelation ([A-Za-z0-9._:-] or a UUID): safe inside a JSON string.
        return requestId == null ? body + "}" : body + ",\"requestId\":\"" + requestId + "\"}";
    }
}
