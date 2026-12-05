package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.catalog.PartnerService;
import lk.dexlanka.erp.dunning.DunningDemoSeed;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.procurement.ProcurementService;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.receivables.ReceivablesDemoSeed;
import lk.dexlanka.erp.sales.ReturnsService;
import lk.dexlanka.erp.sales.SalesService;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxDemoSeed;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The V47 dunning demo seed on top of the base, sales (V3), tax (V25) and receivables (V26) demo seeds and the
 * accountant persona (V24): the default levels, one issued run covering the two overdue demo invoices (Lanka Fresh
 * Dairy at the second notice, Serendib Foods at the final notice with a credit hold), a dispute on the Island Consumer
 * Products invoice and a dunning block on Ceylon Beverage Industries; idempotent on a second run. The demo tenant is
 * removed afterwards.
 */
class DunningDemoSeedTest extends IntegrationTestBase {
    @Autowired
    ManufacturingService mo;

    @Autowired
    ProcurementService procurement;

    @Autowired
    QualityService quality;

    @Autowired
    SalesService sales;

    @Autowired
    ReturnsService returns;

    @Autowired
    CatalogService catalog;

    @Autowired
    PartnerService partners;

    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    AccountingDemoSeed accounting;

    @Autowired
    ReceivablesDemoSeed receivables;

    @Autowired
    DunningDemoSeed dunning;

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
    void oneRunForTheOverdueInvoicesADisputeAndABlockOnce() {
        String demo = DemoPersonas.TENANT;
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new SalesDemoSeed(s, sales, returns, mo, quality, catalog, partners, transactions, true).run(null);
        new TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> accounting.persona());
        tx.executeWithoutResult(status -> receivables.seed());
        tx.executeWithoutResult(status -> dunning.seed());

        assertThat(count("SELECT COUNT(*) FROM dunning_levels WHERE tenant_id=? AND active", demo))
                .isEqualTo(3);
        assertThat(count(
                        "SELECT COUNT(*) FROM dunning_runs WHERE tenant_id=? AND created_by=?",
                        demo,
                        DemoPersonas.FINANCE.id()))
                .isEqualTo(1);
        assertThat(rows(
                        "SELECT customer_id,level_no,hold_placed FROM dunning_letters WHERE tenant_id=? ORDER BY customer_id",
                        demo))
                .extracting(r -> r.get("customer_id") + ":" + r.get("level_no") + ":" + r.get("hold_placed"))
                .containsExactly("lakfood:2:false", "serendib:3:true");
        // Both overdue invoices are on the letters with their open amounts at issue.
        assertThat(count(
                        "SELECT COUNT(*) FROM dunning_letter_lines l JOIN customer_invoices i ON i.tenant_id=l.tenant_id AND i.id=l.invoice_id WHERE l.tenant_id=? AND l.open_amount=i.open_amount",
                        demo))
                .isEqualTo(2);
        assertThat(count(
                        "SELECT COUNT(*) FROM dunning_holds WHERE tenant_id=? AND customer_id='serendib' AND lifted_at IS NULL",
                        demo))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM dunning_disputes d JOIN customer_invoices i ON i.tenant_id=d.tenant_id AND i.id=d.invoice_id WHERE d.tenant_id=? AND i.customer_id='island' AND d.resolved_at IS NULL",
                        demo))
                .isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM dunning_blocks WHERE tenant_id=? AND customer_id='ceylon' AND ended_at IS NULL",
                        demo))
                .isEqualTo(1);
        // Nothing posted to the ledger by dunning.
        assertThat(count("SELECT COUNT(*) FROM journal_entries WHERE tenant_id=? AND reference LIKE 'DR-%'", demo))
                .isZero();

        // Idempotent.
        tx.executeWithoutResult(status -> dunning.seed());
        assertThat(count("SELECT COUNT(*) FROM dunning_runs WHERE tenant_id=?", demo))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM dunning_disputes WHERE tenant_id=?", demo))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM dunning_blocks WHERE tenant_id=?", demo))
                .isEqualTo(1);
    }
}
