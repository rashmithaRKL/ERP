package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.accounting.PeriodCloseQuery;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.catalog.PartnerService;
import lk.dexlanka.erp.manufacturing.ManufacturingService;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.procurement.ProcurementService;
import lk.dexlanka.erp.quality.QualityService;
import lk.dexlanka.erp.receivables.ReceivablesDemoSeed;
import lk.dexlanka.erp.receivables.SettlementDemoSeed;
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
 * The V46 settlement demo seed on top of the V26 receivables demo data: one refund of Ceylon's advance, one small
 * write-off posted within the policy threshold and one bad-debt write-off awaiting approval, all by the accountant; the
 * ledger balanced, receivables reconciled with it and output tax untouched; idempotent on a second run. The demo tenant
 * is removed afterwards.
 */
class SettlementDemoSeedTest extends IntegrationTestBase {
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
    SettlementDemoSeed settlement;

    @Autowired
    PeriodCloseQuery checklists;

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
    void oneRefundAPostedSmallWriteOffAndOneAwaitingApprovalOnce() {
        String demo = DemoPersonas.TENANT;
        new DemoSeed(s, passwords, mo, procurement, quality, sales, true, "", "").run(null);
        new SalesDemoSeed(s, sales, returns, mo, quality, catalog, partners, transactions, true).run(null);
        new TaxDemoSeed(s, taxAdmin, transactions, true).run(null);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> accounting.persona());
        tx.executeWithoutResult(status -> receivables.seed());
        long taxLines = count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", demo);
        var outputTax = decimal(
                "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account='OUTPUT_TAX'",
                demo);
        tx.executeWithoutResult(status -> settlement.seed());

        var refund = row("SELECT * FROM customer_refunds WHERE tenant_id=?", demo);
        assertThat(refund.get("customer_id")).isEqualTo("ceylon");
        assertThat(refund.get("status")).isEqualTo("POSTED");
        assertThat(dec(refund.get("amount"))).isEqualByComparingTo("40000");
        assertThat(refund.get("created_by")).isEqualTo(DemoPersonas.FINANCE.id());
        assertThat(decimal(
                        "SELECT unallocated_amount FROM customer_receipts WHERE tenant_id=? AND customer_id='ceylon'",
                        demo))
                .isEqualByComparingTo("110000");
        assertThat(rows(
                        "SELECT customer_id,kind,status,approval_required,created_by FROM customer_write_offs WHERE tenant_id=? ORDER BY customer_id",
                        demo))
                .extracting(r -> r.get("customer_id") + ":" + r.get("kind") + ":" + r.get("status") + ":"
                        + r.get("approval_required") + ":"
                        + DemoPersonas.FINANCE.id().equals(r.get("created_by")))
                .containsExactly("island:BAD_DEBT:POSTED:false:true", "serendib:BAD_DEBT:SUBMITTED:true:true");
        assertThat(decimal("SELECT amount FROM customer_write_offs WHERE tenant_id=? AND customer_id='island'", demo))
                .isEqualByComparingTo("350");
        // The awaiting one covers the whole open amount of its invoice; the administrator may approve it.
        assertThat(decimal("""
                        SELECT i.open_amount-w.amount FROM customer_write_offs w
                        JOIN customer_invoices i ON i.tenant_id=w.tenant_id AND i.id=w.invoice_id
                        WHERE w.tenant_id=? AND w.status='SUBMITTED'""", demo)).isZero();
        var adminRole = str(row("SELECT role FROM users WHERE id=?", DemoPersonas.ADMIN.id()), "role");
        assertThat(adminRole).isEqualTo("ADMIN");
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='CUSTOMER_WRITE_OFF_AUTO_APPROVED'",
                        demo))
                .isEqualTo(1);

        // The ledger: balanced, tax untouched, receivables reconciled at today's checklist.
        assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", demo))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM tax_lines WHERE tenant_id=?", demo))
                .isEqualTo(taxLines);
        assertThat(decimal(
                        "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account='OUTPUT_TAX'",
                        demo))
                .isEqualByComparingTo(outputTax);
        assertThat(decimal(
                        "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account='BAD_DEBT_EXPENSE'",
                        demo))
                .isEqualByComparingTo("350");
        Actor finance = DemoPersonas.FINANCE;
        var cl = checklists.checklist(finance, Store.today().toString());
        @SuppressWarnings("unchecked")
        var checks = (List<Map<String, Object>>) cl.get("checks");
        assertThat(checks)
                .filteredOn(c -> List.of("AR_RECONCILIATION", "TRIAL_BALANCE").contains(c.get("code")))
                .hasSize(2)
                .allSatisfy(c -> assertThat(c.get("status"))
                        .as(String.valueOf(c.get("detail")))
                        .isEqualTo("OK"));

        // Idempotent.
        tx.executeWithoutResult(status -> settlement.seed());
        assertThat(count("SELECT COUNT(*) FROM customer_refunds WHERE tenant_id=?", demo))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM customer_write_offs WHERE tenant_id=?", demo))
                .isEqualTo(2);
    }
}
