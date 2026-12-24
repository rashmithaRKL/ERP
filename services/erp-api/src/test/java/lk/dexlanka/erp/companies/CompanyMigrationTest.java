package lk.dexlanka.erp.companies;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.TenantContext;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * V121 on real data, the way a live database gets it: two existing workspaces with users of every kind, stock, a
 * balanced journal and a closed period at V119, then V120 (MB-1c: every tenant-owned table under forced row-level
 * security), then V121. Each workspace gets one active primary company (id = workspace id, code MAIN), every user a
 * home membership with their own role, every row of a company-owned table belongs to the primary company although its
 * table is forced (V121 lifts FORCE for its own backfill statements only), every forced table stays forced, the two new
 * tables are under the same policy, and the state of every existing trigger is kept.
 */
class CompanyMigrationTest extends IntegrationTestBase {
    @Test
    void existingWorkspacesBecomeSingleCompanyWorkspacesWithNothingElseChanged() {
        String schema = "companies_v121_" + id().replace("-", "");
        String p = schema + ".";
        try {
            flyway(schema, "119").migrate();
            run(schema, """
                    INSERT INTO tenants(id,name) VALUES('old','Legacy bakery'),('two','Second shop');
                    INSERT INTO users(id,tenant_id,email,name,password_hash,role) VALUES
                      ('admin','old','admin@legacy.test','Admin','x','ADMIN'),
                      ('cash','old','cash@legacy.test','Cashier','x','CASHIER'),
                      ('hr','old','hr@legacy.test','People','x','HR'),
                      ('boss','two','boss@second.test','Boss','x','ADMIN');
                    INSERT INTO factories(id,tenant_id,name,location) VALUES('f','old','Bakery','Here');
                    INSERT INTO warehouses(id,tenant_id,factory_id,name,kind) VALUES('w','old','f','Stock','RAW');
                    INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level) VALUES
                      ('rm','old','RM-FLOUR','Flour','RAW_MATERIAL','kg',200,25),
                      ('fg','old','FG-BUN','Bun','FINISHED_GOOD','pcs',40,10);
                    INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost)
                      VALUES('lot','old','LOT-1','rm','w','RELEASED','OPENING','TEST',200);
                    INSERT INTO financial_periods(tenant_id,end_date,closed) VALUES('old',DATE '2020-01-31',true);
                    INSERT INTO journal_entries(id,tenant_id,reference,description,actor)
                      VALUES('je','old','OPEN-1','Opening cash','Admin');
                    INSERT INTO journal_lines(id,tenant_id,entry_id,account,debit,credit) VALUES
                      ('jl1','old','je','CASH',100,0),('jl2','old','je','BANK',0,100);
                    """);
            flyway(schema, "120").migrate();
            // And a trigger an operator turned off.
            new JdbcTemplate(scratchSchema(schema))
                    .execute("ALTER TABLE " + p + "lots DISABLE TRIGGER lot_requires_active_warehouse");
            var before = triggers(schema);
            var forcedBefore = forced(schema);
            assertThat(forcedBefore).contains("users", "lots", "journal_lines", "financial_periods");

            var current = flyway(schema, "121");
            current.migrate();
            current.validate();

            // One primary company per workspace.
            assertThat(rows("SELECT id,tenant_id,code,name,active FROM " + p + "companies ORDER BY id"))
                    .extracting(r -> r.get("id") + "/" + r.get("tenant_id") + "/" + r.get("code") + "/" + r.get("name")
                            + "/" + r.get("active"))
                    .containsExactly("old/old/MAIN/Legacy bakery/true", "two/two/MAIN/Second shop/true");
            // Every user a home membership with their own role.
            assertThat(rows("SELECT u.id,u.default_company_id,m.company_id,m.role FROM " + p + "users u JOIN " + p
                            + "company_memberships m ON m.tenant_id=u.tenant_id AND m.user_id=u.id ORDER BY u.id"))
                    .extracting(r -> r.get("id") + "/" + r.get("default_company_id") + "/" + r.get("company_id") + "/"
                            + r.get("role"))
                    .containsExactly(
                            "admin/old/old/ADMIN", "boss/two/two/ADMIN", "cash/old/old/CASHIER", "hr/old/old/HR");

            // Every row of every company-owned table belongs to its workspace's primary company (read past the
            // policies as the superuser).
            var tables = superuser()
                    .queryForList(
                            "SELECT table_name FROM information_schema.columns WHERE table_schema=? AND column_name='company_id'"
                                    + " AND table_name NOT IN ('company_memberships')",
                            String.class,
                            schema);
            assertThat(tables).hasSizeGreaterThanOrEqualTo(86);
            for (String table : tables)
                assertThat(superuser()
                                .queryForObject(
                                        "SELECT COUNT(*) FROM " + p + table
                                                + " WHERE company_id IS NULL OR company_id<>tenant_id",
                                        Long.class))
                        .as(table)
                        .isZero();
            assertThat(superuser()
                            .queryForList(
                                    "SELECT company_id FROM " + p + "financial_periods WHERE tenant_id='old'",
                                    String.class))
                    .containsExactly("old");
            for (String table : new String[] {"lots", "journal_entries", "journal_lines"})
                assertThat(superuser()
                                .queryForObject(
                                        "SELECT COUNT(*) FROM " + p + table + " WHERE company_id='old'", Long.class))
                        .as(table)
                        .isPositive();

            // Every forced table stays forced, the new ones join them under tenant_isolation, and no existing
            // trigger changed state.
            var forcedAfter = forced(schema);
            assertThat(forcedAfter).containsAll(forcedBefore).contains("companies", "company_memberships");
            assertThat(forcedAfter).hasSize(forcedBefore.size() + 2);
            assertThat(superuser()
                            .queryForList(
                                    "SELECT tablename||'.'||policyname FROM pg_policies WHERE schemaname=?"
                                            + " AND tablename IN ('companies','company_memberships') ORDER BY 1",
                                    String.class,
                                    schema))
                    .containsExactly("companies.tenant_isolation", "company_memberships.tenant_isolation");
            var after = triggers(schema);
            assertThat(after).containsAllEntriesOf(before);
            assertThat(after.get("lots.lot_requires_active_warehouse")).isEqualTo("D");
            assertThat(after.get("lots.a0_company_fill")).isEqualTo("A");
            assertThat(after).doesNotContainKeys("users.mb28a_quiet_update");
            assertThat(superuser()
                            .queryForObject(
                                    "SELECT COUNT(*) FROM pg_proc f JOIN pg_namespace n ON n.oid=f.pronamespace"
                                            + " WHERE n.nspname=? AND f.proname LIKE 'mb28a%'",
                                    Long.class, schema))
                    .isZero();

            // The API's connection: no workspace context, no company; one workspace sees its own company only.
            assertThatThrownBy(() -> run(schema, "SELECT * FROM companies"))
                    .hasStackTraceContaining("No workspace context");
            assertThat(TenantContext.call("two", () -> runtimeIds(schema, "SELECT id FROM companies")))
                    .containsExactly("two");
            assertThat(TenantContext.call("two", () -> runtimeIds(schema, "SELECT user_id FROM company_memberships")))
                    .containsExactly("boss");

            // New workspaces, users and rows after the upgrade follow the same rules, each in its workspace's context
            // (as TenantSetup and the API do).
            TenantContext.run("new", () -> run(schema, """
                    INSERT INTO tenants(id,name) VALUES('new','New shop');
                    INSERT INTO users(id,tenant_id,email,name,password_hash,role)
                      VALUES('clerk','new','clerk@new.test','Clerk','x','SALES');
                    """));
            TenantContext.run("old", () -> run(schema, """
                    INSERT INTO items(id,tenant_id,sku,name,type,uom,standard_cost,reorder_level)
                      VALUES('rm2','old','RM-SUGAR','Sugar','RAW_MATERIAL','kg',100,0);
                    INSERT INTO lots(id,tenant_id,number,item_id,warehouse_id,status,source_type,source_id,unit_cost)
                      VALUES('lot2','old','LOT-2','rm2','w','RELEASED','OPENING','TEST',100);
                    """));
            assertThat(row("SELECT code,name FROM " + p + "companies WHERE id='new' AND tenant_id='new'"))
                    .containsEntry("code", "MAIN")
                    .containsEntry("name", "New shop");
            assertThat(row("SELECT role,company_id FROM " + p + "company_memberships WHERE user_id='clerk'"))
                    .containsEntry("role", "SALES")
                    .containsEntry("company_id", "new");
            assertThat(row("SELECT company_id FROM " + p + "lots WHERE id='lot2'"))
                    .containsEntry("company_id", "old");
        } finally {
            dropScratchSchema(schema);
        }
    }

    /** The tables of the schema under forced row-level security. */
    private java.util.Set<String> forced(String schema) {
        return new java.util.TreeSet<>(superuser()
                .queryForList(
                        "SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace"
                                + " WHERE n.nspname=? AND c.relforcerowsecurity",
                        String.class,
                        schema));
    }

    /** The first column of {@code sql} read on the API's connection (runtime role, row-level security applies). */
    private java.util.List<String> runtimeIds(String schema, String sql) {
        return s.db().execute((ConnectionCallback<java.util.List<String>>) connection -> {
            String originalSchema = connection.getSchema();
            connection.setSchema(schema);
            try (var statement = connection.createStatement();
                    var result = statement.executeQuery(sql)) {
                var out = new java.util.ArrayList<String>();
                while (result.next()) out.add(result.getString(1));
                return out;
            } finally {
                connection.setSchema(originalSchema);
            }
        });
    }

    /** {@code table.trigger} → {@code tgenabled} (O, D, A or R) of every user trigger in the schema. */
    private Map<String, String> triggers(String schema) {
        var out = new LinkedHashMap<String, String>();
        for (var r : superuser().queryForList("""
                        SELECT c.relname||'.'||t.tgname AS name,t.tgenabled::text AS state FROM pg_trigger t
                        JOIN pg_class c ON c.oid=t.tgrelid JOIN pg_namespace n ON n.oid=c.relnamespace
                        WHERE n.nspname=? AND NOT t.tgisinternal""", schema))
            out.put(r.get("name").toString(), r.get("state").toString());
        return out;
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
