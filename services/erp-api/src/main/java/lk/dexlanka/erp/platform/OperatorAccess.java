package lk.dexlanka.erp.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * V114 (MB-0i): optional limits on where the platform operator console answers. Both are off by default.
 *
 * <ul>
 *   <li>{@code app.operator.host} ({@code OPERATOR_HOST}): {@code /api/operator/**} and the operator's password sign-in
 *       work only on requests whose {@code Host} is that name; on that host the workspace routes (everything except the
 *       console, {@code /api/auth/**}, the health probes and {@code /api/version}) and workspace sign-ins are refused.
 *       The operator's session cookie then belongs to that host alone.
 *   <li>{@code app.operator.allowed-networks} ({@code OPERATOR_ALLOWED_NETWORKS}, comma-separated CIDRs or addresses):
 *       the console and the operator's sign-in answer only for client addresses ({@link TrustedProxies}, resolved by
 *       {@link RequestCorrelation}) inside these networks.
 * </ul>
 *
 * <p>A refused console or workspace route answers 404 {@code {"message":"Not found"}}, so the console's existence is not
 * revealed. A refused sign-in answers exactly like a wrong password (401) without the password being checked or a
 * failure counted. An operator session seen on another host or from outside the networks is ended. The filter sits in
 * the security chain after CSRF and before the sign-in limits and the form login ({@link SecurityConfig}).
 */
@Component
public class OperatorAccess {
    private static final Logger log = LoggerFactory.getLogger(OperatorAccess.class);

    private volatile String host;
    private volatile TrustedProxies networks;
    private final Store s;

    OperatorAccess(
            Store s,
            @Value("${app.operator.host:}") String host,
            @Value("${app.operator.allowed-networks:}") String networks,
            @Value("${app.demo:false}") boolean demo,
            @Value("${app.hosted-demo:false}") boolean hostedDemo) {
        this.s = s;
        configure(host, networks);
        // Security review 22 December 2026 (L6): warn loudly, but start: the console then answers from any address.
        if (!demo && !hostedDemo && this.networks == null)
            log.warn(
                    "SECURITY: OPERATOR_ALLOWED_NETWORKS is empty, so the platform operator console and the operator's sign-in answer from any address. Set it to the operator's office or VPN ranges (docs/deployment/ENVIRONMENTS.md, \"Operator console\").");
    }

    /**
     * The operator's account used outside the operator host or networks, or a workspace account on the operator host:
     * the sign-in is answered exactly like a wrong password and not counted (V114 M1, thrown by {@link
     * LockAwareAuthentication} after the account is loaded).
     */
    static final class Refused extends BadCredentialsException {
        Refused() {
            super("Email or password is incorrect");
        }
    }

    /** Whether {@code address} is inside {@code app.operator.allowed-networks} (false when none are set). */
    boolean allowedNetwork(String address) {
        var n = networks;
        return n != null && address != null && n.trusted(address);
    }

    /** Applies the two settings (also used by tests). Blank = off. Refuses a network that is not an IP or CIDR. */
    public void configure(String operatorHost, String allowedNetworks) {
        String h = operatorHost == null ? "" : operatorHost.strip().toLowerCase(Locale.ROOT);
        if (!h.isEmpty() && !h.matches("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*"))
            throw new IllegalStateException("app.operator.host must be a plain host name such as ops.example.com");
        TrustedProxies n = null;
        if (allowedNetworks != null && !allowedNetworks.isBlank()) {
            try {
                n = new TrustedProxies(allowedNetworks);
            } catch (IllegalStateException e) {
                throw new IllegalStateException(
                        e.getMessage().replace("app.security.trusted-proxies", "app.operator.allowed-networks"));
            }
        }
        this.host = h.isEmpty() ? null : h;
        this.networks = n;
    }

    boolean enabled() {
        return host != null || networks != null;
    }

    /** Whether the request arrived on the operator host ({@code false} when no operator host is set). */
    boolean onOperatorHost(HttpServletRequest req) {
        return host != null && host.equals(serverName(req));
    }

    /** Whether the operator console may answer this request (host and network). */
    boolean consoleAllowed(HttpServletRequest req) {
        if (host != null && !host.equals(serverName(req))) return false;
        return networks == null || networks.trusted(RequestCorrelation.clientAddress(req));
    }

    private static String serverName(HttpServletRequest req) {
        String name = req.getServerName();
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    private boolean operatorName(String entered) {
        String account = SecurityEvents.account(entered);
        return account != null
                && !s.list("SELECT 1 FROM platform_operators WHERE lower(email)=? AND retired_at IS NULL", account)
                        .isEmpty();
    }

    /** The filter; added to the security chain by {@link SecurityConfig}. Deliberately not a bean of its own. */
    Gate gate() {
        return new Gate(this);
    }

    static final class Gate extends OncePerRequestFilter {
        private final OperatorAccess access;

        Gate(OperatorAccess access) {
            this.access = access;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws IOException, ServletException {
            if (!access.enabled()) {
                chain.doFilter(req, res);
                return;
            }
            String path = CanonicalApiPath.decodedPath(req);
            if (!path.startsWith("/api/")) {
                chain.doFilter(req, res);
                return;
            }
            boolean console = path.startsWith(SessionGuard.CONSOLE);
            boolean allowed = access.consoleAllowed(req);
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.getPrincipal() instanceof OperatorUser && !allowed) {
                var session = req.getSession(false);
                if (session != null) session.invalidate();
                SecurityContextHolder.clearContext();
                notFound(res);
                return;
            }
            if (console && !allowed) {
                notFound(res);
                return;
            }
            boolean operatorHost = access.onOperatorHost(req);
            if (operatorHost && !console && !shared(path)) {
                notFound(res);
                return;
            }
            if (LoginRateLimit.SIGN_IN.matches(req)) {
                boolean operator = access.operatorName(req.getParameter("email"));
                if ((operator && !allowed) || (!operator && operatorHost)) {
                    res.setStatus(401);
                    res.setContentType("application/json");
                    res.getWriter().write("{\"message\":\"Email or password is incorrect\"}");
                    return;
                }
            }
            chain.doFilter(req, res);
        }

        /** Routes both kinds of session use: sign-in and account routes, health probes and the build version. */
        private static boolean shared(String path) {
            return path.startsWith("/api/auth/") || path.startsWith("/api/health") || path.equals("/api/version");
        }

        private static void notFound(HttpServletResponse res) throws IOException {
            res.setStatus(404);
            res.setContentType("application/json");
            res.getWriter().write("{\"message\":\"Not found\"}");
        }
    }
}
