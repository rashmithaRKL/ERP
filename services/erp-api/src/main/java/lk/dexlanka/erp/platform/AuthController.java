package lk.dexlanka.erp.platform;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.demo.DemoPersonas;
import lk.dexlanka.erp.operations.BuildVersion;
import lk.dexlanka.erp.sites.SiteAccessDemoSeed;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Health, CSRF bootstrap, current identity, the signed-in user's password change and the demo-only persona switch.
 * Login/logout are Spring Security URLs. V42: the identity and password routes also serve platform operators
 * ({@code kind=OPERATOR}); workspace users get {@code kind=TENANT} and their workspace's {@code entitlements}.
 */
@RestController
class AuthController {
    private final Store s;
    private final UserDetailsService users;
    private final PasswordService passwords;
    private final MfaService mfa;
    private final OperatorMfaService operatorMfa;
    private final Entitlements entitlements;
    private final PlatformAudit audit;
    private final SecurityEvents events;
    private final WorkspaceBranding branding;
    private final BuildVersion build;
    private final WorkspaceTheme theme;
    private final OperatorSessions operatorSessions;
    private final OperatorStepUp stepUp;
    private final ObjectProvider<DemoAccounts> demoAccounts;
    private final Persons persons;
    private final SignInSessions signInSessions;
    private final boolean demo;
    private final boolean hostedDemo;
    private final boolean showSampleAccounts;

    /** Demo persona switch: the role parameter and the persona's sign-in email (V42 adds the operator and trial admin). */
    static final Map<String, String> DEMO_PERSONAS = demoPersonas();

    AuthController(
            Store s,
            UserDetailsService users,
            PasswordService passwords,
            MfaService mfa,
            OperatorMfaService operatorMfa,
            Entitlements entitlements,
            PlatformAudit audit,
            SecurityEvents events,
            WorkspaceBranding branding,
            BuildVersion build,
            WorkspaceTheme theme,
            OperatorSessions operatorSessions,
            OperatorStepUp stepUp,
            ObjectProvider<DemoAccounts> demoAccounts,
            Persons persons,
            SignInSessions signInSessions,
            @Value("${app.demo:false}") boolean demo,
            @Value("${app.hosted-demo:false}") boolean hostedDemo,
            @Value("${app.demo.show-sample-accounts:false}") boolean showSampleAccounts) {
        this.s = s;
        this.users = users;
        this.passwords = passwords;
        this.mfa = mfa;
        this.operatorMfa = operatorMfa;
        this.entitlements = entitlements;
        this.audit = audit;
        this.events = events;
        this.branding = branding;
        this.build = build;
        this.theme = theme;
        this.operatorSessions = operatorSessions;
        this.stepUp = stepUp;
        this.demoAccounts = demoAccounts;
        this.persons = persons;
        this.signInSessions = signInSessions;
        this.demo = demo;
        this.hostedDemo = hostedDemo;
        this.showSampleAccounts = showSampleAccounts;
    }

    /**
     * Whether {@code POST /api/auth/demo} signs personas in: always in the public demo (its guests have no passwords),
     * and in the local demo only with {@code app.demo.show-sample-accounts=true}, so a link shared with a client opens
     * the sign-in page and never a persona.
     */
    private boolean personas() {
        return demo && (hostedDemo || showSampleAccounts);
    }

    private static Map<String, String> demoPersonas() {
        var personas = new LinkedHashMap<String, String>();
        for (String role : List.of(
                "admin", "planner", "operator", "warehouse", "quality", "maintenance", "finance", "hr", "cashier"))
            personas.put(role, "demo." + role + "@dexlanka.test");
        // V37: the warehouse-scoped persona of the demo workspace (its account is checked again in demo()).
        personas.put("scoped", SiteAccessDemoSeed.USER_EMAIL);
        personas.put("platform", OperatorBootstrap.DEMO_EMAIL);
        personas.put("trial", "demo.trial@dexlanka.test");
        return Map.copyOf(personas);
    }

    @WarehouseScopedRoute
    @GetMapping("/api/health")
    Map<String, Object> health() {
        s.db().queryForObject("SELECT 1", Integer.class);
        return Map.of("status", "UP");
    }

    /**
     * MB-14a: {@code version} is the build's release number (only that; {@code /api/version} has the rest).
     * {@code demoPersonas} says whether the persona switch ({@code POST /api/auth/demo}) is open. The local demo adds
     * {@code demoAccounts}, its sample password sign-ins ({@link DemoAccounts}), only with {@code
     * app.demo.show-sample-accounts=true}; no other profile has the key.
     */
    @WarehouseScopedRoute
    @GetMapping("/api/auth/config")
    Map<String, Object> config() {
        var result = new LinkedHashMap<String, Object>();
        result.put("demo", demo);
        result.put("publicDemo", hostedDemo);
        result.put("version", build.version());
        result.put("demoPersonas", personas());
        var accounts = showSampleAccounts ? demoAccounts.getIfAvailable() : null;
        if (accounts != null) result.put("demoAccounts", accounts.describe());
        return result;
    }

    @WarehouseScopedRoute
    @GetMapping("/api/auth/csrf")
    Map<String, String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }

    /**
     * The signed-in user. {@code mustChangePassword} is true after an administrator reset (and for new accounts). V17:
     * {@code mfaPending} while the code step of a sign-in is due, {@code mfaSetupRequired} while an administrator still
     * has to set up two-step sign-in, plus the account's {@code mfaEnabled}, {@code mfaRequired} and
     * {@code recoveryCodesLeft}. V110: {@code theme}, the workspace's theme tokens that differ from the defaults.
     */
    @WarehouseScopedRoute
    @GetMapping("/api/auth/me")
    Map<String, Object> me(Authentication auth, HttpServletRequest req) {
        if (auth != null && auth.getPrincipal() instanceof OperatorUser) return operator(Operator.of(auth), req);
        var a = Actor.of(auth);
        // MB-2a: the password state is the person's (V129), the rest the membership's.
        var account = s.one("""
                SELECT p.id AS person_id,p.must_change_password,u.last_login_at,p.password_changed_at,u.warehouse_scoped,
                       p.email_verified_at
                FROM users u JOIN persons p ON p.id=u.person_id WHERE u.tenant_id=? AND u.id=?""", a.tenant(), a.id());
        var result = new LinkedHashMap<String, Object>();
        result.put("id", a.id());
        result.put("name", a.name());
        result.put("email", a.email());
        result.put("role", a.role());
        result.put("kind", "TENANT");
        result.put("tenant", s.one("SELECT id,name,currency,demo FROM tenants WHERE id=?", a.tenant()));
        result.put("branding", branding.read(a.tenant()));
        result.put("theme", theme.tokens(a.tenant()));
        result.put("publicDemo", hostedDemo);
        // MB-28a: the session's company and every active company the user is a member of (the web shows a switcher
        // when there is more than one).
        result.put(
                "company",
                s.one(
                        "SELECT id,code,name,legal_name,(id=tenant_id) AS primary_company FROM companies WHERE tenant_id=? AND id=?",
                        a.tenant(),
                        Store.company(a)));
        result.put("companies", CompanySwitch.memberships(s, a));
        result.put("entitlements", entitlements.describe(a.tenant(), "ADMIN".equals(a.role())));
        // V133 (D15): the shop type's pages and overview cards (null without a shop profile: everything shown).
        result.put("shop", ShopFeatures.describe(s, a.tenant()));
        result.put("mustChangePassword", Boolean.TRUE.equals(account.get("must_change_password")));
        result.put("warehouseScoped", Boolean.TRUE.equals(account.get("warehouse_scoped")));
        result.put("lastLoginAt", account.get("last_login_at"));
        result.put("passwordChangedAt", account.get("password_changed_at"));
        result.put("emailVerified", account.get("email_verified_at") != null);
        // MB-2a: the workspaces the person can switch to (the current one included).
        result.put("workspaces", persons.workspaces(account.get("person_id").toString(), a.tenant()));
        var status = mfa.status(a);
        result.putAll(status);
        var session = req.getSession(false);
        result.put("mfaPending", session != null && session.getAttribute(MfaService.PENDING) != null);
        result.put(
                "mfaSetupRequired",
                session != null
                        && session.getAttribute(MfaService.PASSWORD_SESSION) != null
                        && Boolean.TRUE.equals(status.get("mfaRequired"))
                        && !Boolean.TRUE.equals(status.get("mfaEnabled")));
        return result;
    }

    /**
     * {@code /api/auth/me} for a platform operator (V42). {@code tenant} is a placeholder naming the platform, so the
     * shared sign-in screens can address the operator; it carries no workspace. V114 adds {@code lastLoginAddress},
     * {@code previousSignIn} (the completed sign-in before this one) and {@code session} ({@link OperatorSessions}).
     */
    private Map<String, Object> operator(Operator op, HttpServletRequest req) {
        var account = s.one(
                "SELECT last_login_at,last_login_ip,previous_login_at,previous_login_ip,password_changed_at FROM platform_operators WHERE id=?",
                op.id());
        var result = new LinkedHashMap<String, Object>();
        result.put("id", op.id());
        result.put("name", op.name());
        result.put("email", op.email());
        result.put("role", "PLATFORM_OPERATOR");
        result.put("kind", "OPERATOR");
        var tenant = new LinkedHashMap<String, Object>();
        tenant.put("id", null);
        tenant.put("name", PlatformBrand.PLATFORM);
        tenant.put("currency", null);
        tenant.put("demo", demo);
        result.put("tenant", tenant);
        result.put("mustChangePassword", false);
        result.put("lastLoginAt", account.get("last_login_at"));
        result.put("lastLoginAddress", account.get("last_login_ip"));
        if (account.get("previous_login_at") == null) result.put("previousSignIn", null);
        else {
            var previous = new LinkedHashMap<String, Object>();
            previous.put("at", account.get("previous_login_at"));
            previous.put("address", account.get("previous_login_ip"));
            result.put("previousSignIn", previous);
        }
        result.put("passwordChangedAt", account.get("password_changed_at"));
        var status = operatorMfa.status(op);
        result.putAll(status);
        var session = req.getSession(false);
        result.put("session", operatorSessions.describe(session));
        result.put("mfaPending", session != null && session.getAttribute(MfaService.PENDING) != null);
        result.put(
                "mfaSetupRequired",
                session != null
                        && session.getAttribute(MfaService.PENDING) == null
                        && session.getAttribute(OperatorMfaService.VERIFIED) == null
                        && session.getAttribute(OperatorMfaService.DEMO_PERSONA) == null
                        && !Boolean.TRUE.equals(status.get("mfaEnabled")));
        return result;
    }

    /**
     * Changes the signed-in user's password (current password required). The user's other sessions end on their next
     * request; this session continues under a new session id.
     */
    @WarehouseScopedRoute
    @PostMapping("/api/auth/password")
    Map<String, Object> changePassword(
            Authentication auth,
            @Valid @RequestBody AccountCommands.ChangePassword c,
            @RequestHeader("Idempotency-Key") String k,
            HttpServletRequest req,
            HttpServletResponse res) {
        if (auth != null && auth.getPrincipal() instanceof OperatorUser) {
            // Security review 22 December 2026 (M4): the operator's password change needs a current step-up too.
            stepUp.require(req);
            var op = Operator.of(auth);
            var result = operatorMfa.changePassword(op, c, k);
            signIn(users.loadUserByUsername(op.email()), req, res);
            return result;
        }
        var actor = Actor.of(auth);
        var result = passwords.change(actor, c, k, req.getSession(false));
        // MB-28a: the session stays in its company; MB-2a: and in its workspace.
        signIn(persons.reload(actor), req, res);
        return result;
    }

    /**
     * The demo persona switch (demo profile only; 404 otherwise). V42 adds {@code platform} (the demo platform operator)
     * and {@code trial} (the administrator of the fictional trial workspace); V37 added {@code scoped} (the
     * warehouse-scoped persona of the demo workspace). A persona session is not a password session, so it skips
     * two-step sign-in like every demo persona (ADR-008).
     */
    @WarehouseScopedRoute
    @PostMapping("/api/auth/demo")
    Map<String, Object> demo(
            HttpServletRequest req, HttpServletResponse res, @RequestParam(required = false) String role) {
        if (!personas()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (role == null) role = hostedDemo ? HostedDemo.DEFAULT_ROLE : "admin";
        if (hostedDemo && !HostedDemo.ROLES.contains(role))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This role is unavailable in the public demo");
        String email = DEMO_PERSONAS.get(role);
        if (email == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown demo role");
        UserDetails u;
        try {
            u = users.loadUserByUsername(email);
            if (hostedDemo
                    && !(u instanceof ErpUser guest
                            && DemoPersonas.TENANT.equals(guest.actor().tenant())))
                throw new UsernameNotFoundException("Demo persona unavailable");
            if ("scoped".equals(role)
                    && !(u instanceof ErpUser scoped
                            && DemoPersonas.TENANT.equals(scoped.actor().tenant())
                            && SiteAccessDemoSeed.USER_ID.equals(scoped.actor().id())))
                throw new UsernameNotFoundException("Demo persona unavailable");
        } catch (UsernameNotFoundException e) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This demo persona is deactivated; an administrator can reactivate it under Administration → Users");
        }
        if ("platform".equals(role)
                && (!(u instanceof OperatorUser operator)
                        || !OperatorBootstrap.DEMO_ID.equals(operator.operator().id())))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The demo platform operator is unavailable");
        if (u instanceof ErpUser user
                && !"ACTIVE"
                        .equals(s.db().queryForObject(
                                        "SELECT status FROM tenants WHERE id=?",
                                        String.class,
                                        user.actor().tenant())))
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "This demo persona's workspace is suspended. Reactivate it in the operator console");
        signInSessions.end(req.getSession(false), "SIGNED_OUT");
        signIn(u, req, res);
        var session = req.getSession();
        session.removeAttribute(MfaService.PENDING);
        session.removeAttribute(MfaService.PASSWORD_SESSION);
        session.removeAttribute(MfaService.ENROLLING);
        session.removeAttribute(OperatorMfaService.VERIFIED);
        session.setAttribute(OperatorMfaService.DEMO_PERSONA, role);
        if (u instanceof OperatorUser operator) {
            // V114: the demo persona gets the operator session clocks, not the one-session rule (several visitors).
            operatorSessions.begin(session);
            s.db().update(
                            "UPDATE platform_operators SET last_login_at=now() WHERE id=?",
                            operator.operator().id());
            audit.log(operator.operator(), "OPERATOR_SIGNED_IN", null, email, "Demo persona sign-in");
            events.record(SecurityEvents.SIGN_IN_SUCCEEDED, operator.operator(), "Demo persona", req);
        } else {
            var user = (ErpUser) u;
            s.db().update(
                            "UPDATE users SET last_login_at=now() WHERE id=?",
                            user.actor().id());
            // MB-2c: a persona session is registered like a password one (device list, lifetimes, revocation).
            signInSessions.begin(req, user, "DEMO", null);
            persons.used(persons.personOf(user.actor()), user.actor().tenant(), true);
            events.record(SecurityEvents.SIGN_IN_SUCCEEDED, user.actor(), "Demo persona", req);
        }
        return Map.of("authenticated", true);
    }

    /** Stores {@code u} as the session principal under a fresh session id, with the signed-in idle time. */
    static void signIn(UserDetails u, HttpServletRequest req, HttpServletResponse res) {
        SessionLimits.signedIn(req.getSession());
        req.changeSessionId();
        var ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(new UsernamePasswordAuthenticationToken(u, null, u.getAuthorities()));
        SecurityContextHolder.setContext(ctx);
        new HttpSessionSecurityContextRepository().saveContext(ctx, req, res);
    }
}
