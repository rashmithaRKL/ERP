package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.operations.BuildVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

/**
 * The local demo's sample sign-ins ({@link DemoAccounts}): only the demo profile (never the hosted demo or any other
 * profile) has them, the sign-in page outside the demo receives no credentials, the seed changes only the demo
 * operator and administrator it names, and outside the demo the sample operator password still leads to two-step
 * sign-in (the V114 hardening is unchanged; the exemption itself needs {@code app.demo=true}).
 *
 * <p>The sign-in link is shared with clients, so even the local demo lists the sample accounts and opens the persona
 * switch only with {@code app.demo.show-sample-accounts=true}; by default every visitor gets the bare sign-in page.
 */
class DemoAccountsTest extends IntegrationTestBase {
    @Autowired
    ApplicationContext context;

    @Autowired
    Environment environment;

    private static AuthController controller(boolean demo, boolean hostedDemo, boolean show, DemoAccounts accounts) {
        var build = mock(BuildVersion.class);
        when(build.version()).thenReturn("test");
        var beans = new StaticListableBeanFactory(accounts == null ? Map.of() : Map.of("demoAccounts", accounts));
        return new AuthController(
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                build,
                null,
                null,
                null,
                beans.getBeanProvider(DemoAccounts.class),
                null,
                null,
                demo,
                hostedDemo,
                show);
    }

    @Test
    void theLocalDemoHidesTheSampleAccountsAndThePersonaSwitchUnlessAskedTo() {
        var accounts = mock(DemoAccounts.class);
        when(accounts.describe())
                .thenReturn(List.of(Map.of(
                        "role", "cakerbakers-owner",
                        "email", DemoAccounts.CLIENT_OWNER_EMAIL,
                        "password", "CakeR-Owner-2026")));

        // The default (the property unset): no emails, no passwords, no persona switch, not even its endpoint.
        var shared = controller(true, false, false, accounts);
        var config = shared.config();
        assertThat(config)
                .containsEntry("demo", true)
                .containsEntry("demoPersonas", false)
                .doesNotContainKey("demoAccounts");
        assertThat(config.toString()).doesNotContain(DemoAccounts.CLIENT_OWNER_EMAIL, "CakeR-Owner-2026");
        assertThatThrownBy(() -> shared.demo(null, null, "admin"))
                .isInstanceOfSatisfying(
                        ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> shared.demo(null, null, null)).isInstanceOf(ResponseStatusException.class);

        // Opted in (the owner's own walkthrough): the panel and the switch are back.
        var walkthrough = controller(true, false, true, accounts).config();
        assertThat(walkthrough).containsEntry("demoPersonas", true).containsKey("demoAccounts");

        // The public demo keeps its password-less personas; outside the demo there are none, whatever the property.
        assertThat(controller(true, true, false, null).config()).containsEntry("demoPersonas", true);
        assertThat(controller(false, false, true, null).config()).containsEntry("demoPersonas", false);
    }

    @Test
    void theSessionCookieLastsOnlyUntilTheBrowserCloses() {
        assertThat(environment.getProperty("server.servlet.session.cookie.max-age"))
                .isNull();
        assertThat(environment.getProperty("server.servlet.session.cookie.http-only"))
                .isEqualTo("true");
    }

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
        var op = OperatorFixture.operator(db(), passwords.encode("demo-accounts-operator-password"));
        String operatorRow = "SELECT email,password_hash,session_version FROM platform_operators WHERE id=?";
        var operatorBefore = row(operatorRow, op.id());
        var accounts = new DemoAccounts(s, passwords, DemoAccounts.Overrides.NONE, Set.of("admin"));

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
    void aStartUpOverrideReplacesThePublishedPasswordAlsoOnAnExistingDemoDatabase() throws Exception {
        var tenant = createTenant("Demo password override").id();
        var admin = createUser(tenant, "ADMIN");
        String userRow = "SELECT password_hash,must_change_password,session_version FROM users WHERE id=?";

        // Unset: the committed default, as before.
        new DemoAccounts(s, passwords, DemoAccounts.Overrides.NONE, Set.of("admin"))
                .apply("no-such-operator", tenant, admin.id());
        assertThat(passwords.matches(DemoAccounts.ADMIN_PASSWORD, str(row(userRow, admin.id()), "password_hash")))
                .isTrue();

        // Set: the next start (the same database) replaces it, keeps the session version, and the default stops
        // working.
        String secret = "Private-Demo-Admin-7f3c";
        var before = row(userRow, admin.id());
        var overridden = new DemoAccounts(
                s, passwords, new DemoAccounts.Overrides(null, secret, null, null, null, null), Set.of("admin"));
        overridden.apply("no-such-operator", tenant, admin.id());
        var after = row(userRow, admin.id());
        assertThat(passwords.matches(secret, str(after, "password_hash"))).isTrue();
        assertThat(passwords.matches(DemoAccounts.ADMIN_PASSWORD, str(after, "password_hash")))
                .isFalse();
        assertThat(after.get("session_version")).isEqualTo(before.get("session_version"));
        mvc.perform(get("/api/auth/me").session(login(admin.email(), secret)))
                .andExpect(jsonPath("$.id").value(admin.id()));

        // Idempotent on the next start with the same value.
        overridden.apply("no-such-operator", tenant, admin.id());
        assertThat(row(userRow, admin.id())).isEqualTo(after);
    }

    @Test
    void aShortOverrideOrAWeakPinStopsTheStartWithoutNamingTheValue() {
        for (var bad : List.of(
                new String[] {"operator", "short-pass"},
                new String[] {"admin", "elevenchars"},
                new String[] {"cakerbakers-owner", "Owner-2026"},
                new String[] {"cakerbakers-cashier", "Cashier-26"},
                new String[] {"cakerbakers-accounts", "Acc-2026"})) {
            var runner = new ApplicationContextRunner()
                    .withBean(Store.class, () -> mock(Store.class))
                    .withBean(PasswordEncoder.class, () -> mock(PasswordEncoder.class))
                    .withUserConfiguration(DemoAccounts.class)
                    .withPropertyValues("app.demo=true", "app.demo.passwords." + bad[0] + "=" + bad[1]);
            runner.run(c -> assertThat(c)
                    .hasFailed()
                    .getFailure()
                    .rootCause()
                    .hasMessageContaining("app.demo.passwords." + bad[0])
                    .hasMessageContaining("at least 12 characters")
                    .message()
                    .doesNotContain(bad[1]));
        }
        for (String pin : List.of("12345", "1234567", "abcdef", "111111", "123456", "654321"))
            assertThatThrownBy(() -> new DemoAccounts.Overrides(null, null, null, null, null, pin))
                    .hasMessageContaining("app.demo.passwords.cakerbakers-pin")
                    .hasMessageNotContaining(pin);
        var good = new DemoAccounts.Overrides("Operator-Override-1", null, null, null, null, "482916");
        assertThat(good.toString()).doesNotContain("Operator-Override-1", "482916");
        assertThat(new DemoAccounts(s, passwords, good, Set.of()).clientPin()).isEqualTo("482916");
        assertThat(new DemoAccounts(s, passwords).clientPin()).isEqualTo("560731");
        new ApplicationContextRunner()
                .withBean(Store.class, () -> mock(Store.class))
                .withBean(PasswordEncoder.class, () -> mock(PasswordEncoder.class))
                .withUserConfiguration(DemoAccounts.class)
                .withPropertyValues("app.demo=true", "app.demo.passwords.cakerbakers-pin=482916")
                .run(c -> assertThat(c.getBean(DemoAccounts.class).clientPin()).isEqualTo("482916"));
    }

    private void refused(String email, String password) throws Exception {
        var random = ThreadLocalRandom.current();
        String address = "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(1, 255);
        mvc.perform(post("/api/auth/login")
                        .with(csrf())
                        .with(request -> {
                            request.setRemoteAddr(address);
                            return request;
                        })
                        .param("email", email)
                        .param("password", password))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void onlyTheListedSampleSignInsWorkAndTheOthersAreDisabledWithTheirSessions() throws Exception {
        assertThat(DemoAccounts.enabled(null)).isEmpty();
        assertThat(DemoAccounts.enabled(DemoAccounts.DEFAULT_ENABLED)).containsExactly("cakerbakers-owner");
        assertThat(DemoAccounts.enabled(" admin , CakeRBakers-Cashier,")).containsOnly("admin", "cakerbakers-cashier");
        assertThatThrownBy(() -> DemoAccounts.enabled("admin,root"))
                .hasMessageContaining("app.demo.sample-accounts")
                .hasMessageContaining("root");
        // The operator needs a private password: the committed one never works.
        assertThatThrownBy(() -> new DemoAccounts(s, passwords, DemoAccounts.Overrides.NONE, Set.of("operator")))
                .hasMessageContaining("app.demo.passwords.operator");

        var tenant = createTenant("Demo disabled sample").id();
        var admin = createUser(tenant, "ADMIN");
        String userRow = "SELECT password_hash,session_version FROM users WHERE id=?";
        var listed = new DemoAccounts(s, passwords, DemoAccounts.Overrides.NONE, Set.of("admin"));
        listed.apply("no-such-operator", tenant, admin.id());
        var session = login(admin.email(), DemoAccounts.ADMIN_PASSWORD);
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk());
        long version = ((Number) row(userRow, admin.id()).get("session_version")).longValue();

        // The default (only the Choice Of Collection owner): the next start disables it on this existing database.
        var shared = new DemoAccounts(s, passwords);
        shared.apply("no-such-operator", tenant, admin.id());
        var disabled = row(userRow, admin.id());
        assertThat(passwords.matches(DemoAccounts.ADMIN_PASSWORD, str(disabled, "password_hash")))
                .isFalse();
        assertThat(((Number) disabled.get("session_version")).longValue()).isGreaterThan(version);
        mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isUnauthorized());
        refused(admin.email(), DemoAccounts.ADMIN_PASSWORD);
        assertThat(shared.describe()).isEmpty();
        assertThat(count("SELECT count(*) FROM users WHERE id=? AND active", admin.id()))
                .isEqualTo(1);

        // Listed again: back on its password.
        listed.apply("no-such-operator", tenant, admin.id());
        login(admin.email(), DemoAccounts.ADMIN_PASSWORD);

        // The operator is disabled the same way when it is not listed.
        var op = OperatorFixture.operator(db(), passwords.encode(DemoAccounts.OPERATOR_PASSWORD));
        String opRow = "SELECT password_hash,session_version FROM platform_operators WHERE id=?";
        long opVersion = ((Number) row(opRow, op.id()).get("session_version")).longValue();
        try {
            shared.apply(op.id(), "no-such-tenant", "no-such-user");
            var after = row(opRow, op.id());
            assertThat(passwords.matches(DemoAccounts.OPERATOR_PASSWORD, str(after, "password_hash")))
                    .isFalse();
            assertThat(((Number) after.get("session_version")).longValue()).isGreaterThan(opVersion);
            assertThat(shared.describe()).isEmpty();
        } finally {
            OperatorFixture.operator(db(), passwords.encode("unused"));
        }
    }

    @Test
    void outsideTheDemoTheSampleOperatorPasswordStillNeedsTwoStepSignIn() throws Exception {
        var op = OperatorFixture.operator(db(), passwords.encode("demo-accounts-operator-password"));
        String email = op.email();
        String secret = "Private-Operator-Pass-42";
        try {
            var accounts = new DemoAccounts(
                    s, passwords, new DemoAccounts.Overrides(secret, null, null, null, null, null), Set.of("operator"));
            accounts.apply(op.id(), "no-such-tenant", "no-such-user");
            assertThat(str(row("SELECT email FROM platform_operators WHERE id=?", op.id()), "email"))
                    .isEqualTo(DemoAccounts.OPERATOR_EMAIL);
            assertThat(accounts.describe())
                    .singleElement()
                    .satisfies(account -> assertThat(account.get("role")).isEqualTo("platform"));

            mvc.perform(OperatorHardeningTest.signInRequest(DemoAccounts.OPERATOR_EMAIL, DemoAccounts.OPERATOR_PASSWORD)
                            .with(OperatorHardeningTest.anywhere()))
                    .andExpect(status().isUnauthorized());
            var result = mvc.perform(OperatorHardeningTest.signInRequest(DemoAccounts.OPERATOR_EMAIL, secret)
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
            OperatorFixture.operator(db(), passwords.encode("unused"));
        }
    }
}
