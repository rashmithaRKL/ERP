package lk.dexlanka.erp.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import lk.dexlanka.erp.operations.LogContext;
import lk.dexlanka.erp.operations.RequestMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * EP-1b: the correlation id of every HTTP request, the outermost servlet filter. A well-formed inbound {@value #HEADER}
 * ({@code [A-Za-z0-9._:-]}, 8 to 128 characters, starting with a letter or digit) is kept when the connection comes
 * from a trusted proxy ({@link TrustedProxies}; MB-14a: the nginx and Caddy configurations set it), anything else, and
 * any id sent by a client directly, is replaced by a new UUID. The id is put in the logging context ({@value #MDC_KEY}; see {@code logging.pattern.correlation}), echoed
 * in the {@value #HEADER} response header, added to every ProblemDetail body ({@code requestId}, {@link ApiErrors}) and
 * stored on audit rows ({@link Store#audit}). The client address ({@link TrustedProxies}) and user agent are resolved
 * here once, for the sign-in limits, security events and audit rows.
 *
 * <p>An exception that escapes everything else (a filter failure; controller errors are answered by {@link ApiErrors})
 * is logged at ERROR with the id and answered as a 500 problem carrying it, instead of a container error page.
 *
 * <p>MB-14a: the logging context ({@link LogContext}) also carries {@code route} ({@code METHOD /path}, no query
 * string) from here, and {@code tenantId}/{@code userId} once {@link WorkspaceRequestContext} knows the signed-in
 * identity; all of it is cleared when the request ends. Every finished request except the health probes is counted in
 * {@link RequestMetrics} (status and time, by workspace).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestCorrelation extends OncePerRequestFilter {
    public static final String HEADER = "X-Request-Id";
    public static final String MDC_KEY = LogContext.REQUEST_ID;
    static final String ID = "dex.requestId";
    static final String CLIENT = "dex.clientAddress";
    /** MB-14a: who made the request ({@link RequestMetrics.Caller}) and their workspace, set by {@link #identify}. */
    static final String CALLER = "dex.caller";

    static final String WORKSPACE = "dex.workspace";
    static final int ROUTE_PATH_MAX = 160;
    static final int USER_AGENT_MAX = 400;

    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{7,127}");
    private static final Logger log = LoggerFactory.getLogger(RequestCorrelation.class);

    private final TrustedProxies proxies;
    private final RequestMetrics metrics;

    RequestCorrelation(TrustedProxies proxies) {
        this(proxies, null);
    }

    @Autowired
    RequestCorrelation(TrustedProxies proxies, RequestMetrics metrics) {
        this.proxies = proxies;
        this.metrics = metrics;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        String id = inboundId(req.getHeader(HEADER), req.getRemoteAddr());
        req.setAttribute(ID, id);
        req.setAttribute(CLIENT, proxies.client(req.getRemoteAddr(), req.getHeader(TrustedProxies.FORWARDED_FOR)));
        res.setHeader(HEADER, id);
        long started = System.nanoTime();
        LogContext.put(LogContext.REQUEST_ID, id);
        LogContext.put(LogContext.ROUTE, route(req));
        try {
            chain.doFilter(req, res);
        } catch (IOException | ServletException | RuntimeException e) {
            log.error(
                    "Request {} {} failed with an unexpected error (request id {})", req.getMethod(), path(req), id, e);
            if (res.isCommitted()) throw e;
            res.reset();
            res.setHeader(HEADER, id);
            res.setStatus(500);
            res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            res.setCharacterEncoding("UTF-8");
            res.getWriter()
                    .write("{\"type\":\"about:blank\",\"title\":\"Internal Server Error\",\"status\":500,\"detail\":\""
                            + ApiErrors.UNEXPECTED + "\",\"requestId\":\"" + id + "\"}");
        } finally {
            try {
                count(req, res, started);
            } finally {
                LogContext.clear();
            }
        }
    }

    /**
     * The request's id: {@code inbound} when it is well formed and {@code remote} is a trusted proxy (so a client cannot
     * choose the id other log lines and audit rows are found by), otherwise a new UUID.
     */
    String inboundId(String inbound, String remote) {
        return inbound != null && VALID.matcher(inbound).matches() && proxies.trusted(remote)
                ? inbound
                : UUID.randomUUID().toString();
    }

    private void count(HttpServletRequest req, HttpServletResponse res, long started) {
        if (metrics == null || isHealthProbe(path(req))) return;
        var caller = req.getAttribute(CALLER) instanceof RequestMetrics.Caller c ? c : RequestMetrics.Caller.SIGNED_OUT;
        String workspace = req.getAttribute(WORKSPACE) instanceof String w ? w : null;
        metrics.record(caller, workspace, res.getStatus(), (System.nanoTime() - started) / 1_000_000);
    }

    private static String path(HttpServletRequest req) {
        return req.getRequestURI().substring(req.getContextPath().length());
    }

    /** {@code METHOD /path} for the logging context: the raw (still percent-encoded) path, cut, no query string. */
    static String route(HttpServletRequest req) {
        String path = path(req);
        if (path.length() > ROUTE_PATH_MAX) path = path.substring(0, ROUTE_PATH_MAX) + "...";
        return req.getMethod() + " " + path;
    }

    /** MB-14a: {@code /api/health} and its probes, never rate limited or counted. */
    public static boolean isHealthProbe(String path) {
        return path.equals("/api/health") || path.startsWith("/api/health/");
    }

    /**
     * MB-14a: records the signed-in identity of this request for the logging context and the request counters. Called
     * by {@link WorkspaceRequestContext} once the session has been revalidated.
     */
    static void identify(HttpServletRequest req, RequestMetrics.Caller caller, String workspace, String user) {
        req.setAttribute(CALLER, caller);
        if (workspace != null) req.setAttribute(WORKSPACE, workspace);
        else req.removeAttribute(WORKSPACE);
        LogContext.identity(workspace, user);
    }

    // ------------------------------------------------------------------ the current request's context

    /** The request's correlation id (null outside a request that passed this filter). */
    public static String requestId(HttpServletRequest req) {
        return req.getAttribute(ID) instanceof String id ? id : null;
    }

    /** The client address behind a trusted proxy (the connection address when the filter did not run). */
    public static String clientAddress(HttpServletRequest req) {
        return req.getAttribute(CLIENT) instanceof String client ? client : req.getRemoteAddr();
    }

    /** The {@code User-Agent} header, cut to {@value #USER_AGENT_MAX} characters, or null. */
    public static String userAgent(HttpServletRequest req) {
        String agent = req.getHeader("User-Agent");
        if (agent == null || agent.isBlank()) return null;
        agent = agent.strip();
        return agent.length() > USER_AGENT_MAX ? agent.substring(0, USER_AGENT_MAX) : agent;
    }

    /** The HTTP request this thread serves, or null (scheduled work, startup seeds, direct service calls in tests). */
    public static HttpServletRequest current() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
                ? attributes.getRequest()
                : null;
    }

    /** The current correlation id: the request's, else the logging context's (null when there is neither). */
    public static String currentRequestId() {
        var req = current();
        String id = req == null ? null : requestId(req);
        return id != null ? id : MDC.get(MDC_KEY);
    }
}
