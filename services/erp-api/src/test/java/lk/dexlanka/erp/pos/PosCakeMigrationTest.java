package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;

/**
 * V115 on a database at V114 holding V89 bookings: every booking gets its lines from the saved cart, settled by its
 * status, and a collected booking gets its sale as the one final collection with the advance its checkout applied.
 */
class PosCakeMigrationTest extends IntegrationTestBase {
    @Test
    void upgradeBuildsLinesAndCollectionsFromTheSavedBookings() {
        String schema = "pickups_v115_" + id().replace("-", "");
        String p = schema + ".";
        try {
            flyway(schema, "114").migrate();
            run(schema, """
                    INSERT INTO tenants(id,name) VALUES('old','Legacy bakery');
                    INSERT INTO users(id,tenant_id,email,name,password_hash,role)
                      VALUES('u','old','u@legacy.test','Cashier','x','ADMIN');
                    INSERT INTO factories(id,tenant_id,name,location) VALUES('f','old','Bakery','Here');
                    INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES('w','old','f','Shop','FINISHED');
                    INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES
                      ('cap','old','FG-C','Cap','FINISHED_GOOD','pcs',2,0),
                      ('bot','old','FG-B','Bottle','FINISHED_GOOD','pcs',12,0);
                    INSERT INTO partners(id,tenant_id,name,type) VALUES('c','old','Customer','CUSTOMER');
                    INSERT INTO pos_registers(id,tenant_id,code,name,warehouse_id,receipt_prefix,created_by,updated_by)
                      VALUES('r','old','FC','Front counter','w','FC','u','u');
                    INSERT INTO pos_sessions(id,tenant_id,number,register_id,cashier_id,business_date,opening_float)
                      VALUES('s','old','S-1','r','u',CURRENT_DATE,0);
                    INSERT INTO journal_entries(id,tenant_id,reference,description,actor)
                      VALUES('je','old','FC-000001','Sale','u'),('ja','old','PKU-2','Advance','u');
                    INSERT INTO pos_sales(id,tenant_id,register_id,session_id,receipt_no,number,business_date,customer_id,
                        customer_name,prices_include_tax,line_count,subtotal,discount_total,net_amount,tax_amount,
                        total_amount,tendered_amount,change_amount,cost_amount,entry_id,cashier_id)
                      VALUES('sale','old','r','s',1,'FC-000001',CURRENT_DATE,'c','Customer',true,1,25,0,25,0,25,25,0,0,
                        'je','u');
                    INSERT INTO customer_receipts(id,tenant_id,number,customer_id,receipt_date,amount,method,
                        settlement_account,reference,notes,entry_id,created_by)
                      VALUES('rc','old','RCT-1','c',CURRENT_DATE,40,'CASH','POS_CASH','PKU-2','Advance','ja','u');
                    INSERT INTO pos_pickup_orders(id,tenant_id,number,register_id,warehouse_id,customer_id,kind,status,
                        pickup_at,instructions,cart,quoted_total,advance_amount,advance_receipt_id,sale_id,created_by,
                        closed_by,closed_at,cancellation_reason) VALUES
                      ('open','old','PKU-1','r','w','c','RESERVATION','OPEN',now()::timestamp + interval '1 day','',
                       '{"customerId":"c","lines":[{"itemId":"cap","quantity":4},{"itemId":"bot","unit":"pcs","quantity":1.5}]}',
                       50,0,NULL,NULL,'u',NULL,NULL,NULL),
                      ('done','old','PKU-2','r','w','c','RESERVATION','COLLECTED',now()::timestamp,'',
                       '{"customerId":"c","lines":[{"itemId":"cap","quantity":5}]}',
                       40,40,'rc','sale','u','u',now(),NULL),
                      ('gone','old','PKU-3','r','w','c','CAKE','CANCELLED',now()::timestamp,'Two tiers',
                       '{"customerId":"c","lines":[{"itemId":"bot","quantity":1},{"chargeCode":"DELIVERY","quantity":1,"unitPrice":500}]}',
                       530,0,NULL,NULL,'u','u',now(),'Changed plans');
                    """);

            var current = flyway(schema, "115");
            current.migrate();
            current.validate();

            assertThat(rows("SELECT pickup_id,line_no,kind,item_id,charge_code,unit,booked_quantity,collected_quantity,"
                            + "released_quantity,booked_amount FROM " + p
                            + "pos_pickup_lines ORDER BY pickup_id,line_no"))
                    .extracting(r -> r.get("pickup_id") + ":" + r.get("line_no") + " " + r.get("kind") + " "
                            + (r.get("item_id") == null ? r.get("charge_code") : r.get("item_id")) + " "
                            + r.get("unit") + " " + plain(r.get("booked_quantity")) + "/"
                            + plain(r.get("collected_quantity")) + "/" + plain(r.get("released_quantity")) + " "
                            + (r.get("booked_amount") == null ? "-" : plain(r.get("booked_amount"))))
                    .containsExactly(
                            "done:1 ITEM cap null 5/5/0 40",
                            "gone:1 ITEM bot null 1/0/1 -",
                            "gone:2 CHARGE DELIVERY null 1/0/1 -",
                            "open:1 ITEM cap null 4/0/0 -",
                            "open:2 ITEM bot pcs 1.5/0/0 -");
            assertThat(rows("SELECT pickup_id,sale_id,seq,final,lines::text AS lines,booked_value,advance_applied,"
                            + "created_by FROM " + p + "pos_pickup_collections"))
                    .singleElement()
                    .satisfies(c -> {
                        assertThat(c)
                                .containsEntry("pickup_id", "done")
                                .containsEntry("sale_id", "sale")
                                .containsEntry("seq", 1)
                                .containsEntry("final", true)
                                .containsEntry("created_by", "u");
                        assertThat(plain(c.get("booked_value"))).isEqualTo("40");
                        assertThat(plain(c.get("advance_applied"))).isEqualTo("25");
                        assertThat(str(c, "lines")).isEqualTo("[{\"line_id\": 1, \"quantity\": 5}]");
                    });
            assertThat(count("SELECT COUNT(*) FROM " + p + "pos_pickup_orders WHERE version<>0"))
                    .isZero();
            assertThat(refusal(schema, "UPDATE pos_pickup_collections SET final=false"))
                    .isNotNull();
            assertThat(refusal(schema, "DELETE FROM pos_pickup_collections")).isNotNull();
            assertThat(refusal(
                            schema,
                            "UPDATE pos_pickup_lines SET collected_quantity=3 WHERE pickup_id='open' AND line_no=2"))
                    .contains("pos_pickup_lines");
        } finally {
            dropScratchSchema(schema);
        }
    }

    private static String plain(Object value) {
        return new java.math.BigDecimal(String.valueOf(value))
                .stripTrailingZeros()
                .toPlainString();
    }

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

    private Flyway flyway(String schema, String target) {
        return Flyway.configure()
                .dataSource(scratchSchema(schema))
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }
}
