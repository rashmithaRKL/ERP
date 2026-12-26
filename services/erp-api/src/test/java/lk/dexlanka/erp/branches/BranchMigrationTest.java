package lk.dexlanka.erp.branches;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import java.util.TreeSet;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.TenantContext;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;

/**
 * V132 on existing data, the way a live database gets it: a single-shop workspace (one site with a till) with a second
 * site, and a workspace of one plain site, at V129 under forced row-level security. Every site gets exactly one branch:
 * the first site of each workspace the default (code MAIN), the site with a till a SHOP whose stock is the till's
 * warehouse; journals and prices are unchanged (no dimension, no branch price), the transfer-loss account is seeded,
 * every forced table stays forced and the new tables join them, and a site added later gets its branch.
 */
class BranchMigrationTest extends IntegrationTestBase {
    @Test
    void everyExistingSiteBecomesOneBranchAndNothingVisibleChanges() {
        String schema = "branches_v132_" + id().replace("-", "");
        String p = schema + ".";
        try {
            flyway(schema, "129").migrate();
            TenantContext.run("old", () -> run(schema, """
                    INSERT INTO tenants(id,name) VALUES('old','Legacy bakery');
                    INSERT INTO users(id,tenant_id,email,name,password_hash,role)
                      VALUES('admin','old','admin@legacy.test','Admin','x','ADMIN');
                    INSERT INTO factories(id,tenant_id,name,location) VALUES
                      ('f1','old','Nugegoda shop','High Level Road'),('f2','old','Store','Back lane');
                    INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES
                      ('w0','old','f1','Store room','RAW'),('w1','old','f1','Counter','FINISHED'),
                      ('w2','old','f2','Back store','RAW');
                    INSERT INTO pos_registers(id,tenant_id,code,name,warehouse_id,receipt_prefix,created_by,updated_by)
                      VALUES('r1','old','FRONT','Front counter','w1','FC','admin','admin');
                    INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level)
                      VALUES('fg','old','FG-BUN','Bun','FINISHED_GOOD','pcs',40,10);
                    INSERT INTO pos_price_entries(id,tenant_id,kind,item_id,unit,price,effective_from,created_by,updated_by)
                      VALUES('pe','old','ITEM','fg','pcs',60,DATE '2020-01-01','admin','admin');
                    INSERT INTO journal_entries(id,tenant_id,reference,description,actor)
                      VALUES('je','old','OPEN-1','Opening cash','Admin');
                    INSERT INTO journal_lines(id,tenant_id,entry_id,account,debit,credit) VALUES
                      ('jl1','old','je','CASH',100,0),('jl2','old','je','BANK',0,100);
                    """));
            TenantContext.run("two", () -> run(schema, """
                    INSERT INTO tenants(id,name) VALUES('two','Second shop');
                    INSERT INTO factories(id,tenant_id,name,location) VALUES('g','two','Plant','There');
                    """));
            // Before V132 the sites of 'old' and 'two' exist without branches (the table does not exist yet).
            var forcedBefore = forced(schema);

            var current = flyway(schema, "132");
            current.migrate();
            current.validate();

            assertThat(superuser()
                            .queryForList(
                                    "SELECT tenant_id||'/'||site_id||'/'||code||'/'||kind||'/'||is_default||'/'||"
                                            + "COALESCE(stock_warehouse_id,'-')||'/'||name||'/'||company_id FROM " + p
                                            + "branches ORDER BY tenant_id,site_id",
                                    String.class))
                    .containsExactly(
                            "old/f1/MAIN/SHOP/true/w1/Nugegoda shop/old",
                            "old/f2/B02/SITE/false/-/Store/old",
                            "two/g/MAIN/SITE/true/-/Plant/two");
            // A branch has its own id (a site is workspace-level, a branch belongs to a company).
            assertThat(superuser()
                            .queryForObject("SELECT COUNT(*) FROM " + p + "branches WHERE id=site_id", Long.class))
                    .isZero();
            // Journals and the price book are as they were.
            assertThat(superuser()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM " + p + "journal_lines WHERE branch_id IS NOT NULL OR"
                                            + " department_id IS NOT NULL OR cost_centre_id IS NOT NULL",
                                    Long.class))
                    .isZero();
            assertThat(superuser()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM " + p + "pos_price_entries WHERE branch_id IS NULL",
                                    Long.class))
                    .isEqualTo(1);
            assertThat(superuser()
                            .queryForList(
                                    "SELECT tenant_id||'/'||type FROM " + p
                                            + "gl_accounts WHERE code='TRANSFER_LOSS' ORDER BY tenant_id",
                                    String.class))
                    .containsExactly("old/EXPENSE", "two/EXPENSE");

            // Every forced table stays forced; the new tables join them under tenant_isolation.
            var forcedAfter = forced(schema);
            var added = Set.of(
                    "branches",
                    "departments",
                    "cost_centres",
                    "branch_orders",
                    "branch_order_lines",
                    "branch_transfers",
                    "branch_transfer_lines",
                    "branch_transfer_lots",
                    "price_lists",
                    "price_list_lines",
                    "wholesale_customers",
                    "standing_orders",
                    "standing_order_lines",
                    "wholesale_orders");
            assertThat(forcedAfter).containsAll(forcedBefore).containsAll(added);
            assertThat(forcedAfter).hasSize(forcedBefore.size() + added.size());
            assertThat(superuser()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM pg_policies WHERE schemaname=? AND policyname='tenant_isolation'"
                                            + " AND tablename = ANY(?)",
                                    Long.class,
                                    schema,
                                    added.toArray(String[]::new)))
                    .isEqualTo(added.size());

            // A site added later gets its branch (in the workspace's context, as the API adds it).
            TenantContext.run("old", () -> run(schema, """
                    INSERT INTO factories(id,tenant_id,name,location) VALUES('f3','old','Maharagama','Main road');
                    """));
            assertThat(superuser()
                            .queryForMap("SELECT code,kind,is_default,name FROM " + p + "branches WHERE site_id='f3'"))
                    .containsEntry("code", "B03")
                    .containsEntry("kind", "SITE")
                    .containsEntry("is_default", false)
                    .containsEntry("name", "Maharagama");
            // A new workspace's first site is its default branch.
            TenantContext.run("new", () -> run(schema, """
                    INSERT INTO tenants(id,name) VALUES('new','New shop');
                    INSERT INTO factories(id,tenant_id,name,location) VALUES('n','new','Shop','Road');
                    """));
            assertThat(superuser().queryForMap("SELECT code,is_default FROM " + p + "branches WHERE tenant_id='new'"))
                    .containsEntry("code", "MAIN")
                    .containsEntry("is_default", true);
            // Its transfer-loss account sits under the chart's EXPENSES header (the trigger runs after the chart's).
            assertThat(superuser()
                            .queryForObject(
                                    "SELECT p.code FROM " + p + "gl_accounts g JOIN " + p
                                            + "gl_accounts p ON p.tenant_id=g.tenant_id AND p.id=g.parent_id"
                                            + " WHERE g.tenant_id='new' AND g.code='TRANSFER_LOSS'",
                                    String.class))
                    .isEqualTo("EXPENSES");
            assertThat(superuser()
                            .queryForList(
                                    "SELECT g.tenant_id FROM " + p + "gl_accounts g WHERE g.code='TRANSFER_LOSS'"
                                            + " AND g.parent_id IS NULL",
                                    String.class))
                    .isEmpty();
        } finally {
            dropScratchSchema(schema);
        }
    }

    private Set<String> forced(String schema) {
        return new TreeSet<>(superuser()
                .queryForList(
                        "SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace"
                                + " WHERE n.nspname=? AND c.relforcerowsecurity",
                        String.class,
                        schema));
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
