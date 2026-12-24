package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import lk.dexlanka.erp.InWorkspace;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.companies.CompanyDemoSeed;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Runs the base, accountant and MB-28a company demo seeds in one rolled-back transaction. */
@InWorkspace(DemoPersonas.TENANT)
class CompanyDemoSeedTest extends IntegrationTestBase {
    @Autowired
    DemoSeed base;

    @Autowired
    AccountingDemoSeed accounting;

    @Autowired
    CompanyDemoSeed companies;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void seedsAnEmptySecondCompanyForTheAdministratorAndTheAccountantOnce() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            base.seedDemo();
            accounting.persona();
            companies.seed();

            var export = row("SELECT * FROM companies WHERE tenant_id='demo' AND code='EXPORT'");
            assertThat(export).containsEntry("name", "DexLanka Exports (demo)").containsEntry("active", true);
            assertThat(rows(
                            "SELECT user_id,role FROM company_memberships WHERE company_id=? ORDER BY user_id",
                            export.get("id")))
                    .extracting(r -> r.get("user_id") + ":" + r.get("role"))
                    .containsExactly("demo-admin:ADMIN", "demo-finance:FINANCE");
            // Every existing demo account keeps the primary company as its home; the second company holds no data.
            assertThat(count("SELECT COUNT(*) FROM users WHERE tenant_id='demo' AND default_company_id<>'demo'"))
                    .isZero();
            assertThat(count(
                            "SELECT COUNT(*) FROM audit_events WHERE tenant_id='demo' AND company_id=?",
                            export.get("id")))
                    .isZero();

            long keys = count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id='demo'");
            companies.seed();
            assertThat(count("SELECT COUNT(*) FROM companies WHERE tenant_id='demo'"))
                    .isEqualTo(2);
            assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id='demo'"))
                    .isEqualTo(keys);
            status.setRollbackOnly();
        });
        assertThat(count("SELECT COUNT(*) FROM companies WHERE tenant_id='demo'"))
                .isZero();
    }
}
