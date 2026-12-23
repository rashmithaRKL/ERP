package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * The local demo's sample sign-ins ({@link DemoAccounts}): only the demo profile (never the hosted demo or any other
 * profile) has them, the sign-in page outside the demo receives no credentials, the seed changes only the demo
 * operator and administrator it names, and outside the demo the sample operator password still leads to two-step
 * sign-in (the V114 hardening is unchanged; the exemption itself needs {@code app.demo=true}).
 */
class DemoAccountsTest extends IntegrationTestBase {
    @Autowired
    ApplicationContext context;

    @Test
    void onlyTheLocalDemoProfileHasTheSampleAccounts() {
        var runner = new ApplicationContextRunner()
                .withBean(Store.class, () -> mock(Store.class))
                .withBean(PasswordEncoder.class, () -> mock(PasswordEncoder.class))
                .withUserConfiguration(DemoAccounts.class);
        runner.run(c -> assertThat(c).doesNotHaveBean(DemoAccounts.class));
        runner.withPropertyValues("app.demo=false").run(c -> assertThat(c).doesNotHaveBean(DemoAccounts.class));
        runner.withPropertyValues("app.demo=true", "app.hosted-demo=true")
                .run(c -> assertThat(c).doesNotHaveBean(DemoAccounts.class));
        runner.withPropertyValues("app.demo=true").run(c -> assertThat(c).hasSingleBean(DemoAccounts.class));
        // This (non-demo) application context has none, so its start-up seeded nothing.
        assertThat(context.getBeanProvider(DemoAccounts.class).getIfAvailable()).isNull();
    }

    @Test
    void theSignInPageOutsideTheDemoReceivesNoSampleCredentials() throws Exception {
        String body = mvc.perform(get("/api/auth/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.demo").value(false))
                .andExpect(jsonPath("$.demoAccounts").doesNotExist())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(body)
                .doesNotContain(
                        DemoAccounts.OPERATOR_EMAIL, DemoAccounts.OPERATOR_PASSWORD, DemoAccounts.ADMIN_PASSWORD);
    }

    @Test
    void theSeedSetsOnlyTheNamedAdministratorAndListsItWhileItsPasswordHolds() throws Exception {
        var tenant = createTenant("Demo sample accounts").id();
        var admin = createUser(tenant, "ADMIN");
        var other = createUser(tenant, "ADMIN");
        update("UPDATE users SET must_change_password=true WHERE id=?", admin.id());
        var op = OperatorFixture.operator(s.db(), passwords.encode("demo-accounts-operator-password"));
        String operatorRow = "SELECT email,password_hash,session_version FROM platform_operators WHERE id=?";
        var operatorBefore = row(operatorRow, op.id());
        var accounts = new DemoAccounts(s, passwords);

        accounts.apply("no-such-operator", tenant, admin.id());
        String userRow = "SELECT password_hash,must_change_password,session_version FROM users WHERE id=?";
        var seeded = row(userRow, admin.id());
        assertThat(passwords.matches(DemoAccounts.ADMIN_PASSWORD, str(seeded, "password_hash")))
                .isTrue();
        assertThat(seeded.get("must_change_password")).isEqualTo(false);
        assertThat(str(row(userRow, other.id()), "password_hash")).isEqualTo("unused");
        assertThat(row(operatorRow, op.id())).isEqualTo(operatorBefore);

        // Idempotent: a restart neither hashes again nor ends the administrator's sessions.
        accounts.apply("no-such-operator", tenant, admin.id());
        assertThat(row(userRow, admin.id())).isEqualTo(seeded);
        assertThat(accounts.describe()).singleElement().satisfies(account -> {
            assertThat(account.get("role")).isEqualTo("admin");
            assertThat(account.get("email")).isEqualTo(admin.email());
            assertThat(account.get("password")).isEqualTo(DemoAccounts.ADMIN_PASSWORD);
        });
        var session = login(admin.email(), DemoAccounts.ADMIN_PASSWORD);
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(jsonPath("$.id").value(admin.id()))
                .andExpect(jsonPath("$.mustChangePassword").value(false));

        // Someone changed the password in the demo: the page no longer lists a password that does not work.
        update("UPDATE users SET password_hash=? WHERE id=?", passwords.encode("changed-in-the-demo-123"), admin.id());
        assertThat(accounts.describe()).isEmpty();
    }

    @Test
    void outsideTheDemoTheSampleOperatorPasswordStillNeedsTwoStepSignIn() throws Exception {
        var op = OperatorFixture.operator(s.db(), passwords.encode("demo-accounts-operator-password"));
        String email = op.email();
        try {
            var accounts = new DemoAccounts(s, passwords);
            accounts.apply(op.id(), "no-such-tenant", "no-such-user");
            assertThat(str(row("SELECT email FROM platform_operators WHERE id=?", op.id()), "email"))
                    .isEqualTo(DemoAccounts.OPERATOR_EMAIL);
            assertThat(accounts.describe())
                    .singleElement()
                    .satisfies(account -> assertThat(account.get("role")).isEqualTo("platform"));

            var result = mvc.perform(OperatorHardeningTest.signInRequest(
                                    DemoAccounts.OPERATOR_EMAIL, DemoAccounts.OPERATOR_PASSWORD)
                            .with(OperatorHardeningTest.anywhere()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.kind").value("OPERATOR"))
                    .andReturn();
            var session = (MockHttpSession) result.getRequest().getSession(false);
            assertThat(session.getAttribute(OperatorMfaService.DEMO_PERSONA)).isNull();
            mvc.perform(get("/api/auth/me").session(session))
                    .andExpect(jsonPath("$.kind").value("OPERATOR"))
                    .andExpect(jsonPath("$.mfaSetupRequired").value(true));
            mvc.perform(get(OperatorHardeningTest.CONSOLE + "/plans").session(session))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("MFA_SETUP_REQUIRED"));
        } finally {
            update("UPDATE platform_operators SET email=? WHERE id=?", email, op.id());
            OperatorFixture.operator(s.db(), passwords.encode("unused"));
        }
    }
}
