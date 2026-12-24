package lk.dexlanka.erp.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MB-28a on current main: a single-company workspace looks exactly as before (one primary company, no company picker,
 * every new row in the primary company), fiscal years follow the per-company periods, the role of a session is the role
 * of its company membership whatever the session principal says, and nothing of another workspace can be reached
 * through the company layer.
 */
@SuppressWarnings("unchecked")
class CompanyLayerTest extends IntegrationTestBase {
    @Autowired
    PlatformTransactionManager transactions;

    TestTenant tenant;
    String t;
    Actor admin;

    @BeforeEach
    void workspace() {
        tenant = createTenant("Simple bakery");
        t = tenant.id();
        admin = createUser(t, "ADMIN", "simple-admin-password-123");
    }

    @Test
    void aSingleCompanyWorkspaceLooksExactlyAsBefore() throws Exception {
        var cashier = createUser(t, "CASHIER");
        var hr = createUser(t, "HR");

        // One primary company (id = workspace id, code MAIN, the workspace's name) and a home membership per user with
        // the user's own role, CASHIER and HR included.
        assertThat(rows("SELECT id,code,name,active FROM companies WHERE tenant_id=?", t))
                .singleElement()
                .satisfies(c -> assertThat(c)
                        .containsEntry("id", t)
                        .containsEntry("code", "MAIN")
                        .containsEntry("name", "Simple bakery")
                        .containsEntry("active", true));
        assertThat(rows(
                        "SELECT u.role,m.role AS member_role,m.company_id,u.default_company_id FROM users u"
                                + " JOIN company_memberships m ON m.tenant_id=u.tenant_id AND m.user_id=u.id"
                                + " WHERE u.tenant_id=?",
                        t))
                .hasSize(3)
                .allSatisfy(r -> assertThat(r)
                        .containsEntry("company_id", t)
                        .containsEntry("default_company_id", t)
                        .containsEntry("member_role", r.get("role")));
        assertThat(row("SELECT role FROM company_memberships WHERE user_id=?", cashier.id()))
                .containsEntry("role", "CASHIER");
        assertThat(row("SELECT role FROM company_memberships WHERE user_id=?", hr.id()))
                .containsEntry("role", "HR");

        // The signed-in user has one company: the web shows no company picker (switchableCompanies is empty).
        var session = login(admin.email(), "simple-admin-password-123");
        var me = json(mvc.perform(get("/api/auth/me").session(session)).andExpect(status().isOk()));
        assertThat((List<Object>) me.get("companies")).hasSize(1);
        assertThat((Map<String, Object>) me.get("company"))
                .containsEntry("id", t)
                .containsEntry("code", "MAIN")
                .containsEntry("primary_company", true);
        assertThat(me).containsEntry("role", "ADMIN");

        // The workspace header keeps the workspace's own name.
        var state = json(query(admin, "/api/state").andExpect(status().isOk()));
        assertThat((Map<String, Object>) state.get("company"))
                .containsEntry("name", "Simple bakery")
                .containsEntry("company_id", t)
                .containsEntry("company_code", "MAIN");

        // Administration lists the one company, managed by its administrator.
        var companies = json(query(admin, "/api/admin/companies").andExpect(status().isOk()));
        assertThat(companies).containsEntry("current", t);
        assertThat((List<Map<String, Object>>) companies.get("items"))
                .singleElement()
                .satisfies(c -> assertThat(c)
                        .containsEntry("code", "MAIN")
                        .containsEntry("primary_company", true)
                        .containsEntry("manage", true));

        // A posting made the way every command makes it lands in the primary company.
        String entry = inCompany(
                admin, () -> s.journal(admin, "MB28A-SIMPLE", "Simple mode", "CASH", "BANK", bd("10"), Store.today()));
        assertThat(row("SELECT company_id FROM journal_entries WHERE id=?", entry))
                .containsEntry("company_id", t);
        assertThat(count("SELECT COUNT(*) FROM journal_lines WHERE entry_id=? AND company_id=?", entry, t))
                .isEqualTo(2);
    }

    @Test
    void fiscalYearsAreClosedPerCompany() throws Exception {
        String b = createCompany("BRANCHCO");
        var inB = admin.inCompany(b, "ADMIN");
        var current = ((List<Map<String, Object>>)
                        json(query(admin, "/api/accounting/year-end/years").andExpect(status().isOk()))
                                .get("items"))
                .getFirst();
        LocalDate start = LocalDate.parse(current.get("start").toString());
        LocalDate end = LocalDate.parse(current.get("end").toString());
        // A's year covering today is CLOSED (planted: the closing journal itself is tested by the year-end tests).
        withTriggersOff(db -> db.update("""
                INSERT INTO fiscal_years(id,tenant_id,company_id,label,start_date,end_date,status,closed_by,closed_at)
                VALUES(?,?,?,'MB28A-A',?,?,'CLOSED',?,now())""", id(), t, t, start, end, admin.id()));
        // The same dates in B are a year of their own (unique per company).
        withTriggersOff(db -> db.update("""
                INSERT INTO fiscal_years(id,tenant_id,company_id,label,start_date,end_date,status)
                VALUES(?,?,?,'MB28A-B',?,?,'OPEN')""", id(), t, b, start, end));

        assertThatThrownBy(() -> inCompany(
                        admin,
                        () -> s.journal(admin, "MB28A-A", "Closed year", "CASH", "BANK", bd("5"), Store.today())))
                .hasMessageContaining("fiscal year MB28A-A is closed");
        String posted =
                inCompany(inB, () -> s.journal(inB, "MB28A-B", "Open year", "CASH", "BANK", bd("5"), Store.today()));
        assertThat(row("SELECT company_id FROM journal_entries WHERE id=?", posted))
                .containsEntry("company_id", b);

        // Each company's year list shows its own year.
        var yearsA = (List<Map<String, Object>>)
                json(query(admin, "/api/accounting/year-end/years").andExpect(status().isOk()))
                        .get("items");
        var yearsB = (List<Map<String, Object>>)
                json(query(inB, "/api/accounting/year-end/years").andExpect(status().isOk()))
                        .get("items");
        assertThat(yearsA.getFirst()).containsEntry("status", "CLOSED");
        assertThat(yearsB.getFirst()).containsEntry("status", "OPEN");
        // The start month is one per workspace: A's closed year locks it for B as well.
        var settingsB = (Map<String, Object>)
                json(query(inB, "/api/accounting/year-end/years").andExpect(status().isOk()))
                        .get("settings");
        assertThat(settingsB).containsEntry("changeable", false).containsEntry("lockedBy", "MB28A-A");
    }

    @Test
    void theRoleOfASessionIsTheRoleOfItsCompanyMembership() throws Exception {
        String b = createCompany("ADMINCO");
        String c = createCompany("OTHERCO");
        var viewer = createUser(t, "VIEWER");
        command(
                        admin.inCompany(b, "ADMIN"),
                        "/api/admin/companies/" + b + "/members",
                        Map.of("userId", viewer.id(), "role", "ADMIN"))
                .andExpect(status().isOk());

        // At home the viewer cannot open Administration → Companies, even with a principal that claims ADMIN.
        query(viewer, "/api/admin/companies").andExpect(status().isForbidden());
        query(viewer.inCompany(t, "ADMIN"), "/api/admin/companies").andExpect(status().isForbidden());
        // In B, where the membership is ADMIN, the same person can, whatever role the principal names.
        query(viewer.inCompany(b, "VIEWER"), "/api/admin/companies")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current").value(b));
        query(viewer.inCompany(b, "VIEWER"), "/api/auth/me")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.companies.length()").value(2));
        // A company without a membership ends the session.
        query(viewer.inCompany(c, "ADMIN"), "/api/auth/me").andExpect(status().isUnauthorized());
        // An administrator of B only cannot manage A (404, like a record of another organization).
        var bAdmin = viewer.inCompany(b, "ADMIN");
        command(bAdmin, "/api/admin/companies/" + t, Map.of("name", "Renamed", "active", true))
                .andExpect(status().isNotFound());
        command(bAdmin, "/api/admin/companies/" + t + "/members", Map.of("userId", viewer.id(), "role", "ADMIN"))
                .andExpect(status().isNotFound());

        // A deactivated company ends the sessions working in it.
        command(admin.inCompany(c, "ADMIN"), "/api/admin/companies/" + c, Map.of("name", "OTHERCO", "active", false))
                .andExpect(status().isConflict());
        command(admin, "/api/admin/companies/" + c, Map.of("name", "OTHERCO", "active", false))
                .andExpect(status().isOk());
        query(admin.inCompany(c, "ADMIN"), "/api/auth/me").andExpect(status().isUnauthorized());
        command(admin, "/api/auth/company", Map.of("company", c)).andExpect(status().isNotFound());
    }

    @Test
    void anotherWorkspaceIsNeverReachedThroughTheCompanyLayer() throws Exception {
        var other = createTenant("Other workspace");
        var otherAdmin = createUser(other.id(), "ADMIN");
        var otherUser = createUser(other.id(), "PLANNER");
        String b = createCompany("CROSSCO");

        // Another workspace's company: not found for reads, switches and writes; a principal naming it is signed out.
        query(admin, "/api/admin/companies/" + other.id()).andExpect(status().isNotFound());
        command(admin, "/api/auth/company", Map.of("company", other.id())).andExpect(status().isNotFound());
        command(admin, "/api/admin/companies/" + other.id(), Map.of("name", "Taken", "active", true))
                .andExpect(status().isNotFound());
        query(admin.inCompany(other.id(), "ADMIN"), "/api/state").andExpect(status().isUnauthorized());
        // Another workspace's user cannot be made a member, and the other workspace never sees this one's companies.
        command(admin, "/api/admin/companies/" + b + "/members", Map.of("userId", otherUser.id(), "role", "VIEWER"))
                .andExpect(status().isNotFound());
        query(otherAdmin, "/api/admin/companies/" + b).andExpect(status().isNotFound());
        assertThat((List<Map<String, Object>>)
                        json(query(otherAdmin, "/api/admin/companies").andExpect(status().isOk()))
                                .get("items"))
                .extracting(r -> r.get("id"))
                .containsExactly(other.id());

        // The database refuses a membership or a document that mixes two workspaces (composite foreign keys).
        assertThatThrownBy(() -> update(
                        "INSERT INTO company_memberships(tenant_id,company_id,user_id,role) VALUES(?,?,?,'VIEWER')",
                        t,
                        b,
                        otherUser.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> update(
                        "INSERT INTO company_memberships(tenant_id,company_id,user_id,role) VALUES(?,?,?,'VIEWER')",
                        other.id(),
                        b,
                        otherUser.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> update(
                        "INSERT INTO financial_periods(tenant_id,company_id,end_date,closed) VALUES(?,?,?,false)",
                        other.id(),
                        b,
                        Store.today()))
                .isInstanceOf(DataIntegrityViolationException.class);
        // Companies and memberships are never deleted from the API's connection.
        assertThatThrownBy(() -> update("DELETE FROM companies WHERE id=?", b))
                .hasMessageContaining("Companies are never deleted");
        assertThatThrownBy(
                        () -> update("DELETE FROM company_memberships WHERE company_id=? AND user_id=?", t, admin.id()))
                .hasMessageContaining("home company");
    }

    private String createCompany(String code) throws Exception {
        return str(
                json(command(admin, "/api/admin/companies", Map.of("code", code, "name", code + " (Pvt) Ltd"))
                        .andExpect(status().isOk())),
                "id");
    }

    /** Runs {@code work} in one transaction whose database company is {@code who}'s, as a command does. */
    private <T> T inCompany(Actor who, java.util.function.Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> {
            s.lock(who);
            return work.get();
        });
    }
}
