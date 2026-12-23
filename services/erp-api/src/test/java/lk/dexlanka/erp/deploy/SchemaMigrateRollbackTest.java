package lk.dexlanka.erp.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * MB-14b, plan scenario 11 ("deployment fails during migration"): what the deploy and rollback runbook
 * (docs/operations/DEPLOY_ROLLBACK.md) relies on, proved with the migrate step's own Flyway settings
 * ({@link SchemaMigrate#configure}: {@code outOfOrder=false}, validate on migrate, clean disabled) on a scratch schema
 * and throwaway migration files.
 */
class SchemaMigrateRollbackTest extends IntegrationTestBase {
    private String schema;
    private DataSource owner;

    @TempDir
    Path newBuild;

    @TempDir
    Path oldBuild;

    @BeforeEach
    void scratch() {
        schema = "rollback_" + UUID.randomUUID().toString().replace("-", "");
        owner = scratchSchema(schema);
    }

    @AfterEach
    void drop() {
        dropScratchSchema(schema);
    }

    private Flyway build(Path migrations) {
        return SchemaMigrate.configure(SchemaMigrate.DEFAULT_RUNTIME_ROLE)
                .dataSource(owner)
                .schemas(schema)
                .defaultSchema(schema)
                .locations("filesystem:" + migrations)
                .load();
    }

    private static void write(Path folder, Map<String, String> files) throws Exception {
        for (var file : files.entrySet()) Files.writeString(folder.resolve(file.getKey()), file.getValue());
    }

    private List<Map<String, Object>> history() {
        return new JdbcTemplate(owner)
                .queryForList("SELECT version, success FROM " + schema
                        + ".flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank");
    }

    private int tables(String name) {
        return new JdbcTemplate(owner)
                .queryForObject(
                        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=? AND table_name=?",
                        Integer.class,
                        schema,
                        name);
    }

    @Test
    void anOlderBuildMigratesNothingAndValidatesOnADatabaseAheadOfIt() throws Exception {
        // App-only rollback: the previous release's migrate step runs against the newer schema and must succeed, so
        // the previous API can start (its readiness then reports migrationsAhead).
        write(
                newBuild,
                Map.of(
                        "V1__core.sql",
                        "CREATE TABLE items(id text);",
                        "V2__notes.sql",
                        "ALTER TABLE items ADD COLUMN note text;"));
        write(oldBuild, Map.of("V1__core.sql", "CREATE TABLE items(id text);"));
        assertThat(build(newBuild).migrate().migrationsExecuted).isEqualTo(2);

        var rollback = build(oldBuild).migrate();

        assertThat(rollback.migrationsExecuted).isZero();
        assertThat(history()).extracting(row -> row.get("version")).containsExactly("1", "2");
    }

    @Test
    void aMigrationOlderThanTheNewestAppliedIsRefusedBeforeAnythingRuns() throws Exception {
        write(
                oldBuild,
                Map.of(
                        "V1__core.sql",
                        "CREATE TABLE items(id text);",
                        "V3__later.sql",
                        "CREATE TABLE later(id text);"));
        build(oldBuild).migrate();
        write(
                newBuild,
                Map.of(
                        "V1__core.sql", "CREATE TABLE items(id text);",
                        "V2__forgotten.sql", "CREATE TABLE forgotten(id text);",
                        "V3__later.sql", "CREATE TABLE later(id text);"));

        assertThatThrownBy(() -> build(newBuild).migrate()).isInstanceOf(FlywayException.class);
        assertThat(tables("forgotten")).isZero();
    }

    @Test
    void anEditedAppliedMigrationIsRefusedBeforeAnythingRuns() throws Exception {
        write(oldBuild, Map.of("V1__core.sql", "CREATE TABLE items(id text);"));
        build(oldBuild).migrate();
        write(
                newBuild,
                Map.of(
                        "V1__core.sql", "CREATE TABLE items(id text, name text);",
                        "V2__next.sql", "CREATE TABLE next_one(id text);"));

        assertThatThrownBy(() -> build(newBuild).migrate()).isInstanceOf(FlywayException.class);
        assertThat(tables("next_one")).isZero();
        assertThat(history()).extracting(row -> row.get("version")).containsExactly("1");
    }

    @Test
    void aFailedMigrationKeepsTheEarlierOnesOfTheRunLeavesNoFailedRowAndARerunResumes() throws Exception {
        write(
                newBuild,
                Map.of(
                        "V1__core.sql", "CREATE TABLE items(id text);",
                        "V2__expand.sql", "ALTER TABLE items ADD COLUMN note text;",
                        "V3__broken.sql", "CREATE TABLE half_done(id text); SELECT 1/0;"));

        assertThatThrownBy(() -> build(newBuild).migrate()).isInstanceOf(FlywayException.class);

        // Each migration is its own transaction: V1 and V2 stay, V3 rolled back completely and is not recorded, so
        // readiness sees no failed migration and a corrected V3 (never applied anywhere) can simply run again.
        assertThat(history()).extracting(row -> row.get("version")).containsExactly("1", "2");
        assertThat(history()).allSatisfy(row -> assertThat(row.get("success")).isEqualTo(true));
        assertThat(tables("half_done")).isZero();

        write(newBuild, Map.of("V3__broken.sql", "CREATE TABLE half_done(id text);"));
        assertThat(build(newBuild).migrate().migrationsExecuted).isEqualTo(1);
        assertThat(tables("half_done")).isEqualTo(1);
    }
}
