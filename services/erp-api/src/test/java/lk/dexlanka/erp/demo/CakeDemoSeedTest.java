package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.InWorkspace;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.catalog.RetailDemoSeed;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.pos.CakeDemoSeed;
import lk.dexlanka.erp.pos.PosDemoSeed;
import lk.dexlanka.erp.procurement.ProcurementService;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.sales.SalesService;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxDemoSeed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The V115 cake order demo seed on top of the base, tax, till and retail seeds: three cakes at different production
 * stages and payment states, a partly collected reservation and a reservation with a deadline, balanced books, and a
 * second run adds nothing. The demo tenant is removed afterwards.
 */
@InWorkspace(DemoPersonas.TENANT)
class CakeDemoSeedTest extends IntegrationTestBase {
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
    CakeDemoSeed cakes;

    @Autowired
    PlatformTransactionManager transactions;

    @AfterEach
    void removeDemoTenant() {
        removeTenant(T);
    }

    @Test
    @SuppressWarnings("unchecked")
    void cakesAndReservationsAreSeededOnceThroughTheTill() throws Exception {
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> pos.seed());
        tx.executeWithoutResult(status -> retail.seed());
        tx.executeWithoutResult(status -> cakes.seed());

        var monitor = json(query(DemoPersonas.ADMIN, "/api/pos/pickups/monitor?status=ALL&limit=100")
                .andExpect(status().isOk()));
        var items = (List<Map<String, Object>>) monitor.get("items");
        assertThat(items)
                .extracting(i -> i.get("kind") + " " + i.get("fulfilment_status") + " " + i.get("payment_status"))
                .containsExactlyInAnyOrder(
                        "CAKE IN_PRODUCTION DEPOSIT_PAID",
                        "CAKE READY PAID",
                        "CAKE AWAITING_PRODUCTION UNPAID",
                        "RESERVATION PARTIALLY_COLLECTED DEPOSIT_PAID",
                        "RESERVATION HELD UNPAID");
        assertThat(count("SELECT COUNT(*) FROM pos_pickup_collections WHERE tenant_id=?", T))
                .isEqualTo(1);
        assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", T))
                .isZero();

        String tomorrow = Store.today().plusDays(1).toString();
        var calendar = json(query(
                        DemoPersonas.ADMIN,
                        "/api/pos/pickups/calendar?from=" + tomorrow + "&to="
                                + Store.today().plusDays(2))
                .andExpect(status().isOk()));
        assertThat(((List<Map<String, Object>>) calendar.get("days")).getFirst())
                .containsEntry("cakes", 2)
                .containsEntry("reservations", 2)
                .containsEntry("production", 2)
                .containsEntry("in_production", 1)
                .containsEntry("ready", 1)
                .containsEntry("expiring", 1);

        long pickups = count("SELECT COUNT(*) FROM pos_pickup_orders WHERE tenant_id=?", T);
        tx.executeWithoutResult(status -> cakes.seed());
        assertThat(count("SELECT COUNT(*) FROM pos_pickup_orders WHERE tenant_id=?", T))
                .isEqualTo(pickups);
    }
}
