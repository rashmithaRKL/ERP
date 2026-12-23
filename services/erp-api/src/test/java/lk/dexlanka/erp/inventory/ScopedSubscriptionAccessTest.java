package lk.dexlanka.erp.inventory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Locale;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.Test;

/**
 * V37 warehouse scope together with V42 subscriptions and operator isolation (the merge of 3 December 2026). Every check
 * still applies to a scoped account, and the interceptor order (session guard, warehouse scope, entitlements, licence)
 * decides which refusal a request that fails several checks receives.
 */
class ScopedSubscriptionAccessTest extends InventoryTestSupport {
    private static final String COUNTS = "/api/inventory/counts";
    private static final String WAREHOUSES = "/api/inventory/warehouses";
    private static final String SCOPE = "WAREHOUSE_SCOPE_REQUIRED";

    @Test
    void scopedSessionCarriesEntitlementsAndAnEndedTrialStillRefusesItsCountWrites() throws Exception {
        scope(warehouse, raw);
        query(warehouse, "/api/auth/me")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("TENANT"))
                .andExpect(jsonPath("$.warehouseScoped").value(true))
                .andExpect(jsonPath("$.entitlements.plan.code").value("STANDARD"))
                .andExpect(jsonPath("$.entitlements.readOnly").value(false));

        endedTrialOnTheCorePlan();
        query(warehouse, "/api/auth/me")
                .andExpect(jsonPath("$.warehouseScoped").value(true))
                .andExpect(jsonPath("$.entitlements.readOnly").value(true));
        // Reads of the assigned warehouse stay open; the scope allows the count route, the ended trial refuses it.
        query(warehouse, WAREHOUSES).andExpect(status().isOk()).andExpect(jsonPath("$.items", hasSize(1)));
        query(warehouse, COUNTS).andExpect(status().isOk());
        command(warehouse, COUNTS, new InventoryCommands.Count(raw, null, null, true, null))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_EXPIRED"));
        // The scope runs before the entitlement checks: company-wide state and a module outside the plan answer with
        // the scope refusal, so a scoped account learns nothing about the plan from routes it may never use.
        query(warehouse, "/api/state")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(SCOPE));
        query(warehouse, "/api/sales/orders")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(SCOPE));
        // A company-wide user of the same workspace gets the V42 refusals.
        query(admin, "/api/sales/orders")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        command(admin, COUNTS, new InventoryCommands.Count(raw, null, null, true, null))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SUBSCRIPTION_EXPIRED"));
        assertThat(((Number) row("SELECT count(*) AS n FROM stock_counts WHERE tenant_id=?", t)
                                .get("n"))
                        .intValue())
                .isZero();
    }

    @Test
    void operatorConsoleAndAccountGatesStillApplyToScopedAccounts() throws Exception {
        scope(warehouse, raw);
        query(warehouse, "/api/operator/workspaces")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("OPERATOR_ONLY"));
        update("UPDATE users SET must_change_password=true WHERE tenant_id=? AND id=?", t, warehouse.id());
        query(warehouse, WAREHOUSES)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        query(warehouse, "/api/auth/me")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mustChangePassword").value(true))
                .andExpect(jsonPath("$.warehouseScoped").value(true));
    }

    @Test
    void suspendingTheWorkspaceEndsAScopedSession() throws Exception {
        String password = "Scoped-session-test-123";
        var account = createUser(t, "WAREHOUSE", password);
        scope(account, raw);
        var session = login(account.email(), password);
        mvc.perform(get(WAREHOUSES).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
        update("UPDATE tenants SET status='SUSPENDED' WHERE id=?", t);
        mvc.perform(get(WAREHOUSES).session(session)).andExpect(status().isUnauthorized());
    }

    private void scope(Actor user, String warehouseId) {
        update("UPDATE users SET warehouse_scoped=true WHERE tenant_id=? AND id=?", t, user.id());
        update(
                "INSERT INTO user_warehouse_grants(tenant_id,user_id,warehouse_id) VALUES(?,?,?)",
                t,
                user.id(),
                warehouseId);
    }

    /**
     * The workspace moves to a plan with only the former core modules (V113: Base, Inventory, Warehouses,
     * Manufacturing) whose trial ends today (read-only from today).
     */
    private void endedTrialOnTheCorePlan() {
        String plan = "plan-" + id();
        update(
                "INSERT INTO subscription_plans(id,code,name,modules) VALUES(?,?,'Core trial',ARRAY['INVENTORY','WAREHOUSE','MANUFACTURING'])",
                plan,
                "MERGE_" + id().substring(0, 8).toUpperCase(Locale.ROOT));
        update("""
                INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,trial_ends_on,reason)
                VALUES(?,?,?,platform_business_date(),platform_business_date(),'Core trial ended')
                """, id(), t, plan);
    }
}
