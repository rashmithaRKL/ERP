package lk.dexlanka.erp.deploy;

import static lk.dexlanka.erp.TestDatabase.MIGRATION_ROLE;
import static lk.dexlanka.erp.TestDatabase.RUNTIME_ROLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.PostedHistoryTruncationTest;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * MB-1b: the API's database role. The application's connection (the same as in every integration test) is the runtime
 * role: no elevated attribute, owner of nothing, data privileges only (no TRUNCATE, in particular on the tables with
 * TRUNCATE guards), no DDL; tables of later migrations are granted to it automatically; and the migrate step's
 * afterMigrate callback re-applies exactly that and refuses an unsafe runtime role.
 */
class RuntimeRoleTest extends IntegrationTestBase {
    private static final String PUBLIC_RELATIONS =
            "FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='public'";

    /** The privilege checks below ask about the connected role: the API's runtime role, not the fixture role. */
    @Override
    protected JdbcTemplate db() {
        return s.db();
    }

    @Test
    void theApiConnectsAsTheRuntimeRoleWithoutElevatedAttributes() {
        assertThat(s.db().queryForObject("SELECT current_user", String.class)).isEqualTo(RUNTIME_ROLE);
        for (String role : List.of(RUNTIME_ROLE, MIGRATION_ROLE)) {
            var r = row(
                    "SELECT rolsuper,rolbypassrls,rolcreatedb,rolcreaterole,rolreplication,rolcanlogin FROM pg_roles WHERE rolname=?",
                    role);
            assertThat(r)
                    .as(role)
                    .containsEntry("rolsuper", false)
                    .containsEntry("rolbypassrls", false)
                    .containsEntry("rolcreatedb", false)
                    .containsEntry("rolcreaterole", false)
                    .containsEntry("rolreplication", false)
                    .containsEntry("rolcanlogin", true);
        }
        // Not a member of the owner (SET ROLE would make it the owner) nor of any other role.
        assertThat(count(
                        "SELECT COUNT(*) FROM pg_auth_members WHERE member=(SELECT oid FROM pg_roles WHERE rolname=?)",
                        RUNTIME_ROLE))
                .isZero();
        assertThat(s.db().queryForObject(
                                "SELECT pg_has_role(current_user, ?::name, 'MEMBER')", Boolean.class, MIGRATION_ROLE))
                .isFalse();
    }

    @Test
    void theMigrationRoleOwnsEverythingAndTheRuntimeRoleNothing() {
        assertThat(count("SELECT COUNT(*) " + PUBLIC_RELATIONS + " AND c.relkind IN ('r','p','v','m','S')"))
                .isGreaterThan(100);
        assertThat(count(
                        "SELECT COUNT(*) " + PUBLIC_RELATIONS
                                + " AND c.relkind IN ('r','p','v','m','S') AND pg_get_userbyid(c.relowner)<>?",
                        MIGRATION_ROLE))
                .isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM pg_proc p JOIN pg_namespace n ON n.oid=p.pronamespace WHERE n.nspname='public' AND pg_get_userbyid(p.proowner)<>?",
                        MIGRATION_ROLE))
                .isZero();
        assertThat(row("SELECT pg_get_userbyid(datdba) AS owner FROM pg_database WHERE datname=current_database()"))
                .containsEntry("owner", MIGRATION_ROLE);
        assertThat(row("SELECT pg_get_userbyid(nspowner) AS owner FROM pg_namespace WHERE nspname='public'"))
                .containsEntry("owner", MIGRATION_ROLE);
        assertThat(count(
                        "SELECT COUNT(*) FROM pg_namespace WHERE nspowner=(SELECT oid FROM pg_roles WHERE rolname=?)",
                        RUNTIME_ROLE))
                .isZero();
    }

    @Test
    void theRuntimeRoleHasDataPrivilegesOnlyAndNoTruncateOnGuardedTables() {
        String tables = PUBLIC_RELATIONS + " AND c.relkind IN ('r','p','f') AND c.relname<>'flyway_schema_history'";
        assertThat(count("SELECT COUNT(*) " + tables
                        + " AND NOT (has_table_privilege(c.oid,'SELECT') AND has_table_privilege(c.oid,'INSERT')"
                        + " AND has_table_privilege(c.oid,'UPDATE') AND has_table_privilege(c.oid,'DELETE'))"))
                .as("tables without full DML for the runtime role")
                .isZero();
        // Views are read-only: the API never writes through them.
        String views = PUBLIC_RELATIONS + " AND c.relkind IN ('v','m')";
        assertThat(s.db().queryForList("SELECT c.relname::text " + views + " ORDER BY 1", String.class))
                .contains("lot_genealogy_links", "machine_downtime", "tax_rate_periods");
        assertThat(count("SELECT COUNT(*) " + views
                        + " AND (NOT has_table_privilege(c.oid,'SELECT') OR has_table_privilege(c.oid,'INSERT')"
                        + " OR has_table_privilege(c.oid,'UPDATE') OR has_table_privilege(c.oid,'DELETE'))"))
                .as("views the runtime role cannot read or can write through")
                .isZero();
        assertThat(count("SELECT COUNT(*) " + PUBLIC_RELATIONS
                        + " AND c.relkind IN ('r','p','v','m','f','S') AND (has_table_privilege(c.oid,'TRUNCATE')"
                        + " OR has_table_privilege(c.oid,'REFERENCES') OR has_table_privilege(c.oid,'TRIGGER'))"))
                .as("relations with TRUNCATE, REFERENCES or TRIGGER for the runtime role")
                .isZero();

        // The tables protected by a TRUNCATE guard trigger: V85 audit, V98 posted history, V100 snapshots, V102
        // backdating (the catalogue, so a guard added later is checked too).
        var guarded = s.db().queryForList(
                        "SELECT DISTINCT c.relname FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid"
                                + " JOIN pg_namespace n ON n.oid=c.relnamespace"
                                + " WHERE n.nspname='public' AND NOT t.tgisinternal AND (t.tgtype & 32)<>0"
                                + " ORDER BY 1",
                        String.class);
        assertThat(guarded)
                .containsAll(PostedHistoryTruncationTest.GUARDED)
                .contains("backdating_approvals", "backdating_settings");
        for (String table : guarded)
            assertThat(s.db().queryForObject("SELECT has_table_privilege(?::text, 'TRUNCATE')", Boolean.class, table))
                    .as("TRUNCATE on " + table)
                    .isFalse();

        assertThat(s.db().queryForObject("SELECT has_schema_privilege('public','CREATE')", Boolean.class))
                .isFalse();
        assertThat(s.db().queryForObject("SELECT has_schema_privilege('public','USAGE')", Boolean.class))
                .isTrue();
        var database = row("SELECT has_database_privilege(current_database(),'CONNECT') AS connect,"
                + " has_database_privilege(current_database(),'CREATE') AS create,"
                + " has_database_privilege(current_database(),'TEMPORARY') AS temporary");
        assertThat(database)
                .containsEntry("connect", true)
                .containsEntry("create", false)
                .containsEntry("temporary", false);
        var history = row("SELECT has_table_privilege('flyway_schema_history','SELECT') AS read,"
                + " has_table_privilege('flyway_schema_history','INSERT') OR has_table_privilege('flyway_schema_history','UPDATE')"
                + " OR has_table_privilege('flyway_schema_history','DELETE') AS write");
        assertThat(history).containsEntry("read", true).containsEntry("write", false);
    }

    @Test
    void ddlTruncateAndPrivilegeChangesAreRefused() {
        for (String sql : List.of(
                "CREATE TABLE mb1b_probe(id integer)",
                "CREATE TEMPORARY TABLE mb1b_probe(id integer)",
                "CREATE SCHEMA mb1b_probe",
                "CREATE FUNCTION mb1b_probe() RETURNS integer LANGUAGE sql AS 'SELECT 1'",
                "ALTER TABLE tenants ADD COLUMN mb1b_probe integer",
                "ALTER TABLE audit_events DISABLE TRIGGER USER",
                "DROP TABLE tenants",
                "TRUNCATE TABLE audit_events",
                "TRUNCATE TABLE tenants",
                "SET session_replication_role = replica",
                "SET ROLE " + MIGRATION_ROLE,
                "DELETE FROM flyway_schema_history WHERE false",
                // machine_downtime is an automatically updatable view over downtime_events.
                "DELETE FROM machine_downtime WHERE false",
                "UPDATE flyway_schema_history SET checksum=checksum WHERE false"))
            // In a workspace context, so that the view's row-level security (MB-1c) does not refuse it first.
            assertThatThrownBy(() -> TenantContext.run("mb1b-probe", () -> s.db().execute(sql)))
                    .as(sql)
                    .isInstanceOf(DataAccessException.class)
                    .satisfies(e -> assertThat(((DataAccessException) e)
                                    .getMostSpecificCause()
                                    .getMessage())
                            .as(sql)
                            .containsAnyOf("permission denied", "must be owner"));
    }

    @Test
    void tablesAndSequencesOfLaterMigrationsAreGrantedAutomatically() {
        // What a later versioned migration does: the migration role creates objects; no re-grant step runs here.
        owner().execute("CREATE TABLE mb1b_later(id text PRIMARY KEY, note text)");
        owner().execute("CREATE SEQUENCE mb1b_later_seq");
        try {
            update("INSERT INTO mb1b_later(id,note) VALUES('a','created by the API')");
            update("UPDATE mb1b_later SET note='changed' WHERE id='a'");
            assertThat(row("SELECT note FROM mb1b_later WHERE id='a'")).containsEntry("note", "changed");
            update("DELETE FROM mb1b_later WHERE id='a'");
            assertThat(count("SELECT nextval('mb1b_later_seq')")).isEqualTo(1);
            assertThatThrownBy(() -> s.db().execute("TRUNCATE TABLE mb1b_later"))
                    .hasStackTraceContaining("permission denied");
            assertThatThrownBy(() -> s.db().execute("SELECT setval('mb1b_later_seq', 100)"))
                    .hasStackTraceContaining("permission denied");
            assertThatThrownBy(() -> s.db().execute("ALTER TABLE mb1b_later ADD COLUMN extra integer"))
                    .hasStackTraceContaining("must be owner");
        } finally {
            owner().execute("DROP TABLE IF EXISTS mb1b_later");
            owner().execute("DROP SEQUENCE IF EXISTS mb1b_later_seq");
        }
    }

    @Test
    void everyMigrateReappliesTheGrantsAndRemovesDrift() {
        owner().execute("GRANT TRUNCATE, REFERENCES ON audit_events TO " + RUNTIME_ROLE);
        owner().execute("GRANT INSERT, UPDATE, DELETE ON machine_downtime TO " + RUNTIME_ROLE);
        assertThat(s.db().queryForObject("SELECT has_table_privilege('audit_events','TRUNCATE')", Boolean.class))
                .isTrue();

        var result = SchemaMigrate.migrate(owner().getDataSource(), RUNTIME_ROLE);

        assertThat(result.migrationsExecuted).isZero();
        assertThat(s.db().queryForObject(
                                "SELECT has_table_privilege('audit_events','TRUNCATE') OR has_table_privilege('audit_events','REFERENCES')",
                                Boolean.class))
                .isFalse();
        assertThat(s.db().queryForObject("SELECT has_table_privilege('audit_events','INSERT')", Boolean.class))
                .isTrue();
        assertThat(s.db().queryForObject(
                                "SELECT has_table_privilege('machine_downtime','INSERT') OR has_table_privilege('machine_downtime','DELETE')",
                                Boolean.class))
                .isFalse();
        assertThat(s.db().queryForObject("SELECT has_table_privilege('machine_downtime','SELECT')", Boolean.class))
                .isTrue();
    }

    @Test
    void theMigrateStepRefusesAnUnsafeRuntimeRole() {
        var superuser = superuser();
        try {
            superuser.execute("CREATE ROLE mb1b_bypass LOGIN BYPASSRLS");
            superuser.execute("CREATE ROLE mb1b_member LOGIN IN ROLE " + MIGRATION_ROLE);
            superuser.execute("CREATE ROLE mb1b_super_member LOGIN IN ROLE postgres");
            // Any membership is refused, predefined roles included (review finding 3).
            superuser.execute("CREATE ROLE mb1b_monitor LOGIN IN ROLE pg_monitor");
            superuser.execute("CREATE ROLE mb1b_reader LOGIN IN ROLE pg_read_all_data");
            superuser.execute("CREATE ROLE mb1b_signal LOGIN IN ROLE pg_signal_backend");
            assertThatThrownBy(() -> SchemaMigrate.migrate(owner().getDataSource(), "mb1b_bypass"))
                    .hasStackTraceContaining("must be NOSUPERUSER NOBYPASSRLS");
            assertThatThrownBy(() -> SchemaMigrate.migrate(owner().getDataSource(), "mb1b_member"))
                    .hasStackTraceContaining("is a member of the migration role");
            assertThatThrownBy(() -> SchemaMigrate.migrate(owner().getDataSource(), "mb1b_super_member"))
                    .hasStackTraceContaining("is a member of role(s) postgres");
            for (String role : List.of("mb1b_monitor", "mb1b_reader", "mb1b_signal"))
                assertThatThrownBy(() -> SchemaMigrate.migrate(owner().getDataSource(), role))
                        .as(role)
                        .hasStackTraceContaining("is a member of role(s) pg_");
            assertThatThrownBy(() -> SchemaMigrate.migrate(owner().getDataSource(), "mb1b_missing"))
                    .hasStackTraceContaining("does not exist");
            assertThatThrownBy(() -> SchemaMigrate.migrate(owner().getDataSource(), MIGRATION_ROLE))
                    .hasStackTraceContaining("must differ from the migration role");
            // The role name becomes an SQL identifier: anything but a plain lower-case name is refused before SQL.
            assertThatThrownBy(() -> SchemaMigrate.migrate(owner().getDataSource(), "x\"; DROP TABLE tenants; --"))
                    .isInstanceOf(IllegalArgumentException.class);
        } finally {
            for (String role : List.of(
                    "mb1b_bypass", "mb1b_member", "mb1b_super_member", "mb1b_monitor", "mb1b_reader", "mb1b_signal"))
                superuser.execute("DROP ROLE IF EXISTS " + role);
        }
        // The refused runs changed nothing: the API's role still works and still cannot truncate.
        assertThat(count("SELECT COUNT(*) FROM tenants WHERE false")).isZero();
        assertThat(s.db().queryForObject("SELECT has_table_privilege('audit_events','TRUNCATE')", Boolean.class))
                .isFalse();
    }
}
