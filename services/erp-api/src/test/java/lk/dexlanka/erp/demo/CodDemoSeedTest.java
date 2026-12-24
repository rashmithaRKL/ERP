package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.InWorkspace;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.DailyReconciliationQuery;
import lk.dexlanka.erp.catalog.RetailDemoSeed;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.pos.CakeDemoSeed;
import lk.dexlanka.erp.pos.CodDemoSeed;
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
 * The V116 cash-on-delivery demo seed on top of the base, tax, till, retail and cake seeds: two couriers, one delivery
 * in each stage (planned, dispatched, failed, delivered), one collection and one remittance with an approved courier
 * fee; COD receivable and courier custody end at zero, today's COD reconciliation lines are clean, and a second run
 * adds nothing. The demo tenant is removed afterwards.
 */
@InWorkspace(DemoPersonas.TENANT)
class CodDemoSeedTest extends IntegrationTestBase {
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
    CodDemoSeed cod;

    @Autowired
    DailyReconciliationQuery reconciliation;

    @Autowired
    PlatformTransactionManager transactions;

    @AfterEach
    void removeDemoTenant() {
        removeTenant(T);
    }

    @Test
    @SuppressWarnings("unchecked")
    void deliveriesCollectionsAndARemittanceAreSeededOnceAndReconcile() throws Exception {
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> pos.seed());
        tx.executeWithoutResult(status -> retail.seed());
        tx.executeWithoutResult(status -> cakes.seed());
        tx.executeWithoutResult(status -> cod.seed());

        assertThat(count("SELECT COUNT(*) FROM pos_cod_couriers WHERE tenant_id=?", T))
                .isEqualTo(2);
        var all = json(query(DemoPersonas.ADMIN, "/api/pos/deliveries/outstanding?limit=100")
                .andExpect(status().isOk()));
        assertThat((List<Map<String, Object>>) all.get("items"))
                .extracting(i -> (String) i.get("status"))
                .containsExactlyInAnyOrder("PLANNED", "DISPATCHED", "FAILED");
        var done = json(query(DemoPersonas.ADMIN, "/api/pos/deliveries/outstanding?status=DELIVERED")
                .andExpect(status().isOk()));
        var delivered = ((List<Map<String, Object>>) done.get("items")).getFirst();
        assertThat(dec(delivered.get("cod_amount"))).isEqualByComparingTo("1260.00");
        assertThat(dec(delivered.get("customer_due"))).isZero();
        assertThat(dec(delivered.get("with_courier"))).isZero();
        assertThat(dec(delivered.get("remitted"))).isEqualByComparingTo("1260.00");

        var remitted =
                json(query(DemoPersonas.ADMIN, "/api/pos/cod-remittances").andExpect(status().isOk()));
        var remittance = ((List<Map<String, Object>>) remitted.get("items")).getFirst();
        assertThat(dec(remittance.get("fee"))).isEqualByComparingTo("150.00");
        assertThat(dec(remittance.get("received"))).isEqualByComparingTo("1110.00");
        assertThat(dec(remittance.get("variance"))).isZero();
        assertThat(remittance.get("variance_reason")).isNotNull();

        assertThat(balance("COD_RECEIVABLE")).isZero();
        assertThat(balance("COURIER_CUSTODY")).isZero();
        assertThat(balance("COURIER_FEES")).isEqualByComparingTo("150.00");
        assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", T))
                .isZero();
        var report = reconciliation.daily(DemoPersonas.FINANCE, null);
        var codLines = ((List<Map<String, Object>>) report.get("sections"))
                .stream()
                        .flatMap(section -> ((List<Map<String, Object>>) section.get("lines")).stream())
                        .filter(l -> String.valueOf(l.get("code")).startsWith("COD_"))
                        .toList();
        assertThat(codLines).hasSize(2).allSatisfy(l -> assertThat(l).containsEntry("flagged", false));

        long events = count("SELECT COUNT(*) FROM pos_cod_events WHERE tenant_id=?", T);
        tx.executeWithoutResult(status -> cod.seed());
        assertThat(count("SELECT COUNT(*) FROM pos_cod_events WHERE tenant_id=?", T))
                .isEqualTo(events);
        assertThat(count("SELECT COUNT(*) FROM pos_cod_deliveries WHERE tenant_id=?", T))
                .isEqualTo(4);
    }

    private BigDecimal balance(String account) {
        return decimal(
                "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account=?", T, account);
    }
}
