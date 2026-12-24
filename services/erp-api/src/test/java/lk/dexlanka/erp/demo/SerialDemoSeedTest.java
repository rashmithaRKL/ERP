package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.InWorkspace;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.pos.PosDemoSeed;
import lk.dexlanka.erp.procurement.ProcurementService;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.sales.SalesService;
import lk.dexlanka.erp.serials.SerialDemoSeed;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxDemoSeed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The V112 serial demo seed on top of the base, tax and till seeds: the IMEI-tracked phone with a 12-month seller
 * warranty, five registered units, one sold at the demo till with its warranty; the seed completes without an error
 * (its runner logs a warning only then) and a second run adds nothing. The demo tenant is removed afterwards.
 */
@InWorkspace(DemoPersonas.TENANT)
class SerialDemoSeedTest extends IntegrationTestBase {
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
    PlatformTransactionManager transactions;

    @AfterEach
    void removeDemoTenant() {
        removeTenant(T);
    }

    @Test
    void thePhoneIsSeededOnceWithRegisteredImeisAndOneSoldUnderWarranty() throws Exception {
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        new TransactionTemplate(transactions).executeWithoutResult(status -> pos.seed());

        // run() logs a warning only when seed() fails; seed() runs here in its own transaction so a failure surfaces.
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> seed.seed());
        tx.executeWithoutResult(status -> seed.seed());

        var phone = row(
                "SELECT id,serial_tracked,serial_format,warranty_months,warranty_type FROM items WHERE tenant_id=? AND sku='TG-PHONE-X1'",
                T);
        assertThat(phone)
                .containsEntry("serial_tracked", true)
                .containsEntry("serial_format", "IMEI")
                .containsEntry("warranty_months", 12)
                .containsEntry("warranty_type", "SELLER");
        assertThat(rows(
                        "SELECT status,COUNT(*) AS n FROM serial_units WHERE tenant_id=? AND item_id=? GROUP BY status ORDER BY status",
                        T,
                        phone.get("id")))
                .extracting(r -> r.get("status") + "=" + r.get("n"))
                .containsExactly("IN_STOCK=4", "SOLD=1");
        assertThat(count(
                        "SELECT COUNT(*) FROM warranty_registrations WHERE tenant_id=? AND item_id=? AND status='ACTIVE'",
                        T,
                        phone.get("id")))
                .isEqualTo(1);
        assertThat(decimal(
                        "SELECT COALESCE(SUM(b.quantity),0) FROM stock_balances b JOIN lots l ON l.tenant_id=b.tenant_id AND l.id=b.lot_id WHERE b.tenant_id=? AND l.item_id=?",
                        T,
                        phone.get("id")))
                .isEqualByComparingTo("4");
        assertThat(count(
                        "SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=? AND request_key LIKE 'demo-v112-%'",
                        T))
                .isEqualTo(5);
    }

    @Autowired
    SerialDemoSeed seed;
}
