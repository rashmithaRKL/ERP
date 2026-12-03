package lk.dexlanka.erp.sites;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class SiteAccessTest extends IntegrationTestBase {
    private static final String BASE = "/api/admin/site-access";
    private static final String PASSWORD = "isolated-scope-fixture-2026";

    private TestTenant tenant;
    private TestTenant foreign;
    private Actor admin;
    private Actor warehouse;

    @BeforeEach
    void fixtures() {
        tenant = createTenant();
        foreign = createTenant();
        admin = createUser(tenant.id(), "ADMIN");
        warehouse = createUser(tenant.id(), "WAREHOUSE", PASSWORD);
    }

    @Test
    void metadataIsPrivateAndRenamingASitePreservesThePrimaryPlant() throws Exception {
        String secondary = "zz-" + id();
        update(
                "INSERT INTO factories(id,tenant_id,name,location) VALUES(?,?,'A first by name','Test annex')",
                secondary,
                tenant.id());

        query(admin, BASE)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sites.length()").value(2))
                .andExpect(jsonPath("$.warehouses[0].id").value(tenant.finishedWarehouse()))
                .andExpect(jsonPath("$.warehouses[0].siteId").value(tenant.plant()))
                .andExpect(jsonPath("$.warehouses[0].active").value(true))
                .andExpect(jsonPath("$.users").doesNotExist());
        query(warehouse, BASE).andExpect(status().isForbidden());
        query(admin, "/api/state")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.site_access.sites.length()").value(2))
                .andExpect(jsonPath("$.factories[0].id").value(tenant.plant()));
        query(warehouse, "/api/state")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.site_access").doesNotExist());

        String key = id();
        var site = Map.of("name", "  A revised annex  ", "location", "  Updated location  ");
        command(warehouse, BASE + "/sites/" + secondary, site).andExpect(status().isForbidden());
        command(admin, BASE + "/sites/" + foreign.plant(), site).andExpect(status().isNotFound());
        command(admin, BASE + "/sites/" + secondary, site, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(secondary))
                .andExpect(jsonPath("$.name").value("A revised annex"))
                .andExpect(jsonPath("$.location").value("Updated location"));
        command(admin, BASE + "/sites/" + secondary, site, key).andExpect(status().isOk());
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='SITE_UPDATED'", tenant.id()))
                .isEqualTo(1);

        command(
                        admin,
                        "/api/organization",
                        Map.of("name", "Updated company", "factoryName", "Z renamed plant", "location", "Elsewhere"))
                .andExpect(status().isOk());
        query(admin, "/api/state")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.company.name").value("Updated company"))
                .andExpect(jsonPath("$.factories[0].id").value(tenant.plant()))
                .andExpect(jsonPath("$.factories[0].name").value("Z renamed plant"))
                .andExpect(jsonPath("$.factories[1].name").value("A revised annex"));
    }

    @Test
    void accessChangesAreCanonicalIdempotentAndRevokeExistingSessions() throws Exception {
        String path = BASE + "/users/" + warehouse.id();
        var noGrants = List.<String>of();
        assertThat(json(query(admin, path).andExpect(status().isOk()))).isEqualTo(scope(false, noGrants, noGrants));

        var first = login(warehouse.email(), PASSWORD);
        var second = login(warehouse.email(), PASSWORD);
        String key = id();
        var update = scope(
                true,
                List.of(tenant.plant(), tenant.plant()),
                List.of(tenant.rawWarehouse(), tenant.finishedWarehouse()));
        var canonical = scope(
                true,
                List.of(tenant.plant()),
                List.of(tenant.rawWarehouse(), tenant.finishedWarehouse()).stream()
                        .sorted()
                        .toList());

        assertThat(json(command(admin, path, update, key).andExpect(status().isOk())))
                .isEqualTo(canonical);
        mvc.perform(get("/api/auth/me").session(first)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").session(second)).andExpect(status().isUnauthorized());

        var next = login(warehouse.email(), PASSWORD);
        assertThat(json(command(admin, path, update, key).andExpect(status().isOk())))
                .isEqualTo(canonical);
        assertThat(json(command(admin, path, canonical).andExpect(status().isOk())))
                .isEqualTo(canonical);
        command(admin, path, scope(false, noGrants, noGrants), key).andExpect(status().isConflict());
        command(admin, path, scope(true, noGrants, List.of(foreign.rawWarehouse())))
                .andExpect(status().isConflict());
        command(admin, path, scope(true, List.of(foreign.plant()), noGrants)).andExpect(status().isConflict());
        assertThat(json(query(admin, path).andExpect(status().isOk()))).isEqualTo(canonical);
        mvc.perform(get("/api/auth/me").session(next)).andExpect(status().isOk());
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='USER_SITE_ACCESS_UPDATED'",
                        tenant.id()))
                .isEqualTo(1);

        assertThat(json(command(admin, path, scope(true, noGrants, noGrants)).andExpect(status().isOk())))
                .isEqualTo(scope(true, noGrants, noGrants));
        mvc.perform(get("/api/auth/me").session(next)).andExpect(status().isUnauthorized());
        assertThat(json(command(admin, path, scope(false, noGrants, noGrants)).andExpect(status().isOk())))
                .isEqualTo(scope(false, noGrants, noGrants));
        assertThat(count("SELECT session_version FROM users WHERE id=?", warehouse.id()))
                .isEqualTo(3);
    }

    @Test
    void administratorsAndForeignReferencesAreProtectedAtTheApiAndDatabase() throws Exception {
        String path = BASE + "/users/" + warehouse.id();
        var adminPath = BASE + "/users/" + admin.id();
        var noGrants = List.<String>of();
        var restricted = scope(true, noGrants, noGrants);
        var foreignUser = createUser(foreign.id(), "WAREHOUSE");

        query(warehouse, path).andExpect(status().isForbidden());
        command(warehouse, path, restricted).andExpect(status().isForbidden());
        query(admin, BASE + "/users/" + foreignUser.id()).andExpect(status().isNotFound());
        command(admin, BASE + "/users/" + foreignUser.id(), restricted).andExpect(status().isNotFound());
        command(admin, adminPath, restricted).andExpect(status().isConflict());
        command(admin, path, Map.of("siteIds", noGrants, "warehouseIds", noGrants))
                .andExpect(status().isBadRequest());
        command(admin, path, scope(true, List.of(""), noGrants)).andExpect(status().isBadRequest());
        command(admin, path, scope(false, List.of(tenant.plant()), noGrants)).andExpect(status().isConflict());

        command(admin, path, restricted).andExpect(status().isOk());
        String userPath = "/api/admin/users/" + warehouse.id();
        var promote = Map.of("name", "Warehouse", "role", "ADMIN");
        command(admin, userPath, promote).andExpect(status().isConflict());
        assertThatThrownBy(() -> update("UPDATE users SET role='ADMIN' WHERE id=?", warehouse.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> update("UPDATE users SET warehouse_scoped=true WHERE id=?", admin.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> update(
                        "INSERT INTO user_site_grants(tenant_id,user_id,site_id) VALUES(?,?,?)",
                        tenant.id(),
                        warehouse.id(),
                        foreign.plant()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> update(
                        "INSERT INTO user_warehouse_grants(tenant_id,user_id,warehouse_id) VALUES(?,?,?)",
                        tenant.id(),
                        foreignUser.id(),
                        tenant.rawWarehouse()))
                .isInstanceOf(DataIntegrityViolationException.class);

        command(admin, path, scope(false, noGrants, noGrants)).andExpect(status().isOk());
        command(admin, userPath, promote)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"));
    }

    private static Map<String, Object> scope(boolean restricted, List<String> siteIds, List<String> warehouseIds) {
        return Map.of("restricted", restricted, "siteIds", siteIds, "warehouseIds", warehouseIds);
    }
}
