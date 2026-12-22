package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Security hardening review, 22 December 2026 (H1): a percent-encoded spelling of a route ({@code /api/auth/l%6Fgin})
 * reaches the same handler as the plain one, so it must meet the same limits. Before the fix the sign-in limits compared
 * the raw request URI, and the encoded path escaped the per-address limit and the account lockout.
 */
class EncodedPathTest extends IntegrationTestBase {
    static final String PASSWORD = "integration-password-123";
    static final URI ENCODED_LOGIN = URI.create("/api/auth/l%6Fgin");

    @Autowired
    SignInProtection protection;

    ResultActions signIn(URI path, String remote, String email, String password) throws Exception {
        return mvc.perform(post(path)
                .with(csrf())
                .with(r -> {
                    r.setRemoteAddr(remote);
                    return r;
                })
                .param("email", email)
                .param("password", password));
    }

    static String unknownEmail() {
        return "nobody-" + Store.id() + "@example.test";
    }

    @Test
    void anEncodedSignInPathDoesNotEscapeTheAddressLimit() throws Exception {
        String from = SignInProtectionTest.address();
        for (int i = 0; i <= LoginRateLimit.MAX_PER_MINUTE; i++) {
            int status = signIn(ENCODED_LOGIN, from, unknownEmail(), "wrong-password-xxxxxxxx")
                    .andReturn()
                    .getResponse()
                    .getStatus();
            assertThat(status).as("attempt %d", i + 1).isIn(400, 429);
        }
    }

    @Test
    void aLockedAccountStaysLockedThroughAnEncodedSignInPath() throws Exception {
        var user = createUser(createTenant("Encoded sign-in path").id(), "PLANNER", PASSWORD);
        for (int i = 0; i < protection.maxFailures(); i++)
            signIn(URI.create("/api/auth/login"), SignInProtectionTest.address(), user.email(), "wrong-password-" + i)
                    .andExpect(status().isUnauthorized());
        assertThat(protection.lockedFor(user.email())).isPositive();
        int status = signIn(ENCODED_LOGIN, SignInProtectionTest.address(), user.email(), PASSWORD)
                .andReturn()
                .getResponse()
                .getStatus();
        assertThat(status).isIn(400, 429);
    }
}
