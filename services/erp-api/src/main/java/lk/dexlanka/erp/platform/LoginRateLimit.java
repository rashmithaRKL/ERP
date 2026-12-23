package lk.dexlanka.erp.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * At most 10 sign-in attempts per client address per minute (per process). Added to the security filter chain by
 * {@link SecurityConfig}; deliberately not a Spring bean, so it is not also registered as a servlet filter.
 *
 * <p>EP-1b: the client address is the one behind a trusted proxy ({@link TrustedProxies}, resolved by {@link
 * RequestCorrelation}), so users behind the Docker nginx proxy no longer share one bucket, while a forwarded header
 * from an untrusted address is ignored. After the address check, a sign-in name locked by {@link SignInProtection} is
 * refused with 429 {@code ACCOUNT_LOCKED} and a {@code Retry-After} header, before the password is checked.
 *
 * <p>Security hardening review, 22 December 2026 (H1): the route is matched on the decoded path, like the form login
 * itself ({@link #SIGN_IN}), so an encoded spelling of {@code /api/auth/login} is limited too ({@link CanonicalApiPath}
 * refuses such spellings before this filter anyway). The lock is also enforced inside authentication ({@link
 * LockAwareAuthentication}), which answers through {@link #refuseLocked} with the same response.
 */
class LoginRateLimit extends OncePerRequestFilter {
    static final int MAX_PER_MINUTE = 10;
    static final RequestMatcher SIGN_IN =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/login");

    private final Map<String, ArrayDeque<Long>> attempts = new ConcurrentHashMap<>();
    private final SignInProtection accounts;

    LoginRateLimit(SignInProtection accounts) {
        this.accounts = accounts;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        if (SIGN_IN.matches(req)) {
            long now = System.currentTimeMillis();
            synchronized (attempts) {
                attempts.entrySet()
                        .removeIf(e -> e.getValue().isEmpty() || e.getValue().getLast() < now - 60000);
                var times = attempts.computeIfAbsent(RequestCorrelation.clientAddress(req), k -> new ArrayDeque<>());
                while (!times.isEmpty() && times.getFirst() < now - 60000) times.removeFirst();
                if (times.size() >= MAX_PER_MINUTE) {
                    res.setStatus(429);
                    res.setContentType("application/json");
                    res.getWriter().write("{\"message\":\"Too many sign-in attempts. Try again in one minute.\"}");
                    return;
                }
                times.add(now);
            }
            if (accounts != null) {
                String email = req.getParameter("email");
                var left = accounts.lockedFor(email);
                if (!left.isZero()) {
                    accounts.blocked(email, left, req);
                    refuseLocked(res, left);
                    return;
                }
            }
        }
        chain.doFilter(req, res);
    }

    /** The answer to a sign-in name that {@link SignInProtection} has locked: 429 {@code ACCOUNT_LOCKED}. */
    static void refuseLocked(HttpServletResponse res, Duration left) throws IOException {
        long minutes = SignInProtection.minutes(left);
        res.setStatus(429);
        res.setHeader("Retry-After", String.valueOf(Math.max(1, left.toSeconds())));
        res.setContentType("application/json");
        res.getWriter()
                .write("{\"message\":\"Too many failed sign-ins for this account. Try again in " + minutes
                        + (minutes == 1 ? " minute" : " minutes") + ".\",\"code\":\"ACCOUNT_LOCKED\"}");
    }

    /** A sign-in name refused inside authentication because it is locked, with the time left. */
    static final class Locked extends LockedException {
        private final transient Duration left;

        Locked(Duration left) {
            super("Too many failed sign-ins for this account");
            this.left = left;
        }

        Duration left() {
            return left;
        }
    }
}
