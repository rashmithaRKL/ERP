package lk.dexlanka.erp.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import lk.dexlanka.erp.operations.RequestMetrics;
import lk.dexlanka.erp.operations.WorkspaceRateLimit;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * MB-14a: runs right after {@link SessionGuard} in the security filter chain, when the signed-in principal is known and
 * revalidated (a revoked session is anonymous by now). It
 *
 * <ol>
 *   <li>puts the workspace ({@code tenantId}) and the user or operator id ({@code userId}) into the logging context and
 *       the request counters ({@link RequestCorrelation#identify});
 *   <li>applies the per-workspace request limit ({@link WorkspaceRateLimit}) to workspace users: over it, the request
 *       is answered here with 429 (problem+json {@code detail} and {@code message}, {@code code}
 *       {@value #CODE}, {@code Retry-After} in seconds) and never reaches a controller. Health probes, signed-out
 *       requests and platform operators are not limited.
 * </ol>
 *
 * <p>Added to the chain by {@link SecurityConfig}; deliberately not a Spring bean (like the other limit filters), so it
 * is not also registered as a servlet filter.
 */
class WorkspaceRequestContext extends OncePerRequestFilter {
    static final String CODE = "WORKSPACE_RATE_LIMITED";
    static final String MESSAGE = "Your workspace is sending too many requests. Wait a moment and try again.";
    private static final String BODY = "{\"type\":\"about:blank\",\"title\":\"Too Many Requests\",\"status\":429,"
            + "\"detail\":\"" + MESSAGE + "\",\"message\":\"" + MESSAGE + "\",\"code\":\"" + CODE + "\"}";

    private final WorkspaceRateLimit limit;

    WorkspaceRequestContext(WorkspaceRateLimit limit) {
        this.limit = limit;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        Object principal = auth == null ? null : auth.getPrincipal();
        if (principal instanceof ErpUser user) {
            var actor = user.actor();
            RequestCorrelation.identify(req, RequestMetrics.Caller.WORKSPACE, actor.tenant(), actor.id());
            String path = req.getRequestURI().substring(req.getContextPath().length());
            if (limit != null && !RequestCorrelation.isHealthProbe(path)) {
                long retryAfter = limit.admit(actor.tenant(), actor);
                if (retryAfter > 0) {
                    res.setStatus(429);
                    res.setHeader("Retry-After", String.valueOf(retryAfter));
                    res.setContentType("application/problem+json");
                    res.setCharacterEncoding(StandardCharsets.UTF_8.name());
                    res.getWriter().write(withRequestId(req));
                    return;
                }
            }
        } else if (principal instanceof OperatorUser operator) {
            RequestCorrelation.identify(
                    req,
                    RequestMetrics.Caller.PLATFORM,
                    null,
                    operator.operator().id());
        } else {
            RequestCorrelation.identify(req, RequestMetrics.Caller.SIGNED_OUT, null, null);
        }
        chain.doFilter(req, res);
    }

    /** The 429 body with the request's correlation id, like every other problem ({@link ApiErrors}). */
    private static String withRequestId(HttpServletRequest req) {
        String id = RequestCorrelation.requestId(req);
        if (id == null) return BODY;
        // The id was validated by RequestCorrelation ([A-Za-z0-9._:-] or a UUID): safe inside a JSON string.
        return BODY.substring(0, BODY.length() - 1) + ",\"requestId\":\"" + id + "\"}";
    }
}
