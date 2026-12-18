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
            checksAndTriggers(schema);
        } finally {
            update("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    /** The V101 CHECKs, the replaced session guard and the handover trigger, on the upgraded schema. */
    private void checksAndTriggers(String schema) {
        String insert =
                "INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,business_date,opening_float";
        // CHECKs on the recovery columns.
        assertThat(
                        refusal(
                                schema,
                                insert
                                        + ",status,recovery_reason) VALUES('x1','old','X1','r','cashier',current_date-1,0,'REVIEW',' abc ')"))
                .contains("check");
        assertThat(
                        refusal(
                                schema,
                                insert
                                        + ",recovery_reason) VALUES('x2','old','X2','r','cashier',current_date-1,0,'Left open')"))
                .contains("check");
        assertThat(
                        refusal(
                                schema,
                                insert
                                        + ",status,close_posting_date) VALUES('x3','old','X3','r','cashier',current_date-1,0,'REVIEW',current_date)"))
                .contains("check");
        assertThat(
                        refusal(
                                schema,
                                insert
                                        + ",status,recovery_reason,close_posting_date) VALUES('x4','old','X4','r','cashier',current_date-1,0,'CLOSED','Left open',current_date-1)"))
                .contains("check");
        assertThat(
                        refusal(
                                schema,
                                insert
                                        + ",handover_from_session_id) VALUES('x5','old','X5','r','cashier',current_date,0,'x5')"))
                .isNotNull();
        // The handover trigger: a counted shift of the same register only.
        run(schema, """
                INSERT INTO pos_registers(id,tenant_id,code,name,warehouse_id,receipt_prefix,created_by,updated_by)
                  VALUES('r2','old','TILL2','Till 2','w','T2','cashier','cashier')""");
        assertThat(
                        refusal(
                                schema,
                                insert
                                        + ",handover_from_session_id) VALUES('x6','old','X6','r2','cashier',current_date,0,'closed')"))
                .contains("can only follow a counted shift of the same register");
        assertThat(
                        refusal(
                                schema,
                                insert
                                        + ",status,counted_by,counted_at,expected_cash,counted_cash,variance,cash_destination,handover_from_session_id)"
                                        + " VALUES('x7','old','X7','r','cashier',current_date-2,0,'REVIEW','cashier',now(),0,0,0,'CASH','before')"))
                .contains("can only follow a counted shift of the same register");
        run(
                schema,
                insert + ",status,counted_by,counted_at,expected_cash,counted_cash,variance,cash_destination,"
                        + "recovery_reason,handover_from_session_id) VALUES('rv','old','TILL-S00002','r','cashier',current_date-2,0,"
                        + "'REVIEW','cashier',now(),0,0,0,'CASH','Left open overnight','closed')");
        // The replaced guard: a counted recovery keeps its reason, and no session changes its handover.
        assertThat(refusal(schema, "UPDATE pos_sessions SET recovery_reason='Another reason' WHERE id='rv'"))
                .contains("keeps its recovery details");
        assertThat(refusal(schema, "UPDATE pos_sessions SET status='OPEN',recovery_reason=NULL WHERE id='rv'"))
                .contains("cannot be reopened");
        assertThat(refusal(schema, "UPDATE pos_sessions SET handover_from_session_id='closed' WHERE id='before'"))
                .contains("keeps its register, cashier, business date, opening float and handover");
        assertThat(refusal(schema, "UPDATE pos_sessions SET handover_from_session_id=NULL WHERE id='rv'"))
                .contains("keeps its register, cashier, business date, opening float and handover");
        assertThat(refusal(schema, "UPDATE pos_sessions SET close_note='x' WHERE id='closed'"))
                .contains("is closed; its record is immutable");
    }

    /** The error message of {@code sql} run in {@code schema}, or null when it succeeds. */
    private String refusal(String schema, String sql) {
        try {
            run(schema, sql);
            return null;
        } catch (RuntimeException e) {
            return String.valueOf(e.getMessage());
        }
    }

    private void run(String schema, String sql) {
        s.db().execute((ConnectionCallback<Void>) connection -> {
            String originalSchema = connection.getSchema();
            connection.setSchema(schema);
            try (var statement = connection.createStatement()) {
                statement.execute(sql);
            } finally {
                connection.setSchema(originalSchema);
            }
            return null;
        });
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
