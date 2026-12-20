package lk.dexlanka.erp.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;

/**
 * V104 on a database at V101: every item keeps its type, the retail fields get their defaults (finished goods are not
 * purchasable), one audit event per workspace records the backfill, and the new guards hold on the upgraded schema.
 */
class RetailItemTypesMigrationTest extends IntegrationTestBase {
    @Test
    void upgradeKeepsEveryTypeAuditsTheBackfillAndGuardsTheNewRules() {
        String schema = "items_v104_" + id().replace("-", "");
        String p = schema + ".";
        try {
            flyway(schema, "101").migrate();
            run(schema, """
                    INSERT INTO tenants(id,name) VALUES('old','Legacy bakery'),('two','Second shop');
                    INSERT INTO users(id,tenant_id,email,name,password_hash,role)
                      VALUES('admin','old','admin@legacy.test','Admin','x','ADMIN');
                    INSERT INTO factories(id,tenant_id,name,location) VALUES('f','old','Bakery','Here');
                    INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES('w','old','f','Stock','RAW');
                    INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES
                      ('rm','old','RM-FLOUR','Flour','RAW_MATERIAL','kg',200,25),
                      ('sf','old','SF-DOUGH','Dough','SEMI_FINISHED','kg',150,0),
                      ('fg','old','FG-BUN','Bun','FINISHED_GOOD','pcs',40,10),
                      ('pk','old','PK-BOX','Cake box','PACKAGING','pcs',30,0),
                      ('sp','old','SP-BELT','Mixer belt','SPARE_PART','pcs',900,1),
                      ('fg2','two','FG-ROLL','Roll','FINISHED_GOOD','pcs',35,0);
                    INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost)
                      VALUES('lot','old','LOT-1','rm','w','RELEASED','OPENING','TEST',200);
                    """);

            var current = flyway(schema, "104");
            current.migrate();
            current.validate();

            assertThat(rows("SELECT sku,type FROM " + p + "items ORDER BY sku"))
                    .extracting(r -> r.get("sku") + "=" + r.get("type"))
                    .containsExactly(
                            "FG-BUN=FINISHED_GOOD",
                            "FG-ROLL=FINISHED_GOOD",
                            "PK-BOX=PACKAGING",
                            "RM-FLOUR=RAW_MATERIAL",
                            "SF-DOUGH=SEMI_FINISHED",
                            "SP-BELT=SPARE_PART");
            assertThat(count("SELECT COUNT(*) FROM " + p + "items WHERE storage_condition<>'AMBIENT' OR NOT sold_at_pos"
                            + " OR brand IS NOT NULL OR primary_supplier_id IS NOT NULL OR reorder_point IS NOT NULL"))
                    .isZero();
            assertThat(rows("SELECT sku FROM " + p + "items WHERE NOT purchasable ORDER BY sku"))
                    .extracting(r -> r.get("sku"))
                    .containsExactly("FG-BUN", "FG-ROLL");
            assertThat(decimal("SELECT reorder_level FROM " + p + "items WHERE id='rm'"))
                    .isEqualByComparingTo("25");
            assertThat(rows("SELECT tenant_id,actor,reference,detail,entity_type FROM " + p
                            + "audit_events WHERE action='ITEM_TYPES_BACKFILLED' ORDER BY tenant_id"))
                    .satisfiesExactly(
                            old -> assertThat(old)
                                    .containsEntry("tenant_id", "old")
                                    .containsEntry("actor", "System")
                                    .containsEntry("reference", "V104")
                                    .containsEntry("entity_type", "ITEM")
                                    .extractingByKey("detail")
                                    .asString()
                                    .contains("1 finished good")
                                    .contains("1 raw material")
                                    .contains("1 spare part")
                                    .endsWith("except 1 finished goods, which are not purchasable"),
                            two -> assertThat(two).containsEntry("tenant_id", "two"));

            // The guards on the upgraded schema.
            assertThat(refusal(schema, "UPDATE items SET type='CONSUMABLE' WHERE id='rm'"))
                    .contains("SKU RM-FLOUR keeps its type");
            run(schema, "UPDATE items SET type='TRADING_GOOD' WHERE id='pk'");
            run(schema, "UPDATE items SET type='KIT',reorder_level=0 WHERE id='sp'");
            assertThat(str(row("SELECT purchasable,reorder_level FROM " + p + "items WHERE id='sp'"), "purchasable"))
                    .isEqualTo("false");
            run(schema, """
                    INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level)
                      VALUES('sv','old','SV-DEC','Decoration','SERVICE','pcs',0,0)""");
            assertThat(refusal(schema, """
                            INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost)
                              VALUES('lot2','old','LOT-2','sv','w','RELEASED','OPENING','TEST',0)""")).contains("SKU SV-DEC is a service item");
            assertThat(refusal(schema, "UPDATE items SET reorder_level=2 WHERE id='sv'"))
                    .contains("items_unstocked_no_planning");
            assertThat(refusal(schema, "UPDATE items SET purchasable=true WHERE id='fg'"))
                    .contains("items_never_purchased");
            assertThat(refusal(schema, """
                            INSERT INTO item_kit_components(id,tenant_id,kit_item_id,component_item_id,position,quantity,created_by)
                              VALUES('k1','old','sp','sv',1,1,'admin')""")).contains("Kit components are stocked items");
            run(schema, """
                    INSERT INTO item_kit_components(id,tenant_id,kit_item_id,component_item_id,position,quantity,created_by)
                      VALUES('k2','old','sp','pk',1,2,'admin')""");
            assertThat(refusal(schema, "UPDATE items SET type='SERVICE' WHERE id='pk'"))
                    .contains("kit component");
        } finally {
            update("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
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
                .dataSource(s.db().getDataSource())
                .schemas(schema)
                .defaultSchema(schema)
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }
}
