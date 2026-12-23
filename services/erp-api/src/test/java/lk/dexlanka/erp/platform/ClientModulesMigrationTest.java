package lk.dexlanka.erp.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/** V113 upgrade: every existing plan and workspace keeps inventory, warehouses and manufacturing. */
class ClientModulesMigrationTest extends IntegrationTestBase {
    @Autowired
    ModuleCatalog catalog;

    private Flyway flyway(String schema, String version) {
        return Flyway.configure()
                .dataSource(scratchSchema(schema))
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .target(version)
                .load();
    }

    /** The newest migration before V113 (V106–V112 were reserved by other features and may not exist yet). */
    private static String before() throws java.io.IOException {
        int newest = 0;
        for (var resource : new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
                .getResources("classpath:db/migration/V*__*.sql")) {
            int version = Integer.parseInt(
                    resource.getFilename().substring(1, resource.getFilename().indexOf("__")));
            if (version < 113) newest = Math.max(newest, version);
        }
        return Integer.toString(newest);
    }

    /** Runs {@code work} with {@code schema} as the search path (workspace_plan resolves its tables there). */
    private <T> T in(String schema, java.util.function.Function<JdbcTemplate, T> work) {
        return s.db().execute((ConnectionCallback<T>) connection -> {
            String previous = connection.getSchema();
            connection.setSchema(schema);
            try {
                return work.apply(new JdbcTemplate(new SingleConnectionDataSource(connection, true)));
            } finally {
                connection.setSchema(previous);
            }
        });
    }

    private static List<String> modules(Map<String, Object> row) {
        return new ArrayList<>(Entitlements.strings(row.get("modules")));
    }

    @Test
    void upgradeGivesEveryPlanAndWorkspaceTheFormerCore() throws Exception {
        String schema = "client_modules_" + id().replace("-", "");
        try {
            flyway(schema, before()).migrate();
            in(schema, db -> {
                db.execute("INSERT INTO tenants(id,name) VALUES ('sales','Sales shop'),('plain','No subscription')");
                db.execute("""
                        INSERT INTO subscription_plans(id,code,name,modules) VALUES
                          ('p-sales','SALES_ONLY','Sales only',ARRAY['SALES_PROCUREMENT']),
                          ('p-none','CORE_ONLY','Core only','{}')""");
                db.execute("""
                        INSERT INTO workspace_subscriptions(id,tenant_id,plan_id,effective_from,reason)
                        VALUES ('s1','sales','p-sales',CURRENT_DATE-1,'Before V113')""");
                return null;
            });
            var current = flyway(schema, "113");
            current.migrate();
            current.validate();

            var former = List.of("INVENTORY", "WAREHOUSE", "MANUFACTURING");
            in(schema, db -> {
                assertThat(modules(db.queryForMap("SELECT modules FROM subscription_plans WHERE code='SALES_ONLY'")))
                        .containsExactly("SALES_PROCUREMENT", "INVENTORY", "WAREHOUSE", "MANUFACTURING");
                assertThat(modules(db.queryForMap("SELECT modules FROM subscription_plans WHERE code='CORE_ONLY'")))
                        .containsExactlyElementsOf(former);
                assertThat(modules(db.queryForMap("SELECT modules FROM subscription_plans WHERE code='STANDARD'")))
                        .containsExactlyInAnyOrderElementsOf(catalog.optionalCodes());
                assertThat(db.queryForObject(
                                "SELECT count(*) FROM subscription_plans WHERE NOT modules @> ARRAY['INVENTORY','WAREHOUSE','MANUFACTURING']",
                                Long.class))
                        .isZero();
                assertThat(modules(db.queryForMap("SELECT modules FROM workspace_plan('sales',CURRENT_DATE)")))
                        .containsAll(former)
                        .contains("SALES_PROCUREMENT");
                assertThat(modules(db.queryForMap("SELECT modules FROM workspace_plan('plain',CURRENT_DATE)")))
                        .containsExactlyInAnyOrderElementsOf(catalog.optionalCodes());
                assertThat(db.queryForObject("SELECT count(*) FROM workspace_modules", Long.class))
                        .isZero();

                // The workspace's own set wins over its plan's; codes outside the catalog are refused.
                db.execute("""
                        INSERT INTO workspace_modules(tenant_id,modules,revision,reason)
                        VALUES ('sales',ARRAY['INVENTORY','POS'],1,'Client A')""");
                assertThat(modules(db.queryForMap("SELECT modules FROM workspace_plan('sales',CURRENT_DATE)")))
                        .containsExactly("INVENTORY", "POS");
                assertThatThrownBy(() -> db.execute("""
                                INSERT INTO workspace_modules(tenant_id,modules,revision,reason)
                                VALUES ('plain',ARRAY['SPACESHIPS'],1,'Not a module')""")).hasMessageContaining("workspace_modules_modules_check");
                return null;
            });
        } finally {
            dropScratchSchema(schema);
        }
    }
}
