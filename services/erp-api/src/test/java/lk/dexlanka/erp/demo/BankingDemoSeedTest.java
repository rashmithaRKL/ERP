package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.banking.BankingDemoSeed;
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
 * Runs the base, item-master, V24, V25 tax, V27 payables, V48 settlement and V80 bank reconciliation seeds in one
 * rolled-back transaction: BANK is registered, an earlier reconciliation is finalised at zero difference, the current
 * statement (with a service charge and interest) is imported with its template saved and left partly unmatched, and the
 * seed is idempotent.
 */
@lk.dexlanka.erp.InWorkspace(DemoPersonas.TENANT)
class BankingDemoSeedTest extends lk.dexlanka.erp.IntegrationTestBase {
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
    BankingDemoSeed banking;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void seedsAFinalisedAndACurrentPartlyMatchedStatementOnce() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            base.seedDemo();
            itemMaster.seed();
            accounting.persona();
            accounting.seed();
            var admin = DemoPersonas.ADMIN;
            taxAdmin.applyTemplate(admin, "LK", "test-v50-template");
            String vat = str(row("SELECT id FROM tax_codes WHERE tenant_id='demo' AND code='VAT-STD'"), "id");
            taxAdmin.updateItemTax(admin, "pet", new TaxCommands.ItemTax(null, vat), "test-v50-item");
            taxAdmin.updatePartnerTax(
                    admin, "resinco", new TaxCommands.PartnerTax(true, null, null, null, vat), "test-v50-partner");
            payables.seed();
            settlement.seed();

            banking.seed();

            var account = row("SELECT * FROM bank_accounts WHERE tenant_id='demo'");
            assertThat(account)
                    .containsEntry("account_last4", "4821")
                    .containsEntry("created_by", "demo-finance")
                    .containsEntry("active", true);
            assertThat(account.get("import_template")).isNotNull();
            var rec = row("SELECT * FROM bank_reconciliations WHERE tenant_id='demo'");
            assertThat(rec).containsEntry("status", "FINALISED");
            assertThat(rec.get("end_date").toString())
                    .isEqualTo(Store.today().minusDays(10).toString());
            assertThat(Store.dec(rec.get("difference"))).isEqualByComparingTo("0");
            assertThat(count(
                            "SELECT COUNT(*) FROM bank_statement_imports WHERE tenant_id='demo' AND status='IMPORTED'"))
                    .isBetween(1L, 2L);
            // The service charge and the interest are on the statement and not yet in the books.
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id='demo' AND match_id IS NULL AND (description LIKE 'SERVICE CHARGE%' OR description LIKE 'INTEREST CREDIT%')"))
                    .isEqualTo(2);
            // Every match made so far is SUGGESTED (confirmed suggestions); none on the current statement is locked.
            assertThat(count("SELECT COUNT(*) FROM bank_matches WHERE tenant_id='demo' AND kind<>'SUGGESTED'"))
                    .isZero();
            assertThat(count(
                            "SELECT COUNT(*) FROM bank_matches WHERE tenant_id='demo' AND reconciliation_id IS NULL AND cleared_on<=?",
                            Store.today().minusDays(10)))
                    .isZero();
            assertThat(
                            count(
                                    "SELECT COUNT(*) FROM (SELECT entry_id FROM journal_lines WHERE tenant_id='demo' GROUP BY entry_id HAVING SUM(debit)<>SUM(credit)) x"))
                    .isZero();

            long keys = count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id='demo'");
            long lines = count("SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id='demo'");
            banking.seed();
            assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id='demo'"))
                    .isEqualTo(keys);
            assertThat(count("SELECT COUNT(*) FROM bank_statement_lines WHERE tenant_id='demo'"))
                    .isEqualTo(lines);
            status.setRollbackOnly();
        });
    }
}
