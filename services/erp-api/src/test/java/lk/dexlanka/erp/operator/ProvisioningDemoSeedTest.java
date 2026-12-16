package lk.dexlanka.erp.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.AccountActivation;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V97: the demo trial workspace's administrator (persona {@code trial}) keeps working without any password: provisioning
 * gives it only an activation link, which the seed withdraws, and the persona needs no password change.
 */
class ProvisioningDemoSeedTest extends IntegrationTestBase {
    @Autowired
    WorkspaceSubscriptions subscriptions;

    @Autowired
    ProvisioningService provisioning;

    @Autowired
    AccountActivation activations;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void theTrialPersonaHasNoPasswordNoOpenLinkAndNoForcedPasswordChange() throws Exception {
        update("""
                INSERT INTO platform_operators(id,email,name,password_hash)
                VALUES('demo-platform-operator','demo.platform@dexlanka.test','Sasha de Silva','unused')
                ON CONFLICT DO NOTHING""");
        var seed = new ProvisioningDemoSeed(s, subscriptions, provisioning, activations);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> seed.run(null));
        tx.executeWithoutResult(status -> seed.run(null));

        var admin = row(
                "SELECT id,tenant_id,email,name,role,must_change_password FROM users WHERE email='demo.trial@dexlanka.test'");
        String tenant = str(admin, "tenant_id");
        assertThat(admin).containsEntry("role", "ADMIN").containsEntry("must_change_password", false);
        assertThat(count("SELECT count(*) FROM account_activation_tokens WHERE tenant_id=?", tenant))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM account_activation_tokens WHERE tenant_id=? AND used_at IS NULL AND revoked_at IS NULL",
                        tenant))
                .isZero();
        assertThat(row("SELECT first_admin_password_claimed FROM tenants WHERE id=?", tenant))
                .containsEntry("first_admin_password_claimed", true);
        var trial = new Actor(str(admin, "id"), tenant, str(admin, "email"), str(admin, "name"), "ADMIN");
        query(trial, "/api/auth/me")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(false));
        query(trial, "/api/state").andExpect(status().isOk());
    }
}
