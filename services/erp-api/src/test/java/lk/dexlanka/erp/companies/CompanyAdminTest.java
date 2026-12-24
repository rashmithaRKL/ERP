package lk.dexlanka.erp.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

/**
 * MB-28a: companies and memberships (Administration → Companies) and the company switch of a signed-in session
 * ({@code POST /api/auth/company}) without signing in again.
 */
@SuppressWarnings("unchecked")
class CompanyAdminTest extends IntegrationTestBase {
    TestTenant tenant;
    String t;
    Actor admin;

    @BeforeEach
    void workspace() {
        tenant = createTenant("Company administration");
        t = tenant.id();
        admin = createUser(t, "ADMIN");
    }

    private String create(Actor who, String code) throws Exception {
        return str(
                json(command(who, "/api/admin/companies", Map.of("code", code, "name", code + " (Pvt) Ltd"))
                        .andExpect(status().isOk())),
                "id");
    }

    @Test
    void aUserSwitchesCompanyWithoutSigningInAgain() throws Exception {
        var planner = createUser(t, "PLANNER", "planner-password-123");
        String export = create(admin, "EXPORT");
        var session = login(planner.email(), "planner-password-123");
        var me = json(mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk()));
        assertThat((Map<String, Object>) me.get("company")).containsEntry("id", t);
        assertThat((List<Object>) me.get("companies")).hasSize(1);

        // Not a member yet: the company is not found.
        switchTo(session, export).andExpect(status().isNotFound());

        command(
                        admin.inCompany(export, "ADMIN"),
                        "/api/admin/companies/" + export + "/members",
                        Map.of("userId", planner.id(), "role", "SALES"))
                .andExpect(status().isOk());
        String order = str(
                json(command(admin.inCompany(export, "ADMIN"), "/api/sales/orders", order())
                        .andExpect(status().isOk())),
                "id");

        var switched = switchTo(session, export).andExpect(status().isOk()).andReturn();
        var next = (MockHttpSession) switched.getRequest().getSession(false);
        mvc.perform(get("/api/auth/me").session(next))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.company.code").value("EXPORT"))
                .andExpect(jsonPath("$.role").value("SALES"));
        // The session now reads the second company's documents with the role held there.
        mvc.perform(get("/api/sales/orders/" + order).session(next)).andExpect(status().isOk());
        assertThat(row(
                        "SELECT company_id,action FROM audit_events WHERE tenant_id=? AND action='COMPANY_SWITCHED' AND actor_id=?",
                        t,
                        planner.id()))
                .containsEntry("company_id", export);

        // Back to the home company, where the order is not found.
        var back = (MockHttpSession) switchTo(next, t)
                .andExpect(status().isOk())
                .andReturn()
                .getRequest()
                .getSession(false);
        mvc.perform(get("/api/sales/orders/" + order).session(back)).andExpect(status().isNotFound());
        back = (MockHttpSession) switchTo(back, export)
                .andExpect(status().isOk())
                .andReturn()
                .getRequest()
                .getSession(false);

        // Removing the membership ends a session working in that company.
        command(
                        admin.inCompany(export, "ADMIN"),
                        "/api/admin/companies/" + export + "/members/" + planner.id() + "/remove",
                        null)
                .andExpect(status().isOk());
        mvc.perform(get("/api/sales/orders").session(back)).andExpect(status().isUnauthorized());
    }

    @Test
    void administratorsManageOnlyTheCompaniesTheyAdminister() throws Exception {
        var otherAdmin = createUser(t, "ADMIN");
        var planner = createUser(t, "PLANNER");
        command(planner, "/api/admin/companies", Map.of("code", "X1", "name", "X1"))
                .andExpect(status().isForbidden());

        String export = create(admin, "EXPORT");
        command(admin, "/api/admin/companies", Map.of("code", "EXPORT", "name", "Again"))
                .andExpect(status().isConflict());
        command(admin, "/api/admin/companies", Map.of("code", "bad code", "name", "Bad"))
                .andExpect(status().isBadRequest());

        // The other administrator of the primary company is no member of EXPORT: 404 on its detail and members.
        query(otherAdmin, "/api/admin/companies/" + export).andExpect(status().isNotFound());
        command(
                        otherAdmin,
                        "/api/admin/companies/" + export + "/members",
                        Map.of("userId", otherAdmin.id(), "role", "ADMIN"))
                .andExpect(status().isNotFound());
        var list = json(query(otherAdmin, "/api/admin/companies").andExpect(status().isOk()));
        assertThat((List<Object>) list.get("items")).hasSize(2);

        var detail = json(query(admin, "/api/admin/companies/" + export).andExpect(status().isOk()));
        assertThat((List<Object>) detail.get("members")).hasSize(1);

        // Grant, change, refuse the home membership and the last administrator.
        var member = Map.of("userId", planner.id(), "role", "VIEWER");
        command(admin, "/api/admin/companies/" + export + "/members", member).andExpect(status().isOk());
        command(admin, "/api/admin/companies/" + export + "/members", Map.of("userId", planner.id(), "role", "PLANNER"))
                .andExpect(status().isOk());
        assertThat(row("SELECT role FROM company_memberships WHERE company_id=? AND user_id=?", export, planner.id()))
                .containsEntry("role", "PLANNER");
        command(admin, "/api/admin/companies/" + t + "/members", Map.of("userId", planner.id(), "role", "SALES"))
                .andExpect(status().isConflict());
        command(admin, "/api/admin/companies/" + t + "/members/" + planner.id() + "/remove", null)
                .andExpect(status().isConflict());
        command(admin, "/api/admin/companies/" + export + "/members/" + admin.id() + "/remove", null)
                .andExpect(status().isConflict());

        // The primary company stays active; the company one works in cannot be deactivated from inside it.
        command(admin, "/api/admin/companies/" + t, Map.of("name", "Main", "active", false))
                .andExpect(status().isConflict());
        command(
                        admin.inCompany(export, "ADMIN"),
                        "/api/admin/companies/" + export,
                        Map.of("name", "Export", "active", false))
                .andExpect(status().isConflict());
        command(admin, "/api/admin/companies/" + export, Map.of("name", "Export Lanka", "active", false))
                .andExpect(status().isOk());
        assertThat(row("SELECT name,active FROM companies WHERE id=?", export))
                .containsEntry("name", "Export Lanka")
                .containsEntry("active", false);
        // A deactivated company is no longer offered and cannot be switched to.
        var me = json(query(admin, "/api/auth/me").andExpect(status().isOk()));
        assertThat((List<Object>) me.get("companies")).hasSize(1);
        query(admin.inCompany(export, "ADMIN"), "/api/auth/me").andExpect(status().isUnauthorized());

        // Idempotent replay and key reuse with another body.
        String key = id();
        var first = json(command(admin, "/api/admin/companies", Map.of("code", "LOCAL", "name", "Local"), key)
                .andExpect(status().isOk()));
        var replay = json(command(admin, "/api/admin/companies", Map.of("code", "LOCAL", "name", "Local"), key)
                .andExpect(status().isOk()));
        assertThat(replay).isEqualTo(first);
        command(admin, "/api/admin/companies", Map.of("code", "OTHER", "name", "Other"), key)
                .andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='COMPANY_CREATED'", t))
                .isEqualTo(2);
    }

    @Test
    void anotherTenantsCompanyIsNotFound() throws Exception {
        var other = createTenant("Other workspace");
        var otherAdmin = createUser(other.id(), "ADMIN");
        query(otherAdmin, "/api/admin/companies/" + t).andExpect(status().isNotFound());
        query(admin.inCompany(other.id(), "ADMIN"), "/api/auth/me").andExpect(status().isUnauthorized());
        command(admin, "/api/auth/company", Map.of("company", other.id())).andExpect(status().isNotFound());
    }

    @Test
    void accountsAreAdministeredInTheirHomeCompany() throws Exception {
        String export = create(admin, "EXPORT");
        var inExport = admin.inCompany(export, "ADMIN");
        // An account created while working in EXPORT has EXPORT as its home company (and its role there).
        String clerk = str(
                json(command(
                                inExport,
                                "/api/users",
                                Map.of(
                                        "email",
                                        "clerk-" + id().substring(0, 8) + "@example.test",
                                        "name",
                                        "Export clerk",
                                        "password",
                                        "export-clerk-password-123",
                                        "role",
                                        "SALES"))
                        .andExpect(status().isOk())),
                "id");
        assertThat(row("SELECT default_company_id FROM users WHERE id=?", clerk))
                .containsEntry("default_company_id", export);
        assertThat(row("SELECT role FROM company_memberships WHERE company_id=? AND user_id=?", export, clerk))
                .containsEntry("role", "SALES");

        // Administration → Users lists the session company's accounts only; another company's account is 404.
        assertThat(userIds(inExport)).containsExactly(clerk);
        assertThat(userIds(admin)).contains(admin.id()).doesNotContain(clerk);
        command(admin, "/api/admin/users/" + clerk + "/reset-password", null).andExpect(status().isNotFound());
        command(admin, "/api/admin/users/" + clerk, Map.of("name", "Taken over", "role", "ADMIN"))
                .andExpect(status().isNotFound());
        command(inExport, "/api/admin/users/" + admin.id() + "/deactivate", null)
                .andExpect(status().isNotFound());
        command(inExport, "/api/admin/users/" + clerk, Map.of("name", "Export clerk", "role", "VIEWER"))
                .andExpect(status().isOk());
        assertThat(row("SELECT role FROM company_memberships WHERE company_id=? AND user_id=?", export, clerk))
                .containsEntry("role", "VIEWER");

        // A company stays active while it is an active user's home company.
        command(admin, "/api/admin/companies/" + export, Map.of("name", "Export", "active", false))
                .andExpect(status().isConflict());
        command(inExport, "/api/admin/users/" + clerk + "/deactivate", null).andExpect(status().isOk());
        command(admin, "/api/admin/companies/" + export, Map.of("name", "Export", "active", false))
                .andExpect(status().isOk());
    }

    @SuppressWarnings("unchecked")
    private List<Object> userIds(Actor who) throws Exception {
        return ((List<Object>) json(query(who, "/api/admin/users?limit=200").andExpect(status().isOk()))
                        .get("items"))
                .stream().map(r -> ((Map<String, Object>) r).get("id")).toList();
    }

    private org.springframework.test.web.servlet.ResultActions switchTo(MockHttpSession session, String company)
            throws Exception {
        return mvc.perform(
                commandRequest("/api/auth/company", Map.of("company", company)).session(session));
    }

    private Map<String, Object> order() {
        String product = id();
        String customer = id();
        update(
                "INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES(?,?,?,'Bottle','FINISHED_GOOD','pcs',10,0)",
                product,
                t,
                "FG-" + product.substring(0, 6));
        update("INSERT INTO partners(id,tenant_id,name,type) VALUES(?,?,'Customer','CUSTOMER')", customer, t);
        return Map.of(
                "customerId",
                customer,
                "dueDate",
                "2030-01-31",
                "lines",
                List.of(Map.of("productId", product, "quantity", 5, "unitPrice", 100)));
    }
}
