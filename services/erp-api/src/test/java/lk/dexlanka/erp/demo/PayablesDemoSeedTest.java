package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.payables.PayablesDemoSeed;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs the base, item-master and V24 seeds, the V25 tax set-up the tax demo seed makes (VAT on PET resin, Lanka Polymer
 * Trading registered) and the V27 payables seed in one rolled-back transaction.
 */
@lk.dexlanka.erp.InWorkspace(DemoPersonas.TENANT)
class PayablesDemoSeedTest extends lk.dexlanka.erp.IntegrationTestBase {
    @Autowired
    DemoSeed base;

    @Autowired
    ItemMasterDemoSeed itemMaster;

    @Autowired
    AccountingDemoSeed accounting;

    @Autowired
    TaxAdminService taxAdmin;

    @Autowired
    PayablesDemoSeed payables;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void seedsInvoicesPaymentsAndAnAdvanceOnce() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            base.seedDemo();
            itemMaster.seed();
            accounting.persona();
            accounting.seed();
            var admin = DemoPersonas.ADMIN;
            taxAdmin.applyTemplate(admin, "LK", "test-v27-template");
            String vat = str(row("SELECT id FROM tax_codes WHERE tenant_id='demo' AND code='VAT-STD'"), "id");
            taxAdmin.updateItemTax(admin, "pet", new TaxCommands.ItemTax(null, vat), "test-v27-item");
            taxAdmin.updatePartnerTax(
                    admin, "resinco", new TaxCommands.PartnerTax(true, null, null, null, vat), "test-v27-partner");

            payables.seed();

            var resin = row(
                    "SELECT * FROM supplier_invoices WHERE tenant_id='demo' AND supplier_reference='LPT-INV-30917'");
            assertThat(dec(resin.get("amount"))).isEqualByComparingTo("104000");
            assertThat(dec(resin.get("tax_amount"))).isEqualByComparingTo("18720");
            assertThat(row(
                            "SELECT entered_unit FROM supplier_invoice_lines WHERE tenant_id='demo' AND invoice_id=?",
                            resin.get("id")))
                    .containsEntry("entered_unit", "bag");
            assertThat(count(
                            "SELECT COUNT(*) FROM tax_lines WHERE tenant_id='demo' AND source_type='SUPPLIER_INVOICE'"))
                    .isGreaterThanOrEqualTo(2);
            assertThat(rows("SELECT status FROM supplier_payments WHERE tenant_id='demo' ORDER BY status"))
                    .extracting(r -> r.get("status"))
                    .containsExactly("POSTED", "SUBMITTED");
            var posted = row("SELECT * FROM supplier_payments WHERE tenant_id='demo' AND status='POSTED'");
            assertThat(dec(posted.get("advance_amount"))).isEqualByComparingTo("50000");
            assertThat(posted).containsEntry("created_by", "demo-finance").containsEntry("approved_by", "demo-admin");
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM supplier_invoices WHERE tenant_id='demo' AND kind='EXPENSE' AND due_date<CURRENT_DATE"))
                    .isGreaterThanOrEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM supplier_invoices WHERE tenant_id='demo' AND kind='EXPENSE'"))
                    .isEqualTo(2);
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM (SELECT entry_id FROM journal_lines WHERE tenant_id='demo' GROUP BY entry_id HAVING SUM(debit)<>SUM(credit)) x"))
                    .isZero();

            long keys = count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id='demo'");
            payables.seed();
            assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id='demo'"))
                    .isEqualTo(keys);
            status.setRollbackOnly();
        });
        assertThat(count("SELECT COUNT(*) FROM supplier_payments WHERE tenant_id='demo'"))
                .isZero();
    }
}
