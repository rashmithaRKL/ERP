package lk.dexlanka.erp.pos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.accounting.DailyReconciliationQuery;
import lk.dexlanka.erp.banking.BankAccountService;
import lk.dexlanka.erp.banking.StatementImportService;
import lk.dexlanka.erp.catalog.CatalogService;
import lk.dexlanka.erp.catalog.CategoryService;
import lk.dexlanka.erp.catalog.ItemImages;
import lk.dexlanka.erp.catalog.ItemService;
import lk.dexlanka.erp.notifications.NotificationTestSupport;
import lk.dexlanka.erp.operator.ProvisioningService;
import lk.dexlanka.erp.platform.AccountActivation;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.DemoAccounts;
import lk.dexlanka.erp.platform.OperatorFixture;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.WorkspaceBranding;
import lk.dexlanka.erp.platform.WorkspaceLookup;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The Choice Of Collection demo client: its own demo workspace on exactly POS + Accounts + Inventory (V113 client modules), the
 * three sample sign-ins land in it, manufacturing is refused, the data is there and balanced, and a restart adds
 * nothing.
 */
class CakeRBakersDemoSeedTest extends IntegrationTestBase {
    @Autowired
    ApplicationContext context;

    @Autowired
    ProvisioningService provisioning;

    @Autowired
    AccountActivation activations;

    @Autowired
    WorkspaceBranding branding;

    @Autowired
    CategoryService categories;

    @Autowired
    CatalogService catalog;

    @Autowired
    ItemService items;

    @Autowired
    PosSetupService setup;

    @Autowired
    PosSessionService sessions;

    @Autowired
    PosSaleService sales;

    @Autowired
    PosOverrideService overrides;

    @Autowired
    PosLedger ledger;

    @Autowired
    PosPickupService pickups;

    @Autowired
    PosCakeProduction cakes;

    @Autowired
    CodDeliveryService deliveries;

    @Autowired
    CodRemittanceService remittances;

    @Autowired
    PosTransferService transfers;

    @Autowired
    PosTransferQuery transferQuery;

    @Autowired
    BankAccountService banks;

    @Autowired
    StatementImportService imports;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    WorkspaceLookup workspaces;

    @Autowired
    DailyReconciliationQuery reconciliation;

    @Autowired
    ItemImages itemImages;

    private static final String COUNTS = """
            SELECT (SELECT count(*) FROM items WHERE tenant_id=?) AS items,
                   (SELECT count(*) FROM pos_sales WHERE tenant_id=?) AS sales,
                   (SELECT count(*) FROM pos_pickup_orders WHERE tenant_id=?) AS pickups,
                   (SELECT count(*) FROM journal_entries WHERE tenant_id=?) AS journals,
                   (SELECT count(*) FROM idempotency_keys WHERE tenant_id=?) AS keys,
                   (SELECT count(*) FROM users WHERE tenant_id=?) AS users""";

    /** The flagged lines of a daily reconciliation report (empty when it balances). */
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

    @Test
    void theClientWorkspaceIsSeededOnceWithItsModulesLoginsAndBalancedBooks() throws Exception {
        // V114: the seed provisions as the database's one platform operator.
        OperatorFixture.operator(db(), "unused");
        var accounts = new DemoAccounts(s, passwords);
        var factory = new StaticListableBeanFactory(Map.of("demoAccounts", accounts));
        var seed = new CakeRBakersDemoSeed(
                s,
                passwords,
                provisioning,
                activations,
                branding,
                factory.getBeanProvider(DemoAccounts.class),
                categories,
                catalog,
                items,
                setup,
                sessions,
                sales,
                overrides,
                ledger,
                pickups,
                cakes,
                deliveries,
                remittances,
                transfers,
                transferQuery,
                banks,
                imports,
                objectMapper,
                transactions,
                true,
                workspaces);
        seed.run(null);

        var owner = row("SELECT id,tenant_id,role FROM users WHERE lower(email)=?", DemoAccounts.CLIENT_OWNER_EMAIL);
        String tenant = str(owner, "tenant_id");
        assertThat(row("SELECT name,currency,demo,brand_color FROM tenants WHERE id=?", tenant))
                .containsEntry("name", "Choice Of Collection")
                .containsEntry("currency", "LKR")
                .containsEntry("demo", true)
                .containsEntry("brand_color", CakeRBakersDemoSeed.ACCENT);
        assertThat(rows("SELECT email,role FROM users WHERE tenant_id=? ORDER BY role", tenant))
                .extracting(r -> r.get("email") + " " + r.get("role"))
                .containsExactly(
                        DemoAccounts.CLIENT_OWNER_EMAIL + " ADMIN",
                        DemoAccounts.CLIENT_CASHIER_EMAIL + " CASHIER",
                        DemoAccounts.CLIENT_ACCOUNTS_EMAIL + " FINANCE");

        // Bakery data, posted through the commands (up to 29 more when the V125 bake plan seed ran on this workspace:
        // its ingredients and sub-recipes).
        assertThat(count("SELECT count(*) FROM items WHERE tenant_id=?", tenant))
                .isBetween(25L, 75L);
        assertThat(count("SELECT count(*) FROM pos_registers WHERE tenant_id=?", tenant))
                .isEqualTo(2);
        assertThat(count("SELECT count(*) FROM pos_cod_couriers WHERE tenant_id=?", tenant))
                .isEqualTo(2);
        assertThat(count("SELECT count(*) FROM pos_pickup_orders WHERE tenant_id=? AND kind='CAKE'", tenant))
                .isEqualTo(4);
        assertThat(count(
                        "SELECT count(*) FROM pos_sales p JOIN pos_sessions x ON x.tenant_id=p.tenant_id AND x.id=p.session_id WHERE p.tenant_id=? AND x.business_date=?",
                        tenant,
                        Store.today()))
                .isGreaterThanOrEqualTo(8);
        assertThat(rows("SELECT status FROM pos_bank_transfers WHERE tenant_id=? ORDER BY status", tenant))
                .extracting(r -> r.get("status"))
                .containsExactly("PENDING", "VERIFIED");
        assertThat(count("SELECT count(*) FROM pos_sessions WHERE tenant_id=? AND status='CLOSED'", tenant))
                .isEqualTo(1);

        // The shared demo keeps only the owner's sign-in; the cashier and accountant are staff in the data, but their
        // published passwords do not sign in (the seed ran as them without a password).
        assertThat(accounts.describe())
                .filteredOn(a -> DemoAccounts.CLIENT.equals(a.get("client")))
                .extracting(a -> a.get("email"))
                .containsExactly(DemoAccounts.CLIENT_OWNER_EMAIL);
        int address = 1;
        for (var sample : List.of(
                List.of(DemoAccounts.CLIENT_CASHIER_EMAIL, "CakeR-Cashier-2026"),
                List.of(DemoAccounts.CLIENT_ACCOUNTS_EMAIL, "CakeR-Accounts-2026"))) {
            String from = "10.77.0." + address++;
            mvc.perform(post("/api/auth/login")
                            .with(csrf())
                            .with(request -> {
                                request.setRemoteAddr(from);
                                return request;
                            })
                            .param("email", sample.get(0))
                            .param("password", sample.get(1)))
                    .andExpect(status().isUnauthorized());
        }

        // Listed in app.demo.sample-accounts, all three land in this workspace with its modules.
        var everyone = new DemoAccounts(
                s,
                passwords,
                DemoAccounts.Overrides.NONE,
                Set.of("cakerbakers-owner", "cakerbakers-cashier", "cakerbakers-accounts"));
        everyone.applyClient();
        assertThat(everyone.describe())
                .filteredOn(a -> DemoAccounts.CLIENT.equals(a.get("client")))
                .extracting(a -> a.get("email"))
                .containsExactly(
                        DemoAccounts.CLIENT_OWNER_EMAIL,
                        DemoAccounts.CLIENT_CASHIER_EMAIL,
                        DemoAccounts.CLIENT_ACCOUNTS_EMAIL);
        for (var sample : List.of(
                List.of(DemoAccounts.CLIENT_OWNER_EMAIL, "CakeR-Owner-2026"),
                List.of(DemoAccounts.CLIENT_CASHIER_EMAIL, "CakeR-Cashier-2026"),
                List.of(DemoAccounts.CLIENT_ACCOUNTS_EMAIL, "CakeR-Accounts-2026"))) {
            var session = login(sample.get(0), sample.get(1));
            mvc.perform(get("/api/auth/me").session(session))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.tenant.id").value(tenant))
                    .andExpect(jsonPath("$.mustChangePassword").value(false))
                    .andExpect(
                            jsonPath("$.entitlements.modules").value(contains("CORE", "INVENTORY", "FINANCE", "POS")));
        }

        // Only those modules: manufacturing, sales orders and the rest are refused, the POS and stock are not.
        var ownerSession = login(DemoAccounts.CLIENT_OWNER_EMAIL, "CakeR-Owner-2026");
        mvc.perform(get("/api/manufacturing/orders").session(ownerSession))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("MODULE_NOT_ENTITLED"));
        mvc.perform(get("/api/sales/orders").session(ownerSession)).andExpect(status().isForbidden());
        mvc.perform(get("/api/inventory/lots").session(ownerSession)).andExpect(status().isOk());

        // A demo tenant like the demo workspace (the till's demo card terminal and drawer); the owner runs the POS back
        // office; the accountant (FINANCE) sees Accounting and the bank transfers it verifies.
        mvc.perform(get("/api/auth/me").session(ownerSession))
                .andExpect(jsonPath("$.tenant.demo").value(true))
                .andExpect(jsonPath("$.role").value("ADMIN"));
        mvc.perform(get("/api/pos/registers").session(ownerSession)).andExpect(status().isOk());
        mvc.perform(get("/api/pos/cod-remittances").session(ownerSession)).andExpect(status().isOk());
        // The cashier's own open shift is on Front counter, while the owner holds the Cake counter (first by code):
        // the till's default answer names the cashier's register so the web opens there.
        String front = str(row("SELECT id FROM pos_registers WHERE tenant_id=? AND code='FRONT'", tenant), "id");
        var cashierSession = login(DemoAccounts.CLIENT_CASHIER_EMAIL, "CakeR-Cashier-2026");
        mvc.perform(get("/api/pos/till").session(cashierSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.own_session_register_id").value(front));
        mvc.perform(get("/api/pos/till").param("registerId", front).session(cashierSession))
                .andExpect(jsonPath("$.session_is_mine").value(true));
        var accountsSession = login(DemoAccounts.CLIENT_ACCOUNTS_EMAIL, "CakeR-Accounts-2026");
        mvc.perform(get("/api/auth/me").session(accountsSession))
                .andExpect(jsonPath("$.role").value("FINANCE"));
        mvc.perform(get("/api/accounting/trial-balance").session(accountsSession))
                .andExpect(status().isOk());
        mvc.perform(get("/api/pos/bank-transfers").session(accountsSession)).andExpect(status().isOk());

        // MB-6g: the sample photos are added once, after the client's data (as on a demo database seeded before photos
        // existed), and the cashier's till lists their versions and reads the thumbnails.
        var photos = new CakeRBakersImageSeed(s, itemImages, true, workspaces);
        photos.run(null);
        long photographed = count("SELECT count(*) FROM item_images WHERE tenant_id=? AND image IS NOT NULL", tenant);
        assertThat(photographed).isEqualTo(CakeRBakersImageSeed.PHOTOS.size()).isGreaterThanOrEqualTo(25);
        photos.run(null);
        assertThat(count("SELECT count(*) FROM item_images WHERE tenant_id=? AND version=1", tenant))
                .isEqualTo(photographed);
        String sku = CakeRBakersImageSeed.PHOTOS.keySet().iterator().next();
        String photographedItem = str(row("SELECT id FROM items WHERE tenant_id=? AND sku=?", tenant, sku), "id");
        mvc.perform(get("/api/pos/catalog")
                        .param("registerId", front)
                        .param("limit", "100")
                        .session(cashierSession))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.sku=='" + sku + "')].image_version")
                        .value(contains(1)))
                .andExpect(jsonPath("$.items[?(@.sku=='NS-DELIVERY')].image_version")
                        .value(contains(org.hamcrest.Matchers.nullValue())));
        mvc.perform(get("/api/items/" + photographedItem + "/image")
                        .param("size", "thumb")
                        .param("v", "1")
                        .session(cashierSession))
                .andExpect(status().isOk());

        // The books reconcile today.
        var finance = new Actor(
                str(row("SELECT id FROM users WHERE lower(email)=?", DemoAccounts.CLIENT_ACCOUNTS_EMAIL), "id"),
                tenant,
                DemoAccounts.CLIENT_ACCOUNTS_EMAIL,
                "Malsha Fernando",
                "FINANCE");
        var report = reconciliation.daily(finance, Store.today().toString());
        assertThat(flags(report)).as("flagged reconciliation lines").isEmpty();

        // A restart adds nothing.
        var before = db().queryForMap(COUNTS, tenant, tenant, tenant, tenant, tenant, tenant);
        var hash = str(
                row("SELECT password_hash FROM users WHERE tenant_id=? AND id=?", tenant, str(owner, "id")),
                "password_hash");
        seed.run(null);
        assertThat(db().queryForMap(COUNTS, tenant, tenant, tenant, tenant, tenant, tenant))
                .isEqualTo(before);
        assertThat(count("SELECT count(*) FROM tenants WHERE name='Choice Of Collection'"))
                .isEqualTo(1);
        assertThat(str(
                        row("SELECT password_hash FROM users WHERE tenant_id=? AND id=?", tenant, str(owner, "id")),
                        "password_hash"))
                .isEqualTo(hash);

        // V124: the notifications demo turns the shop's messages on through the development inbox and delivers a
        // confirmed and a ready cake and yesterday's summary, once.
        NotificationTestSupport.runDemoSeed(context);
        assertThat(row("SELECT sender_name,owner_phone FROM notification_settings WHERE tenant_id=?", tenant))
                .containsEntry("sender_name", "Choice Of Collection")
                .containsEntry("owner_phone", "+94771230000");
        assertThat(count("SELECT count(*) FROM notification_event_channels WHERE tenant_id=? AND enabled", tenant))
                .isEqualTo(13);
        String sent = """
                SELECT channel FROM notification_messages
                WHERE tenant_id=? AND event_key=? AND status='SENT' ORDER BY channel""";
        assertThat(rows(sent, tenant, "CAKE_ORDER_READY"))
                .extracting(r -> r.get("channel"))
                .containsExactly("SMS", "WHATSAPP");
        assertThat(rows(sent, tenant, "OWNER_DAILY_SUMMARY"))
                .extracting(r -> r.get("channel"))
                .containsExactly("EMAIL", "SMS");
        assertThat(count(
                        "SELECT count(*) FROM notification_messages WHERE tenant_id=? AND event_key='CAKE_ORDER_CONFIRMED' AND status='SENT'",
                        tenant))
                .isGreaterThanOrEqualTo(1);
        assertThat(count(
                        "SELECT count(*) FROM notification_dev_inbox WHERE tenant_id=? AND body LIKE '%is ready for pickup%'",
                        tenant))
                .isEqualTo(2);
        String demoMessages = """
                SELECT count(*) FROM notification_messages WHERE tenant_id=?
                  AND event_key IN ('CAKE_ORDER_READY','OWNER_DAILY_SUMMARY','CAKE_ORDER_CONFIRMED')""";
        long messages = count(demoMessages, tenant);
        long keys = count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant);
        NotificationTestSupport.runDemoSeed(context);
        assertThat(count(demoMessages, tenant)).isEqualTo(messages);
        assertThat(count("SELECT count(*) FROM idempotency_keys WHERE tenant_id=?", tenant))
                .isEqualTo(keys);

        // Start-up overrides (the repository is public): the next start on this database replaces the owner's password
        // and supervisor PIN.
        String ownerSecret = "Private-Owner-Override-91";
        var ownerId = str(owner, "id");
        String pinRow = "SELECT pin_hash FROM pos_manager_pins WHERE tenant_id=? AND user_id=?";
        assertThat(passwords.matches(CakeRBakersDemoSeed.PIN, str(row(pinRow, tenant, ownerId), "pin_hash")))
                .isTrue();
        new DemoAccounts(
                        s,
                        passwords,
                        new DemoAccounts.Overrides(null, null, ownerSecret, null, null, "482916"),
                        Set.of("cakerbakers-owner"))
                .applyClient();
        assertThat(passwords.matches("482916", str(row(pinRow, tenant, ownerId), "pin_hash")))
                .isTrue();
        mvc.perform(get("/api/auth/me").session(login(DemoAccounts.CLIENT_OWNER_EMAIL, ownerSecret)))
                .andExpect(jsonPath("$.tenant.id").value(tenant));

        // Back to the defaults for the classes sharing this database.
        new DemoAccounts(
                        s,
                        passwords,
                        new DemoAccounts.Overrides(null, null, null, null, null, CakeRBakersDemoSeed.PIN),
                        Set.of("cakerbakers-owner"))
                .applyClient();
        assertThat(passwords.matches(CakeRBakersDemoSeed.PIN, str(row(pinRow, tenant, ownerId), "pin_hash")))
                .isTrue();
        login(DemoAccounts.CLIENT_OWNER_EMAIL, "CakeR-Owner-2026");
    }
}
