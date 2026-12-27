package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V135 demo: the Choice Of Collection front counter prints in English with Sinhala and its cake counter in Sinhala,
 * set through the register edit (audited, receipt texts unchanged); a rerun changes nothing and a register the owner
 * set back is left alone.
 */
class ReceiptLanguageDemoSeedTest extends IntegrationTestBase {
    @Autowired
    CakeRBakersDemoSeed cakeRBakers;

    @Autowired
    ReceiptLanguageDemoSeed seed;

    @Autowired
    WorkspaceLookup workspaces;

    @Test
    void theSampleShopPrintsBilingualAndSinhalaReceipts() {
        OperatorFixture.operator(db(), "unused");
        forget();
        try {
            assertThat(seed.seed()).as("no workspace yet").isZero();
            cakeRBakers.seed();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
            var before =
                    row("SELECT header_text,footer_text FROM pos_registers WHERE tenant_id=? AND code='FRONT'", tenant);

            assertThat(seed.seed()).isEqualTo(2);
            assertThat(language(tenant, "FRONT")).isEqualTo("EN_SI");
            assertThat(language(tenant, "CAKE")).isEqualTo("SI");
            assertThat(row(
                            "SELECT header_text,footer_text FROM pos_registers WHERE tenant_id=? AND code='FRONT'",
                            tenant))
                    .isEqualTo(before);
            assertThat(count(
                            "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='POS_REGISTER_UPDATED'",
                            tenant))
                    .isGreaterThanOrEqualTo(2);

            // A rerun changes nothing, also after the owner set a register back to English.
            update("UPDATE pos_registers SET receipt_language='EN' WHERE tenant_id=? AND code='CAKE'", tenant);
            long keys = count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant);
            assertThat(seed.seed()).isZero();
            assertThat(language(tenant, "CAKE")).isEqualTo("EN");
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
