package lk.dexlanka.erp.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Revalidates the signed-in principal against {@code users} on every authenticated request (one primary-key lookup):
 *
 * <ul>
 *   <li><b>Revocation</b> — a deactivated or deleted account, or a principal whose {@code sessionVersion} is older than
 *       {@code users.session_version} (deactivation, password reset or change), loses its session: the session is
 *       invalidated and the request continues anonymously, so protected routes answer 401.
 *   <li><b>Fresh identity</b> — a changed name, email or role (an administrator edit) replaces the session principal in
 *       place, so a demotion takes effect on the user's next request without signing them out.
 *   <li><b>Forced password change</b> — while {@code must_change_password} is set, only the identity, CSRF, sign-out and
 *       password-change routes are served; everything else answers 403 with {@code code=PASSWORD_CHANGE_REQUIRED}.
 *   <li><b>Two-step sign-in (V17)</b> — after a correct password of an account with two-step sign-in on, only the
 *       identity, CSRF, sign-out and code routes are served ({@code code=MFA_REQUIRED}) for
 *       {@value MfaService#PENDING_MILLIS} ms, then the session ends. A password session of a user whom
 *       {@link MfaPolicy} requires to use it, but who has not set it up, is limited to the set-up routes
 *       ({@code code=MFA_SETUP_REQUIRED}); this also covers a user promoted to administrator mid-session.
 *   <li><b>Warehouse scope (V37)</b> — a live workspace session carries {@code users.warehouse_scoped} as the request
 *       attribute {@link WarehouseAccessEnforcement#RESTRICTED}; that interceptor (fail closed when the attribute is
 *       missing) limits a scoped account to its reviewed inventory and account routes. It and the V42
 *       {@link EntitlementInterceptor} run after this filter, then the licence read-only interceptor.
 *   <li><b>Suspended workspace (V42)</b> — a user of a suspended workspace loses the session on the next request.
 *   <li><b>Company (MB-28a)</b> — the session works in one company ({@link Actor#company()}, the user's home company
 *       when the principal names none). The actor's role is the role of the membership in that company; a removed
 *       membership or a deactivated company ends the session. Two-step sign-in is required when the home role or the
 *       membership role requires it. The request then runs with that company as {@link CompanyContext}.
 *   <li><b>Platform operators (V42)</b> — revalidated against {@code platform_operators} the same way. An operator
 *       session is served only once it is <i>verified</i> (the code step or the two-step set-up finished in this
 *       session, or the demo persona switch); before that only the code routes ({@code MFA_REQUIRED}) or, for an
 *       operator without two-step sign-in yet, the set-up routes ({@code MFA_SETUP_REQUIRED}) are open, and any other
 *       unverified operator session is ended (fail closed). A verified operator reaches only the operator console and
 *       the account routes ({@link #OPERATOR_PATHS}); everything else answers 403 {@code OPERATOR_FORBIDDEN}. A
 *       workspace user calling the console answers 403 {@code OPERATOR_ONLY}.
 * </ul>
 *
 * <p>V97: the public activation routes ({@code /api/auth/activation}, {@code /api/auth/activation/check}) are open in
 * every gate and to operator sessions: they neither need nor change a session, so a browser that happens to be signed
 * in elsewhere can still activate an account.
 *
 * <p>Security hardening review, 22 December 2026 (H2): the route checks use the decoded path ({@link
 * CanonicalApiPath#decodedPath}), never the raw request URI, so an encoded spelling of {@code /api/operator/} is refused
 * to a workspace user like the plain one.
 * <p>MB-14a: the request limit ({@link RequestRateLimit}) runs just before this filter, so a principal over its limit
 * costs no revalidation query. While the password-change or two-step set-up gate holds, this filter marks the session
 * ({@link RequestRateLimit#SESSION_SCOPED}) so the limit counts it on its own, like a session whose code is pending.
 *
 * <p>V114 (MB-0i): an operator session also follows {@link OperatorSessions}: 15 minutes idle, 8 hours absolute, and
 * one current session (the marker in {@code platform_operators.session_marker}). A session ended for one of these
 * reasons continues anonymously like any revoked session; the 401 then names the reason ({@code
 * OPERATOR_SESSION_ENDED}).
 *
 * <p>A per-user version in the database (rather than an in-memory session registry) works across restarts and several
 * API processes. Added to the security filter chain by {@link SecurityConfig}; deliberately not a Spring bean.
 */
class SessionGuard extends OncePerRequestFilter {
    static final Set<String> OPEN_DURING_PASSWORD_CHANGE = Set.of(
            "/api/health",
            "/api/health/live",
            "/api/health/ready",
            "/api/auth/config",
            "/api/auth/csrf",
            "/api/auth/me",
            "/api/auth/demo",
            "/api/auth/logout",
            "/api/auth/activation",
            "/api/auth/activation/check",
            // MB-2b: one-time links work for their holder whatever this browser's own sign-in is waiting for.
            "/api/auth/password-reset/request",
            "/api/auth/password-reset/check",
            "/api/auth/password-reset",
            "/api/auth/email-verification",
            "/api/auth/invitation/check",
            "/api/auth/password");

    static final Set<String> OPEN_DURING_MFA = Set.of(
            "/api/health",
            "/api/health/live",
            "/api/health/ready",
            "/api/auth/config",
            "/api/auth/csrf",
            "/api/auth/me",
            "/api/auth/demo",
            "/api/auth/logout",
            "/api/auth/activation",
            "/api/auth/activation/check",
            "/api/auth/password-reset/request",
            "/api/auth/password-reset/check",
            "/api/auth/password-reset",
            "/api/auth/email-verification",
            "/api/auth/invitation/check",
            "/api/auth/mfa/verify");

    static final Set<String> OPEN_DURING_MFA_SETUP = Set.of(
            "/api/health",
            "/api/health/live",
            "/api/health/ready",
            "/api/auth/config",
            "/api/auth/csrf",
            "/api/auth/me",
            "/api/auth/demo",
            "/api/auth/logout",
            "/api/auth/activation",
            "/api/auth/activation/check",
            "/api/auth/password-reset/request",
            "/api/auth/password-reset/check",
            "/api/auth/password-reset",
            "/api/auth/email-verification",
            "/api/auth/invitation/check",
            "/api/auth/password",
            "/api/auth/mfa/setup",
            "/api/auth/mfa/enable");

    /**
     * The account routes a verified platform operator may use besides {@code /api/operator/**} (V42; MB-14a adds the
     * health probes and {@code /api/version}).
     */
    static final Set<String> OPERATOR_PATHS = Set.of(
            "/api/health",
            "/api/health/live",
            "/api/health/ready",
            "/api/version",
            "/api/auth/config",
            "/api/auth/csrf",
            "/api/auth/me",
            "/api/auth/demo",
            "/api/auth/logout",
            "/api/auth/activation",
            "/api/auth/activation/check",
            "/api/auth/password-reset/request",
            "/api/auth/password-reset/check",
            "/api/auth/password-reset",
            "/api/auth/email-verification",
            "/api/auth/invitation/check",
            "/api/auth/password",
            "/api/auth/mfa",
            "/api/auth/mfa/setup",
            "/api/auth/mfa/enable",
            "/api/auth/mfa/verify",
            "/api/auth/mfa/recovery-codes",
            "/api/auth/mfa/disable");

    static final String CONSOLE = "/api/operator/";

    private final JdbcTemplate db;
    private final MfaPolicy mfa;
    private final boolean demo;
    private final OperatorSessions operatorSessions;
    private final SignInSessions signInSessions;
    private final HttpSessionSecurityContextRepository sessions = new HttpSessionSecurityContextRepository();

    SessionGuard(
            JdbcTemplate db,
            MfaPolicy mfa,
            boolean demo,
            OperatorSessions operatorSessions,
            SignInSessions signInSessions) {
        this.db = db;
        this.mfa = mfa;
        this.demo = demo;
        this.operatorSessions = operatorSessions;
        this.signInSessions = signInSessions;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws IOException, ServletException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof OperatorUser operator) {
            if (operator(req, res, operator)) chain.doFilter(req, res);
            return;
        }
        if (auth != null && auth.getPrincipal() instanceof ErpUser user) {
            // MB-28a: the membership of the session's company (the home company when the session names none).
            // MB-2a: the password and two-step state are the person's (V129 persons), the rest the membership's.
            var rows = db.queryForList("""
                    SELECT u.tenant_id,p.email,u.name,u.role,u.active,u.session_version,p.must_change_password,
                           p.mfa_enabled_at,u.warehouse_scoped,t.demo,t.status,
                           m.company_id AS member_company,m.role AS member_role,c.active AS company_active
                    FROM users u JOIN tenants t ON t.id=u.tenant_id JOIN persons p ON p.id=u.person_id
                    LEFT JOIN company_memberships m ON m.tenant_id=u.tenant_id AND m.user_id=u.id
                         AND m.company_id=COALESCE(?,u.default_company_id)
                    LEFT JOIN companies c ON c.tenant_id=m.tenant_id AND c.id=m.company_id
                    WHERE u.id=?
                    """, user.actor().company(), user.actor().id());
            var row = rows.isEmpty() ? null : rows.getFirst();
            if (row == null
                    || !Boolean.TRUE.equals(row.get("active"))
                    || !"ACTIVE".equals(row.get("status"))
                    || !user.actor().tenant().equals(row.get("tenant_id"))
                    || row.get("member_company") == null
                    || !Boolean.TRUE.equals(row.get("company_active"))
                    || ((Number) row.get("session_version")).intValue() != user.sessionVersion()
                    || !registered(req, user)) {
                var session = req.getSession(false);
                if (session != null) session.invalidate();
                SecurityContextHolder.clearContext();
            } else {
                req.setAttribute(WarehouseAccessEnforcement.RESTRICTED, row.get("warehouse_scoped"));
                var actor = user.actor();
                String company = Objects.toString(row.get("member_company"));
                String role = Objects.toString(row.get("member_role"));
                if (!actor.email().equals(row.get("email"))
                        || !actor.name().equals(row.get("name"))
                        || !actor.role().equals(role)
                        || !company.equals(actor.company())) {
                    var fresh = new ErpUser(
                            new Actor(
                                    actor.id(),
                                    actor.tenant(),
                                    Objects.toString(row.get("email")),
                                    Objects.toString(row.get("name")),
                                    role,
                                    company),
                            user.hash(),
                            user.sessionVersion());
                    var context = SecurityContextHolder.createEmptyContext();
                    context.setAuthentication(
                            UsernamePasswordAuthenticationToken.authenticated(fresh, null, fresh.getAuthorities()));
                    SecurityContextHolder.setContext(context);
                    if (req.getSession(false) != null) sessions.saveContext(context, req, res);
                }
                var session = req.getSession(false);
                String uri = CanonicalApiPath.decodedPath(req);
                if (uri.startsWith(CONSOLE)) {
                    deny(res, "Only platform operators can use the operator console", "OPERATOR_ONLY");
                    return;
                }
                Object pending = session == null ? null : session.getAttribute(MfaService.PENDING);
                if (pending != null) {
                    if (System.currentTimeMillis() - (Long) pending > MfaService.PENDING_MILLIS) {
                        session.invalidate();
                        SecurityContextHolder.clearContext();
                    } else if (!OPEN_DURING_MFA.contains(uri)) {
                        deny(res, "Enter the code from your authenticator app to finish signing in", "MFA_REQUIRED");
                        return;
                    }
                    chain.doFilter(req, res);
                    return;
                }
                boolean passwordChange = Boolean.TRUE.equals(row.get("must_change_password"));
                boolean mfaSetup = session != null
                        && session.getAttribute(MfaService.PASSWORD_SESSION) != null
                        && row.get("mfa_enabled_at") == null
                        && (mfa.required(Objects.toString(row.get("role")), Boolean.TRUE.equals(row.get("demo")))
                                || mfa.required(role, Boolean.TRUE.equals(row.get("demo"))));
                // MB-14a: while either gate holds, the request limit counts this session on its own.
                if (session != null) RequestRateLimit.markSessionScoped(session, passwordChange || mfaSetup);
                if (passwordChange && !OPEN_DURING_PASSWORD_CHANGE.contains(uri)) {
                    deny(res, "Change your temporary password to continue", "PASSWORD_CHANGE_REQUIRED");
                    return;
                }
                if (mfaSetup && !OPEN_DURING_MFA_SETUP.contains(uri)) {
                    deny(res, "Set up two-step sign-in to continue", "MFA_SETUP_REQUIRED");
                    return;
                }
                CompanyContext.set(company);
                try {
                    chain.doFilter(req, res);
                } finally {
                    CompanyContext.clear();
                }
                return;
            }
        }
        chain.doFilter(req, res);
    }

    /**
     * The platform operator checks (V42). Returns whether the request may continue down the chain; false when this
     * method already answered it.
     */
    private boolean operator(HttpServletRequest req, HttpServletResponse res, OperatorUser principal)
            throws IOException {
        var rows = db.queryForList(
                "SELECT email,name,active,session_version,mfa_enabled_at,session_marker FROM platform_operators WHERE id=? AND retired_at IS NULL",
                principal.operator().id());
        var row = rows.isEmpty() ? null : rows.getFirst();
        var session = req.getSession(false);
        if (row == null
                || session == null
                || !Boolean.TRUE.equals(row.get("active"))
                || ((Number) row.get("session_version")).intValue() != principal.sessionVersion()) {
            end(req);
            return true;
        }
        var op = principal.operator();
        boolean demoPersona = demo
                && OperatorBootstrap.DEMO_ID.equals(op.id())
                && "platform".equals(session.getAttribute(OperatorMfaService.DEMO_PERSONA));
        boolean verified = session.getAttribute(OperatorMfaService.VERIFIED) != null || demoPersona;
        // V114: idle and absolute timeouts, and one current session (OperatorSessions).
        String ended = operatorSessions.check(
                session,
                (String) row.get("session_marker"),
                verified && session.getAttribute(MfaService.PENDING) == null,
                demoPersona);
        if (ended != null) {
            req.setAttribute(OperatorSessions.ENDED, ended);
            end(req);
            return true;
        }
        if (!op.email().equals(row.get("email")) || !op.name().equals(row.get("name"))) {
            var fresh = new OperatorUser(
                    new Operator(op.id(), Objects.toString(row.get("email")), Objects.toString(row.get("name"))),
                    principal.hash(),
                    principal.sessionVersion());
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(
                    UsernamePasswordAuthenticationToken.authenticated(fresh, null, fresh.getAuthorities()));
            SecurityContextHolder.setContext(context);
            sessions.saveContext(context, req, res);
        }
        String uri = CanonicalApiPath.decodedPath(req);
        // Even incomplete operator sign-ins cannot reach a tenant handler.
        if (!(uri.startsWith(CONSOLE) || OPERATOR_PATHS.contains(uri))) {
            deny(res, "Platform operators cannot open workspace data", "OPERATOR_FORBIDDEN");
            return false;
        }
        Object pending = session.getAttribute(MfaService.PENDING);
        if (pending != null) {
            if (System.currentTimeMillis() - (Long) pending > MfaService.PENDING_MILLIS) {
                end(req);
                return true;
            }
            if (OPEN_DURING_MFA.contains(uri)) return true;
            deny(res, "Enter the code from your authenticator app to finish signing in", "MFA_REQUIRED");
            return false;
        }
        if (!verified) {
            if (session.getAttribute(MfaService.PASSWORD_SESSION) == null || row.get("mfa_enabled_at") != null) {
                // Fail closed: an operator session that is neither verified nor setting up two-step sign-in ends.
                end(req);
                return true;
            }
            if (OPEN_DURING_MFA_SETUP.contains(uri)) return true;
            deny(res, "Set up two-step sign-in to continue", "MFA_SETUP_REQUIRED");
            return false;
        }
        return true;
    }

    /**
     * MB-2c: a session that stores a workspace user's sign-in must be open in the sign-in register ({@link
     * SignInSessions#check}: not ended, revoked, idle or past its absolute lifetime). A session that carries no register
     * key yet (one that began before V129, or a sign-in path that does not register) is registered now, as {@code
     * CONTINUED}, so every signed-in session is listed and revocable; a key whose row is missing or ended ends it.
     */
    private boolean registered(HttpServletRequest req, ErpUser user) {
        var session = req.getSession(false);
        if (session == null) return true;
        Object stored;
        try {
            stored = session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        } catch (IllegalStateException invalidated) {
            return false;
        }
        if (!(stored instanceof org.springframework.security.core.context.SecurityContext context)
                || context.getAuthentication() == null
                || !(context.getAuthentication().getPrincipal() instanceof ErpUser)) return true;
        if (session.getAttribute(SignInSessions.KEY) == null) {
            signInSessions.begin(req, user, "CONTINUED", null);
            return true;
        }
        return signInSessions.check(session, user) == null;
    }

    private static void end(HttpServletRequest req) {
        var session = req.getSession(false);
        if (session != null) session.invalidate();
        SecurityContextHolder.clearContext();
    }

    private static void deny(HttpServletResponse res, String message, String code) throws IOException {
        res.setStatus(403);
        res.setContentType("application/json");
        res.getWriter().write("{\"message\":\"" + message + "\",\"code\":\"" + code + "\"}");
    }
}
