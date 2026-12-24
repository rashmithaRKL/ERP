package lk.dexlanka.erp.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.accounting.AccountingDemoSeed;
import lk.dexlanka.erp.banking.BankingDemoSeed;
import lk.dexlanka.erp.payables.PayablesDemoSeed;
import lk.dexlanka.erp.payables.PayablesSettlementDemoSeed;
import lk.dexlanka.erp.pos.PosDemoSeed;
import lk.dexlanka.erp.pos.PosTransferDemoSeed;
import lk.dexlanka.erp.pos.PosTransferQuery;
import lk.dexlanka.erp.tax.TaxAdminService;
import lk.dexlanka.erp.tax.TaxCommands;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The V118 bank-transfer seed on top of the V80 banking and V84 till seeds, in one rolled-back transaction: verification
 * is on for "Bank transfer / QR" with the demo bank account, the cashier's four transfers of today are one verified, two
 * pending (one with a credit that lacks the reference) and one rejected, the clearing account holds the pending two, and
 * a second run adds nothing.
 */
@lk.dexlanka.erp.InWorkspace(DemoPersonas.TENANT)
class PosTransferDemoSeedTest extends lk.dexlanka.erp.IntegrationTestBase {
    private static final String T = DemoPersonas.TENANT;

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
    PosDemoSeed pos;

    @Autowired
    PosTransferDemoSeed seed;

    @Autowired
    PosTransferQuery transfers;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void oneVerifiedTwoPendingAndOneRejectedTransferOnce() {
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
            pos.seed();

            seed.seed();

            assertThat(row(
                            "SELECT m.account,x.enabled FROM pos_payment_methods m JOIN pos_transfer_settings x ON x.tenant_id=m.tenant_id AND x.method_id=m.id WHERE m.tenant_id=? AND m.code='BANK_QR'",
                            T))
                    .containsEntry("account", "POS_TRANSFER_CLEARING")
                    .containsEntry("enabled", true);
            var rows = rows("SELECT * FROM pos_bank_transfers WHERE tenant_id=? ORDER BY created_at,number", T);
            assertThat(rows)
                    .extracting(r -> r.get("status"))
                    .containsExactly("VERIFIED", "PENDING", "PENDING", "REJECTED");
            assertThat(rows)
                    .extracting(r -> str(r, "reference"))
                    .allSatisfy(reference -> assertThat(reference).startsWith("FRONT-"));
            assertThat(rows.getFirst()).containsEntry("decided_by", DemoPersonas.FINANCE.id());
            @SuppressWarnings("unchecked")
            var candidates = (List<Map<String, Object>>) transfers
                    .candidates(DemoPersonas.FINANCE, str(rows.get(1), "id"))
                    .get("items");
            assertThat(candidates)
                    .singleElement()
                    .satisfies(c -> assertThat(c).containsEntry("reference_matched", false));
            BigDecimal pending =
                    dec(rows.get(1).get("amount")).add(dec(rows.get(2).get("amount")));
            assertThat(decimal(
                            "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account='POS_TRANSFER_CLEARING'",
                            T))
                    .isEqualByComparingTo(pending);

            long keys = count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=?", T);
            seed.seed();
            assertThat(count("SELECT COUNT(*) FROM idempotency_keys WHERE tenant_id=?", T))
                    .isEqualTo(keys);
            status.setRollbackOnly();
        });
    }
}
