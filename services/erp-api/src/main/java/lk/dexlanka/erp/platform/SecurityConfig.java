package lk.dexlanka.erp.platform;

import java.time.Duration;
import lk.dexlanka.erp.operations.WorkspaceRateLimit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/**
 * Session authentication (form login at {@code /api/auth/login}), CSRF on every unsafe method, JSON error bodies, the
 * login rate limit ({@link LoginRateLimit}), the V97 rate limit of the public activation routes ({@link
 * ActivationRateLimit}) and per-request session revalidation ({@link SessionGuard}). Only active accounts can sign in; a
 * successful sign-in records {@code users.last_login_at} and reports {@code mustChangePassword}; with two-step sign-in
 * on (V17) it reports {@code mfaRequired} instead and the sign-in completes at {@code /api/auth/mfa/verify}. Every route except the
 * few {@code permitAll} ones requires a signed-in user; role checks happen in the domain services via
 * {@link Actor#allow}.
 *
 * <p>EP-1b: a wrong password counts toward the per-account lockout ({@link SignInProtection}) and every outcome is a
 * security event ({@link SecurityEvents}): {@code SIGN_IN_SUCCEEDED} when a password-only sign-in completes (with two-step
 * sign-in on, when the code step completes, in {@code MfaController}), {@code SIGN_IN_FAILED} for a wrong password, an
 * unknown or deactivated account and a suspended workspace.
 *
 * <p>Security hardening review, 22 December 2026: the chain's authentication manager is {@link LockAwareAuthentication}
 * alone (the account lock holds inside authentication too, H1); {@link CanonicalApiPath} refuses encoded API paths before
 * this chain; no request is saved on a 401 and only {@code GET /api/auth/csrf} starts a signed-out session, with a short
 * idle time that a sign-in raises ({@link SessionLimits}, M1).
 * <p>MB-14a: the liveness and readiness probes ({@code /api/health/live}, {@code /api/health/ready}) are open like
 * {@code /api/health}; the request limit ({@link RequestRateLimit}) runs right before {@link SessionGuard}, so a throttled
 * principal costs no revalidation query, and {@link WorkspaceRequestContext} right after it (the logging context's
 * identity).
 * <p>V114 (MB-0i): {@link OperatorAccess}'s gate (operator host and networks) runs after CSRF and before the sign-in
 * limits; an operator's password sign-in starts its session clocks ({@link OperatorSessions#begin}); a session that
 * {@link SessionGuard} ended for an operator reason gets {@code code=OPERATOR_SESSION_ENDED} and the reason in its 401.
 */
@Configuration
class SecurityConfig {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    /**
     * Workspace users first, then (V42) platform operators: one sign-in name space, kept disjoint by the database
     * triggers {@code users_email_not_operator} and {@code platform_operators_email_not_user}.
     */
    @Bean
    UserDetailsService users(Store s, Persons persons) {
        return entered -> {
            // M1 (security review 22 December 2026): the entered name is folded once, in Java, and the same value is
            // what the lockout, the operator delay and the operator gate use (SecurityEvents.account).
            String email = SecurityEvents.account(entered);
            if (email == null) throw new UsernameNotFoundException("Invalid credentials");
            // MB-2a (V129): the name is a person's; the session works in one of the person's memberships, read under
            // its own workspace's row-level security context (Persons).
            var person = persons.byEmail(email);
            if (person != null) return persons.signInPrincipal(person);
            var operators = s.list(
                    "SELECT * FROM platform_operators WHERE lower(email)=? AND active=true AND retired_at IS NULL",
                    email);
            if (operators.isEmpty()) throw new UsernameNotFoundException("Invalid credentials");
            var o = operators.getFirst();
            return new OperatorUser(
                    new Operator(
                            o.get("id").toString(),
                            o.get("email").toString(),
                            o.get("name").toString()),
                    o.get("password_hash").toString(),
                    ((Number) o.get("session_version")).intValue());
        };
    }

    @Bean
    SecurityFilterChain chain(
            HttpSecurity http,
            Store store,
            Persons persons,
            SignInSessions signInSessions,
            MfaService mfa,
            OperatorMfaService operatorMfa,
            MfaPolicy policy,
            PlatformAudit audit,
            SignInProtection signIns,
            SecurityEvents events,
            WorkspaceRateLimit workspaceRateLimit,
            OperatorSessions operatorSessions,
            OperatorAccess operatorAccess,
            @Value("${app.demo:false}") boolean demo,
            @Value("${app.hosted-demo:false}") boolean hostedDemo,
            @Value("${app.security.activation.max-requests-per-minute:" + ActivationRateLimit.DEFAULT_PER_MINUTE + "}")
                    int activationPerMinute,
            @Value("${app.security.sessions.anonymous-timeout:10m}") Duration anonymousTimeout)
            throws Exception {
        http.authorizeHttpRequests(a -> a.requestMatchers(
                                "/api/auth/csrf",
                                "/api/auth/config",
                                "/api/auth/demo",
                                "/api/auth/activation",
                                "/api/auth/activation/check",
                                // MB-2b, V129: one-time links, used before or instead of signing in.
                                "/api/auth/password-reset/request",
                                "/api/auth/password-reset/check",
                                "/api/auth/password-reset",
                                "/api/auth/email-verification",
                                "/api/auth/invitation/check",
                                "/api/auth/invitation/accept",
                                "/api/health",
                                "/api/health/live",
                                "/api/health/ready",
                                // V127: the customer's payment page, the demo's simulated payment and PayHere's
                                // notify URL, see docs/security/PAYMENTS.md.
                                "/api/public/payments/view",
                                "/api/public/payments/simulate",
                                "/api/public/payments/payhere/notify",
                                // V131: a shop's cake order page and the customer's status page: POST with a CSRF
                                // token and per-address limits, see PublicCakePortal.
                                "/api/public/cake-portal/shop",
                                "/api/public/cake-portal/quote",
                                "/api/public/cake-portal/requests",
                                "/api/public/cake-portal/status",
                                "/api/public/cake-portal/respond",
                                "/api/public/cake-portal/pay",
                                "/api/public/cake-portal/transfer")
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .authenticationManager(new ProviderManager(
                        new LockAwareAuthentication(users(store, persons), passwordEncoder(), signIns, operatorAccess)))
                .csrf(c -> c.csrfTokenRepository(new SessionLimits.CsrfTokens(anonymousTimeout))
                        // V127: PayHere posts server to server without a session; its md5sig is the check.
                        .ignoringRequestMatchers(PathPatternRequestMatcher.withDefaults()
                                .matcher(HttpMethod.POST, "/api/public/payments/payhere/notify")))
                .requestCache(c -> c.requestCache(new NullRequestCache()))
                .sessionManagement(s -> s.sessionFixation(f -> f.changeSessionId()))
                .formLogin(f -> f.loginProcessingUrl("/api/auth/login")
                        .usernameParameter("email")
                        .successHandler((req, res, auth) -> {
                            var session = req.getSession();
                            SessionLimits.signedIn(session);
                            // A password sign-in starts afresh: no earlier code step or demo persona carries over.
                            session.removeAttribute(OperatorMfaService.VERIFIED);
                            session.removeAttribute(OperatorMfaService.DEMO_PERSONA);
                            session.removeAttribute(MfaService.PASSWORD_SESSION);
                            session.removeAttribute(MfaService.PENDING);
                            session.removeAttribute(MfaService.ENROLLING);
                            // MB-2c: an earlier workspace sign-in of this browser session leaves the register.
                            signInSessions.end(session, "SIGNED_OUT");
                            res.setContentType("application/json");
                            if (auth.getPrincipal() instanceof OperatorUser operator
                                    && demo
                                    && !hostedDemo
                                    && OperatorBootstrap.DEMO_ID.equals(
                                            operator.operator().id())) {
                                // The local demo's sample super-admin sign-in (DemoAccounts) is the platform persona:
                                // the same exemption as the persona switch (ADR-008), never outside the demo.
                                signIns.succeeded(operator.operator().email());
                                operatorSessions.begin(session);
                                session.setAttribute(OperatorMfaService.DEMO_PERSONA, "platform");
                                store.db()
                                        .update(
                                                "UPDATE platform_operators SET last_login_at=now() WHERE id=?",
                                                operator.operator().id());
                                audit.log(
                                        operator.operator(),
                                        "OPERATOR_SIGNED_IN",
                                        null,
                                        operator.operator().email(),
                                        "Demo sample sign-in");
                                events.record(
                                        SecurityEvents.SIGN_IN_SUCCEEDED,
                                        operator.operator(),
                                        "Demo sample password",
                                        req);
                                res.getWriter()
                                        .write(
                                                "{\"authenticated\":true,\"kind\":\"OPERATOR\",\"mfaRequired\":false,\"mustChangePassword\":false}");
                                return;
                            }
                            if (auth.getPrincipal() instanceof OperatorUser operator) {
                                // V42: operators always use two-step sign-in (the code step, or the set-up first).
                                boolean second =
                                        operatorMfa.enabled(operator.operator().id());
                                signIns.succeeded(operator.operator().email());
                                operatorSessions.begin(session);
                                if (second) session.setAttribute(MfaService.PENDING, System.currentTimeMillis());
                                else {
                                    session.setAttribute(MfaService.PASSWORD_SESSION, true);
                                    events.record(
                                            SecurityEvents.SIGN_IN_SUCCEEDED,
                                            operator.operator(),
                                            "Password; two-step sign-in set-up pending",
                                            req);
                                }
                                res.getWriter()
                                        .write("{\"authenticated\":true,\"kind\":\"OPERATOR\",\"mfaRequired\":" + second
                                                + ",\"mustChangePassword\":false}");
                                return;
                            }
                            var principal = (ErpUser) auth.getPrincipal();
                            var actor = principal.actor();
                            String id = actor.id();
                            // MB-2a: the forced change belongs to the person's password, the status to the workspace.
                            var account = store.db()
                                    .queryForMap(
                                            "SELECT p.must_change_password,t.status,p.id AS person FROM persons p,tenants t WHERE p.id=? AND t.id=?",
                                            persons.personOf(actor),
                                            actor.tenant());
                            signIns.succeeded(actor.email());
                            if (!"ACTIVE".equals(account.get("status"))) {
                                // V42: a suspended workspace cannot sign in (said only after a correct password).
                                events.record(SecurityEvents.SIGN_IN_FAILED, actor, "Workspace suspended", req);
                                session.invalidate();
                                SecurityContextHolder.clearContext();
                                res.setStatus(403);
                                res.getWriter()
                                        .write(
                                                "{\"message\":\"This workspace is suspended. Contact your service provider.\",\"code\":\"WORKSPACE_SUSPENDED\"}");
                                return;
                            }
                            boolean change = Boolean.TRUE.equals(account.get("must_change_password"));
                            boolean second = mfa.enabled(actor);
                            // MB-2c: the session enters the sign-in register (device list, lifetimes, revocation).
                            signInSessions.begin(req, principal, "PASSWORD", req.getParameter("timeZone"));
                            persons.used(account.get("person").toString(), actor.tenant(), !second);
                            if (second) session.setAttribute(MfaService.PENDING, System.currentTimeMillis());
                            else {
                                session.setAttribute(MfaService.PASSWORD_SESSION, true);
                                store.db().update("UPDATE users SET last_login_at=now() WHERE id=?", id);
                                events.record(SecurityEvents.SIGN_IN_SUCCEEDED, actor, "Password", req);
                            }
                            res.getWriter()
                                    .write("{\"authenticated\":true,\"kind\":\"TENANT\",\"mfaRequired\":" + second
                                            + ",\"mustChangePassword\":" + change + "}");
                        })
                        .failureHandler(signInFailed(signIns))
                        .permitAll())
                .logout(l -> l.logoutUrl("/api/auth/logout")
                        // MB-2c: the register row ends before the session is invalidated.
                        .addLogoutHandler((req, res, auth) -> signInSessions.end(req.getSession(false), "SIGNED_OUT"))
                        .logoutSuccessHandler((req, res, auth) -> {
                            if (auth != null && auth.getPrincipal() instanceof OperatorUser operator) {
                                audit.log(
                                        operator.operator(),
                                        "OPERATOR_SIGNED_OUT",
                                        null,
                                        operator.operator().email(),
                                        "Signed out");
                            }
                            res.setStatus(204);
                        }))
                .exceptionHandling(e -> e.authenticationEntryPoint((req, res, err) -> {
                            res.setStatus(401);
                            res.setContentType("application/json");
                            Object ended = req.getAttribute(OperatorSessions.ENDED);
                            res.getWriter()
                                    .write(
                                            ended == null
                                                    ? "{\"message\":\"Please sign in\"}"
                                                    : "{\"message\":\"Please sign in\",\"code\":\"OPERATOR_SESSION_ENDED\",\"reason\":\""
                                                            + ended + "\"}");
                        })
                        .accessDeniedHandler((req, res, err) -> {
                            res.setStatus(403);
                            res.setContentType("application/json");
                            if (err instanceof CsrfException && QueuedWriteOwner.isQueued(req)) {
                                res.getWriter()
                                        .write("{\"message\":\"Refresh your session to send queued writes\",\"code\":\""
                                                + QueuedWriteOwner.SESSION_REQUIRED + "\"}");
                                return;
                            }
                            res.getWriter()
                                    .write(
                                            "{\"message\":\"Access denied or session token expired. Refresh and try again.\"}");
                        }))
                .headers(h ->
                        h.contentSecurityPolicy(c -> c.policyDirectives("default-src 'none'; frame-ancestors 'none'")));
        if (hostedDemo)
            http.addFilterBefore(new HostedDemo.ReadOnlyFilter(), UsernamePasswordAuthenticationFilter.class);
        http.addFilterBefore(operatorAccess.gate(), UsernamePasswordAuthenticationFilter.class);
        http.addFilterBefore(new LoginRateLimit(signIns), UsernamePasswordAuthenticationFilter.class);
        http.addFilterBefore(new ActivationRateLimit(activationPerMinute), UsernamePasswordAuthenticationFilter.class);
        // Filters of equal order keep the order they were added in: the request limit, SessionGuard, then the logging
        // context's identity.
        http.addFilterBefore(new RequestRateLimit(workspaceRateLimit), AuthorizationFilter.class);
        http.addFilterBefore(
                new SessionGuard(store.db(), policy, demo, operatorSessions, signInSessions),
                AuthorizationFilter.class);
        http.addFilterBefore(new WorkspaceRequestContext(), AuthorizationFilter.class);
        return http.build();
    }

    /**
     * A refused password sign-in: a name locked inside authentication ({@link LockAwareAuthentication}) gets the same
     * 429 {@code ACCOUNT_LOCKED} as from {@link LoginRateLimit} and is not counted again; anything else is a failure
     * that counts toward the lockout.
     */
    static AuthenticationFailureHandler signInFailed(SignInProtection signIns) {
        return (req, res, e) -> {
            if (e instanceof LoginRateLimit.Locked locked) {
                signIns.blocked(req.getParameter("email"), locked.left(), req);
                LoginRateLimit.refuseLocked(res, locked.left());
                return;
            }
            // V114 M1: the operator's account outside its host or networks: answered like a wrong password, not
            // counted.
            if (!(e instanceof OperatorAccess.Refused)) signIns.failed(req.getParameter("email"), req);
            res.setStatus(401);
            res.setContentType("application/json");
            res.getWriter().write("{\"message\":\"Email or password is incorrect\"}");
        };
    }
}
