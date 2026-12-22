package lk.dexlanka.erp.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UrlPathHelper;

/**
 * Security hardening review, 22 December 2026 (H1/H2): an API request must spell its path exactly as the handlers see
 * it. Spring MVC and Spring Security match the decoded path, so {@code /api/auth/l%6Fgin} or {@code /%61pi/state} reach
 * the same handlers as the plain spelling, while a check that compares the raw request URI does not recognise them. Any
 * request whose decoded path is under {@code /api} is refused with 400 here, before the security filter chain, when its
 * raw path contains a percent escape, a path parameter ({@code ;}) or a backslash, or differs from the container's
 * normalised path (a malformed escape is refused too). Every API route and path variable (UUIDs, unit and defect codes, dates) uses unreserved characters
 * only, so no client needs an escape; the web app's own pages are not under {@code /api} and are not affected.
 *
 * <p>Ordered right after {@link RequestCorrelation}, so the refusal carries the request id.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class CanonicalApiPath extends OncePerRequestFilter {
    static final String DETAIL = "The request path is not in canonical form.";

    private static final String BODY =
            "{\"type\":\"about:blank\",\"title\":\"Bad Request\",\"status\":400,\"detail\":\"" + DETAIL
                    + "\",\"message\":\"" + DETAIL + "\"";

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        boolean refuse;
        try {
            refuse = api(decodedPath(req)) && !canonical(req);
        } catch (IllegalArgumentException malformedEscape) {
            refuse = true;
        }
        if (refuse) {
            res.setStatus(400);
            res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            res.setCharacterEncoding(StandardCharsets.UTF_8.name());
            String id = RequestCorrelation.requestId(req);
            res.getWriter().write(BODY + (id == null ? "" : ",\"requestId\":\"" + id + "\"") + "}");
            return;
        }
        chain.doFilter(req, res);
    }

    /**
     * The path within the application as Spring matches it: decoded, path parameters removed. Use it (or the handler's
     * {@code BEST_MATCHING_PATTERN}) for every path decision, never the raw {@link HttpServletRequest#getRequestURI()}.
     */
    static String decodedPath(HttpServletRequest req) {
        return UrlPathHelper.defaultInstance.getPathWithinApplication(req);
    }

    static boolean api(String path) {
        return path.equals("/api") || path.startsWith("/api/");
    }

    static boolean canonical(HttpServletRequest req) {
        String raw = req.getRequestURI();
        if (raw == null) return true;
        if (raw.indexOf('%') >= 0 || raw.indexOf(';') >= 0 || raw.indexOf('\\') >= 0) return false;
        String servletPath = req.getServletPath() == null ? "" : req.getServletPath();
        String pathInfo = req.getPathInfo() == null ? "" : req.getPathInfo();
        // Both empty only for a request that never passed a servlet mapping (unit tests): nothing to compare against.
        if (servletPath.isEmpty() && pathInfo.isEmpty()) return true;
        return raw.equals(req.getContextPath() + servletPath + pathInfo);
    }
}
