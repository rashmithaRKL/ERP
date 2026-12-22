package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.test.web.servlet.ResultActions;

/** V113 (MB-0h): the operator chooses each client's modules; plans stay templates. */
class ClientModulesTest extends IntegrationTestBase {
    private static final String PREFIX = "/api/operator";
    private static final List<String> RETAIL = List.of("INVENTORY", "FINANCE", "POS");

    @Autowired
    private ModuleCatalog catalog;

    @Test
    void theCatalogListsEveryModuleWithItsRequirementsAndGroup() throws Exception {
        var operator = operatorSession();
        read(operator, PREFIX + "/modules")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modules[0].code").value("CORE"))
                .andExpect(jsonPath("$.modules[0].label").value("Base"))
                .andExpect(jsonPath("$.modules[0].group").value("Base"))
                .andExpect(jsonPath("$.modules[?(@.code=='WAREHOUSE')].requires[0]")
                        .value("INVENTORY"))
                .andExpect(jsonPath("$.modules[?(@.code=='WAREHOUSE')].group").value("Stock"))
                .andExpect(jsonPath(
                        "$.modules[?(@.code=='INVENTORY')].requiredBy[*]",
                        org.hamcrest.Matchers.hasItems(
                                "WAREHOUSE", "MANUFACTURING", "SALES_PROCUREMENT", "QUALITY", "POS")))
                .andExpect(jsonPath("$.modules[?(@.code=='MAINTENANCE')].requires[0]")
                        .value("MANUFACTURING"));
        var user = createUser(createTenant().id(), "ADMIN");
        query(user, PREFIX + "/modules").andExpect(status().isForbidden());
        read(operator, PREFIX + "/workspaces/" + id() + "/modules").andExpect(status().isNotFound());
    }

    @Test
    void aClientGetsOnlyItsOwnModulesAndEveryChangeIsGuardedAndAudited() throws Exception {
        var operator = operatorSession();
        var admin = createUser(createTenant("Lanka Corner Store").id(), "ADMIN");
        String path = PREFIX + "/workspaces/" + admin.tenant() + "/modules";
        int all = catalog.optionalCodes().size();

        read(operator, path)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("PLAN"))
                .andExpect(jsonPath("$.revision").value(0))
                .andExpect(jsonPath("$.plan.code").value("STANDARD"))
                .andExpect(jsonPath("$.modules.length()").value(all))
                .andExpect(jsonPath("$.catalog[0].enabled").value(true))
                .andExpect(jsonPath("$.updatedBy").doesNotExist());

        String key = id();
        var body = set(RETAIL, 0);
        command(operator, path, body, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changed").value(true))
                .andExpect(jsonPath("$.revision").value(1))
                .andExpect(jsonPath("$.source").value("CUSTOM"))
                .andExpect(jsonPath("$.templateCode").doesNotExist())
                .andExpect(jsonPath("$.modules").value(org.hamcrest.Matchers.contains(RETAIL.toArray())))
                .andExpect(jsonPath("$.planModules.length()").value(all))
                .andExpect(jsonPath("$.updatedBy").value("Test platform operator"));
        // The idempotent replay answers the stored result without a second change.
        command(operator, path, body, key).andExpect(jsonPath("$.revision").value(1));
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action=?",
                        admin.tenant(),
                        "WORKSPACE_MODULES_CHANGED"))
                .isEqualTo(1);
        var tenantAudit = row(
                "SELECT actor,detail FROM audit_events WHERE tenant_id=? AND action='WORKSPACE_MODULES_CHANGED'",
                admin.tenant());
        assertThat((String) tenantAudit.get("actor")).endsWith("(service provider)");
        assertThat((String) tenantAudit.get("detail"))
                .contains("Before: [")
                .contains("After: [INVENTORY, FINANCE, POS]");

        query(admin, "/api/auth/me")
                .andExpect(jsonPath("$.entitlements.modules")
                        .value(org.hamcrest.Matchers.contains("CORE", "INVENTORY", "FINANCE", "POS")));
        query(admin, "/api/inventory/lots").andExpect(status().isOk());
        query(admin, "/api/accounting/accounts").andExpect(status().isOk());
        query(admin, "/api/manufacturing/orders")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"))
                .andExpect(jsonPath("$.module").value("MANUFACTURING"));
        query(admin, "/api/inventory/warehouses")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.module").value("WAREHOUSE"));
        query(admin, "/api/state")
                .andExpect(jsonPath("$.orders.length()").value(0))
                .andExpect(jsonPath("$.machines.length()").value(0))
                .andExpect(jsonPath("$.sales.length()").value(0))
                .andExpect(jsonPath("$.site_access").doesNotExist());

        // Exactly the current set again: no change, even with an older revision.
        command(operator, path, set(List.of("POS", "INVENTORY", "FINANCE"), 0))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changed").value(false))
                .andExpect(jsonPath("$.revision").value(1));
        command(operator, path, set(List.of("INVENTORY"), 0))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("STALE_REVISION"))
                .andExpect(jsonPath("$.currentRevision").value(1));
        command(operator, path, set(List.of("WAREHOUSE", "FINANCE"), 1))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MODULE_DEPENDENCY"))
                .andExpect(jsonPath("$.missing[0].module").value("WAREHOUSE"))
                .andExpect(jsonPath("$.missing[0].requires").value("INVENTORY"))
                .andExpect(jsonPath("$.detail").value(containsString("Warehouses needs Inventory")));
        command(operator, path, set(List.of("CORE", "INVENTORY"), 1)).andExpect(status().isConflict());
        command(operator, path, set(List.of("INVENTORY", "INVENTORY"), 1)).andExpect(status().isConflict());
        command(operator, path, set(List.of("SPACESHIPS"), 1)).andExpect(status().isConflict());
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action=?",
                        admin.tenant(),
                        "WORKSPACE_MODULES_CHANGED"))
                .isEqualTo(1);

        // A template copies a plan's modules; the workspace keeps its own plan.
        String template = "RETAIL_" + id().substring(0, 8).toUpperCase(Locale.ROOT);
        command(operator, PREFIX + "/plans", plan(template, List.of("POS"))).andExpect(status().isConflict());
        command(operator, PREFIX + "/plans", plan(template, List.of("INVENTORY", "WAREHOUSE", "FINANCE", "POS")))
                .andExpect(status().isOk());
        command(
                        operator,
                        path + "/apply-template",
                        Map.of("planCode", template, "expectedRevision", 1, "reason", "Client C"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.revision").value(2))
                .andExpect(jsonPath("$.templateCode").value(template))
                .andExpect(jsonPath("$.plan.code").value("STANDARD"))
                .andExpect(jsonPath("$.modules.length()").value(4));
        query(admin, "/api/inventory/warehouses").andExpect(status().isOk());

        command(operator, path + "/use-plan", Map.of("expectedRevision", 2, "reason", "Back to the plan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("PLAN"))
                .andExpect(jsonPath("$.revision").value(3))
                .andExpect(jsonPath("$.modules.length()").value(all));
        command(operator, path + "/use-plan", Map.of("expectedRevision", 0, "reason", "Back to the plan"))
                .andExpect(jsonPath("$.changed").value(false));
        query(admin, "/api/manufacturing/orders").andExpect(status().isOk());
        assertThat(count(
                        "SELECT count(*) FROM platform_audit_events WHERE workspace_id=? AND action=?",
                        admin.tenant(),
                        "WORKSPACE_MODULES_VIEWED"))
                .isEqualTo(1);
    }

    @Test
    void turningAModuleOffHidesItsDataButNeverDeletesIt() throws Exception {
        var operator = operatorSession();
        var admin = createUser(createTenant().id(), "ADMIN");
        String path = PREFIX + "/workspaces/" + admin.tenant() + "/modules";
        long warehouses = count("SELECT count(*) FROM warehouses WHERE tenant_id=?", admin.tenant());
        assertThat(warehouses).isPositive();

        command(operator, path, set(RETAIL, 0)).andExpect(status().isOk());
        query(admin, "/api/inventory/warehouses").andExpect(status().isForbidden());
        assertThat(count("SELECT count(*) FROM warehouses WHERE tenant_id=?", admin.tenant()))
                .isEqualTo(warehouses);
        command(operator, path, set(List.of("INVENTORY", "WAREHOUSE", "FINANCE", "POS"), 1))
                .andExpect(status().isOk());
        query(admin, "/api/inventory/warehouses")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value((int) warehouses));

        // The row can never be removed, so a workspace never silently falls back to its plan's modules.
        assertThatThrownBy(() -> owner().update("DELETE FROM workspace_modules WHERE tenant_id=?", admin.tenant()))
                .hasMessageContaining("workspace_modules");
    }

    @Test
    void provisioningChoosesTheClientsModulesAndTheListShowsThem() throws Exception {
        var operator = operatorSession();
        long tenants = count("SELECT count(*) FROM tenants");
        command(operator, PREFIX + "/workspaces", provision(List.of("POS", "FINANCE")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MODULE_DEPENDENCY"));
        assertThat(count("SELECT count(*) FROM tenants")).isEqualTo(tenants);

        var created = json(command(operator, PREFIX + "/workspaces", provision(RETAIL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").value(org.hamcrest.Matchers.contains(RETAIL.toArray()))));
        String id = (String) created.get("id");
        read(operator, PREFIX + "/workspaces/" + id + "/modules")
                .andExpect(jsonPath("$.source").value("CUSTOM"))
                .andExpect(jsonPath("$.revision").value(1));
        read(operator, PREFIX + "/workspaces/" + id)
                .andExpect(jsonPath("$.modules").value(org.hamcrest.Matchers.contains(RETAIL.toArray())))
                .andExpect(jsonPath("$.modulesSource").value("CUSTOM"))
                .andExpect(jsonPath("$.lastActivityAt").value(notNullValue()));
        read(operator, PREFIX + "/workspaces?limit=1")
                .andExpect(jsonPath("$.rows[0].id").value(id))
                .andExpect(jsonPath("$.rows[0].modules.length()").value(3))
                .andExpect(jsonPath("$.rows[0].modulesSource").value("CUSTOM"));

        var plain = json(command(operator, PREFIX + "/workspaces", provision(List.copyOf(catalog.optionalCodes())))
                .andExpect(status().isOk()));
        read(operator, PREFIX + "/workspaces/" + plain.get("id") + "/modules")
                .andExpect(jsonPath("$.source").value("PLAN"))
                .andExpect(jsonPath("$.revision").value(0));
    }

    private Map<String, Object> set(List<String> modules, int revision) {
        return Map.of("modules", modules, "expectedRevision", revision, "reason", "Client asked for this");
    }

    private Map<String, Object> plan(String code, List<String> modules) {
        var plan = new LinkedHashMap<String, Object>();
        plan.put("code", code);
        plan.put("name", "Retail template");
        plan.put("modules", modules);
        plan.put("seatLimit", 5);
        plan.put("active", true);
        return plan;
    }

    private Map<String, Object> provision(List<String> modules) {
        var body = new LinkedHashMap<String, Object>();
        body.put("name", "Client workspace");
        body.put("currency", "LKR");
        body.put("taxRegime", "LK");
        body.put("planCode", "STANDARD");
        body.put("adminName", "Client administrator");
        body.put("adminEmail", id() + "@example.test");
        body.put("modules", modules);
        return body;
    }

    private MockHttpSession operatorSession() {
        String id = id();
        var op = new Operator(id, id + "@example.test", "Test platform operator");
        update(
                "INSERT INTO platform_operators(id,email,name,password_hash) VALUES(?,?,?,?)",
                id,
                op.email(),
                op.name(),
                "unused");
        var principal = new OperatorUser(op, "unused", 0);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(principal, null, principal.getAuthorities()));
        var session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        session.setAttribute(OperatorMfaService.VERIFIED, true);
        return session;
    }

    private ResultActions read(MockHttpSession session, String path) throws Exception {
        return mvc.perform(get(path).session(session));
    }

    private ResultActions command(MockHttpSession session, String path, Object body, String key) throws Exception {
        return mvc.perform(commandRequest(path, body, key).session(session));
    }
}
