package lk.dexlanka.erp.operator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.AccountActivation;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** V113: the demo's retail templates and the trial persona's workspace on POS + Accounts + Inventory (client A). */
class ClientModulesDemoSeedTest extends IntegrationTestBase {
    @Autowired
    WorkspaceSubscriptions subscriptions;

    @Autowired
    ProvisioningService provisioning;

    @Autowired
    AccountActivation activations;

    @Autowired
    OperatorModules modules;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    WorkspaceLookup workspaces;

    @Test
    void theTrialPersonaIsARetailClientAndTheSeedIsIdempotent() throws Exception {
        // V114: the seeds run as the database's one platform operator.
        OperatorFixture.operator(db(), "unused");
        var tx = new TransactionTemplate(transactions);
        var workspace = new ProvisioningDemoSeed(s, subscriptions, provisioning, activations);
        var clients = new ClientModulesDemoSeed(s, subscriptions, modules, workspaces);
        tx.executeWithoutResult(status -> workspace.run(null));
        tx.executeWithoutResult(status -> clients.run(null));
        tx.executeWithoutResult(status -> clients.run(null));

        assertThat(count("SELECT count(*) FROM subscription_plans WHERE code IN ('RETAIL_POS','RETAIL_POS_WAREHOUSE')"))
                .isEqualTo(2);
        var admin = row("SELECT id,tenant_id,email,name FROM users WHERE email='demo.trial@dexlanka.test'");
        String tenant = str(admin, "tenant_id");
        assertThat(row(
                        "SELECT m.revision,p.code FROM workspace_modules m JOIN subscription_plans p ON p.id=m.template_plan_id WHERE m.tenant_id=?",
                        tenant))
                .containsEntry("revision", 1)
                .containsEntry("code", "RETAIL_POS");
        var trial = new Actor(str(admin, "id"), tenant, str(admin, "email"), str(admin, "name"), "ADMIN");
        query(trial, "/api/auth/me")
                .andExpect(jsonPath("$.entitlements.plan.code").value("DEMO_TRIAL"))
                .andExpect(jsonPath("$.entitlements.modules").value(contains("CORE", "INVENTORY", "FINANCE", "POS")));
        query(trial, "/api/manufacturing/orders").andExpect(status().isForbidden());
        query(trial, "/api/inventory/lots").andExpect(status().isOk());
    }
}
