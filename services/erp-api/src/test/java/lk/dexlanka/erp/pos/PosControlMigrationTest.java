package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/**
 * V99 upgrade: a private schema is migrated with a fixture migration (V98_9) holding pre-V99 POS rows (a register, an
 * open session, a line void logged without a quantity, a cart void, a granted approval and sign-in events), then V99
 * runs. Existing registers require no-sale approval and have no void threshold; existing rows still satisfy the
 * widened checks.
 */
class PosControlMigrationTest extends IntegrationTestBase {
    private static final String LEGACY = """
            INSERT INTO tenants(id,name) VALUES('t1','Legacy shop');
            INSERT INTO users(id,tenant_id,email,name,password_hash,role) VALUES
                ('u1','t1','owner-%1$s@example.test','Owner','x','ADMIN'),
                ('u2','t1','till-%1$s@example.test','Till','x','CASHIER');
            INSERT INTO factories(id,tenant_id,name,location) VALUES('f1','t1','Shop','Here');
            INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES('w1','t1','f1','Shop floor','FINISHED');
            INSERT INTO pos_registers(id,tenant_id,code,name,warehouse_id,receipt_prefix,created_by,updated_by)
                VALUES('r1','t1','FRONT','Front','w1','FC','u1','u1');
            INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,business_date,opening_float)
                VALUES('s1','t1','FRONT-S00001','r1','u2',current_date,0);
            INSERT INTO pos_void_events(id,tenant_id,register_id,session_id,kind,description,amount,reason,created_by)
                VALUES('v1','t1','r1','s1','LINE','Bottle',30,'Scanned twice','u2'),
                      ('v2','t1','r1','s1','CART','Current sale',120,'Walked out','u2');
            INSERT INTO pos_overrides(id,tenant_id,register_id,session_id,action,subject,amount,requested_by,approved_by,expires_at)
                VALUES('o1','t1','r1','s1','NO_SALE','NO_SALE',0,'u2','u1',now()+interval '15 minutes');
            INSERT INTO security_events(id,tenant_id,user_id,kind,account,event)
                VALUES('e1','t1','u1','USER','owner-%1$s@example.test','SIGN_IN_FAILED'),
                      ('e2',NULL,NULL,'UNKNOWN','activation-link','ACTIVATION_BLOCKED');
            """;

    @Test
    void existingRegistersRequireNoSaleApprovalAndKeepTheirHistory() throws Exception {
        String schema = "pos_v99_" + id().replace("-", "");
        var folder = Files.createTempDirectory("dexlanka-v99-migration-");
        try {
            Files.writeString(folder.resolve("V98_9__legacy_pos.sql"), LEGACY.formatted(schema));
            Flyway.configure()
                    .dataSource(s.db().getDataSource())
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration", "filesystem:" + folder)
                    .target("99")
                    .load()
                    .migrate();
            String q = schema + ".";

            assertThat(row("SELECT void_approval_amount,no_sale_requires_approval FROM " + q
                            + "pos_registers WHERE id='r1'"))
                    .containsEntry("void_approval_amount", null)
                    .containsEntry("no_sale_requires_approval", true);
            assertThat(rows("SELECT id,kind,quantity,override_id FROM " + q + "pos_void_events ORDER BY id"))
                    .extracting(r -> r.get("id") + ":" + r.get("kind") + ":"
                            + dec(r.get("quantity")).signum() + ":" + r.get("override_id"))
                    .containsExactly("v1:LINE:0:null", "v2:CART:0:null");
            assertThat(count("SELECT COUNT(*) FROM " + q + "security_events")).isEqualTo(2);

            // The widened checks accept the V99 values and still refuse the rest.
            update("INSERT INTO " + q
                    + "pos_overrides(id,tenant_id,register_id,action,subject,amount,requested_by,approved_by,expires_at) "
                    + "VALUES('o2','t1','r1','VOID_LINE','VOID',500,'u2','u1',now()+interval '15 minutes')");
            update("INSERT INTO " + q
                    + "pos_void_events(id,tenant_id,register_id,session_id,kind,description,quantity,amount,reason,override_id,created_by) "
                    + "VALUES('v3','t1','r1','s1','QUANTITY','Bottle',2,500,'Fewer bottles','o2','u2')");
            assertThatThrownBy(() -> update("INSERT INTO " + q
                            + "pos_void_events(id,tenant_id,register_id,session_id,kind,description,quantity,amount,reason,created_by) "
                            + "VALUES('v4','t1','r1','s1','QUANTITY','Bottle',0,30,'No units','u2')"))
                    .hasMessageContaining("pos_void_events_quantity_reduction_check");
            assertThatThrownBy(() -> update("UPDATE " + q + "pos_registers SET void_approval_amount=-1 WHERE id='r1'"))
                    .hasMessageContaining("pos_registers_void_approval_amount_check");
            update(
                    "INSERT INTO " + q
                            + "security_events(id,tenant_id,user_id,kind,account,event) VALUES('e3','t1','u1','USER','owner','POS_PIN_LOCKED')");
            assertThatThrownBy(
                            () -> update(
                                    "INSERT INTO " + q
                                            + "security_events(id,tenant_id,user_id,kind,account,event) VALUES('e4','t1','u1','USER','owner','POS_PIN_OTHER')"))
                    .hasMessageContaining("security_events_event_check");
            update(
                    "INSERT INTO " + q
                            + "pos_pin_attempts(id,tenant_id,approver_id,register_id,requested_by) VALUES('p1','t1','u1','r1','u2')");
            assertThat(count("SELECT COUNT(*) FROM " + q + "pos_pin_attempts")).isEqualTo(1);
            assertThatThrownBy(() -> update("INSERT INTO " + q
                            + "pos_pin_attempts(id,tenant_id,approver_id,register_id) VALUES('p2','t1','u1','r1')"))
                    .hasMessageContaining("requested_by");

            // Review fixes: void approvals bound to "<session>:<cart>:<line>", voids carry their cart and line.
            String subject = "s1:" + "c".repeat(64) + ":" + "l".repeat(64);
            update("INSERT INTO " + q
                    + "pos_overrides(id,tenant_id,register_id,session_id,action,subject,amount,requested_by,approved_by,expires_at) "
                    + "VALUES('o3','t1','r1','s1','VOID_LINE','" + subject
                    + "',5,'u2','u1',now()+interval '15 minutes')");
            assertThatThrownBy(() -> update("INSERT INTO " + q
                            + "pos_overrides(id,tenant_id,register_id,action,subject,amount,requested_by,approved_by,expires_at) "
                            + "VALUES('o4','t1','r1','VOID_LINE','" + "x".repeat(201)
                            + "',5,'u2','u1',now()+interval '15 minutes')"))
                    .hasMessageContaining("pos_overrides_subject_check");
            update("INSERT INTO " + q
                    + "pos_void_events(id,tenant_id,register_id,session_id,kind,description,quantity,amount,reason,cart_id,line_key,created_by) "
                    + "VALUES('v5','t1','r1','s1','LINE','Bottle',1,30,'Scanned twice','cart-1','item:L_1*','u2')");
            assertThatThrownBy(() -> update("INSERT INTO " + q
                            + "pos_void_events(id,tenant_id,register_id,session_id,kind,description,quantity,amount,reason,cart_id,line_key,created_by) "
                            + "VALUES('v6','t1','r1','s1','LINE','Bottle',1,30,'Scanned twice','cart 1','L1','u2')"))
                    .hasMessageContaining("pos_void_events_cart_id_check");
            assertThatThrownBy(() -> update("INSERT INTO " + q
                            + "pos_void_events(id,tenant_id,register_id,session_id,kind,description,quantity,amount,reason,cart_id,line_key,created_by) "
                            + "VALUES('v7','t1','r1','s1','LINE','Bottle',1,30,'Scanned twice','cart-1','"
                            + "L".repeat(65)
                            + "','u2')"))
                    .hasMessageContaining("pos_void_events_line_key_check");
        } finally {
            update("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            try (var files = Files.list(folder)) {
                for (var file : files.toList()) Files.delete(file);
            }
            Files.delete(folder);
        }
    }
}
