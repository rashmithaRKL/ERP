package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;

class PosShiftRecoveryMigrationTest extends IntegrationTestBase {
    @Test
    void upgradePreservesEarlierAndClosedSessionsWithoutInventingHandoverHistory() {
        String schema = "pos_v101_" + id().replace("-", "");
        try {
            flyway(schema, "99").migrate();
            String prefix = schema + ".";
            seedPreviousRelease(schema);

            var current = flyway(schema, "101");
            current.migrate();
            current.validate();
            assertThat(row("SELECT cashier_id,status,opening_float,recovery_reason,close_posting_date,"
                            + "handover_from_session_id FROM " + prefix + "pos_sessions WHERE id='before'"))
                    .containsEntry("cashier_id", "cashier")
                    .containsEntry("status", "OPEN")
                    .containsEntry("recovery_reason", null)
                    .containsEntry("handover_from_session_id", null)
                    .containsEntry("close_posting_date", null);
            assertThat(decimal("SELECT opening_float FROM " + prefix + "pos_sessions WHERE id='before'"))
                    .isEqualByComparingTo("21");
            assertThat(row("SELECT status,close_posting_date FROM " + prefix + "pos_sessions WHERE id='closed'"))
                    .containsEntry("status", "CLOSED")
                    .containsEntry("close_posting_date", null);
        } finally {
            update("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    private void seedPreviousRelease(String schema) {
        s.db().execute((ConnectionCallback<Void>) connection -> {
            String originalSchema = connection.getSchema();
            connection.setSchema(schema);
            try (var statement = connection.createStatement()) {
                statement.execute("""
                        INSERT INTO tenants(id,name) VALUES('old','Legacy shop');
                        INSERT INTO users(id,tenant_id,email,name,password_hash,role)
                          VALUES('cashier','old','cashier@legacy.test','Cashier','x','CASHIER');
                        INSERT INTO factories(id,tenant_id,name,location) VALUES('f','old','Shop','Here');
                        INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES('w','old','f','Stock','FINISHED');
                        INSERT INTO pos_registers(id,tenant_id,code,name,warehouse_id,receipt_prefix,created_by,updated_by)
                          VALUES('r','old','TILL','Till','w','TL','cashier','cashier');
                        INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,business_date,opening_float)
                          VALUES('before','old','TILL-S00001','r','cashier',current_date-1,21);
                        INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,business_date,opening_float,status,
                          counted_by,counted_at,expected_cash,counted_cash,variance,cash_destination,closed_at)
                          VALUES('closed','old','TILL-S00000','r','cashier',current_date-3,12,'CLOSED','cashier',
                            now(),12,12,0,'CASH',now());
                        """);
            } finally {
                connection.setSchema(originalSchema);
            }
            return null;
        });
    }

    private Flyway flyway(String schema, String target) {
        return Flyway.configure()
                .dataSource(s.db().getDataSource())
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }
}
