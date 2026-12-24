package lk.dexlanka.erp.operator;

import java.util.List;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.AccountActivation;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Profile("!hosted-demo")
@ConditionalOnProperty(name = "app.demo", havingValue = "true")
@Order(DemoSeed.ORDER + 420)
class ProvisioningDemoSeed implements ApplicationRunner {
    private final Store s;
    private final WorkspaceSubscriptions subscriptions;
    private final ProvisioningService provisioning;
    private final AccountActivation activations;

    ProvisioningDemoSeed(
            Store s,
            WorkspaceSubscriptions subscriptions,
            ProvisioningService provisioning,
            AccountActivation activations) {
        this.s = s;
        this.subscriptions = subscriptions;
        this.provisioning = provisioning;
        this.activations = activations;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // V114: the database's one platform operator (the demo persona on a fresh demo database).
        var row = s.one("SELECT id,email,name FROM platform_operators WHERE retired_at IS NULL");
        var op = new Operator(Store.str(row, "id"), Store.str(row, "email"), Store.str(row, "name"));
        subscriptions.savePlan(
                op,
                new OperatorCommands.Plan(
                        "DEMO_TRIAL",
                        "Manufacturing trial",
                        // V113: the former core is three modules now; the trial keeps what it had.
                        List.of("INVENTORY", "WAREHOUSE", "MANUFACTURING", "SALES_PROCUREMENT"),
                        3,
                        14,
                        true),
                "demo-v113-trial-plan");
        subscriptions.savePlan(
                op,
                new OperatorCommands.Plan(
                        "DEMO_GROWTH",
                        "Manufacturing growth",
                        List.of(
                                "INVENTORY",
                                "WAREHOUSE",
                                "MANUFACTURING",
                                "SALES_PROCUREMENT",
                                "QUALITY",
                                "MAINTENANCE",
                                "SCHEDULING_PERFORMANCE",
                                "FINANCE",
                                "ANALYTICS",
                                "TELEMETRY"),
                        25,
                        null,
                        true),
                "demo-v113-growth-plan");
        var workspace = provisioning.provision(
                op,
                new OperatorCommands.Provision(
                        "Serendib Workshop",
                        "LKR",
                        "LK",
                        "DEMO_TRIAL",
                        "Kavini Jayawardena",
                        "demo.trial@dexlanka.test",
                        null,
                        "Galle, Sri Lanka",
                        null,
                        null),
                "demo-v42-workspace");
        if (workspace.get("activation") != null) {
            // This fictional persona switches through the demo route: it has no password and its link is withdrawn.
            String tenant = Store.str(workspace, "id");
            String admin = Store.str(workspace, "adminId");
            TenantContext.run(
                    tenant,
                    () -> s.db().update(
                                    "UPDATE users SET must_change_password=false WHERE tenant_id=? AND id=?",
                                    tenant,
                                    admin));
            activations.revokeOpen(tenant, admin);
        }
    }
}
