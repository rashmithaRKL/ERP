package lk.dexlanka.erp.deploy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.output.MigrateResult;

/**
 * MB-1b: the database migration as a deploy step of its own, separate from the API.
 *
 * <p>The compose {@code migrate} services run this class from the API image (same jar, no Spring context, no web
 * server) as the <b>migration role</b>, the schema owner, then exit; the API starts only after it succeeded and
 * connects as the <b>runtime role</b> with Flyway disabled. After the versioned migrations Flyway runs the
 * {@code afterMigrate} callback in {@value #CALLBACK_LOCATION}, which (re)grants the runtime role exactly its data
 * privileges and fails the migration when the runtime role is unsafe (superuser, BYPASSRLS, owner, member of the
 * owner). The integration tests migrate their database through {@link #migrate(DataSource, String)} too.
 *
 * <p>Launch: {@code java -Dloader.main=lk.dexlanka.erp.deploy.SchemaMigrate -cp app.jar
 * org.springframework.boot.loader.launch.PropertiesLauncher}. Environment:
 *
 * <ul>
 *   <li>{@code DATABASE_URL}: the JDBC URL ({@code jdbc:postgresql://db:5432/dexlanka});
 *   <li>{@code DATABASE_MIGRATION_USER} (default {@value #DEFAULT_MIGRATION_ROLE}) and
 *       {@code DATABASE_MIGRATION_PASSWORD}, or {@code DATABASE_MIGRATION_PASSWORD_FILE} for a Docker secret;
 *   <li>{@code DATABASE_RUNTIME_USER} (default {@value #DEFAULT_RUNTIME_ROLE}): the role the API connects as.
 * </ul>
 *
 * Exit code 0 on success, 1 on any failure (the message is printed, never a password). The Windows server keeps its
 * own migrate step ({@code ServerTool migrate} plus {@code deploy/windows/sql/grants.sql}).
 */
public final class SchemaMigrate {
    public static final String MIGRATION_LOCATION = "classpath:db/migration";
    public static final String CALLBACK_LOCATION = "classpath:db/callback";
    public static final String RUNTIME_ROLE_PLACEHOLDER = "runtime_role";
    public static final String DEFAULT_MIGRATION_ROLE = "dexlanka_owner";
    public static final String DEFAULT_RUNTIME_ROLE = "dexlanka_app";

    /** A role name that is safe as a quoted SQL identifier and in a placeholder (the Windows scripts use the same). */
    private static final Pattern ROLE_NAME = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    private SchemaMigrate() {}

    /** The settings read from the environment (see the class comment). */
    record Settings(String url, String migrationRole, String migrationPassword, String runtimeRole) {
        @Override
        public String toString() { // never print the password
            return "Settings[url=" + url + ", migrationRole=" + migrationRole + ", runtimeRole=" + runtimeRole + "]";
        }

        static Settings from(UnaryOperator<String> env) {
            String url = text(env.apply("DATABASE_URL"));
            if (url == null || !url.startsWith("jdbc:postgresql:"))
                throw new IllegalArgumentException("Set DATABASE_URL to the PostgreSQL JDBC URL (jdbc:postgresql://…)");
            String migration = role(env, "DATABASE_MIGRATION_USER", DEFAULT_MIGRATION_ROLE);
            String runtime = role(env, "DATABASE_RUNTIME_USER", DEFAULT_RUNTIME_ROLE);
            if (migration.equals(runtime))
                throw new IllegalArgumentException(
                        "DATABASE_MIGRATION_USER and DATABASE_RUNTIME_USER must be different roles");
            return new Settings(url, migration, secret(env, "DATABASE_MIGRATION_PASSWORD"), runtime);
        }

        private static String role(UnaryOperator<String> env, String name, String fallback) {
            String value = text(env.apply(name));
            return checkRole(value == null ? fallback : value, name);
        }

        /** {@code NAME}, or the content of the file named by {@code NAME_FILE} (Docker secrets); exactly one. */
        private static String secret(UnaryOperator<String> env, String name) {
            String value = env.apply(name);
            String file = text(env.apply(name + "_FILE"));
            if (value != null && !value.isEmpty() && file != null)
                throw new IllegalArgumentException("Set either " + name + " or " + name + "_FILE, not both");
            if (file != null) {
                try {
                    value = Files.readString(Path.of(file), StandardCharsets.UTF_8)
                            .strip();
                } catch (IOException e) {
                    throw new IllegalArgumentException(name + "_FILE cannot be read: " + file);
                }
            }
            if (value == null || value.isEmpty()) throw new IllegalArgumentException("Set " + name);
            return value;
        }

        private static String text(String value) {
            return value == null || value.isBlank() ? null : value.strip();
        }
    }

    /** {@code role} when it is a plain lower-case role name; otherwise an exception naming {@code setting}. */
    static String checkRole(String role, String setting) {
        if (role == null || !ROLE_NAME.matcher(role).matches())
            throw new IllegalArgumentException(
                    setting + " must be a lower-case role name (a letter, then letters, digits or _; at most 63)");
        return role;
    }

    /**
     * Flyway over this application's migrations and the runtime-role callback, with the API's settings (Spring Boot's
     * Flyway defaults: {@code outOfOrder=false}, validate on migrate) and clean disabled. The caller adds the
     * migration role's data source and loads it.
     */
    public static FluentConfiguration configure(String runtimeRole) {
        checkRole(runtimeRole, "the runtime role");
        return Flyway.configure(SchemaMigrate.class.getClassLoader())
                .locations(MIGRATION_LOCATION, CALLBACK_LOCATION)
                .placeholders(Map.of(RUNTIME_ROLE_PLACEHOLDER, runtimeRole))
                .cleanDisabled(true);
    }

    /**
     * Applies the pending migrations as the role of {@code migration}, then the runtime role's grants (the
     * {@code afterMigrate} callback runs on every call, also when nothing was pending).
     */
    public static MigrateResult migrate(DataSource migration, String runtimeRole) {
        return configure(runtimeRole).dataSource(migration).load().migrate();
    }

    public static void main(String[] args) {
        quietLibraryLogging();
        try {
            var settings = Settings.from(System::getenv);
            var result = configure(settings.runtimeRole())
                    .dataSource(settings.url(), settings.migrationRole(), settings.migrationPassword())
                    // The database may still be finishing its first start: about 35 s of retries (1, 2, 4, 8, 10, 10 s)
                    // so that a wrong password or host fails the step within a minute.
                    .connectRetries(6)
                    .connectRetriesInterval(10)
                    .load()
                    .migrate();
            System.out.println("Migrated as " + settings.migrationRole() + ": " + result.migrationsExecuted
                    + " migration(s) applied, schema version "
                    + (result.targetSchemaVersion != null ? result.targetSchemaVersion : result.initialSchemaVersion)
                    + "; privileges of " + settings.runtimeRole() + " re-applied");
            System.exit(0);
        } catch (RuntimeException e) {
            System.err.println("Migration failed: "
                    + (e.getMessage() == null ? e.getClass().getName() : e.getMessage()));
            System.exit(1);
        }
    }

    /** Flyway's progress at INFO; the driver and other libraries only at WARN (logback's default would be DEBUG). */
    private static void quietLibraryLogging() {
        try {
            var root = org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
            if (root instanceof ch.qos.logback.classic.Logger logback)
                logback.setLevel(ch.qos.logback.classic.Level.WARN);
            var flyway = org.slf4j.LoggerFactory.getLogger("org.flywaydb");
            if (flyway instanceof ch.qos.logback.classic.Logger logback)
                logback.setLevel(ch.qos.logback.classic.Level.INFO);
        } catch (RuntimeException | LinkageError ignored) {
            // logging configuration is cosmetic
        }
    }
}
