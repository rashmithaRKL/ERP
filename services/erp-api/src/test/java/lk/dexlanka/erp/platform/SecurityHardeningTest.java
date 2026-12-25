package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.apache.catalina.core.StandardContext;
import org.apache.catalina.session.ManagerBase;
import org.apache.catalina.session.StandardManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.web.server.ResponseStatusException;

/**
 * Security hardening review, 22 December 2026: each defence on its own, without relying on {@link CanonicalApiPath}
 * refusing the encoded spelling first (H1, H2), plus the session bounds (M1) and the demo guards (L4).
 */
class SecurityHardeningTest extends IntegrationTestBase {
    static final String PASSWORD = "integration-password-123";

    @Autowired
    SignInProtection protection;

    @Autowired
    UserDetailsService users;

    @Autowired
    MfaPolicy mfaPolicy;

    @Autowired
    OperatorSessions operatorSessions;

    @Autowired
    SignInSessions signInSessions;

    @Autowired
    OperatorAccess operatorAccess;

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    static MockHttpServletRequest request(String method, String rawUri) {
        var request = new MockHttpServletRequest(method, rawUri);
        request.setRemoteAddr(SignInProtectionTest.address());
        return request;
    }

    /** A request as the servlet container presents it: raw request URI, decoded servlet path. */
    static MockHttpServletRequest mapped(String method, String rawUri, String servletPath) {
        var request = request(method, rawUri);
        request.setServletPath(servletPath);
        return request;
    }

    void lock(String email) {
        for (int i = 0; i < protection.maxFailures(); i++) protection.failed(email, request("POST", "/api/auth/login"));
        assertThat(protection.lockedFor(email)).isPositive();
    }

    // ------------------------------------------------------------------ H1 (c): canonical API paths

    @Test
    void canonicalApiPathRefusesEncodedAndUnnormalisedApiPathsOnly() throws Exception {
        var filter = new CanonicalApiPath();
        for (var refused : List.of(
                mapped("POST", "/api/auth/l%6Fgin", "/api/auth/login"),
                mapped("GET", "/%61pi/state", "/api/state"),
                mapped("GET", "/api/items;jsessionid=x", "/api/items"),
                mapped("GET", "/api//items", "/api/items"),
                mapped("GET", "/api/items/%zz", "/api/items/%zz"))) {
            refused.setAttribute(RequestCorrelation.ID, "test-request-id");
            var response = new MockHttpServletResponse();
            var chain = new MockFilterChain();
            filter.doFilter(refused, response, chain);
            assertThat(response.getStatus()).as(refused.getRequestURI()).isEqualTo(400);
            assertThat(chain.getRequest()).isNull();
            assertThat(response.getContentAsString())
                    .contains(CanonicalApiPath.DETAIL)
                    .contains("\"requestId\":\"test-request-id\"");
        }
        for (var passed : List.of(
                mapped("POST", "/api/auth/login", "/api/auth/login"),
                mapped(
                        "GET",
                        "/api/items/0b7f3c52-31b7-4d0b-9a4e-6f0b0c1d2e3f",
                        "/api/items/0b7f3c52-31b7-4d0b-9a4e-6f0b0c1d2e3f"),
                mapped("GET", "/assets/a%20b.js", "/assets/a b.js"),
                request("GET", "/api/state"))) {
            var chain = new MockFilterChain();
            filter.doFilter(passed, new MockHttpServletResponse(), chain);
            assertThat(chain.getRequest()).as(passed.getRequestURI()).isNotNull();
        }
    }

    // ------------------------------------------------------------------ H1 (b): the limits match the decoded path

    @Test
    void theSignInLimitCountsAnEncodedSpelling() throws Exception {
        var limit = new LoginRateLimit(null);
        String from = SignInProtectionTest.address();
        for (int i = 0; i < LoginRateLimit.MAX_PER_MINUTE; i++) {
            var request = request("POST", "/api/auth/l%6Fgin");
            request.setRemoteAddr(from);
            var chain = new MockFilterChain();
            limit.doFilter(request, new MockHttpServletResponse(), chain);
            assertThat(chain.getRequest()).isNotNull();
        }
        var request = request("POST", "/api/auth/l%6Fgin");
        request.setRemoteAddr(from);
        var response = new MockHttpServletResponse();
        limit.doFilter(request, response, new MockFilterChain());
        assertThat(response.getStatus()).isEqualTo(429);
    }

    @Test
    void theActivationLimitCountsEncodedSpellings() throws Exception {
        var limit = new ActivationRateLimit(1);
        String from = SignInProtectionTest.address();
        var first = request("POST", "/api/auth/activation/ch%65ck");
        first.setRemoteAddr(from);
        var chain = new MockFilterChain();
        limit.doFilter(first, new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();
        var second = request("POST", "/api/auth/%61ctivation");
        second.setRemoteAddr(from);
        var response = new MockHttpServletResponse();
        limit.doFilter(second, response, new MockFilterChain());
        assertThat(response.getStatus()).isEqualTo(429);
    }

    // ------------------------------------------------------------------ H1 (a): the lock holds inside authentication

    @Test
    void authenticationRefusesALockedNameWhetherOrNotItHasAnAccount() {
        var authentication = new LockAwareAuthentication(users, passwords, protection, operatorAccess);
        var user = createUser(createTenant("Lock inside authentication").id(), "PLANNER", PASSWORD);
        var colleague = createUser(user.tenant(), "PLANNER", PASSWORD);
        String nobody = "nobody-" + Store.id() + "@example.test";
        lock(user.email());
        lock(nobody);

        assertThatThrownBy(() -> authentication.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(
                        user.email().toUpperCase(), PASSWORD)))
                .isInstanceOf(LoginRateLimit.Locked.class)
                .satisfies(e -> assertThat(((LoginRateLimit.Locked) e).left()).isPositive());
        assertThatThrownBy(() -> authentication.authenticate(
                        UsernamePasswordAuthenticationToken.unauthenticated(nobody, PASSWORD)))
                .isInstanceOf(LoginRateLimit.Locked.class);
        // Other names still sign in or fail as before.
        assertThat(authentication
                        .authenticate(UsernamePasswordAuthenticationToken.unauthenticated(colleague.email(), PASSWORD))
                        .isAuthenticated())
                .isTrue();
        assertThatThrownBy(() -> authentication.authenticate(
                        UsernamePasswordAuthenticationToken.unauthenticated(colleague.email(), "wrong-password")))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void aNameLockedInsideAuthenticationGetsTheFiltersAnswerAndIsNotCountedAgain() throws Exception {
        var user = createUser(createTenant("Locked answer").id(), "PLANNER", PASSWORD);
        lock(user.email());
        long failures = count(
                "SELECT COUNT(*) FROM security_events WHERE account=? AND event=?",
                user.email(),
                SecurityEvents.SIGN_IN_FAILED);
        var request = request("POST", "/api/auth/login");
        request.setParameter("email", user.email());
        var response = new MockHttpServletResponse();
        SecurityConfig.signInFailed(protection)
                .onAuthenticationFailure(request, response, new LoginRateLimit.Locked(Duration.ofMinutes(15)));

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("900");
        assertThat(s.decode(response.getContentAsString()))
                .containsEntry("code", "ACCOUNT_LOCKED")
                .containsEntry("message", SignInProtectionTest.LOCKED);
        assertThat(count(
                        "SELECT COUNT(*) FROM security_events WHERE account=? AND event=?",
                        user.email(),
                        SecurityEvents.SIGN_IN_FAILED))
                .isEqualTo(failures);
        assertThat(count(
                        "SELECT COUNT(*) FROM security_events WHERE account=? AND event=?",
                        user.email(),
                        SecurityEvents.SIGN_IN_BLOCKED))
                .isEqualTo(1);
    }

    // ------------------------------------------------------------------ H2: decisions on the decoded path

    @Test
    void costFieldsAreRedactedForAnEncodedApiPath() {
        var operator = createUser(createTenant("Encoded redaction").id(), "OPERATOR");
        var context = SecurityContextHolder.createEmptyContext();
        var principal = new ErpUser(operator, "unused");
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
        var body = Map.of("quantity", 5, "unit_cost", 12, "standard_cost", 10);

        Object redacted = new FieldAccessAdvice()
                .beforeBodyWrite(
                        body,
                        null,
                        MediaType.APPLICATION_JSON,
                        MappingJackson2HttpMessageConverter.class,
                        new ServletServerHttpRequest(request("GET", "/%61pi/inventory/lots")),
                        null);

        assertThat(String.valueOf(((Map<?, ?>) redacted).keySet())).isEqualTo("[quantity]");
    }

    @Test
    void aWorkspaceUserIsRefusedAnEncodedOperatorConsolePath() throws Exception {
        var admin = createUser(createTenant("Encoded console").id(), "ADMIN");
        var context = SecurityContextHolder.createEmptyContext();
        var principal = new ErpUser(admin, "unused", 0);
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        SecurityContextHolder.setContext(context);
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();

        new SessionGuard(db(), mfaPolicy, false, operatorSessions, signInSessions)
                .doFilter(request("GET", "/api/%6Fperator/workspaces"), response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("OPERATOR_ONLY");
    }

    // ------------------------------------------------------------------ M1: session bounds

    @Test
    void aSignedOutRequestToAProtectedRouteLeavesNoSession() throws Exception {
        var result = mvc.perform(get("/api/state"))
                .andExpect(status().isUnauthorized())
                .andReturn();
        assertThat(result.getRequest().getSession(false)).isNull();
    }

    @Test
    void onlyTheTokenRouteStartsASignedOutSessionAndItsIdleTimeIsShort() {
        var tokens = new SessionLimits.CsrfTokens(Duration.ofMinutes(10));

        var write = request("POST", "/api/items");
        tokens.saveToken(tokens.generateToken(write), write, new MockHttpServletResponse());
        assertThat(write.getSession(false)).isNull();

        var issue = request("GET", "/api/auth/csrf");
        var token = tokens.generateToken(issue);
        tokens.saveToken(token, issue, new MockHttpServletResponse());
        assertThat(issue.getSession(false)).isNotNull();
        assertThat(issue.getSession(false).getMaxInactiveInterval()).isEqualTo(600);
        assertThat(tokens.loadToken(issue).getToken()).isEqualTo(token.getToken());

        // A request with a session (a signed-in user) keeps its idle time.
        var signedIn = request("POST", "/api/items");
        var session = new MockHttpSession();
        session.setMaxInactiveInterval(1800);
        signedIn.setSession(session);
        tokens.saveToken(tokens.generateToken(signedIn), signedIn, new MockHttpServletResponse());
        assertThat(session.getMaxInactiveInterval()).isEqualTo(1800);
        assertThat(tokens.loadToken(signedIn)).isNotNull();
    }

    @Test
    void theTokenRouteAnswers503WhenTheSessionCapIsReached() {
        var tokens = new SessionLimits.CsrfTokens(Duration.ofMinutes(10));
        var issue = new MockHttpServletRequest("GET", "/api/auth/csrf") {
            @Override
            public jakarta.servlet.http.HttpSession getSession(boolean create) {
                if (create) throw new IllegalStateException("too many active sessions");
                return null;
            }
        };
        assertThatThrownBy(() -> tokens.saveToken(tokens.generateToken(issue), issue, new MockHttpServletResponse()))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("503");
    }

    @Test
    void aSignInRaisesTheIdleTimeAndTheProcessCapsItsSessions() {
        var servletContext = new MockServletContext();
        servletContext.setSessionTimeout(30);
        var session = new MockHttpSession(servletContext);
        session.setMaxInactiveInterval(600);
        SessionLimits.signedIn(session);
        assertThat(session.getMaxInactiveInterval()).isEqualTo(1800);

        var context = new StandardContext();
        context.setManager(new StandardManager());
        SessionLimits.cap(25).customize(context);
        assertThat(((ManagerBase) context.getManager()).getMaxActiveSessions()).isEqualTo(25);
        var bare = new StandardContext();
        SessionLimits.cap(7).customize(bare);
        assertThat(((ManagerBase) bare.getManager()).getMaxActiveSessions()).isEqualTo(7);
    }

    // ------------------------------------------------------------------ L4: demo guards

    @Test
    void theDemoListensOnlyOnLoopbackUnlessItIsTheHostedDemo() {
        for (String loopback : new String[] {"127.0.0.1", "::1", "localhost", "127.0.1.1"})
            LoopbackDemo.require(true, false, loopback);
        for (String open : new String[] {"0.0.0.0", "", "192.168.1.20", "::"})
            assertThatThrownBy(() -> LoopbackDemo.require(true, false, open))
                    .as(open)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("BIND_ADDRESS");
        LoopbackDemo.require(false, false, "0.0.0.0");
        LoopbackDemo.require(true, true, "0.0.0.0");
    }

    @Test
    void thePublishedTwoStepKeysWorkOnlyUnderTheirOwnProfile() {
        String demoKey = "SwRttkCU3eIIyKzMZui+QG61ipfFXb5gJT7clvyGOG8=";
        String testKey = "wvsQ/FZxy1sI83sLd8ZoPkhndb/a3U6Wr15qBCdKCrk=";
        String ownKey = "a2V5LWZyb20tZmlsZS1rZXktZnJvbS1maWxlLWtleS0=";
        var production = new MockEnvironment();
        var hosted = new MockEnvironment();
        hosted.setActiveProfiles("hosted-demo");
        var demo = new MockEnvironment();
        demo.setActiveProfiles("demo");
        var test = new MockEnvironment();
        test.setActiveProfiles("test");

        for (var environment : List.of(production, hosted, test))
            assertThatThrownBy(() -> new MfaSecrets(demoKey, environment))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("published for the demo profile");
        for (var environment : List.of(production, hosted, demo))
            assertThatThrownBy(() -> new MfaSecrets(testKey, environment))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("published for the test profile");
        var secrets = new MfaSecrets(demoKey, demo);
        assertThat(secrets.decrypt("u1", secrets.encrypt("u1", "JBSWY3DPEHPK3PXP")))
                .isEqualTo("JBSWY3DPEHPK3PXP");
        new MfaSecrets(testKey, test);
        new MfaSecrets(ownKey, production);
    }
}
