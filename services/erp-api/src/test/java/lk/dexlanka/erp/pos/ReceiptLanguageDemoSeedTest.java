package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The Choice Of Collection demo prints English receipts: a fresh demo is left untouched, a demo database where the first
 * V135 seed set Sinhala receipts is set back to English through the register edit (audited, receipt texts unchanged),
 * and a language the owner chooses afterwards is kept.
 */
class ReceiptLanguageDemoSeedTest extends IntegrationTestBase {
    @Autowired
    CakeRBakersDemoSeed cakeRBakers;

    @Autowired
    ReceiptLanguageDemoSeed seed;

    @Autowired
    WorkspaceLookup workspaces;

    @Test
    void theSampleShopPrintsEnglishReceipts() {
        OperatorFixture.operator(db(), "unused");
        forget();
        try {
            assertThat(seed.seed()).as("no workspace yet").isZero();
            cakeRBakers.seed();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
            assertThat(seed.seed()).as("a fresh demo is already English").isZero();
            assertThat(language(tenant, "FRONT")).isEqualTo("EN");
            assertThat(language(tenant, "CAKE")).isEqualTo("EN");

            // A demo database from the first V135 seed.
            update("UPDATE pos_registers SET receipt_language='EN_SI' WHERE tenant_id=? AND code='FRONT'", tenant);
            update("UPDATE pos_registers SET receipt_language='SI' WHERE tenant_id=? AND code='CAKE'", tenant);
            var before =
                    row("SELECT header_text,footer_text FROM pos_registers WHERE tenant_id=? AND code='FRONT'", tenant);

            assertThat(seed.seed()).isEqualTo(2);
            assertThat(language(tenant, "FRONT")).isEqualTo("EN");
            assertThat(language(tenant, "CAKE")).isEqualTo("EN");
            assertThat(row(
                            "SELECT header_text,footer_text FROM pos_registers WHERE tenant_id=? AND code='FRONT'",
                            tenant))
                    .isEqualTo(before);
            assertThat(count(
                            "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_REGISTER_UPDATED'",
                            tenant))
                    .isGreaterThanOrEqualTo(2);

            // The owner later chooses Sinhala at the cake counter: a rerun keeps it.
            update("UPDATE pos_registers SET receipt_language='SI' WHERE tenant_id=? AND code='CAKE'", tenant);
            long keys = count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant);
            assertThat(seed.seed()).isZero();
            assertThat(language(tenant, "CAKE")).isEqualTo("SI");
            assertThat(count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant))
                    .isEqualTo(keys);
        } finally {
            forget();
        }
    }

    @Test
    void anOrdinaryWorkspaceIsNeverSeeded() {
        forget();
        var t = createTenant();
        assertThat(seed.seed()).isZero();
        assertThat(count("SELECT COUNT(*) FROM pos_registers WHERE tenant_id=? AND receipt_language<>'EN'", t.id()))
                .isZero();
    }

    private String language(String tenant, String code) {
        return str(
                row("SELECT receipt_language FROM pos_registers WHERE tenant_id=? AND code=?", tenant, code),
                "receipt_language");
    }

    private void forget() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant != null) removeTenant(tenant);
        update("DELETE FROM platform_idempotency_keys WHERE request_key LIKE 'demo-cakerbakers-%'");
    }
}
