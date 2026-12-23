package lk.dexlanka.erp.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import lk.dexlanka.erp.IntegrationTestBase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TaxAccountMigrationTest extends IntegrationTestBase {
    @Test
    void upgradePreservesLegacyMappingsAndStopsNewCrossTenantReferences(@TempDir Path folder) throws Exception {
        String schema = "tax_v29_" + id().replace("-", "");
        Files.writeString(folder.resolve("V28_1__legacy_tax_accounts.sql"), """
                INSERT INTO tenants(id,name) VALUES('t1','Legacy'),('t2','Foreign');
                INSERT INTO gl_accounts(id,tenant_id,code,name,type)
                    VALUES('foreign-vat','t2','VAT_OTHER','Foreign VAT','LIABILITY');
                INSERT INTO tax_codes(id,tenant_id,code,name,applies_to,kind,output_account_code)
                    VALUES('vat1','t1','EXEMPT','Exempt','BOTH','EXEMPT','VAT_OTHER');
                INSERT INTO tax_lines(id,tenant_id,source_type,source_id,line_no,tax_code_id,kind,account_code,
                                      base,tax,direction,posting_date,document_date)
                    VALUES('recorded','t1','CUSTOMER_INVOICE','legacy-invoice',1,'vat1','EXEMPT','VAT_OTHER',
                           100,0,'OUTPUT','2026-01-01','2026-01-01');
                """);
        try {
            Flyway.configure()
                    .dataSource(scratchSchema(schema))
                    .schemas(schema)
                    .defaultSchema(schema)
                    .locations("classpath:db/migration", "filesystem:" + folder)
                    .target("29")
                    .load()
                    .migrate();
            String q = schema + ".";
            assertThat(row("SELECT output_account_code,input_account_code FROM " + q + "tax_codes WHERE id='vat1'"))
                    .containsEntry("output_account_code", "VAT_OTHER")
                    .containsEntry("input_account_code", "INPUT_TAX");
            assertThat(row("SELECT account_code FROM " + q + "tax_lines WHERE id='recorded'"))
                    .containsEntry("account_code", "VAT_OTHER");
            assertThat(validated(schema, "tax_codes_input_account_fk")).isTrue();
            assertThat(validated(schema, "tax_codes_output_account_fk")).isFalse();
            assertThatThrownBy(() ->
                            update("UPDATE " + q + "tax_codes SET input_account_code='VAT_OTHER' WHERE id='vat1'"))
                    .hasMessageContaining("tax_codes_input_account_fk");
            assertThatThrownBy(() -> update(
                            "INSERT INTO " + q + "tax_codes(id,tenant_id,code,name,applies_to,kind,output_account_code)"
                                    + " VALUES('vat2','t1','OTHER','Other','BOTH','EXEMPT','VAT_OTHER')"))
                    .hasMessageContaining("tax_codes_output_account_fk");
            update("UPDATE " + q + "tax_codes SET output_account_code='OUTPUT_TAX' WHERE id='vat1'");
            // Only the schema owner may run DDL (MB-1b): the runtime role cannot validate a constraint.
            owner().execute("ALTER TABLE " + q + "tax_codes VALIDATE CONSTRAINT tax_codes_output_account_fk");
            assertThat(validated(schema, "tax_codes_output_account_fk")).isTrue();
            assertThat(row("SELECT account_code FROM " + q + "tax_lines WHERE id='recorded'"))
                    .containsEntry("account_code", "VAT_OTHER");
        } finally {
            dropScratchSchema(schema);
        }
    }

    private boolean validated(String schema, String name) {
        return Boolean.TRUE.equals(row("""
                        SELECT c.convalidated
                        FROM pg_constraint c
                        JOIN pg_namespace n ON n.oid=c.connamespace
                        WHERE n.nspname=? AND c.conname=?
                        """, schema, name).get("convalidated"));
    }
}
