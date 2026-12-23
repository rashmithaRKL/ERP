package lk.dexlanka.erp.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lk.dexlanka.erp.operations.RequestMetrics;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * MB-14a: runs right after {@link SessionGuard} in the security filter chain, when the signed-in principal is known and
 * revalidated (a revoked session is anonymous by now), and puts the workspace ({@code tenantId}) and the user or
 * operator id ({@code userId}) into the logging context and the request counters ({@link RequestCorrelation#identify}).
 * The request limit itself runs earlier, before the revalidation query ({@link RequestRateLimit}).
 *
 * <p>Added to the chain by {@link SecurityConfig}; deliberately not a Spring bean, so it is not also registered as a
 * servlet filter.
 */
class WorkspaceRequestContext extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        Object principal = auth == null ? null : auth.getPrincipal();
        if (principal instanceof ErpUser user) {
            var actor = user.actor();
            RequestCorrelation.identify(req, RequestMetrics.Caller.WORKSPACE, actor.tenant(), actor.id());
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
}
