package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.industry.IndustryDemoSeed;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.procurement.ProcurementService;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.sales.SalesService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The V53 industry package demo seed on top of the base demo: one application of part of the plastics package 1.0.0
 * as the demo administrator, with BOM drafts waiting for review and nothing of the base demo changed; idempotent on a
 * second run. The demo tenant is removed afterwards.
 */
class IndustryDemoSeedTest extends IntegrationTestBase {
    @Autowired
    ManufacturingService mo;

    @Autowired
    ProcurementService procurement;

    @Autowired
    QualityService quality;

    @Autowired
    SalesService sales;

    @Autowired
    IndustryDemoSeed industry;

    @Autowired
    PlatformTransactionManager transactions;

    @AfterEach
    void removeDemoTenant() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            update("SET LOCAL session_replication_role = replica");
            for (var table : rows(
                    "SELECT c.table_name FROM information_schema.columns c JOIN information_schema.tables t ON t.table_schema=c.table_schema AND t.table_name=c.table_name WHERE c.table_schema=current_schema() AND c.column_name='tenant_id' AND t.table_type='BASE TABLE'")) {
                update("DELETE FROM " + table.get("table_name") + " WHERE tenant_id=?", DemoPersonas.TENANT);
            }
            update("DELETE FROM tenants WHERE id=?", DemoPersonas.TENANT);
        });
    }

    @Test
    void appliesPartOfThePlasticsPackageOnce() {
        String demo = DemoPersonas.TENANT;
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        long items = count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku NOT LIKE 'PKG-%'", demo);
        long machines = count("SELECT COUNT(*) FROM machines WHERE tenant_id=?", demo);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> industry.seed());

        assertThat(count("SELECT COUNT(*) FROM industry_package_applications WHERE tenant_id=?", demo))
                .isEqualTo(1);
        assertThat(row(
                        "SELECT package_code,package_version,applied_by FROM industry_package_applications WHERE tenant_id=?",
                        demo))
                .containsEntry("package_code", "plastics-packaging")
                .containsEntry("package_version", "1.0.0")
                .containsEntry("applied_by", DemoPersonas.ADMIN.id());
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku LIKE 'PKG-PL-%'", demo))
                .isEqualTo(14);
        assertThat(count(
                        "SELECT COUNT(*) FROM boms b JOIN items i ON i.tenant_id=b.tenant_id AND i.id=b.product_id WHERE b.tenant_id=? AND i.sku LIKE 'PKG-PL-%' AND b.status='DRAFT'",
                        demo))
                .isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM defect_codes WHERE tenant_id=? AND code LIKE 'PKG-PL-%'", demo))
                .isEqualTo(6);
        // Work centers, routings, maintenance plans and accounts stay previewable; the base demo is unchanged.
        assertThat(count("SELECT COUNT(*) FROM machines WHERE tenant_id=?", demo))
                .isEqualTo(machines);
        assertThat(count("SELECT COUNT(*) FROM gl_accounts WHERE tenant_id=? AND code LIKE 'PKG-%'", demo))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM items WHERE tenant_id=? AND sku NOT LIKE 'PKG-%'", demo))
                .isEqualTo(items);

        tx.executeWithoutResult(status -> industry.seed());
        assertThat(count("SELECT COUNT(*) FROM industry_package_applications WHERE tenant_id=?", demo))
                .isEqualTo(1);
    }
}
