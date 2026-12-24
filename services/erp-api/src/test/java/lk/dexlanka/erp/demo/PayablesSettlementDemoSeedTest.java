package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.accounting.PeriodCloseQuery;
import lk.dexlanka.erp.payables.PayablesDemoSeed;
import lk.dexlanka.erp.payables.PayablesSettlementDemoSeed;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs the base, item-master, V24, the V25 tax set-up, the V27 payables and the V48 settlement seeds in one rolled-back
 * transaction: a refund of part of the Lanka Polymer advance, a posted remainder write-off and one awaiting approval;
 * the V27 documents are unchanged, payables still reconcile with the ledger, and the seed is idempotent.
 */
@lk.dexlanka.erp.InWorkspace(DemoPersonas.TENANT)
class PayablesSettlementDemoSeedTest extends lk.dexlanka.erp.IntegrationTestBase {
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
    PayablesSettlementDemoSeed settlement;

    @Autowired
    PeriodCloseQuery checklists;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void seedsARefundAPostedAndAWaitingWriteOffOnce() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            base.seedDemo();
            itemMaster.seed();
            accounting.persona();
            accounting.seed();
            var admin = DemoPersonas.ADMIN;
            taxAdmin.applyTemplate(admin, "LK", "test-v48-template");
            String vat = str(row("SELECT id FROM tax_codes WHERE tenant_id='demo' AND code='VAT-STD'"), "id");
            taxAdmin.updateItemTax(admin, "pet", new TaxCommands.ItemTax(null, vat), "test-v48-item");
            taxAdmin.updatePartnerTax(
                    admin, "resinco", new TaxCommands.PartnerTax(true, null, null, null, vat), "test-v48-partner");
            payables.seed();
            var advance = row("SELECT * FROM supplier_payments WHERE tenant_id='demo' AND status='POSTED'");

            settlement.seed();

            var refund = row("SELECT * FROM supplier_refunds WHERE tenant_id='demo'");
            assertThat(refund)
                    .containsEntry("payment_id", advance.get("id"))
                    .containsEntry("status", "POSTED")
                    .containsEntry("created_by", "demo-finance");
            assertThat(dec(refund.get("amount"))).isEqualByComparingTo("20000");
            assertThat(rows("SELECT status FROM supplier_write_offs WHERE tenant_id='demo' ORDER BY amount"))
                    .extracting(r -> r.get("status"))
                    .containsExactly("POSTED", "SUBMITTED");
            var rounding = row("SELECT * FROM supplier_write_offs WHERE tenant_id='demo' AND status='POSTED'");
            assertThat(dec(rounding.get("amount"))).isEqualByComparingTo("37.5");
            var waiting = row("SELECT * FROM supplier_write_offs WHERE tenant_id='demo' AND status='SUBMITTED'");
            assertThat(dec(waiting.get("amount"))).isGreaterThan(dec("5000"));
            assertThat(waiting).containsEntry("created_by", "demo-finance");
            // The V27 documents keep their meaning: the advance payment, the waiting payment, two V27 expense invoices.
            assertThat(dec(row("SELECT advance_amount FROM supplier_payments WHERE id=?", advance.get("id"))
                            .get("advance_amount")))
                    .isEqualByComparingTo("50000");
            assertThat(count("SELECT COUNT(*) FROM supplier_payments WHERE tenant_id='demo' AND status='SUBMITTED'"))
                    .isEqualTo(1);
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM (SELECT entry_id FROM journal_lines WHERE tenant_id='demo' GROUP BY entry_id HAVING SUM(debit)<>SUM(credit)) x"))
                    .isZero();
            @SuppressWarnings("unchecked")
            var checks = (List<Map<String, Object>>) checklists
                    .checklist(DemoPersonas.FINANCE, Store.today().toString())
                    .get("checks");
            assertThat(checks.stream()
                            .filter(c -> "AP_RECONCILIATION".equals(c.get("code")))
                            .findFirst()
                            .orElseThrow())
                    .containsEntry("status", "OK");

            long keys = count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id='demo'");
            settlement.seed();
            assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id='demo'"))
                    .isEqualTo(keys);
            status.setRollbackOnly();
        });
        assertThat(count("SELECT COUNT(*) FROM supplier_refunds WHERE tenant_id='demo'"))
                .isZero();
    }
}
