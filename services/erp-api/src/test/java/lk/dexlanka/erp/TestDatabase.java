package lk.dexlanka.erp;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import javax.sql.DataSource;
import lk.dexlanka.erp.deploy.SchemaMigrate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * MB-1b: the integration tests' database has the deployment's role split. The embedded cluster's superuser creates
 * the migration role (schema owner) and the runtime role (non-owner, data privileges only) and a database owned by the
 * migration role, as {@code infrastructure/docker/postgres/initdb/10-dexlanka-roles.sh} does on a new Docker volume;
 * {@link SchemaMigrate} then applies the migrations and the runtime role's grants as the migration role, as the compose
 * {@code migrate} service does. The application's {@link DataSource} connects as the runtime role and Spring's Flyway
 * is off ({@code application-test.yml}), like the compose {@code api} service. So every integration test runs with the
 * API's production privileges: a code path that needs DDL, TRUNCATE or ownership fails here.
 *
 * <p>{@link Access} hands tests two other connections for test-only work the runtime role may not do: the migration
 * role (migrations into scratch schemas, owner-only checks) and the superuser (planting data the database rules refuse,
 * removing a demo tenant). Application code never receives them.
 */
@Configuration(proxyBeanMethods = false)
@Profile("test")
public class TestDatabase {
    public static final String DATABASE = "dexlanka";
    public static final String MIGRATION_ROLE = SchemaMigrate.DEFAULT_MIGRATION_ROLE;
    public static final String RUNTIME_ROLE = SchemaMigrate.DEFAULT_RUNTIME_ROLE;
    private static final String SUPERUSER = "postgres";

    /** Test-only connections other than the application's (see the class comment). */
    public record Access(DataSource owner, DataSource superuser) {}

    @Bean(destroyMethod = "close")
    EmbeddedPostgres embeddedPostgres() throws Exception {
        return EmbeddedPostgres.builder().setPort(0).start();
    }

    /** The application's data source: the runtime role, on a database the migration role has just migrated. */
    @Bean
    DataSource dataSource(EmbeddedPostgres postgres) {
        bootstrap(postgres);
        SchemaMigrate.migrate(postgres.getDatabase(MIGRATION_ROLE, DATABASE), RUNTIME_ROLE);
        return postgres.getDatabase(RUNTIME_ROLE, DATABASE);
    }

    @Bean
    Access testDatabaseAccess(EmbeddedPostgres postgres) {
        return new Access(postgres.getDatabase(MIGRATION_ROLE, DATABASE), postgres.getDatabase(SUPERUSER, DATABASE));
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
        cluster.execute("CREATE DATABASE " + DATABASE + " OWNER " + MIGRATION_ROLE);
        cluster.execute("REVOKE ALL ON DATABASE " + DATABASE + " FROM PUBLIC");
        cluster.execute("GRANT CONNECT ON DATABASE " + DATABASE + " TO " + RUNTIME_ROLE);
        var database = new JdbcTemplate(postgres.getDatabase(SUPERUSER, DATABASE));
        database.execute("ALTER SCHEMA public OWNER TO " + MIGRATION_ROLE);
        database.execute("REVOKE ALL ON SCHEMA public FROM PUBLIC");
        database.execute("GRANT USAGE ON SCHEMA public TO " + RUNTIME_ROLE);
    }
}
