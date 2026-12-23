package lk.dexlanka.erp.snapshots;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import lk.dexlanka.erp.TestDatabase;
import lk.dexlanka.erp.platform.Store;
import org.flywaydb.core.Flyway;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The V100 upgrade of a workspace whose documents were posted through the real services: a private schema is migrated
 * to V99, the workspace's rows are copied into it with triggers and foreign-key checks off (as a database restored from
 * before V100), and {@link #migrate()} then runs V100 on it, so the backfill sees every document type as an upgrade
 * would. Statements run with the private schema first on the search path. {@link #close()} drops it.
 *
 * <p>MB-1b: the schema is migrated by the migration role into a scratch schema granted to the runtime role, and the
 * copy and {@link #force} run on the test-only superuser connection, because only it may switch triggers off.
 */
public final class LegacyWorkspace implements AutoCloseable {
    private final Store s;
    private final TransactionTemplate tx;
    private final TestDatabase.Access database;
    public final String schema;

    private LegacyWorkspace(
            Store s, PlatformTransactionManager transactions, TestDatabase.Access database, String schema) {
        this.s = s;
        this.tx = new TransactionTemplate(transactions);
        this.database = database;
        this.schema = schema;
    }

    /** A private schema at V99 holding a copy of {@code tenant}'s rows from the test schema. */
    public static LegacyWorkspace copy(
            Store s, PlatformTransactionManager transactions, TestDatabase.Access database, String tenant) {
        return copy(s, transactions, database, tenant, "99");
    }

    /** A private schema at {@code version} holding a copy of {@code tenant}'s rows from the test schema. */
    public static LegacyWorkspace copy(
            Store s,
            PlatformTransactionManager transactions,
            TestDatabase.Access database,
            String tenant,
            String version) {
        var legacy = new LegacyWorkspace(
                s,
                transactions,
                database,
                "legacy_v" + version + "_" + UUID.randomUUID().toString().replace("-", ""));
        String source = s.db().queryForObject("SELECT current_schema()", String.class);
        legacy.flyway(version);
        database.withTriggersOff(db -> {
            for (var table : db.queryForList("""
                            SELECT t.table_name FROM information_schema.tables t
                            WHERE t.table_schema=? AND t.table_type='BASE TABLE'
                              AND EXISTS (SELECT 1 FROM information_schema.tables o
                                          WHERE o.table_schema=? AND o.table_name=t.table_name)
                              AND (t.table_name='tenants' OR EXISTS (
                                  SELECT 1 FROM information_schema.columns c WHERE c.table_schema=t.table_schema
                                    AND c.table_name=t.table_name AND c.column_name='tenant_id'))""", String.class, legacy.schema, source)) {
                List<String> columns = db.queryForList("""
                                SELECT c.column_name FROM information_schema.columns c
                                WHERE c.table_schema=? AND c.table_name=? AND c.is_generated='NEVER'
                                  AND c.identity_generation IS NULL
                                ORDER BY c.ordinal_position""", String.class, legacy.schema, table);
                String list = String.join(
                        ",", columns.stream().map(c -> '"' + c + '"').toList());
                db.update(
                        "INSERT INTO " + legacy.schema + "." + table + "(" + list + ") SELECT " + list
                                + " FROM " + source + "." + table + " WHERE "
                                + (table.equals("tenants") ? "id" : "tenant_id") + "=?",
                        tenant);
            }
        });
        return legacy;
    }

    /** Runs V100 on the copy: the backfill. */
    public void migrate() {
        flyway("100");
    }

    /** Upgrades the copy to {@code version}. */
    public void migrate(String version) {
        flyway(version);
    }

    /** A service read in one transaction with the private schema first on the search path. */
    public <T> T call(Supplier<T> work) {
        return tx.execute(status -> {
            s.db().execute("SET LOCAL search_path TO " + schema);
            return work.get();
        });
    }

    /** One statement with the private schema first on the search path. */
    public void update(String sql, Object... args) {
        tx.executeWithoutResult(status -> {
            s.db().execute("SET LOCAL search_path TO " + schema);
            s.db().update(sql, args);
        });
    }

    /**
     * One statement with triggers off, as a direct database edit: the database refuses a back-dated tax rate once tax is
     * recorded on the component, so a test changes the rate table underneath this way to show which rate wins.
     */
    public void force(String sql, Object... args) {
        database.withTriggersOff(db -> {
            db.execute("SET LOCAL search_path TO " + schema);
            db.update(sql, args);
        });
    }

    public List<Map<String, Object>> rows(String sql, Object... args) {
        return tx.execute(status -> {
            s.db().execute("SET LOCAL search_path TO " + schema);
            return s.db().queryForList(sql, args);
        });
    }

    private void flyway(String target) {
        Flyway.configure()
                .dataSource(database.scratchSchema(schema))
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .target(target)
                .load()
                .migrate();
    }

    @Override
    public void close() {
        database.dropScratchSchema(schema);
    }
}
