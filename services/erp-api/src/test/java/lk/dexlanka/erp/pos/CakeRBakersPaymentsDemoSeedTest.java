package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.DailyReconciliationQuery;
import lk.dexlanka.erp.payments.PaymentsDemo;
import lk.dexlanka.erp.payments.PaymentsFixture;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * V127 Choice Of Collection payments demo (simulated PayHere sandbox, no external call): a cake order whose deposit was paid
 * online through the signed notify path, a LankaQR sale waiting for verification and a matched card terminal batch; the
 * books and the daily reconciliation stay clean, and a second run adds nothing.
 */
class CakeRBakersPaymentsDemoSeedTest extends IntegrationTestBase {
    @Autowired
    CakeRBakersDemoSeed seed;

    @Autowired
    CakeRBakersPaymentsDemoSeed payments;

    @Autowired
    PaymentsDemo payhere;

    @Autowired
    WorkspaceLookup workspaces;

    @Autowired
    DailyReconciliationQuery reconciliation;

    private static final String COUNTS = """
            SELECT (SELECT count(*) FROM payment_intents WHERE tenant_id=?) AS intents,
                   (SELECT count(*) FROM payment_intent_events WHERE tenant_id=?) AS events,
                   (SELECT count(*) FROM pos_card_settlements WHERE tenant_id=?) AS settlements,
                   (SELECT count(*) FROM pos_sales WHERE tenant_id=?) AS sales,
                   (SELECT count(*) FROM journal_entries WHERE tenant_id=?) AS journals""";

    @Test
    void theSampleClientShowsAnOnlineDepositALankaQrSaleAndAMatchedCardBatch() throws Exception {
        OperatorFixture.operator(db(), "unused");
        forget();
        try {
            seed.seed();
            PaymentsFixture.simulated(payhere);
            payments.seed();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);

            var deposit = row("SELECT * FROM payment_intents WHERE tenant_id=? AND provider='PAYHERE'", tenant);
            assertThat(deposit)
                    .containsEntry("purpose", "DEPOSIT")
                    .containsEntry("status", "SUCCEEDED")
                    .containsEntry("provider_method", "VISA")
                    .containsEntry("attention", null);
            var order = row(
                    "SELECT kind,status,advance_amount,advance_receipt_id,quoted_total FROM pos_pickup_orders WHERE tenant_id=? AND id=?",
                    tenant,
                    deposit.get("pickup_id"));
            assertThat(order).containsEntry("kind", "CAKE").containsEntry("status", "OPEN");
            assertThat(dec(order.get("advance_amount"))).isEqualByComparingTo(dec(deposit.get("amount")));
            assertThat(dec(deposit.get("amount")))
                    .isEqualByComparingTo(dec(order.get("quoted_total"))
                            .multiply(bd("0.5"))
                            .setScale(2, java.math.RoundingMode.HALF_UP));
            assertThat(order).containsEntry("advance_receipt_id", deposit.get("receipt_id"));
            assertThat(rows(
                            "SELECT source,outcome,to_status FROM payment_intent_events WHERE tenant_id=? AND intent_id=? ORDER BY created_at,id",
                            tenant,
                            deposit.get("id")))
                    .extracting(e -> e.get("source") + " " + e.get("outcome") + " " + e.get("to_status"))
                    .containsExactly("COMMAND CHANGED CREATED", "WEBHOOK CHANGED SUCCEEDED");

            var qr = row("SELECT * FROM payment_intents WHERE tenant_id=? AND provider='LANKAQR'", tenant);
            assertThat(qr).containsEntry("purpose", "POS_SALE").containsEntry("status", "PENDING");
            assertThat(row(
                            "SELECT status FROM pos_bank_transfers WHERE tenant_id=? AND id=?",
                            tenant,
                            qr.get("transfer_id")))
                    .containsEntry("status", "PENDING");
            assertThat(row("SELECT lankaqr_enabled,online_enabled FROM payment_settings WHERE tenant_id=?", tenant))
                    .containsEntry("lankaqr_enabled", true)
                    .containsEntry("online_enabled", true);

            var batch = row("SELECT * FROM pos_card_settlements WHERE tenant_id=?", tenant);
            assertThat(batch).containsEntry("status", "MATCHED");
            assertThat(dec(batch.get("difference"))).isZero();
            assertThat(dec(batch.get("batch_total"))).isPositive();

            assertThat(decimal("SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=?", tenant))
                    .isZero();
            assertThat(decimal(
                            "SELECT COALESCE(SUM(debit-credit),0) FROM journal_lines WHERE tenant_id=? AND account='ONLINE_PAYMENT_CLEARING'",
                            tenant))
                    .isEqualByComparingTo(dec(deposit.get("amount")));
            var finance = actor(tenant, DemoAccounts.CLIENT_ACCOUNTS_EMAIL);
            for (String day : List.of(
                    lk.dexlanka.erp.platform.Store.today().toString(),
                    batch.get("business_date").toString()))
                assertThat(flags(reconciliation.daily(finance, day)))
                        .as("flagged reconciliation lines on " + day)
                        .isEmpty();

            var before = counts(tenant);
            payments.seed();
            assertThat(counts(tenant)).isEqualTo(before);
        } finally {
            PaymentsFixture.off(payhere);
            forget();
        }
    }

    private void forget() {
        String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
        if (tenant != null) removeTenant(tenant);
        update("DELETE FROM platform_idempotency_keys WHERE request_key LIKE 'demo-cakerbakers-%'");
    }

    private Map<String, Object> counts(String tenant) {
        return db().queryForMap(COUNTS, tenant, tenant, tenant, tenant, tenant);
    }

    private Actor actor(String tenant, String email) {
        var u = row("SELECT id,email,name,role FROM users WHERE tenant_id=? AND lower(email)=?", tenant, email);
        return new Actor(str(u, "id"), tenant, str(u, "email"), str(u, "name"), str(u, "role"));
    }

    @SuppressWarnings("unchecked")
    private static List<String> flags(Map<String, Object> report) {
        return ((List<Map<String, Object>>) report.get("sections"))
                .stream()
                        .flatMap(section -> ((List<Map<String, Object>>) section.get("lines")).stream())
                        .filter(l -> Boolean.TRUE.equals(l.get("flagged")))
                        .map(l -> l.get("code") + " " + l.get("scope") + ": " + l.get("source") + " vs "
                                + l.get("ledger") + " · " + l.get("detail"))
                        .toList();
    }
}
