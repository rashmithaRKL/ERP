package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.notifications.NotificationTestSupport;
import lk.dexlanka.erp.payments.PaymentsDemo;
import lk.dexlanka.erp.payments.PaymentsFixture;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.TenantContext;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * The sample client's rename: a demo database seeded as CakeRBakers gets the Choice Of Collection names and sign-ins
 * once, owner-edited text and history stay, a fresh seed and a second run change nothing.
 */
class CakeRBakersRenameTest extends IntegrationTestBase {
    @Autowired
    CakeRBakersDemoSeed seed;

    @Autowired
    CakeRBakersPaymentsDemoSeed payments;

    @Autowired
    ShopServerDemoSeed shopServer;

    @Autowired
    CakeRBakersRename rename;

    @Autowired
    PaymentsDemo payhere;

    @Autowired
    WorkspaceLookup workspaces;

    @Autowired
    ApplicationContext context;

    private static final String NAMES = """
            SELECT (SELECT name FROM tenants WHERE id=?) AS workspace,
                   (SELECT name FROM companies WHERE tenant_id=? AND code='MAIN') AS company,
                   (SELECT string_agg(name, ',' ORDER BY name) FROM factories WHERE tenant_id=?) AS site,
                   (SELECT header_text FROM pos_registers WHERE tenant_id=? AND code='FRONT') AS header,
                   (SELECT footer_text FROM pos_registers WHERE tenant_id=? AND code='FRONT') AS footer,
                   (SELECT footer_text FROM pos_registers WHERE tenant_id=? AND code='CAKE') AS cake_footer,
                   (SELECT string_agg(reference_hint, ' | ' ORDER BY reference_hint) FROM pos_transfer_settings
                    WHERE tenant_id=?) AS hints,
                   (SELECT lankaqr_merchant_name FROM payment_settings WHERE tenant_id=?) AS merchant,
                   (SELECT sender_name FROM notification_settings WHERE tenant_id=?) AS sender,
                   (SELECT sms_sender_id FROM notification_settings WHERE tenant_id=?) AS sms_sender,
                   (SELECT owner_email FROM notification_settings WHERE tenant_id=?) AS owner_email,
                   (SELECT string_agg(name, ',' ORDER BY name) FROM shop_servers WHERE tenant_id=?) AS servers,
                   (SELECT string_agg(email, ',' ORDER BY email) FROM users WHERE tenant_id=?) AS emails,
                   (SELECT count(*) FROM audit_events WHERE tenant_id=?) AS audits""";

    @Test
    void aDatabaseSeededAsCakeRBakersIsRenamedOnceAndAFreshOneIsLeftAlone() throws Exception {
        OperatorFixture.operator(db(), "unused");
        forget();
        try {
            seed.seed();
            NotificationTestSupport.runDemoSeed(context);
            PaymentsFixture.simulated(payhere);
            payments.seed();
            String tenant = workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL);
            assertThat(tenant).isNotNull();
            assertThat(TenantContext.call(tenant, () -> shopServer.seedInto(tenant, "FRONT")))
                    .isTrue();

            // A fresh database already has the new names: nothing to do.
            var fresh = names(tenant);
            assertThat(fresh)
                    .containsEntry("workspace", "Choice Of Collection")
                    .containsEntry("company", "Choice Of Collection")
                    .containsEntry("site", "Choice Of Collection shop")
                    .containsEntry("merchant", "Choice Of Collection")
                    .containsEntry("sms_sender", "ChoiceOfCol");
            assertThat(rename.rename()).isZero();
            assertThat(names(tenant)).isEqualTo(fresh);

            // Turn it back into a database seeded before the rename (old names and sign-ins), with two owner edits.
            update("UPDATE tenants SET name='CakeRBakers' WHERE id=?", tenant);
            update("UPDATE companies SET name='CakeRBakers' WHERE tenant_id=? AND code='MAIN'", tenant);
            update("UPDATE factories SET name='CakeRBakers bakery and shop' WHERE tenant_id=?", tenant);
            update(
                    "UPDATE pos_registers SET header_text=replace(header_text,'Choice Of Collection','CakeRBakers'),footer_text=replace(footer_text,'Choice Of Collection','CakeRBakers') WHERE tenant_id=?",
                    tenant);
            update(
                    "UPDATE pos_registers SET footer_text='CakeRBakers: see you tomorrow!' WHERE tenant_id=? AND code='CAKE'",
                    tenant);
            update(
                    "UPDATE pos_transfer_settings SET reference_hint=replace(reference_hint,'Choice Of Collection','CakeRBakers') WHERE tenant_id=?",
                    tenant);
            update(
                    "UPDATE payment_settings SET lankaqr_merchant_name='CakeRBakers Nugegoda' WHERE tenant_id=?",
                    tenant);
            update(
                    "UPDATE notification_settings SET sender_name='CakeRBakers Nugegoda',sms_sender_id='CakeRBakers',owner_email='owner@cakerbakers.demo' WHERE tenant_id=?",
                    tenant);
            update("UPDATE shop_servers SET name='CakeRBakers front server' WHERE tenant_id=?", tenant);
            update(
                    "UPDATE users SET email=replace(email,'@choiceofcollection.demo','@cakerbakers.demo') WHERE tenant_id=?",
                    tenant);
            assertThat(workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL)).isNull();
            assertThat(workspaces.ofAccount("owner@cakerbakers.demo")).isEqualTo(tenant);
            // V129: the sign-ins are the persons' addresses; an e-mail written on users moves its person too.
            assertThat(personEmails(tenant))
                    .contains("owner@cakerbakers.demo")
                    .isEqualTo(names(tenant).get("emails"));
            long sent = count("SELECT count(*) FROM notification_messages WHERE tenant_id=?", tenant);
            long journals = count("SELECT count(*) FROM journal_entries WHERE tenant_id=?", tenant);

            assertThat(rename.rename()).isGreaterThanOrEqualTo(12);

            var renamed = names(tenant);
            assertThat(renamed)
                    .containsEntry("workspace", "Choice Of Collection")
                    .containsEntry("company", "Choice Of Collection")
                    .containsEntry("site", "Choice Of Collection shop")
                    .containsEntry("header", fresh.get("header"))
                    .containsEntry(
                            "footer", "Thank you for visiting Choice Of Collection! Fresh bakes daily from 7 am.")
                    .containsEntry("cake_footer", "CakeRBakers: see you tomorrow!")
                    .containsEntry("hints", fresh.get("hints"))
                    .containsEntry("merchant", "Choice Of Collection")
                    .containsEntry("sender", "CakeRBakers Nugegoda")
                    .containsEntry("sms_sender", "ChoiceOfCol")
                    .containsEntry("owner_email", DemoAccounts.CLIENT_OWNER_EMAIL)
                    .containsEntry("servers", "Choice Of Collection front server")
                    .containsEntry("emails", fresh.get("emails"));
            assertThat((String) renamed.get("header")).startsWith("Choice Of Collection · Front counter");
            assertThat(workspaces.ofAccount(DemoAccounts.CLIENT_OWNER_EMAIL)).isEqualTo(tenant);
            assertThat(workspaces.ofAccount(DemoAccounts.CLIENT_CASHIER_EMAIL)).isEqualTo(tenant);
            assertThat(workspaces.ofAccount("owner@cakerbakers.demo")).isNull();
            assertThat(personEmails(tenant)).isEqualTo(fresh.get("emails"));
            assertThat(count("SELECT count(*) FROM persons WHERE lower(email) LIKE '%@cakerbakers.demo'"))
                    .isZero();
            assertThat(count(
                            "SELECT count(*) FROM audit_events WHERE tenant_id=? AND action='DEMO_CLIENT_RENAMED'",
                            tenant))
                    .isEqualTo(1);
            assertThat(count("SELECT count(*) FROM notification_messages WHERE tenant_id=?", tenant))
                    .isEqualTo(sent);
            assertThat(count("SELECT count(*) FROM journal_entries WHERE tenant_id=?", tenant))
                    .isEqualTo(journals);

            // The seeds find the renamed workspace again, and a second run changes nothing.
            seed.seed();
            assertThat(count("SELECT count(*) FROM tenants WHERE name='Choice Of Collection' AND demo"))
                    .isEqualTo(1);
            var after = names(tenant);
            assertThat(rename.rename()).isZero();
            assertThat(names(tenant)).isEqualTo(after);
        } finally {
            PaymentsFixture.off(payhere);
            forget();
        }
    }

    private Map<String, Object> names(String t) {
        return db().queryForMap(NAMES, t, t, t, t, t, t, t, t, t, t, t, t, t, t);
    }

    private String personEmails(String t) {
        return db().queryForObject(
                        "SELECT string_agg(p.email, ',' ORDER BY p.email) FROM users u JOIN persons p ON p.id=u.person_id WHERE u.tenant_id=?",
                        String.class,
                        t);
    }

    private void forget() {
        for (String email : new String[] {DemoAccounts.CLIENT_OWNER_EMAIL, "owner@cakerbakers.demo"}) {
            String tenant = workspaces.ofAccount(email);
            if (tenant != null) removeTenant(tenant);
        }
        update("DELETE FROM platform_idempotency_keys WHERE request_key LIKE 'demo-cakerbakers-%'");
    }
}
