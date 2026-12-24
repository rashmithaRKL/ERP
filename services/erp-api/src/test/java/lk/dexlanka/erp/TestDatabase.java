package lk.dexlanka.erp;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.util.function.Consumer;
import javax.sql.DataSource;
import lk.dexlanka.erp.deploy.SchemaMigrate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * MB-1b: the integration tests' database has the deployment's role split. The embedded cluster's superuser creates
 * the migration role (schema owner) and the runtime role (non-owner, data privileges only) and a database owned by the
 * migration role, as {@code infrastructure/docker/postgres/initdb/10-dexlanka-roles.sh} does on a new Docker volume;
 * {@link SchemaMigrate} then applies the migrations and the runtime role's grants as the migration role, as the compose
 * {@code migrate} service does. The application's {@link DataSource} connects as the runtime role and Spring's Flyway
 * is off ({@code application-test.yml}), like the compose {@code api} service. So every integration test runs with the
 * API's production privileges: a code path that needs DDL, TRUNCATE or ownership fails here.
 *
 * <p>{@link Access} hands tests three other connections for test-only work the runtime role may not do: the migration
 * role (migrations into scratch schemas, owner-only checks), the superuser (planting data the database rules refuse,
 * removing a demo tenant) and, MB-1c, the fixture role: the runtime role's privileges plus {@code BYPASSRLS}, for the
 * fixtures and assertions a test writes in SQL across workspaces ({@code IntegrationTestBase#update} and friends).
 * Application code never receives them; the application still runs as the runtime role, under row-level security.
 */
@Configuration(proxyBeanMethods = false)
@Profile("test")
public class TestDatabase {
    public static final String DATABASE = "dexlanka";
    public static final String MIGRATION_ROLE = SchemaMigrate.DEFAULT_MIGRATION_ROLE;
    public static final String RUNTIME_ROLE = SchemaMigrate.DEFAULT_RUNTIME_ROLE;
    /** MB-1c, test-only: the runtime role's data privileges plus BYPASSRLS (fixtures and assertions in SQL). */
    public static final String FIXTURE_ROLE = "dexlanka_test_fixtures";

    private static final String SUPERUSER = "postgres";

    /**
     * Test-only connections other than the application's (see the class comment), and the test-only work done on them.
     * {@code IntegrationTestBase} delegates here; helpers outside the test class hierarchy take an {@code Access}.
     */
    public record Access(DataSource owner, DataSource superuser, DataSource fixtures) {
        /**
         * An empty scratch schema owned by the migration role, where the tables and sequences the migrations create
         * are granted to the runtime role (as the afterMigrate callback does for {@code public}). Returns the migration
         * role's data source for Flyway. Idempotent; remove with {@link #dropScratchSchema}.
         */
        public DataSource scratchSchema(String schema) {
            var db = new JdbcTemplate(owner);
            db.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
            db.execute("GRANT USAGE ON SCHEMA " + schema + " TO " + RUNTIME_ROLE);
            db.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA " + schema
                    + " GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO " + RUNTIME_ROLE);
            db.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA " + schema + " GRANT USAGE, SELECT ON SEQUENCES TO "
                    + RUNTIME_ROLE);
            grantFixtures(db, schema);
            return owner;
        }

        public void dropScratchSchema(String schema) {
            new JdbcTemplate(owner).execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }

        /**
         * Runs {@code work} in one transaction on the superuser's connection with triggers and foreign-key checks off
         * ({@code session_replication_role = replica}). The runtime role cannot switch them off, by design.
         */
        public void withTriggersOff(Consumer<JdbcTemplate> work) {
            var db = new JdbcTemplate(superuser);
            new TransactionTemplate(new DataSourceTransactionManager(superuser)).executeWithoutResult(tx -> {
                db.execute("SET LOCAL session_replication_role = replica");
                work.accept(db);
            });
        }

        /** Runs {@code work} as the migration role in one transaction that is always rolled back. */
        public void asOwnerRolledBack(Consumer<JdbcTemplate> work) {
            var db = new JdbcTemplate(owner);
            new TransactionTemplate(new DataSourceTransactionManager(owner)).executeWithoutResult(tx -> {
                tx.setRollbackOnly();
                work.accept(db);
            });
        }
    }

    @Bean(destroyMethod = "close")
    EmbeddedPostgres embeddedPostgres() throws Exception {
        return EmbeddedPostgres.builder().setPort(0).start();
    }

    /** The application's data source: the runtime role, on a database the migration role has just migrated. */
    @Bean
    DataSource dataSource(EmbeddedPostgres postgres) {
        bootstrap(postgres);
        SchemaMigrate.migrate(postgres.getDatabase(MIGRATION_ROLE, DATABASE), RUNTIME_ROLE);
        grantFixtures(new JdbcTemplate(postgres.getDatabase(MIGRATION_ROLE, DATABASE)), "public");
        return postgres.getDatabase(RUNTIME_ROLE, DATABASE);
    }

    @Bean
    Access testDatabaseAccess(EmbeddedPostgres postgres) {
        return new Access(
                postgres.getDatabase(MIGRATION_ROLE, DATABASE),
                postgres.getDatabase(SUPERUSER, DATABASE),
                postgres.getDatabase(FIXTURE_ROLE, DATABASE));
    }

    /**
     * MB-1c: the fixture role gets what the afterMigrate callback grants the runtime role in {@code schema}, now and for
     * the objects the migration role creates there later. Run as the migration role (the owner grants).
     */
    static void grantFixtures(JdbcTemplate owner, String schema) {
        owner.execute("GRANT USAGE ON SCHEMA " + schema + " TO " + FIXTURE_ROLE);
        owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA " + schema + " TO " + FIXTURE_ROLE);
        owner.execute("GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA " + schema + " TO " + FIXTURE_ROLE);
        owner.execute("GRANT EXECUTE ON ALL FUNCTIONS IN SCHEMA " + schema + " TO " + FIXTURE_ROLE);
        owner.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA " + schema
                + " GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO " + FIXTURE_ROLE);
        owner.execute("ALTER DEFAULT PRIVILEGES IN SCHEMA " + schema + " GRANT USAGE, SELECT ON SEQUENCES TO "
                + FIXTURE_ROLE);
        owner.execute(
                "ALTER DEFAULT PRIVILEGES IN SCHEMA " + schema + " GRANT EXECUTE ON FUNCTIONS TO " + FIXTURE_ROLE);
    }

    /**
     * What the Docker init script does as the superuser: both login roles without any elevated attribute, the database
     * owned by the migration role, and the public schema owned by it with no {@code PUBLIC} access (PostgreSQL 14,
     * the embedded version, still grants {@code CREATE} on {@code public} to everyone).
     */
    private static void bootstrap(EmbeddedPostgres postgres) {
        var cluster = new JdbcTemplate(postgres.getPostgresDatabase());
        for (String role : new String[] {MIGRATION_ROLE, RUNTIME_ROLE})
            cluster.execute("CREATE ROLE " + role
                    + " LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS INHERIT");
        // MB-1c, test-only (BYPASSRLS needs the superuser): fixtures and assertions see every workspace.
        cluster.execute("CREATE ROLE " + FIXTURE_ROLE
                + " LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION BYPASSRLS INHERIT");
        cluster.execute("CREATE DATABASE " + DATABASE + " OWNER " + MIGRATION_ROLE);
        cluster.execute("REVOKE ALL ON DATABASE " + DATABASE + " FROM PUBLIC");
        cluster.execute("GRANT CONNECT ON DATABASE " + DATABASE + " TO " + RUNTIME_ROLE);
        cluster.execute("GRANT CONNECT ON DATABASE " + DATABASE + " TO " + FIXTURE_ROLE);
        var database = new JdbcTemplate(postgres.getDatabase(SUPERUSER, DATABASE));
        database.execute("ALTER SCHEMA public OWNER TO " + MIGRATION_ROLE);
        database.execute("REVOKE ALL ON SCHEMA public FROM PUBLIC");
        database.execute("GRANT USAGE ON SCHEMA public TO " + RUNTIME_ROLE);
    }
}
