package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.InWorkspace;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.catalog.RetailDemoSeed;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.pos.PosDemoSeed;
import lk.dexlanka.erp.procurement.ProcurementService;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.sales.SalesService;
import lk.dexlanka.erp.sourcing.LifecycleService;
import lk.dexlanka.erp.sourcing.ReorderPlanner;
import lk.dexlanka.erp.sourcing.SourcingDemoSeed;
import lk.dexlanka.erp.sourcing.StockLevelService;
import lk.dexlanka.erp.sourcing.SubstitutionService;
import lk.dexlanka.erp.sourcing.SupplierLinkService;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxDemoSeed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The V111 demo seed on top of the base, tax, till and retail seeds: supplier links (one preferred per item, written
 * through to the item), the retail items' primary suppliers as links, raw-store stock levels, cap compatibility and two
 * lifecycle changes, recorded without a warning; a second run adds nothing. The demo tenant is removed afterwards.
 */
@ExtendWith(OutputCaptureExtension.class)
@InWorkspace(DemoPersonas.TENANT)
class SourcingDemoSeedTest extends IntegrationTestBase {
    private static final String T = DemoPersonas.TENANT;

    @Autowired
    ManufacturingService mo;

    @Autowired
    ProcurementService procurement;

    @Autowired
    QualityService quality;

    @Autowired
    SalesService sales;

    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    PosDemoSeed pos;

    @Autowired
    RetailDemoSeed retail;

    @Autowired
    SupplierLinkService suppliers;

    @Autowired
    StockLevelService levels;

    @Autowired
    SubstitutionService substitutions;

    @Autowired
    LifecycleService lifecycle;

    @Autowired
    ReorderPlanner planner;

    @Autowired
    PlatformTransactionManager transactions;

    @AfterEach
    void removeDemoTenant() {
        removeTenant(T);
    }

    @Test
    void suppliersLevelsCompatibilityAndLifecycleAreSeededOnceWithoutWarnings(CapturedOutput output) {
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> pos.seed());
        tx.executeWithoutResult(status -> retail.seed());
        var seed = new SourcingDemoSeed(s, suppliers, levels, substitutions, lifecycle, transactions, true);
        seed.run(null);

        assertThat(output.getAll()).doesNotContain("demo data (V111) was not added");
        assertThat(count("SELECT COUNT(*) FROM item_suppliers WHERE tenant_id=? AND item_id='hdpe'", T))
                .isEqualTo(2);
        assertThat(str(row("SELECT primary_supplier_id FROM items WHERE id='hdpe'"), "primary_supplier_id"))
                .isEqualTo("resinco");
        assertThat(count("""
                        SELECT COUNT(*) FROM (SELECT item_id FROM item_suppliers WHERE tenant_id=?
                        GROUP BY item_id HAVING COUNT(*) FILTER (WHERE preferred)<>1) x""", T)).isZero();
        // Every retail item that names a primary supplier has it as its preferred link.
        assertThat(count("""
                        SELECT COUNT(*) FROM items i WHERE i.tenant_id=? AND i.primary_supplier_id IS NOT NULL
                          AND NOT EXISTS (SELECT 1 FROM item_suppliers x WHERE x.tenant_id=i.tenant_id
                                          AND x.item_id=i.id AND x.supplier_id=i.primary_supplier_id AND x.preferred)""", T)).isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM item_suppliers WHERE tenant_id=? AND item_id IN (SELECT id FROM items"
                                + " WHERE tenant_id=? AND sku LIKE 'TG-%')",
                        T, T))
                .isPositive();
        assertThat(count("SELECT COUNT(*) FROM item_stock_levels WHERE tenant_id=? AND warehouse_id='demo-raw'", T))
                .isEqualTo(5);
        assertThat(count(
                        "SELECT COUNT(*) FROM item_compatibility WHERE tenant_id=? AND (item_id='cap' OR compatible_item_id='cap')",
                        T))
                .isEqualTo(2);
        assertThat(row("SELECT lifecycle_status,lifecycle_replacement_id FROM items WHERE id='food'"))
                .containsEntry("lifecycle_status", "PHASE_OUT")
                .containsEntry("lifecycle_replacement_id", "container");
        assertThat(str(
                        row("SELECT lifecycle_status FROM items WHERE tenant_id=? AND sku='TG-MOULD-12'", T),
                        "lifecycle_status"))
                .isEqualTo("DISCONTINUED");
        var plan = planner.plan(T, null, null, false);
        assertThat(plan).containsKeys("groups", "lineCount", "skipped");

        long links = count("SELECT COUNT(*) FROM item_suppliers WHERE tenant_id=?", T);
        long events = count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=?", T);
        seed.run(null);
        tx.executeWithoutResult(status -> seed.seed());
        assertThat(count("SELECT COUNT(*) FROM item_suppliers WHERE tenant_id=?", T))
                .isEqualTo(links);
        assertThat(count("SELECT COUNT(*) FROM audit_events WHERE tenant_id=?", T))
                .isEqualTo(events);
        assertThat(output.getAll()).doesNotContain("demo data (V111) was not added");
    }
}
