package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.catalog.PartnerService;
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
 * The V26 receivables demo seed on top of the base, sales (V3) and tax (V25) demo seeds and the accountant persona
 * (V24): invoices from the demo deliveries (paid, partly paid, two overdue and a draft), a credit note and two receipts,
 * one leaving an advance; idempotent on a second run. The demo tenant is removed afterwards.
 */
class ReceivablesDemoSeedTest extends IntegrationTestBase {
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
    void invoicesCreditNoteAndReceiptsFromTheDemoDeliveriesOnce() {
        String demo = DemoPersonas.TENANT;
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new SalesDemoSeed(s, sales, returns, mo, quality, catalog, partners, transactions, true).run(null);
        new TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> accounting.persona());
        tx.executeWithoutResult(status -> receivables.seed());

        assertThat(rows(
                        "SELECT p.id,i.status FROM customer_invoices i JOIN partners p ON p.tenant_id=i.tenant_id AND p.id=i.customer_id WHERE i.tenant_id=? ORDER BY p.id,i.status",
                        demo))
                .extracting(r -> r.get("id") + ":" + r.get("status"))
                .containsExactly(
                        "ceylon:PAID", "island:PARTLY_PAID", "lakfood:POSTED", "serendib:DRAFT", "serendib:POSTED");
        // Every posted invoice is by the accountant; tax was recorded (the exempt customer's lines as exempt).
        assertThat(count(
                        "SELECT COUNT(*) FROM customer_invoices WHERE tenant_id=? AND posted_by=? AND status<>'DRAFT'",
                        demo,
                        DemoPersonas.FINANCE.id()))
                .isEqualTo(4);
        assertThat(count(
                        "SELECT COUNT(*) FROM tax_lines WHERE tenant_id=? AND source_type='CUSTOMER_INVOICE' AND kind='EXEMPT'",
                        demo))
                .isEqualTo(2);
        assertThat(decimal("SELECT tax_amount FROM customer_invoices WHERE tenant_id=? AND customer_id='island'", demo))
                .isPositive();
        // The 300 returned bottles were deducted from the Lanka Fresh Dairy invoice.
        assertThat(decimal(
                        "SELECT l.quantity FROM customer_invoice_lines l JOIN deliveries d ON d.tenant_id=l.tenant_id AND d.id=l.delivery_id WHERE l.tenant_id=? AND d.reference='DN-DEMO-S4'",
                        demo))
                .isEqualByComparingTo("1200");
        assertThat(count("SELECT COUNT(*) FROM customer_credit_notes WHERE tenant_id=? AND kind='ALLOWANCE'", demo))
                .isEqualTo(1);
        assertThat(decimal(
                        "SELECT unallocated_amount FROM customer_receipts WHERE tenant_id=? AND customer_id='ceylon'",
                        demo))
                .isEqualByComparingTo("150000");
        // Two invoices are overdue (1-30 and 31-60 days); deliveries remain ready to invoice.
        assertThat(count(
                        "SELECT COUNT(*) FROM customer_invoices WHERE tenant_id=? AND status IN ('POSTED','PARTLY_PAID') AND due_date<CURRENT_DATE",
                        demo))
                .isEqualTo(2);
        assertThat(count(
                        "SELECT COUNT(*) FROM deliveries d WHERE d.tenant_id=? AND NOT EXISTS (SELECT 1 FROM customer_invoice_lines l WHERE l.tenant_id=d.tenant_id AND l.delivery_id=d.id AND NOT l.cancelled)",
                        demo))
                .isPositive();
        assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", demo))
                .isZero();

        // Idempotent.
        long invoices = count("SELECT COUNT(*) FROM customer_invoices WHERE tenant_id=?", demo);
        tx.executeWithoutResult(status -> receivables.seed());
        assertThat(count("SELECT COUNT(*) FROM customer_invoices WHERE tenant_id=?", demo))
                .isEqualTo(invoices);
        assertThat(count("SELECT COUNT(*) FROM customer_receipts WHERE tenant_id=?", demo))
                .isEqualTo(2);
    }
}
