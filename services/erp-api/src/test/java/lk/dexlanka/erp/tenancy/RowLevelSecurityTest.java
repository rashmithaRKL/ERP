package lk.dexlanka.erp.tenancy;

import static lk.dexlanka.erp.TestDatabase.MIGRATION_ROLE;
import static lk.dexlanka.erp.TestDatabase.RUNTIME_ROLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.sql.DataSource;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.TenantContextDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MB-1c: PostgreSQL row-level security on every tenant-owned table (plan section 5, {@code docs/security/RLS.md}). The
 * code under test connects as the runtime role; the assertions about other workspaces use the fixture role.
 */
class RowLevelSecurityTest extends IntegrationTestBase {
    /**
     * V120's reviewed SECURITY DEFINER functions, and V129's for persons (MB-2a/2b): the only code that reads across
     * workspaces.
     */
    static final Set<String> DEFINER_FUNCTIONS = Set.of(
            "workspace_of_account",
            "person_memberships",
            "workspace_of_invitation_token",
            "workspace_of_activation_token",
            "record_platform_security_event",
            "platform_job_workspaces",
            "platform_outbox_workspaces",
            "platform_pickup_workspaces",
            "platform_job_depth",
            "platform_outbox_backlog",
            "platform_licensed_workspaces",
            "platform_workspace_overview",
            // V127: the customer's payment page and PayHere's notify URL (docs/security/PAYMENTS.md).
            "workspace_of_payment_link",
            "workspace_of_payment_order",
            // V131: the shop's public cake order page and the customer's status page.
            "workspace_of_cake_portal",
            "workspace_of_cake_request");

    private static final String POLICY = "(tenant_id = app_current_tenant())";
    static final String NO_CONTEXT = "No workspace context";
    private static final String WAREHOUSES = "SELECT count(*) FROM warehouses WHERE tenant_id=?";
    private static final String NEW_WAREHOUSE =
            "INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES(?,?,?,'Foreign','RAW')";

    @Autowired
    DataSource dataSource;

    @Autowired
    PlatformTransactionManager transactions;

    // ------------------------------------------------------------------ catalogue

    @Test
    void everyTableWithAWorkspaceColumnForcesRowLevelSecurityWithTheWorkspacePolicy() {
        String tenantTables = """
                FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE n.nspname='public' AND c.relkind IN ('r','p')
                  AND EXISTS (SELECT 1 FROM pg_attribute a
                              WHERE a.attrelid=c.oid AND a.attname='tenant_id' AND NOT a.attisdropped)
                """;
        var unprotected =
                db().queryForList("SELECT c.relname::text " + tenantTables + """
                          AND NOT (c.relrowsecurity AND c.relforcerowsecurity AND EXISTS (
                                SELECT 1 FROM pg_policy p
                                WHERE p.polrelid=c.oid AND p.polname='tenant_isolation' AND p.polcmd='*'
                                  AND p.polpermissive AND p.polroles=ARRAY[0]::oid[]
                                  AND pg_get_expr(p.polqual,p.polrelid)=?
                                  AND pg_get_expr(p.polwithcheck,p.polrelid)=?))
                        ORDER BY 1""", String.class, POLICY, POLICY);
        assertThat(unprotected)
                .as("tables with tenant_id without ENABLE + FORCE + tenant_isolation")
                .isEmpty();
        assertThat(count("SELECT count(*) " + tenantTables)).isGreaterThan(200);

        // The two tables that reach their workspace through their parent.
        for (String child : List.of("background_job_runs", "outbox_deliveries"))
            assertThat(row("""
                            SELECT c.relrowsecurity AND c.relforcerowsecurity AS forced,
                                   (SELECT count(*) FROM pg_policy p WHERE p.polrelid=c.oid AND p.polname='tenant_isolation')
                                     AS policies
                            FROM pg_class c WHERE c.oid=to_regclass(?)""", "public." + child))
                    .as(child)
                    .containsEntry("forced", true)
                    .containsEntry("policies", 1L);
    }

    @Test
    void everyWorkspaceTableHasAnIndexLedByTheWorkspaceColumnForThePolicy() {
        assertThat(db().queryForList("""
                        SELECT c.relname::text
                        FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
                        JOIN pg_attribute a ON a.attrelid=c.oid AND a.attname='tenant_id' AND NOT a.attisdropped
                        WHERE n.nspname='public' AND c.relkind IN ('r','p')
                          AND NOT EXISTS (SELECT 1 FROM pg_index i WHERE i.indrelid=c.oid AND i.indkey[0]=a.attnum)
                        ORDER BY 1""", String.class))
                .as("tenant-owned tables whose policy has no index led by tenant_id")
                .isEmpty();
    }

    @Test
    void theApplicationRoleIsNeitherOwnerNorSuperuserNorExemptFromRowLevelSecurity() {
        assertThat(s.db().queryForObject("SELECT current_user", String.class)).isEqualTo(RUNTIME_ROLE);
        for (String role : List.of(RUNTIME_ROLE, MIGRATION_ROLE))
            assertThat(row("SELECT rolsuper,rolbypassrls FROM pg_roles WHERE rolname=?", role))
                    .as(role)
                    .containsEntry("rolsuper", false)
                    .containsEntry("rolbypassrls", false);
        assertThat(count(
                        "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace"
                                + " WHERE n.nspname='public' AND pg_get_userbyid(c.relowner)=?",
                        RUNTIME_ROLE))
                .isZero();
    }

    @Test
    void securityDefinerFunctionsAreTheReviewedListPinnedToTheCatalogAndClosedToEveryone() {
        var functions = db().queryForList("""
                SELECT p.proname::text AS name, array_to_string(p.proconfig, ';') AS config,
                       has_function_privilege('public', p.oid, 'EXECUTE') AS everyone,
                       has_function_privilege(?, p.oid, 'EXECUTE') AS runtime
                FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace
                WHERE n.nspname='public' AND p.prosecdef
                """, RUNTIME_ROLE);
        assertThat(new TreeSet<>(functions.stream().map(f -> str(f, "name")).toList()))
                .containsExactlyElementsOf(new TreeSet<>(DEFINER_FUNCTIONS));
        for (var f : functions)
            assertThat(f)
                    .as(str(f, "name"))
                    .containsEntry("config", "search_path=pg_catalog, public")
                    .containsEntry("everyone", false)
                    .containsEntry("runtime", true);
    }

    // ------------------------------------------------------------------ isolation

    @Test
    void aWorkspaceSeesAndChangesOnlyItsOwnRows() {
        var a = createTenant("RLS workspace A");
        var b = createTenant("RLS workspace B");
        TenantContext.run(a.id(), () -> {
            assertThat(s.db().queryForList("SELECT DISTINCT tenant_id FROM warehouses", String.class))
                    .containsExactly(a.id());
            assertThat(s.db().queryForObject(WAREHOUSES, Long.class, b.id())).isZero();
            assertThat(s.db().update("UPDATE warehouses SET name='Taken' WHERE tenant_id=?", b.id()))
                    .isZero();
            assertThat(s.db().update("DELETE FROM factories WHERE tenant_id=?", b.id()))
                    .isZero();
            assertThatThrownBy(() -> s.db().update(NEW_WAREHOUSE, id(), b.id(), b.plant()))
                    .hasStackTraceContaining("violates row-level security policy");
            assertThat(s.db().update(NEW_WAREHOUSE, id(), a.id(), a.plant())).isOne();
        });
        assertThat(count(WAREHOUSES, b.id())).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM warehouses WHERE tenant_id=? AND name='Taken'", b.id()))
                .isZero();
        assertThat(count(WAREHOUSES, a.id())).isEqualTo(3);
    }

    @Test
    void withoutAWorkspaceContextEveryReadAndWriteFailsLoudly() {
        var a = createTenant();
        assertThat(TenantContext.current()).isNull();
        assertThatThrownBy(() -> s.db().queryForObject(WAREHOUSES, Long.class, a.id()))
                .hasStackTraceContaining(NO_CONTEXT);
        assertThatThrownBy(() -> s.db().queryForObject("SELECT count(*) FROM users", Long.class))
                .hasStackTraceContaining(NO_CONTEXT);
        assertThatThrownBy(() -> s.db().update(NEW_WAREHOUSE, id(), a.id(), a.plant()))
                .hasStackTraceContaining(NO_CONTEXT);
        assertThatThrownBy(() -> s.db().update("DELETE FROM warehouses WHERE tenant_id=?", a.id()))
                .hasStackTraceContaining(NO_CONTEXT);

        // A missing, empty or blank setting is no context: an error, never an empty result.
        var tx = new TransactionTemplate(transactions);
        for (String value : Arrays.asList("", "   "))
            assertThatThrownBy(() -> tx.execute(status -> {
                        s.db().queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, value);
                        return s.db().queryForObject("SELECT count(*) FROM warehouses", Long.class);
                    }))
                    .as("app.tenant_id = '%s'", value)
                    .hasStackTraceContaining(NO_CONTEXT);
        // A setting that names no workspace shows nothing: an unknown id, an injection attempt, a pattern.
        for (String value : Arrays.asList("no-such-workspace", a.id() + "' OR '1'='1", "%"))
            assertThat(tx.<Long>execute(status -> {
                        s.db().queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, value);
                        return s.db().queryForObject("SELECT count(*) FROM warehouses", Long.class);
                    }))
                    .as("app.tenant_id = '%s'", value)
                    .isZero();
        assertThat(tx.<String>execute(status -> {
                    s.db().queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, " " + a.id());
                    return s.db().queryForObject("SELECT app_current_tenant()", String.class);
                }))
                .isEqualTo(a.id());
    }

    @Test
    void thePlatformGateOpensNothingForTheApplicationRole() {
        var a = createTenant();
        createUser(a.id(), "ADMIN");
        var tx = new TransactionTemplate(transactions);
        assertThat(tx.<Long>execute(status -> {
                    s.db().queryForObject("SELECT set_config('app.platform_access', 'on', true)", String.class);
                    return s.db().queryForObject("SELECT count(*) FROM users WHERE tenant_id=?", Long.class, a.id());
                }))
                .isZero();
    }

    @Test
    void theContextNeverOutlivesItsTransactionOnAPooledConnection() throws Exception {
        var a = createTenant();
        var config = new HikariConfig();
        config.setDataSource(((TenantContextDataSource) dataSource).getTargetDataSource());
        config.setMaximumPoolSize(1);
        config.setPoolName("rls-one-connection");
        try (var pool = new HikariDataSource(config)) {
            var tenantAware = new TenantContextDataSource(pool);
            var jdbc = new JdbcTemplate(tenantAware);
            var tx = new TransactionTemplate(new JdbcTransactionManager(tenantAware));
            int backend = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);

            assertThat(TenantContext.<Long>call(
                            a.id(), () -> tx.execute(status -> jdbc.queryForObject(WAREHOUSES, Long.class, a.id()))))
                    .isEqualTo(2);
            assertNoContext(jdbc, a.id());

            assertThatThrownBy(() -> TenantContext.run(
                            a.id(),
                            () -> tx.executeWithoutResult(status -> {
                                jdbc.queryForObject(WAREHOUSES, Long.class, a.id());
                                throw new IllegalStateException("roll back");
                            })))
                    .hasMessage("roll back");
            assertNoContext(jdbc, a.id());

            // Outside a transaction each statement runs in a transaction of its own.
            assertThat(TenantContext.<Long>call(a.id(), () -> jdbc.queryForObject(WAREHOUSES, Long.class, a.id())))
                    .isEqualTo(2);
            assertNoContext(jdbc, a.id());
            assertThatThrownBy(() -> TenantContext.run(a.id(), () -> jdbc.queryForObject("SELECT 1/0", Integer.class)))
                    .hasMessageContaining("division by zero");
            assertNoContext(jdbc, a.id());

            assertThat(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class))
                    .as("the same pooled connection throughout")
                    .isEqualTo(backend);
            try (var connection = tenantAware.getConnection()) {
                assertThat(connection.getAutoCommit()).isTrue();
            }
        }
    }

    private static void assertNoContext(JdbcTemplate jdbc, String tenant) {
        assertThatThrownBy(() -> jdbc.queryForObject(WAREHOUSES, Long.class, tenant))
                .hasStackTraceContaining(NO_CONTEXT);
        assertThat(jdbc.queryForObject("SELECT coalesce(current_setting('app.tenant_id', true), '')", String.class))
                .isEmpty();
    }

    // ------------------------------------------------------------------ paths without a signed-in workspace user

    @Test
    void signInFindsTheAccountInItsWorkspaceAndTheSessionSeesOnlyThatWorkspace() throws Exception {
        var a = createTenant();
        createTenant();
        String password = "rls-sign-in-password-" + id();
        var user = createUser(a.id(), "PLANNER", password);
        var session = login(user.email(), password);
        mvc.perform(get("/api/auth/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(user.email()))
                .andExpect(jsonPath("$.tenant.id").value(a.id()));
        assertThat(db().queryForObject(
                                "SELECT workspace_of_account(?)",
                                String.class,
                                user.email().toUpperCase()))
                .isEqualTo(a.id());
        assertThat(db().queryForObject("SELECT workspace_of_account('nobody@example.test')", String.class))
                .isNull();
    }

    @Test
    void thePlatformOperatorStillListsAndOpensEveryWorkspace() throws Exception {
        var a = createTenant("RLS operator view " + id());
        var admin = createUser(a.id(), "ADMIN");
        var session = OperatorFixture.session(db(), OperatorFixture.operator(db(), "unused"));
        mvc.perform(get("/api/operator/workspaces").param("q", admin.email()).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[*].id").value(contains(a.id())))
                .andExpect(jsonPath("$.rows[0].seatsUsed").value(1));
        mvc.perform(get("/api/operator/workspaces/" + a.id()).session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(a.id()));
    }
}
