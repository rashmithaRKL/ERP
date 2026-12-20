package lk.dexlanka.erp.backdating;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;

class BackdatingMigrationTest extends IntegrationTestBase {
    private Flyway flyway(String schema, String version) {
        return Flyway.configure()
                .dataSource(s.db().getDataSource())
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .target(version)
                .load();
    }

    private void post(String schema, String id) {
        s.db().execute((ConnectionCallback<Void>) connection -> {
            String previous = connection.getSchema();
            connection.setSchema(schema);
            try (var statement = connection.createStatement()) {
                if (id.equals("old")) statement.execute("INSERT INTO tenants(id,name) VALUES ('old','Legacy shop')");
                statement.execute("""
                        INSERT INTO journal_entries(id,tenant_id,reference,description,actor,posting_date)
                        VALUES ('%1$s','old','%1$s','Old posting','Finance',CURRENT_DATE-90);
                        INSERT INTO journal_lines(id,tenant_id,entry_id,account,debit,credit) VALUES
                         ('%1$s-dr','old','%1$s','CASH',10,0),('%1$s-cr','old','%1$s','BANK',0,10)
                        """.formatted(id));
            } finally {
                connection.setSchema(previous);
            }
            return null;
        });
    }

    @Test
    void upgradeKeepsPastEntriesAndDoesNotEnableTheWindowOnAnExistingWorkspace() {
        String schema = "backdating_" + id().replace("-", "");
        try {
            flyway(schema, "101").migrate();
            post(schema, "old");
            var current = flyway(schema, "102");
            current.migrate();
            current.validate();
            post(schema, "new");
            assertThat(count("SELECT COUNT(*) FROM " + schema + ".journal_entries WHERE tenant_id='old'"))
                    .isEqualTo(2);
            assertThat(count("SELECT COUNT(*) FROM " + schema + ".backdating_settings"))
                    .isZero();
            assertThat(count("SELECT COUNT(*) FROM " + schema + ".backdating_approvals"))
                    .isZero();
        } finally {
            update("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }
}
