package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.ResultActions;

/**
 * V97 (MB-0g): first-administrator activation links replace temporary passwords. No response carries a password, a
 * hash or a stored link; a link works once, for 24 hours, for its own administrator only; re-issuing revokes the
 * earlier link; invalid links reveal nothing and are limited per client address; the password rule and the two-step
 * policy still apply; every outcome is audited and recorded in the sign-in history.
 */
class AccountActivationTest extends IntegrationTestBase {
    private static final String PASSWORD = "activation-test-password-1";
    private static final String OPERATOR = "/api/operator/workspaces";
    private static final Map<String, String> REASON = Map.of("reason", "Customer lost the first link");

    @Autowired
    ActivationAttemptLimit limit;

    @Autowired
    MfaPolicy policy;

    @AfterEach
    void restore() {
        limit.clock(null);
        policy.requiredForAdmins(false);
    }

    @Test
    void operatorResponsesCarryALinkButNeverAPasswordHashOrStoredLink() throws Exception {
        var operator = operatorSession();
        String key = id();
        var body = provisionBody();
        var result = mvc.perform(commandRequest(OPERATOR, body, key).session(operator))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.temporaryPassword").doesNotExist())
                .andExpect(jsonPath("$.activation.path").value(startsWith(AccountActivation.PATH)))
                .andExpect(jsonPath("$.adminEmail").value(body.get("adminEmail")));
        var created = json(result);
        String text = result.andReturn().getResponse().getContentAsString();
        String token = token(created);
        String tenant = str(created, "id");
        String admin = str(created, "adminId");
        assertThat(created)
                .containsOnlyKeys("id", "name", "planCode", "trialEndsOn", "adminId", "adminEmail", "activation");
        assertThat(token).matches("[A-Za-z0-9_-]{43}");
        Instant expires = Instant.parse(str(activationOf(created), "expiresAt"));
        assertThat(Duration.between(Instant.now(), expires)).isBetween(Duration.ofHours(23), Duration.ofHours(24));

        var stored = row("SELECT * FROM account_activation_tokens WHERE tenant_id=? AND user_id=?", tenant, admin);
        assertThat(stored)
                .containsEntry("token_hash", AccountActivation.hash(token))
                .containsEntry("purpose", AccountActivation.PURPOSE);
        assertThat(stored.values()).doesNotContain(token);
        String hash = str(row("SELECT password_hash FROM users WHERE id=?", admin), "password_hash");
        assertThat(text)
                .doesNotContainIgnoringCase("password\":")
                .doesNotContain(hash)
                .doesNotContain(AccountActivation.hash(token))
                .doesNotContain("$2a$");
        assertThat(str(
                        row("SELECT response::text FROM platform_idempotency_keys WHERE request_key=?", key),
                        "response"))
                .doesNotContain(token)
                .doesNotContain("/activate");
        // An identical replay returns the workspace without a link.
        var replay = mvc.perform(commandRequest(OPERATOR, body, key).session(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(tenant))
                .andExpect(jsonPath("$.activation").value(nullValue()));
        assertThat(replay.andReturn().getResponse().getContentAsString()).contains("\"activation\":null");
        // Nobody can sign in to an account that has not been activated: it has no password.
        loginAttempt(str(created, "adminEmail"), "any-password-at-all-123").andExpect(status().isUnauthorized());

        String linkKey = id();
        var reissue = mvc.perform(commandRequest(link(tenant), REASON, linkKey).session(operator))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.adminEmail").value(body.get("adminEmail")))
                .andExpect(jsonPath("$.temporaryPassword").doesNotExist())
                .andExpect(jsonPath("$.activation.path").value(startsWith(AccountActivation.PATH)))
                .andExpect(jsonPath("$.activation.expiresAt").isString());
        String second = token(json(reissue));
        assertThat(reissue.andReturn().getResponse().getContentAsString()).doesNotContain("$2a$");
        mvc.perform(commandRequest(link(tenant), REASON, linkKey).session(operator))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.adminEmail").value(body.get("adminEmail")))
                .andExpect(jsonPath("$.activation").value(nullValue()));
        assertThat(str(
                        row("SELECT response::text FROM platform_idempotency_keys WHERE request_key=?", linkKey),
                        "response"))
                .doesNotContain(second);
        // The V42 route that returned a password is gone.
        mvc.perform(commandRequest(OPERATOR + "/" + tenant + "/resend-password", REASON)
                        .session(operator))
                .andExpect(status().isNotFound());
    }

    @Test
    void aLinkSetsThePasswordOnceAndTheAdministratorThenSignsInNormally() throws Exception {
        var operator = operatorSession();
        var created = provision(operator);
        String token = token(created);
        String tenant = str(created, "id");
        String admin = str(created, "adminId");
        String email = str(created, "adminEmail");
        int version = ((Number) row("SELECT session_version FROM users WHERE id=?", admin)
                        .get("session_version"))
                .intValue();
        String address = address();

        check(token, address)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.workspaceName").value("Activation test workspace"))
                .andExpect(jsonPath("$.expiresAt").value(str(activationOf(created), "expiresAt")));
        activate(token, PASSWORD, address)
                .andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", containsString("no-store")));

        var user = row("SELECT * FROM users WHERE id=?", admin);
        assertThat(passwords.matches(PASSWORD, str(user, "password_hash"))).isTrue();
        assertThat(user).containsEntry("must_change_password", false);
        assertThat(((Number) user.get("session_version")).intValue()).isEqualTo(version + 1);
        assertThat(row("SELECT first_admin_password_claimed FROM tenants WHERE id=?", tenant))
                .containsEntry("first_admin_password_claimed", true);
        assertThat(row("SELECT used_at,revoked_at FROM account_activation_tokens WHERE tenant_id=?", tenant))
                .containsEntry("revoked_at", null)
                .extractingByKey("used_at")
                .isNotNull();
        assertThat(count(
                        "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action='PASSWORD_CHANGED' AND actor_id=?",
                        tenant,
                        admin))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action='WORKSPACE_ADMIN_ACTIVATED'",
                        tenant))
                .isEqualTo(1);
        assertThat(events(tenant)).containsExactly("ACTIVATION_ISSUED", "ACTIVATION_SUCCEEDED");

        var session = login(email, PASSWORD);
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(jsonPath("$.mustChangePassword").value(false))
                .andExpect(jsonPath("$.tenant.id").value(tenant));
        mvc.perform(get("/api/state").session(session)).andExpect(status().isOk());

        // Single use: the link, and a new one, are refused once the administrator has their own password.
        activate(token, "another-password-entirely", address)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(AccountActivation.INVALID));
        check(token, address).andExpect(status().isBadRequest());
        assertThat(passwords.matches(
                        PASSWORD, str(row("SELECT password_hash FROM users WHERE id=?", admin), "password_hash")))
                .isTrue();
        mvc.perform(commandRequest(link(tenant), REASON).session(operator)).andExpect(status().isConflict());
        assertThat(row(
                        "SELECT detail FROM security_events WHERE tenant_id=? AND event='ACTIVATION_FAILED' ORDER BY created_at LIMIT 1",
                        tenant))
                .containsEntry("detail", "Link already used");
    }

    @Test
    void expiredAndReplacedLinksAreRefusedAndOnlyTheNewestWorks() throws Exception {
        var operator = operatorSession();
        var created = provision(operator);
        String tenant = str(created, "id");
        String admin = str(created, "adminId");
        String first = token(created);
        String second = token(json(command(operator, link(tenant), REASON).andExpect(status().isOk())));
        assertThat(second).isNotEqualTo(first);
        assertThat(count(
                        "SELECT count(*) FROM account_activation_tokens WHERE tenant_id=? AND revoked_at IS NOT NULL",
                        tenant))
                .isEqualTo(1);
        invalid(check(first, address()));
        invalid(activate(first, PASSWORD, address()));
        check(second, address()).andExpect(status().isOk());

        // An expired link (24 hours later) is refused like any other.
        update(
                "UPDATE account_activation_tokens SET revoked_at=now() WHERE tenant_id=? AND used_at IS NULL AND revoked_at IS NULL",
                tenant);
        String expired = AccountActivation.newToken();
        update(
                "INSERT INTO account_activation_tokens(id,tenant_id,user_id,purpose,token_hash,created_by_operator,created_at,expires_at) SELECT ?,?,?,?,?,created_by_operator,now()-interval '25 hours',now()-interval '1 hour' FROM account_activation_tokens WHERE tenant_id=? LIMIT 1",
                id(),
                tenant,
                admin,
                AccountActivation.PURPOSE,
                AccountActivation.hash(expired),
                tenant);
        invalid(check(expired, address()));
        invalid(activate(expired, PASSWORD, address()));
        assertThat(row("SELECT must_change_password FROM users WHERE id=?", admin))
                .containsEntry("must_change_password", true);
        assertThat(rows(
                        "SELECT detail FROM security_events WHERE tenant_id=? AND event='ACTIVATION_FAILED' ORDER BY created_at",
                        tenant))
                .extracting(r -> r.get("detail"))
                .containsExactly(
                        "Link replaced by a newer one or revoked",
                        "Link replaced by a newer one or revoked",
                        "Link expired",
                        "Link expired");

        // History is kept: links are never deleted and a used or revoked link cannot be reopened.
        String revokedId = str(
                row("SELECT id FROM account_activation_tokens WHERE token_hash=?", AccountActivation.hash(first)),
                "id");
        assertThat(rejects("UPDATE account_activation_tokens SET revoked_at=NULL WHERE id='" + revokedId + "'"))
                .isTrue();
        assertThat(rejects("DELETE FROM account_activation_tokens WHERE id='" + revokedId + "'"))
                .isTrue();
    }

    @Test
    void aLinkOnlyEverTouchesItsOwnWorkspaceAndAdministrator() throws Exception {
        var operator = operatorSession();
        var a = provision(operator);
        var b = provision(operator);
        String tokenA = token(a);
        // Issuing a new link for B leaves A's link alone.
        String tokenB = token(json(command(operator, link(str(b, "id")), REASON).andExpect(status().isOk())));
        String bHash = str(row("SELECT password_hash FROM users WHERE id=?", b.get("adminId")), "password_hash");
        check(tokenA, address())
                .andExpect(jsonPath("$.email").value(a.get("adminEmail")))
                .andExpect(jsonPath("$.workspaceName").value("Activation test workspace"));

        activate(tokenA, PASSWORD, address()).andExpect(status().isNoContent());
        var bAdmin = row("SELECT * FROM users WHERE id=?", b.get("adminId"));
        assertThat(bAdmin).containsEntry("must_change_password", true).containsEntry("password_hash", bHash);
        assertThat(passwords.matches(PASSWORD, str(bAdmin, "password_hash"))).isFalse();
        assertThat(row("SELECT first_admin_password_claimed FROM tenants WHERE id=?", b.get("id")))
                .containsEntry("first_admin_password_claimed", false);
        check(tokenB, address())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(b.get("adminEmail")));
        assertThat(count(
                        "SELECT count(*) FROM security_events WHERE tenant_id=? AND event='ACTIVATION_SUCCEEDED'",
                        b.get("id")))
                .isZero();

        // A link stops working while its workspace is suspended or the account is no longer eligible.
        String tenantB = str(b, "id");
        command(operator, OPERATOR + "/" + tenantB + "/suspend", REASON).andExpect(status().isOk());
        invalid(check(tokenB, address()));
        command(operator, OPERATOR + "/" + tenantB + "/reactivate", REASON).andExpect(status().isOk());
        check(tokenB, address()).andExpect(status().isOk());
        createUser(tenantB, "ADMIN"); // the last-administrator rule needs another administrator first
        update("UPDATE users SET active=false WHERE id=?", b.get("adminId"));
        invalid(activate(tokenB, PASSWORD, address()));
        update("UPDATE users SET active=true WHERE id=?", b.get("adminId"));
        activate(tokenB, PASSWORD + "-b", address()).andExpect(status().isNoContent());
    }

    @Test
    void invalidLinksRevealNothingAndAreLimitedPerClientAddress() throws Exception {
        var created = provision(operatorSession());
        String token = token(created);
        String attacker = address();
        var start = Instant.now();
        limit.clock(() -> start);
        var bodies = new ArrayList<Map<String, Object>>();
        bodies.add(Map.of("token", AccountActivation.newToken()));
        bodies.add(Map.of("token", ""));
        bodies.add(Map.of("token", "not a token"));
        bodies.add(Map.of("token", token + "x"));
        bodies.add(new HashMap<>());
        while (bodies.size() < limit.maxFailures()) bodies.add(Map.of("token", AccountActivation.newToken()));
        for (var body : bodies) {
            var result = mvc.perform(activationRequest("/api/auth/activation/check", body, attacker))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(AccountActivation.INVALID))
                    .andExpect(jsonPath("$.detail").value(AccountActivation.INVALID_DETAIL))
                    .andExpect(jsonPath("$.email").doesNotExist())
                    .andExpect(jsonPath("$.workspaceName").doesNotExist());
            assertThat(result.andReturn().getResponse().getContentAsString())
                    .doesNotContain(str(created, "adminEmail"))
                    .doesNotContain(token);
        }
        assertThat(count(
                        "SELECT count(*) FROM security_events WHERE event='ACTIVATION_FAILED' AND kind='UNKNOWN' AND ip=?",
                        attacker))
                .isEqualTo(limit.maxFailures());

        // Even the right link waits, from that address only.
        check(token, attacker)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.detail").value("Too many invalid activation links. Try again in 15 minutes."));
        activate(token, PASSWORD, attacker).andExpect(status().isTooManyRequests());
        assertThat(count("SELECT count(*) FROM security_events WHERE event='ACTIVATION_BLOCKED' AND ip=?", attacker))
                .isEqualTo(2);
        assertThat(row("SELECT must_change_password FROM users WHERE id=?", created.get("adminId")))
                .containsEntry("must_change_password", true);
        check(token, address()).andExpect(status().isOk());

        // The window slides: once the oldest failure is 15 minutes old the address may try again.
        limit.clock(() -> start.plus(limit.window()).plusSeconds(1));
        activate(token, PASSWORD, attacker).andExpect(status().isNoContent());
    }

    @Test
    void thePasswordRuleAppliesAndARefusedPasswordKeepsTheLinkUsable() throws Exception {
        var created = provision(operatorSession());
        String token = token(created);
        String email = str(created, "adminEmail");
        String address = address();
        activate(token, "too-short", address)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("Use a password of 16 to 128 characters"))
                .andExpect(jsonPath("$.message").value("Use a password of 16 to 128 characters"));
        activate(token, email.toUpperCase(java.util.Locale.ROOT), address)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Your password cannot be your email address"));
        activate(token, "é".repeat(40), address)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Use a password of at most 72 UTF-8 bytes"));
        activate(token, "x".repeat(129), address)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Use a password of 16 to 128 characters"));
        mvc.perform(activationRequest("/api/auth/activation", Map.of("token", token), address))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").doesNotExist());
        assertThat(count("SELECT count(*) FROM activation_attempts WHERE ip=?", address))
                .isZero();
        assertThat(row(
                        "SELECT used_at FROM account_activation_tokens WHERE token_hash=?",
                        AccountActivation.hash(token)))
                .containsEntry("used_at", null);
        activate(token, PASSWORD, address).andExpect(status().isNoContent());
    }

    @Test
    void administratorsStillSetUpTwoStepSignInAtTheirFirstSignIn() throws Exception {
        policy.requiredForAdmins(true);
        var created = provision(operatorSession());
        activate(token(created), PASSWORD, address()).andExpect(status().isNoContent());
        var session = login(str(created, "adminEmail"), PASSWORD);
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(jsonPath("$.mfaSetupRequired").value(true))
                .andExpect(jsonPath("$.mustChangePassword").value(false));
        mvc.perform(get("/api/state").session(session))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MFA_SETUP_REQUIRED"));
    }

    @Test
    void activationNeedsCsrfButNoSessionAndIgnoresAnyCurrentSession() throws Exception {
        var operator = operatorSession();
        var created = provision(operator);
        String token = token(created);
        mvc.perform(post("/api/auth/activation/check")
                        .contentType("application/json")
                        .content(toJson(Map.of("token", token))))
                .andExpect(status().isForbidden());
        // A browser signed in as someone else (here the operator, or a user who must change a password) can check it.
        mvc.perform(commandRequest("/api/auth/activation/check", Map.of("token", token))
                        .session(operator)
                        .with(remote(address())))
                .andExpect(status().isOk());
        var other = createUser(createTenant().id(), "PLANNER", PASSWORD);
        update("UPDATE users SET must_change_password=true WHERE id=?", other.id());
        mvc.perform(commandRequest("/api/auth/activation/check", Map.of("token", token))
                        .session(login(other.email(), PASSWORD))
                        .with(remote(address())))
                .andExpect(status().isOk());
    }

    @Test
    void concurrentActivationsWithOneLinkSucceedExactlyOnce() throws Exception {
        var created = provision(operatorSession());
        String token = token(created);
        var ready = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var calls = new ArrayList<Callable<Integer>>();
            for (int i = 0; i < 2; i++) {
                String password = PASSWORD + "-" + i;
                calls.add(() -> {
                    ready.await();
                    return activate(token, password, address())
                            .andReturn()
                            .getResponse()
                            .getStatus();
                });
            }
            var futures = calls.stream().map(pool::submit).toList();
            ready.countDown();
            var statuses = new ArrayList<Integer>();
            for (var f : futures) statuses.add(f.get());
            assertThat(statuses).containsExactlyInAnyOrder(204, 400);
        } finally {
            pool.shutdownNow();
        }
        assertThat(count(
                        "SELECT count(*) FROM security_events WHERE tenant_id=? AND event='ACTIVATION_SUCCEEDED'",
                        created.get("id")))
                .isEqualTo(1);
    }

    // ------------------------------------------------------------------ helpers

    private ResultActions check(String token, String address) throws Exception {
        return mvc.perform(activationRequest("/api/auth/activation/check", Map.of("token", token), address));
    }

    private ResultActions activate(String token, String password, String address) throws Exception {
        return mvc.perform(
                activationRequest("/api/auth/activation", Map.of("token", token, "password", password), address));
    }

    private static void invalid(ResultActions result) throws Exception {
        result.andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value(AccountActivation.INVALID));
    }

    /** Anonymous, with CSRF and an Idempotency-Key header (the web client sends one on every call). */
    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder activationRequest(
            String path, Object body, String address) {
        return commandRequest(path, body).with(remote(address));
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor remote(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }

    /** A random address from 203.0.113.0/24-like private test space, so the per-address limit is never shared. */
    private static String address() {
        var r = ThreadLocalRandom.current();
        return "172." + r.nextInt(16, 32) + "." + r.nextInt(256) + "." + r.nextInt(1, 255);
    }

    private ResultActions loginAttempt(String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login")
                .with(csrf())
                .with(remote(address()))
                .param("email", email)
                .param("password", password));
    }

    private boolean rejects(String sql) {
        try {
            update(sql);
            return false;
        } catch (org.springframework.dao.DataAccessException e) {
            return true;
        }
    }

    private List<Object> events(String tenant) {
        return rows("SELECT event FROM security_events WHERE tenant_id=? ORDER BY created_at,event", tenant).stream()
                .map(r -> r.get("event"))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> activationOf(Map<String, Object> response) {
        return (Map<String, Object>) response.get("activation");
    }

    private static String token(Map<String, Object> response) {
        String path = str(activationOf(response), "path");
        assertThat(path).startsWith(AccountActivation.PATH);
        return path.substring(AccountActivation.PATH.length());
    }

    private static String link(String tenant) {
        return OPERATOR + "/" + tenant + "/activation-link";
    }

    private Map<String, Object> provision(MockHttpSession operator) throws Exception {
        return json(command(operator, OPERATOR, provisionBody()).andExpect(status().isOk()));
    }

    private static Map<String, String> provisionBody() {
        return Map.of(
                "name", "Activation test workspace",
                "currency", "LKR",
                "taxRegime", "LK",
                "planCode", "STANDARD",
                "adminName", "Initial administrator",
                "adminEmail", id() + "@example.test");
    }

    private MockHttpSession operatorSession() {
        String id = id();
        var op = new Operator(id, id + "@example.test", "Activation test operator");
        update(
                "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,'unused')",
                id,
                op.email(),
                op.name());
        var principal = new OperatorUser(op, "unused", 0);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        session.setAttribute(OperatorMfaService.VERIFIED, true);
        return session;
    }
}
