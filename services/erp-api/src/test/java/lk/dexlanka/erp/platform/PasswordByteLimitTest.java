package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.catalog.CatalogCommands;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.web.server.ResponseStatusException;

/**
 * Spring Security 6.5's bcrypt encoder refuses more than 72 bytes, which used to surface as a 500. {@link
 * Passwords#requireAcceptable} now carries the byte limit for every path that hashes a person's password, so each
 * answers the same 409 policy error and changes nothing.
 */
class PasswordByteLimitTest extends IntegrationTestBase {
    private static final String PASSWORD = "byte-limit-test-password-1";
    private static final String MESSAGE = "Use a password of at most 72 UTF-8 bytes";

    /** 73 bytes in 73 characters: inside the 16 to 128 character rule, one byte too long for bcrypt. */
    private static final String ASCII_73 = "a".repeat(73);

    /** 37 characters, 74 bytes. */
    private static final String ACCENTED_74 = "é".repeat(37);

    @Test
    void theRuleAcceptsExactly72BytesAndRefusesMore() {
        Passwords.requireAcceptable("a".repeat(72), "someone@example.test");
        Passwords.requireAcceptable("é".repeat(36), "someone@example.test");
        for (var password : new String[] {ASCII_73, ACCENTED_74})
            assertThatThrownBy(() -> Passwords.requireAcceptable(password, "someone@example.test"))
                    .isInstanceOf(ResponseStatusException.class)
                    .hasMessageContaining(MESSAGE);
        assertThat(ASCII_73.getBytes(StandardCharsets.UTF_8)).hasSize(73);
        assertThat(ACCENTED_74.getBytes(StandardCharsets.UTF_8)).hasSize(74);
        // Generated temporary passwords (administrator reset) always fit.
        for (int i = 0; i < 50; i++)
            assertThat(Passwords.temporary().getBytes(StandardCharsets.UTF_8).length)
                    .isLessThanOrEqualTo(Passwords.MAX_BYTES);
    }

    @Test
    void changingYourOwnPasswordToMoreThan72BytesIsAPolicyErrorNotA500() throws Exception {
        var user = createUser(createTenant().id(), "PLANNER", PASSWORD);
        var session = login(user.email(), PASSWORD);
        for (var next : new String[] {ASCII_73, ACCENTED_74})
            command(session, "/api/auth/password", new AccountCommands.ChangePassword(PASSWORD, next))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.detail").value(MESSAGE));
        assertThat(passwords.matches(
                        PASSWORD, str(row("SELECT password_hash FROM users WHERE id=?", user.id()), "password_hash")))
                .isTrue();
        command(session, "/api/auth/password", new AccountCommands.ChangePassword(PASSWORD, "a".repeat(72)))
                .andExpect(status().isOk());
    }

    @Test
    void anAdministratorCreatingAUserWithMoreThan72BytesGetsAPolicyErrorNotA500() throws Exception {
        var admin = createUser(createTenant().id(), "ADMIN");
        for (var password : new String[] {ASCII_73, ACCENTED_74}) {
            String email = id() + "@example.test";
            command(admin, "/api/users", new CatalogCommands.User(email, "New planner", password, "PLANNER"))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.detail").value(MESSAGE));
            assertThat(count("SELECT count(*) FROM users WHERE email=?", email)).isZero();
        }
        String email = id() + "@example.test";
        command(admin, "/api/users", new CatalogCommands.User(email, "New planner", "a".repeat(72), "PLANNER"))
                .andExpect(status().isOk());
    }

    @Test
    void anOperatorChangingTheirPasswordToMoreThan72BytesGetsAPolicyErrorNotA500() throws Exception {
        String id = id();
        var op = new Operator(id, id + "@example.test", "Byte limit operator");
        update(
                "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,?)",
                id,
                op.email(),
                op.name(),
                passwords.encode(PASSWORD));
        var principal = new OperatorUser(op, "unused", 0);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        session.setAttribute(OperatorMfaService.VERIFIED, true);
        for (var next : new String[] {ASCII_73, ACCENTED_74})
            command(session, "/api/auth/password", new AccountCommands.ChangePassword(PASSWORD, next))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.detail").value(MESSAGE));
        assertThat(passwords.matches(
                        PASSWORD,
                        str(row("SELECT password_hash FROM platform_operators WHERE id=?", id), "password_hash")))
                .isTrue();
    }

    @Test
    void anAdministratorResetIssuesAGeneratedPasswordThatAlwaysFits() throws Exception {
        String tenant = createTenant().id();
        var admin = createUser(tenant, "ADMIN");
        var planner = createUser(tenant, "PLANNER");
        var reset = json(command(admin, "/api/admin/users/" + planner.id() + "/reset-password", null)
                .andExpect(status().isOk()));
        assertThat(reset.get("temporaryPassword").toString().getBytes(StandardCharsets.UTF_8))
                .hasSize(23);
    }
}
