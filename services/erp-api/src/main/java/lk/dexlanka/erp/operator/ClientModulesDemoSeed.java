package lk.dexlanka.erp.operator;

import java.util.List;
import lk.dexlanka.erp.demo.DemoSeed;
import lk.dexlanka.erp.platform.Operator;
import lk.dexlanka.erp.platform.Store;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * V113 (MB-0h) demo: two retail templates and the operator's demo client (the {@code trial} persona's workspace, from
 * {@link ProvisioningDemoSeed}) on <i>POS + Accounts + Inventory</i>, so the trial persona sees what client A sees.
 * Idempotent through the operator commands' keys.
 */
@Component
@Profile("!hosted-demo")
@ConditionalOnProperty(name = "app.demo", havingValue = "true")
@Order(DemoSeed.ORDER + 1130)
class ClientModulesDemoSeed implements ApplicationRunner {
    static final String RETAIL = "RETAIL_POS";

    private final Store s;
    private final WorkspaceSubscriptions subscriptions;
    private final OperatorModules modules;

    ClientModulesDemoSeed(Store s, WorkspaceSubscriptions subscriptions, OperatorModules modules) {
        this.s = s;
        this.subscriptions = subscriptions;
        this.modules = modules;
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
                        RETAIL, "POS + Accounts + Inventory", List.of("INVENTORY", "FINANCE", "POS"), 5, null, true),
                "demo-v113-retail-plan");
        subscriptions.savePlan(
                op,
                new OperatorCommands.Plan(
                        "RETAIL_POS_WAREHOUSE",
                        "POS + Accounts + Inventory + Warehouses",
                        List.of("INVENTORY", "WAREHOUSE", "FINANCE", "POS"),
                        10,
                        null,
                        true),
                "demo-v113-retail-warehouse-plan");
        var trial = s.list("""
                SELECT t.id FROM tenants t JOIN users u ON (u.tenant_id,u.id)=(t.id,t.first_admin_id)
                WHERE lower(u.email)='demo.trial@dexlanka.test'
                """);
        if (trial.isEmpty()) return;
        modules.applyTemplate(
                op,
                Store.str(trial.getFirst(), "id"),
                new OperatorModuleCommands.ApplyTemplate(
                        RETAIL, 0, "Demo client A: point of sale, accounts and inventory only"),
                "demo-v113-trial-modules");
    }
}
