package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;
import org.apache.catalina.session.ManagerBase;
import org.apache.catalina.session.StandardManager;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.embedded.tomcat.TomcatContextCustomizer;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.server.ResponseStatusException;

/**
 * Security hardening review, 22 December 2026 (M1): bounds on HTTP sessions. MB-2c (V129): with {@code
 * app.security.sessions.store=database} (the default) the sessions live in the database and every API instance serves
 * them ({@link DatabaseSessions}); {@code memory} keeps them in one process.
 *
 * <ul>
 *   <li>Only {@code GET /api/auth/csrf} starts a session for a signed-out visitor ({@link CsrfTokens}). Any other
 *       request without a session that fails the CSRF check no longer leaves one behind, and the security filter chain
 *       keeps no saved request on a 401 ({@code NullRequestCache} in {@link SecurityConfig}).
 *   <li>A signed-out session expires after {@code app.security.sessions.anonymous-timeout} (10 minutes) without a
 *       request; a sign-in raises it to {@code server.servlet.session.timeout} (30 minutes) through {@link #signedIn}.
 *   <li>At most {@code app.security.sessions.max-active} (10,000) sessions are open (Tomcat's {@code
 *       maxActiveSessions}; with the database store, across all instances); beyond it a new visitor gets 503 from
 *       {@code /api/auth/csrf} until sessions expire, while signed-in users keep working.
 * </ul>
 */
@Configuration
class SessionLimits {
    static final String BUSY = "The server has too many open sessions. Try again in a few minutes.";

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> sessionCap(
            @Value("${app.security.sessions.max-active:10000}") int maxActive,
            @Value("${app.security.sessions.store:database}") String store,
            ObjectProvider<JdbcTemplate> db) {
        if (maxActive < 1) throw new IllegalStateException("app.security.sessions.max-active must be positive");
        return switch (store) {
            // MB-2c (V129): sessions shared by every API instance through http_sessions (DatabaseSessions).
            case "database" ->
                factory -> factory.addContextCustomizers(
                        context -> DatabaseSessions.install(context, db::getObject, maxActive));
            case "memory" -> factory -> factory.addContextCustomizers(cap(maxActive));
            default ->
                throw new IllegalStateException("app.security.sessions.store must be database or memory, not " + store);
        };
    }

    static TomcatContextCustomizer cap(int maxActive) {
        return context -> {
            if (!(context.getManager() instanceof ManagerBase)) context.setManager(new StandardManager());
            ((ManagerBase) context.getManager()).setMaxActiveSessions(maxActive);
        };
    }

    /** A sign-in completed in {@code session}: it now expires after the configured signed-in idle time. */
    static void signedIn(HttpSession session) {
        int minutes = session.getServletContext().getSessionTimeout();
        session.setMaxInactiveInterval(minutes > 0 ? minutes * 60 : -1);
    }

    /**
     * The session-backed CSRF token store, which starts a session only for {@code GET /api/auth/csrf}, with the short
     * signed-out idle time. A request that already has a session is handled exactly like {@link
     * HttpSessionCsrfTokenRepository}.
     */
    static final class CsrfTokens implements CsrfTokenRepository {
        static final RequestMatcher ISSUE =
                PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/api/auth/csrf");

        private final HttpSessionCsrfTokenRepository delegate = new HttpSessionCsrfTokenRepository();
        private final int anonymousSeconds;

        CsrfTokens(Duration anonymousTimeout) {
            if (anonymousTimeout.isNegative() || anonymousTimeout.isZero())
                throw new IllegalStateException("app.security.sessions.anonymous-timeout must be positive");
            this.anonymousSeconds = (int) Math.min(Integer.MAX_VALUE, anonymousTimeout.toSeconds());
        }

        @Override
        public CsrfToken generateToken(HttpServletRequest request) {
            return delegate.generateToken(request);
        }

        @Override
        public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
            if (token == null || request.getSession(false) != null) {
                delegate.saveToken(token, request, response);
                return;
            }
            // A token nobody receives (a write without a session, refused by the CSRF check) needs no session.
            if (!ISSUE.matches(request)) return;
            HttpSession session;
            try {
                session = request.getSession(true);
            } catch (IllegalStateException tooManySessions) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, BUSY, tooManySessions);
            }
            int configured = session.getMaxInactiveInterval();
            if (configured <= 0 || configured > anonymousSeconds) session.setMaxInactiveInterval(anonymousSeconds);
            delegate.saveToken(token, request, response);
        }

        @Override
        public CsrfToken loadToken(HttpServletRequest request) {
            return delegate.loadToken(request);
        }
    }
}
