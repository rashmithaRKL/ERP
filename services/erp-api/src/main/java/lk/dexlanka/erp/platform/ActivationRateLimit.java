package lk.dexlanka.erp.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * V97 (MB-0g): at most {@code app.security.activation.max-requests-per-minute} (30) requests per client address per
 * minute (per process) to the two public activation routes together, {@code POST /api/auth/activation/check} and {@code
 * POST /api/auth/activation}, valid links included. It is {@link LoginRateLimit}'s approach for these routes: a sliding
 * window in memory, added to the security filter chain by {@link SecurityConfig} and deliberately not a Spring bean.
 *
 * <p>A refused request is answered here with 429 (problem+json {@code detail}, {@code Retry-After}) and never reaches
 * the controller: it reads and writes nothing in the database and is not logged, so an unauthenticated flood cannot
 * grow {@code security_events}. A refused request is not counted, so waiting is enough to be let in again. The level
 * is far above what a person needs (one check and one or two password attempts); the database limit of {@link
 * ActivationAttemptLimit} (invalid links per address in 15 minutes) is the stricter, durable one. The address is the
 * one behind a trusted proxy ({@link RequestCorrelation#clientAddress}).
 *
 * <p>Security hardening review, 22 December 2026 (H1): the routes are matched on the decoded path ({@link #ROUTES}),
 * like the controller's mapping, so an encoded spelling is limited too.
 */
class ActivationRateLimit extends OncePerRequestFilter {
    static final int DEFAULT_PER_MINUTE = 30;
    static final String CHECK = "/api/auth/activation/check";
    static final String ACTIVATE = "/api/auth/activation";
    static final RequestMatcher ROUTES = new OrRequestMatcher(
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, CHECK),
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, ACTIVATE),
            // MB-2b (V129): the other public one-time-link routes share the limit.
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/password-reset/request"),
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/password-reset/check"),
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/password-reset"),
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/email-verification"),
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/invitation/check"),
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/invitation/accept"));

    private static final String BODY = "{\"type\":\"about:blank\",\"title\":\"Too Many Requests\",\"status\":429,"
            + "\"detail\":\"Too many activation requests. Try again in a minute.\","
            + "\"message\":\"Too many activation requests. Try again in a minute.\"}";

    private static final long WINDOW_MILLIS = 60_000;
    private static final long PRUNE_EVERY_MILLIS = 1_000;

    private final Map<String, ArrayDeque<Long>> requests = new ConcurrentHashMap<>();
    private final int perMinute;
    private LongSupplier clock = System::currentTimeMillis;
    private long prunedAt;

    ActivationRateLimit(int perMinute) {
        if (perMinute < 1) throw new IllegalStateException("app.security.activation limits must be positive");
        this.perMinute = perMinute;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        if (ROUTES.matches(req)) {
            long wait = admit(address(req));
            if (wait > 0) {
                long seconds = Math.max(1, (wait + 999) / 1000);
                res.setStatus(429);
                res.setHeader("Retry-After", String.valueOf(seconds));
                res.setContentType("application/problem+json");
                res.setCharacterEncoding(StandardCharsets.UTF_8.name());
                res.getWriter().write(BODY);
                return;
            }
        }
        chain.doFilter(req, res);
    }

    /** 0 when the request is let in (and counted); otherwise the milliseconds until the address may try again. */
    long admit(String address) {
        long now = clock.getAsLong();
        synchronized (requests) {
            if (now - prunedAt >= PRUNE_EVERY_MILLIS || now < prunedAt) {
                requests.entrySet()
                        .removeIf(e -> e.getValue().isEmpty() || e.getValue().getLast() <= now - WINDOW_MILLIS);
                prunedAt = now;
            }
            var times = requests.computeIfAbsent(address, k -> new ArrayDeque<>());
            while (!times.isEmpty() && times.getFirst() <= now - WINDOW_MILLIS) times.removeFirst();
            if (times.size() >= perMinute) return times.getFirst() + WINDOW_MILLIS - now;
            times.add(now);
            return 0;
        }
    }

    private static String address(HttpServletRequest req) {
        String ip = RequestCorrelation.clientAddress(req);
        return ip == null || ip.isBlank() ? "unknown" : ip.length() > 64 ? ip.substring(0, 64) : ip;
    }

    /** Tests only: a controllable clock ({@code null} restores the system clock). */
    void clock(LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
    }
}
