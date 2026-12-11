package lk.dexlanka.erp.traceability;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/**
 * V70 backfills: every lot of an already contained recall is put on hold (open, closed and cancelled recalls get none),
 * and a BOM draft gets its author where the audit trail names exactly one user. A private schema is migrated with a
 * fixture migration (V69_9) holding the pre-V70 rows, then V70 runs.
 */
class RecallHoldMigrationTest extends IntegrationTestBase {
    private static final String LEGACY = """
            INSERT INTO tenants(id,name) VALUES('t1','Legacy');
            INSERT INTO users(id,tenant_id,email,name,password_hash,role) VALUES
                ('u1','t1','pat-%1$s@example.test','Pat Planner','x','PLANNER'),
                ('u2','t1','quinn-%1$s@example.test','Quinn Quality','x','QUALITY'),
                ('u3','t1','sam1-%1$s@example.test','Sam Twin','x','PLANNER'),
                ('u4','t1','sam2-%1$s@example.test','Sam Twin','x','PLANNER');
            INSERT INTO factories(id,tenant_id,name,location) VALUES('f1','t1','Plant','Here');
            INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES('w1','t1','f1','Raw','RAW');
            INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost) VALUES
                ('rm','t1','RM','Resin','RAW_MATERIAL','kg',10),('fg','t1','FG','Bottle','FINISHED_GOOD','pcs',5);
            INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost) VALUES
                ('l1','t1','RM-L1','rm','w1','RELEASED','OPENING','X',10),
                ('l2','t1','RM-L2','rm','w1','QUARANTINE','OPENING','X',10);
            INSERT INTO recalls(id,tenant_id,number,title,reason,severity,scope,basis,defect_code,trace_depth,created_by)
            VALUES ('rc1','t1','RCL-1','Contained','Metal','CRITICAL','FORWARD','LOTS','CONT',20,'u2'),
                   ('rc2','t1','RCL-2','Open','Metal','MAJOR','FORWARD','LOTS','CONT',20,'u2'),
                   ('rc3','t1','RCL-3','Closed','Metal','MINOR','FORWARD','LOTS','CONT',20,'u2');
            INSERT INTO recall_lots(id,tenant_id,recall_id,lot_id,item_id,warehouse_id,relation,depth,quantity,uom,lot_status,containment)
            VALUES ('x1','t1','rc1','l1','rm','w1','SUSPECT',0,5,'kg','RELEASED','AWAITING_INSPECTION'),
                   ('x2','t1','rc1','l2','rm','w1','SUSPECT',0,7,'kg','QUARANTINE','ALREADY_HELD'),
                   ('x3','t1','rc2','l1','rm','w1','SUSPECT',0,5,'kg','RELEASED',NULL),
                   ('x4','t1','rc3','l1','rm','w1','SUSPECT',0,5,'kg','RELEASED','AWAITING_INSPECTION');
            UPDATE recalls SET status='CONTAINED',contained_by='u2',contained_at=now() WHERE id IN ('rc1','rc3');
            UPDATE recalls SET status='CLOSED',closed_by='u2',closed_at=now() WHERE id='rc3';
            INSERT INTO boms(id,tenant_id,product_id,revision,status,output_qty) VALUES
                ('b1','t1','fg','R1','DRAFT',1),('b2','t1','fg','R2','DRAFT',1),('b3','t1','fg','R3','DRAFT',1),
                ('b4','t1','fg','R4','DRAFT',1);
            INSERT INTO boms(id,tenant_id,product_id,revision,status,output_qty,created_at)
                VALUES('b5','t1','fg','R5','DRAFT',1,now()-interval '1 hour');
            UPDATE boms SET status='APPROVED' WHERE id='b4';
            INSERT INTO audit_events(id,tenant_id,actor,action,reference,detail) VALUES
                ('a1','t1','Pat Planner','BOM_DRAFT_CREATED','R1','x'),
                ('a2','t1','Sam Twin','BOM_COPIED','R2','x'),
                ('a4','t1','Pat Planner','BOM_DRAFT_CREATED','R4','x'),
                ('a5','t1','Pat Planner','BOM_DRAFT_CREATED','R5','x');
            """;

    @Test
    void containedRecallsHoldTheirLotsAndDraftsGetAKnownAuthor() throws Exception {
        String schema = "recall_v70_" + id().replace("-", "");
        var folder = Files.createTempDirectory("dexlanka-v70-migration-");
        try {
            Files.writeString(folder.resolve("V69_9__legacy_recalls_and_boms.sql"), LEGACY.formatted(schema));
            Flyway.configure()
                    .dataSource(s.db().getDataSource())
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration", "filesystem:" + folder)
                    .target("70")
                    .load()
                    .migrate();
            String q = schema + ".";

            assertThat(rows("SELECT recall_id,lot_id,status FROM " + q + "recall_holds ORDER BY recall_id,lot_id"))
                    .extracting(r -> r.get("recall_id") + "/" + r.get("lot_id") + "/" + r.get("status"))
                    .containsExactly("rc1/l1/HELD", "rc1/l2/HELD");
            // The backfilled holds are standing: rc1 is contained and none was released (active_recall_hold() resolves
            // its tables through the session search path, so it is exercised by RecallHoldTest, not here).
            assertThat(count("SELECT COUNT(*) FROM " + q
                            + "recall_holds WHERE released_at IS NULL AND released_by IS NULL"))
                    .isEqualTo(2);

            assertThat(rows("SELECT id,created_by,approved_by FROM " + q + "boms ORDER BY id"))
                    .extracting(r -> r.get("id") + ":" + r.get("created_by") + ":" + r.get("approved_by"))
                    .containsExactly("b1:u1:null", "b2:null:null", "b3:null:null", "b4:null:null", "b5:null:null");
        } finally {
            update("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            try (var files = Files.list(folder)) {
                for (var file : files.toList()) Files.delete(file);
            }
            Files.delete(folder);
        }
    }
}
