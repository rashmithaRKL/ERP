package lk.dexlanka.erp.licensing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

/**
 * The licence's maximum of active named accounts: creating or reactivating beyond it is refused with a clear message;
 * existing users are never locked out and deactivation is never blocked.
 */
class UserLimitTest extends LicensingTestSupport {

    private Map<String, Object> newUser(String email) {
        return Map.of("email", email, "name", "New person", "password", "a-long-initial-password-1", "role", "VIEWER");
    }

    @Test
    void creatingOrReactivatingBeyondTheLimitIsRefusedDeactivationNever() throws Exception {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        var planner = createUser(t.id(), "PLANNER");
        install(admin, signed(payload(t, 365, 3)));
        assertThat(row("SELECT user_limit FROM licence_status WHERE tenant_id=?", t.id()))
                .containsEntry("user_limit", 3);

        // 2 active of 3: one more account fits.
        command(admin, "/api/users", newUser(id() + "@example.test")).andExpect(status().isOk());
        // 3 of 3: refused with the licence message; nothing is created.
        command(admin, "/api/users", newUser("fourth-" + id() + "@example.test"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value(Matchers.containsString("Your licence allows 3 active users and 3 are active")));
        assertThat(count("SELECT COUNT(*) FROM users WHERE tenant_id=?", t.id()))
                .isEqualTo(3);
        var detail = json(query(admin, "/api/licence"));
        assertThat((Map<String, Object>) detail.get("users"))
                .containsEntry("active", 3)
                .containsEntry("max", 3)
                .containsEntry("enforced", true);

        // Deactivation is always possible and makes room.
        postAs(admin, "/api/admin/users/" + planner.id() + "/deactivate").andExpect(status().isOk());
        var viewer = row("SELECT id FROM users WHERE tenant_id=? AND role='VIEWER'", t.id());
        postAs(admin, "/api/admin/users/" + viewer.get("id") + "/deactivate").andExpect(status().isOk());
        command(admin, "/api/users", newUser("fifth-" + id() + "@example.test")).andExpect(status().isOk());
        // 2 active of 3: the planner can come back, then the viewer cannot.
        postAs(admin, "/api/admin/users/" + planner.id() + "/reactivate").andExpect(status().isOk());
        postAs(admin, "/api/admin/users/" + viewer.get("id") + "/reactivate")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value(Matchers.containsString("Deactivate a user or install a licence with more users")));
        assertThat(row("SELECT active FROM users WHERE id=?", viewer.get("id"))).containsEntry("active", false);
    }

    @Test
    void aSmallerLicenceNeverLocksOutExistingUsers() throws Exception {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        var a = createUser(t.id(), "PLANNER");
        var b = createUser(t.id(), "OPERATOR");
        install(admin, signed(payload(t, 365, 2)));
        // 3 active users on a 2-user licence: all keep working.
        assertThat(count("SELECT COUNT(*) FROM users WHERE tenant_id=? AND active", t.id()))
                .isEqualTo(3);
        command(a, "/api/items", Map.of()).andExpect(status().isBadRequest()); // not blocked by licensing
        query(b, "/api/state?days=7").andExpect(status().isOk());
        // Changing a user's role is not an activation and stays possible.
        command(admin, "/api/admin/users/" + b.id(), Map.of("name", "Operator", "role", "VIEWER"))
                .andExpect(status().isOk());
        // Deactivating one does not make room yet (2 of 2), so reactivation is refused until another leaves.
        postAs(admin, "/api/admin/users/" + b.id() + "/deactivate").andExpect(status().isOk());
        postAs(admin, "/api/admin/users/" + b.id() + "/reactivate").andExpect(status().isConflict());
        postAs(admin, "/api/admin/users/" + a.id() + "/deactivate").andExpect(status().isOk());
        postAs(admin, "/api/admin/users/" + b.id() + "/reactivate").andExpect(status().isOk());
    }

    @Test
    void aSignedLicenceAndSubscriptionEachIndependentlyLimitTheWorkspace() throws Exception {
        var licenceLimited = createTenant();
        var licenceAdmin = createUser(licenceLimited.id(), "ADMIN");
        install(licenceAdmin, signed(payload(licenceLimited, 365, 1)));
        setSubscription(licenceLimited, 2, false);
        command(licenceAdmin, "/api/users", newUser(id() + "@example.test"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("Your licence allows 1 active users")));

        var subscriptionLimited = createTenant();
        var subscriptionAdmin = createUser(subscriptionLimited.id(), "ADMIN");
        install(subscriptionAdmin, signed(payload(subscriptionLimited, 365, 2)));
        setSubscription(subscriptionLimited, 1, false);
        command(subscriptionAdmin, "/api/users", newUser(id() + "@example.test"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(Matchers.containsString("Your plan includes 1 active users")));

        var expiredTrial = createTenant();
        var expiredTrialAdmin = createUser(expiredTrial.id(), "ADMIN");
        install(expiredTrialAdmin, signed(payload(expiredTrial, 365, 5)));
        setSubscription(expiredTrial, 5, true);
        command(expiredTrialAdmin, "/api/users", newUser(id() + "@example.test"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_EXPIRED"));

        var expiredLicence = createTenant();
        var expiredLicenceAdmin = createUser(expiredLicence.id(), "ADMIN");
        expiredLicence(expiredLicence, 30);
        setSubscription(expiredLicence, 5, false);
        command(expiredLicenceAdmin, "/api/users", newUser(id() + "@example.test"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("LICENCE_READ_ONLY"));
    }

    private void setSubscription(TestTenant tenant, int seats, boolean expiredTrial) {
        String plan = id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules,seat_limit) VALUES(?,?,'Test plan','{}',?)",
                plan,
                "TEST_" + plan.substring(0, 8).toUpperCase(java.util.Locale.ROOT),
                seats);
        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,trial_ends_on,reason)
                VALUES(?,?,?,platform_business_date(),CASE WHEN ? THEN platform_business_date() END,'Test subscription')
                """, id(), tenant.id(), plan, expiredTrial);
    }

    @Test
    void theDatabaseEnforcesTheLimitForEveryWriterAndNoLimitAppliesWithoutAVerifiedLicence() {
        var t = createTenant();
        var admin = createUser(t.id(), "ADMIN");
        // Evaluation: no limit.
        for (int i = 0; i < 5; i++) createUser(t.id(), "VIEWER");
        install(admin, signed(payload(t, 365, 6)));
        // 6 of 6 active: a direct insert (bootstrap, seed, import) is refused by the trigger as well.
        assertThatThrownBy(() -> createUser(t.id(), "VIEWER"))
                .hasMessageContaining("Your licence allows 6 active users");
        // An inactive account can always be added.
        update(
                "INSERT INTO users(id,tenant_id,email,name,password_hash,role,active) VALUES(?,?,?,?,'x','VIEWER',false)",
                id(),
                t.id(),
                id() + "@example.test",
                "Former");

        // With enforcement off (demo) the install sets no limit.
        var demo = createTenant();
        var demoAdmin = createUser(demo.id(), "ADMIN");
        with(settings.withEnforce(false))
                .install(demoAdmin, new LicenceCommands.Install("licence.json", signed(payload(demo, 365, 1))), id());
        assertThat(row("SELECT user_limit FROM licence_status WHERE tenant_id=?", demo.id()))
                .containsEntry("user_limit", null);
        createUser(demo.id(), "VIEWER");
        createUser(demo.id(), "VIEWER");
        assertThat(count("SELECT COUNT(*) FROM users WHERE tenant_id=? AND active", demo.id()))
                .isEqualTo(3);
    }
}
