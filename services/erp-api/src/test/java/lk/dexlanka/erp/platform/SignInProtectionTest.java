package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * EP-1b sign-in protection: the per-address limit keys on the client behind a trusted proxy (and ignores a spoofed
 * header from anyone else), the per-account lockout is stored in the database (any address, survives a restart, lifts
 * by itself), and every outcome is a security event that the workspace's administrators can list.
 */
class SignInProtectionTest extends IntegrationTestBase {
    static final String PASSWORD = "integration-password-123";
    static final String LOCKED = "Too many failed sign-ins for this account. Try again in 15 minutes.";

    @Autowired
    SignInProtection protection;

    @Autowired
    SecurityEvents events;

    @Autowired
    PlatformAudit platformAudit;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    OperatorAccess operatorAccess;

    String t;

    @BeforeEach
    void tenant() {
        t = createTenant("Sign-in protection").id();
    }

    @AfterEach
    void systemClock() {
        protection.clock(null);
    }

    /** A random address from 198.18.0.0/15 (benchmarking range), never used by other test classes. */
    static String address() {
        var random = ThreadLocalRandom.current();
        return "198." + random.nextInt(18, 20) + "." + random.nextInt(256) + "." + random.nextInt(1, 255);
    }

    ResultActions attempt(String remote, String forwardedFor, String email, String password) throws Exception {
        var request = post("/api/auth/login")
                .with(csrf())
                .with(r -> {
                    r.setRemoteAddr(remote);
                    return r;
                })
                .header("User-Agent", "SignInProtectionTest/1.0")
                .param("email", email)
                .param("password", password);
        if (forwardedFor != null) request.header(TrustedProxies.FORWARDED_FOR, forwardedFor);
        return mvc.perform(request);
    }

    static String unknownEmail() {
        return "nobody-" + Store.id() + "@example.test";
    }

    long events(String account, String event) {
        return count("SELECT COUNT(*) FROM security_events WHERE account=? AND event=?", account.toLowerCase(), event);
    }

    @Test
    void clientsBehindTheTrustedProxyAreLimitedSeparatelyAndSpoofedHeadersAreIgnored() throws Exception {
        String a = address();
        String b = address();
        // Through the proxy on the same computer (127.0.0.1): the forwarded address is the client.
        for (int i = 0; i < LoginRateLimit.MAX_PER_MINUTE; i++)
            attempt("127.0.0.1", a, unknownEmail(), "wrong-password-xxxxxxxx").andExpect(status().isUnauthorized());
        attempt("127.0.0.1", a, unknownEmail(), "wrong-password-xxxxxxxx")
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value("Too many sign-in attempts. Try again in one minute."));
        attempt("127.0.0.1", b, unknownEmail(), "wrong-password-xxxxxxxx").andExpect(status().isUnauthorized());

        // From an untrusted address, a changing X-Forwarded-For does not open new buckets.
        String spoofer = address();
        for (int i = 0; i < LoginRateLimit.MAX_PER_MINUTE; i++)
            attempt(spoofer, address(), unknownEmail(), "wrong-password-xxxxxxxx")
                    .andExpect(status().isUnauthorized());
        attempt(spoofer, address(), unknownEmail(), "wrong-password-xxxxxxxx").andExpect(status().isTooManyRequests());
        // The failures were recorded with the real client address, not the spoofed one.
        assertThat(rows("SELECT DISTINCT ip FROM sign_in_attempts WHERE ip=? OR ip=?", spoofer, a))
                .extracting(r -> r.get("ip"))
                .containsExactlyInAnyOrder(spoofer, a);
    }

    @Test
    void oneAccountIsLockedAfterFiveFailuresFromAnyAddressAndUnlocksByItself() throws Exception {
        var planner = createUser(t, "PLANNER", PASSWORD);
        var colleague = createUser(t, "PLANNER", PASSWORD);
        for (int i = 0; i < protection.maxFailures(); i++)
            attempt(address(), null, planner.email().toUpperCase(), "wrong-password-" + i + "-xxxxx")
                    .andExpect(status().isUnauthorized());
        // The right password from a fresh address waits too.
        attempt(address(), null, planner.email(), PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", org.hamcrest.Matchers.matchesPattern("\\d+")))
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"))
                .andExpect(jsonPath("$.message").value(LOCKED));
        // Other accounts are not affected.
        attempt(address(), null, colleague.email(), PASSWORD).andExpect(status().isOk());

        assertThat(events(planner.email(), SecurityEvents.SIGN_IN_FAILED)).isEqualTo(5);
        assertThat(events(planner.email(), SecurityEvents.ACCOUNT_LOCKED)).isEqualTo(1);
        assertThat(events(planner.email(), SecurityEvents.SIGN_IN_BLOCKED)).isEqualTo(1);
        var failure = row(
                "SELECT * FROM security_events WHERE account=? AND event='SIGN_IN_FAILED' LIMIT 1", planner.email());
        assertThat(failure)
                .containsEntry("tenant_id", t)
                .containsEntry("user_id", planner.id())
                .containsEntry("kind", "USER")
                .containsEntry("detail", "Wrong password")
                .containsEntry("user_agent", "SignInProtectionTest/1.0");
        assertThat(str(failure, "ip")).startsWith("198.1");
        assertThat(str(failure, "request_id")).isNotBlank();

        // Stored in the database: a fresh protection and a fresh address limit (an API restart) still refuse.
        var restarted =
                new SignInProtection(s, events, platformAudit, operatorAccess, transactions, 5, 15, 15, 3, 60, 30);
        assertThat(restarted.lockedFor(planner.email())).isPositive();
        var request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setRemoteAddr(address());
        request.setParameter("email", planner.email());
        var response = new MockHttpServletResponse();
        new LoginRateLimit(restarted).doFilter(request, response, new MockFilterChain());
        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getContentAsString()).contains("ACCOUNT_LOCKED");

        // The lock lifts by itself once its time is up; a correct password then clears the failures.
        protection.clock(() -> Instant.now().plus(Duration.ofMinutes(16)));
        attempt(address(), null, planner.email(), PASSWORD).andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM sign_in_attempts WHERE account=?", planner.email()))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM sign_in_lockouts WHERE account=?", planner.email()))
                .isZero();
    }

    @Test
    void aCorrectPasswordClearsEarlierFailures() throws Exception {
        var user = createUser(t, "WAREHOUSE", PASSWORD);
        for (int i = 0; i < protection.maxFailures() - 1; i++)
            attempt(address(), null, user.email(), "wrong-password-" + i + "-xxxxx")
                    .andExpect(status().isUnauthorized());
        attempt(address(), null, user.email(), PASSWORD).andExpect(status().isOk());
        for (int i = 0; i < protection.maxFailures() - 1; i++)
            attempt(address(), null, user.email(), "wrong-password-" + i + "-yyyyy")
                    .andExpect(status().isUnauthorized());
        attempt(address(), null, user.email(), PASSWORD).andExpect(status().isOk());
        assertThat(events(user.email(), SecurityEvents.SIGN_IN_SUCCEEDED)).isEqualTo(2);
        assertThat(events(user.email(), SecurityEvents.ACCOUNT_LOCKED)).isZero();
    }

    @Test
    void namesThatMatchNoAccountLockTheSameWaySoTheAnswerRevealsNothing() throws Exception {
        String nobody = unknownEmail();
        for (int i = 0; i < protection.maxFailures(); i++)
            attempt(address(), null, nobody, "wrong-password-" + i + "-xxxxx")
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value("Email or password is incorrect"));
        attempt(address(), null, nobody, PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"))
                .andExpect(jsonPath("$.message").value(LOCKED));
        assertThat(row("SELECT * FROM security_events WHERE account=? AND event='ACCOUNT_LOCKED'", nobody))
                .containsEntry("kind", "UNKNOWN")
                .containsEntry("tenant_id", null)
                .containsEntry("user_id", null);
    }

    @Test
    @SuppressWarnings("unchecked")
    void administratorsListTheirWorkspacesSignInsWithTimeAccountAddressAndResult() throws Exception {
        var admin = createUser(t, "ADMIN", PASSWORD);
        var planner = createUser(t, "PLANNER", PASSWORD);
        var other = createTenant("Another workspace").id();
        var outsider = createUser(other, "PLANNER", PASSWORD);
        String from = address();
        attempt(from, null, planner.email(), "wrong-password-xxxxxxxx").andExpect(status().isUnauthorized());
        attempt(address(), null, planner.email(), PASSWORD).andExpect(status().isOk());
        attempt(address(), null, outsider.email(), "wrong-password-xxxxxxxx").andExpect(status().isUnauthorized());
        attempt(address(), null, unknownEmail(), "wrong-password-xxxxxxxx").andExpect(status().isUnauthorized());

        var page = json(query(admin, "/api/admin/security-events").andExpect(status().isOk()));
        var items = (List<Map<String, Object>>) page.get("items");
        assertThat(items).extracting(e -> e.get("event")).containsExactly("SIGN_IN_SUCCEEDED", "SIGN_IN_FAILED");
        assertThat(items).allSatisfy(e -> assertThat(e.get("account")).isEqualTo(planner.email()));
        var failed = items.get(1);
        assertThat(failed)
                .containsEntry("ip", from)
                .containsEntry("detail", "Wrong password")
                .containsEntry("user_name", "PLANNER")
                .containsKey("created_at")
                .containsKey("request_id");
        assertThat((Map<String, Object>) page.get("summary")).containsEntry("failures", 1);

        var onlyFailures = json(query(admin, "/api/admin/security-events?event=SIGN_IN_FAILED&q=" + planner.email()));
        assertThat((List<?>) onlyFailures.get("items")).hasSize(1);
        query(admin, "/api/admin/security-events?event=NOPE").andExpect(status().isConflict());
        query(admin, "/api/admin/security-events?from=yesterday").andExpect(status().isBadRequest());
        query(planner, "/api/admin/security-events").andExpect(status().isForbidden());
    }

    @Test
    void wrongTwoStepCodesAreRecordedThoughTheCodeCheckRollsBack() throws Exception {
        var user = createUser(t, "PLANNER", PASSWORD);
        var first = (MockHttpSession) attempt(address(), null, user.email(), PASSWORD)
                .andExpect(status().isOk())
                .andReturn()
                .getRequest()
                .getSession(false);
        String secret = str(json(command(first, "/api/auth/mfa/setup", Map.of()).andExpect(status().isOk())), "secret");
        @SuppressWarnings("unchecked")
        var codes = (List<String>) json(command(
                                first,
                                "/api/auth/mfa/enable",
                                Map.of("currentPassword", PASSWORD, "code", TotpCodes.now(secret)))
                        .andExpect(status().isOk()))
                .get("recoveryCodes");

        var second = (MockHttpSession) attempt(address(), null, user.email(), PASSWORD)
                .andExpect(jsonPath("$.mfaRequired").value(true))
                .andReturn()
                .getRequest()
                .getSession(false);
        String wrong = TotpCodes.now(secret).equals("123456") ? "654321" : "123456";
        command(second, "/api/auth/mfa/verify", Map.of("code", wrong)).andExpect(status().isConflict());
        assertThat(events(user.email(), SecurityEvents.MFA_FAILED)).isEqualTo(1);
        assertThat(row("SELECT * FROM security_events WHERE account=? AND event='MFA_FAILED'", user.email()))
                .containsEntry("tenant_id", t)
                .containsEntry("detail", "Wrong or reused authenticator or recovery code");

        command(second, "/api/auth/mfa/verify", Map.of("code", codes.getFirst()))
                .andExpect(status().isOk());
        assertThat(rows(
                        "SELECT detail FROM security_events WHERE account=? AND event='SIGN_IN_SUCCEEDED' ORDER BY created_at",
                        user.email()))
                .extracting(r -> r.get("detail"))
                .containsExactly("Password", "Password and a recovery code");
        mvc.perform(get("/api/auth/me").session(second)).andExpect(status().isOk());
    }
}
