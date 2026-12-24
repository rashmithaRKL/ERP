package lk.dexlanka.erp.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V124 Administration → Notifications: who may use it, settings and switches, templates with preview, test sends, the
 * delivery log and its filters, the development inbox, opt-outs, a customer's message settings, the owner's daily
 * summary (its figures and its daily job), and workspace isolation.
 */
class NotificationAdminTest extends IntegrationTestBase {
    private static final String BASE = "/api/admin/notifications";

    @Autowired
    NotificationDailyJob daily;

    @Autowired
    PlatformTransactionManager transactions;

    Actor admin;
    Actor sales;
    Actor planner;
    Actor cashier;

    @BeforeEach
    void workspace() {
        String tenant = createTenant("Admin Bakery").id();
        admin = createUser(tenant, "ADMIN");
        sales = createUser(tenant, "SALES");
        planner = createUser(tenant, "PLANNER");
        cashier = createUser(tenant, "CASHIER");
    }

    private Map<String, Object> ok(Actor a, String path, Object body) throws Exception {
        return json(command(a, path, body).andExpect(status().isOk()));
    }

    private Map<String, Object> get(Actor a, String path) throws Exception {
        return json(query(a, path).andExpect(status().isOk()));
    }

    private NotificationCommands.SaveSettings settings(int version, String summary) {
        return new NotificationCommands.SaveSettings(
                "Admin Bakery",
                "AdminBake",
                "shop@example.lk",
                "si",
                "077 999 1234",
                "owner@example.lk",
                summary,
                "09:30",
                100,
                100,
                300,
                version);
    }

    @Test
    void onlyAdministratorsUseTheCentreAndSalesKeepsCustomerSettings() throws Exception {
        for (Actor a : List.of(sales, planner, cashier)) {
            query(a, BASE).andExpect(status().isForbidden());
            query(a, BASE + "/messages").andExpect(status().isForbidden());
            command(a, BASE + "/settings", settings(0, "21:00")).andExpect(status().isForbidden());
            command(a, BASE + "/events/CAKE_ORDER_READY", new NotificationCommands.SaveEvent(List.of("SMS")))
                    .andExpect(status().isForbidden());
            command(a, BASE + "/test", new NotificationCommands.TestSend("SMS", "0771234567", null))
                    .andExpect(status().isForbidden());
        }
        String customer = customer("0771234567", "nethmi@example.lk");
        query(planner, "/api/partners/" + customer + "/messaging").andExpect(status().isForbidden());
        query(cashier, "/api/partners/" + customer + "/messaging").andExpect(status().isForbidden());
        command(
                        planner,
                        "/api/partners/" + customer + "/messaging",
                        new NotificationCommands.CustomerMessaging(true, false, null))
                .andExpect(status().isForbidden());
        assertThat(get(sales, "/api/partners/" + customer + "/messaging"))
                .containsEntry("phone", "+9477•••567")
                .containsEntry("phoneOptOut", false);
    }

    @Test
    void overviewShowsChannelStatusWithoutSecretsAndSettingsSaveWithVersions() throws Exception {
        var overview = get(admin, BASE);
        assertThat(overview).containsEntry("devInbox", true);
        assertThat(list(overview, "channels"))
                .extracting(c -> c.get("channel") + ":" + c.get("provider") + ":" + c.get("ready"))
                .containsExactly("SMS:dev:true", "WHATSAPP:dev:true", "EMAIL:dev:true");
        assertThat(list(overview, "events")).hasSize(NotificationEvent.values().length);
        assertThat(list(overview, "events").stream()
                        .filter(e -> e.get("key").equals("CAKE_ORDER_READY"))
                        .findFirst())
                .get()
                .satisfies(e -> assertThat(e.get("enabled")).asList().isEmpty());

        ok(admin, BASE + "/settings", settings(0, "20:30"));
        command(admin, BASE + "/settings", settings(0, "20:30")).andExpect(status().isConflict());
        var bad = new NotificationCommands.SaveSettings(
                null, "Cake*Bake", null, "en", null, null, "21:00", "10:00", 1, 1, 1, 1);
        command(admin, BASE + "/settings", bad).andExpect(status().isConflict());
        var landline = new NotificationCommands.SaveSettings(
                null, null, null, "en", "011 234 5678", null, "21:00", "10:00", 1, 1, 1, 1);
        command(admin, BASE + "/settings", landline).andExpect(status().isConflict());
        var saved = map(get(admin, BASE), "settings");
        assertThat(saved.get("ownerPhone")).isEqualTo("+94779991234");
        assertThat(saved.get("smsSenderId")).isEqualTo("AdminBake");
        assertThat(saved.get("summaryTime")).isEqualTo("20:30");
        assertThat(saved.get("defaultLanguage")).isEqualTo("si");
        assertThat(saved.get("version")).isEqualTo(1);
        assertThat(row(
                        "SELECT action FROM audit_events WHERE tenant_id=? AND action='NOTIFY_SETTINGS_SAVED'",
                        admin.tenant()))
                .isNotEmpty();
    }

    @Test
    void templatesValidateVariablesPreviewInEveryLanguageAndResetToTheBuiltIn() throws Exception {
        String path = BASE + "/templates/CAKE_ORDER_READY/TEXT/ta";
        command(admin, path, new NotificationCommands.SaveTemplate(null, "Hi {{name}}", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("{{name}}")));
        command(
                        admin,
                        BASE + "/templates/CAKE_ORDER_READY/EMAIL/en",
                        new NotificationCommands.SaveTemplate("S", "B", null))
                .andExpect(status().isConflict());
        ok(admin, path, new NotificationCommands.SaveTemplate(null, "{{shop}}: {{order}} தயார்", "cake_ready_ta"));
        var templates = list(get(admin, BASE + "/templates"), "items");
        var ta = templates.stream()
                .filter(t -> t.get("event").equals("CAKE_ORDER_READY")
                        && t.get("language").equals("ta"))
                .findFirst()
                .orElseThrow();
        assertThat(ta).containsEntry("custom", true).containsEntry("whatsappTemplate", "cake_ready_ta");
        assertThat(templates).hasSizeGreaterThan(30);

        var preview = ok(
                admin,
                BASE + "/preview",
                new NotificationCommands.Preview("CAKE_ORDER_READY", "TEXT", null, "{{shop}}: {{order}} தயார்"));
        assertThat(preview)
                .containsEntry("body", "Admin Bakery: CK-000123 தயார்")
                .containsEntry("problem", null);
        assertThat(map(preview, "sms")).containsEntry("unicode", true).containsEntry("segments", 1);
        var problem = ok(
                admin,
                BASE + "/preview",
                new NotificationCommands.Preview("CAKE_ORDER_READY", "TEXT", null, "{{nope}}"));
        assertThat(str(problem, "problem")).contains("{{nope}}");

        ok(admin, path + "/reset", null);
        command(admin, path + "/reset", null).andExpect(status().isConflict());
        assertThat(count("SELECT COUNT(*) FROM notification_templates WHERE tenant_id=?", admin.tenant()))
                .isZero();
    }

    @Test
    void theDeliveryLogFiltersAndPagesAndTheInboxShowsWhatWasSent() throws Exception {
        ok(admin, BASE + "/test", new NotificationCommands.TestSend("SMS", "077 123 4567", "si"));
        ok(admin, BASE + "/test", new NotificationCommands.TestSend("EMAIL", "owner@example.lk", null));
        ok(admin, BASE + "/test", new NotificationCommands.TestSend("WHATSAPP", "0711112222", null));
        command(admin, BASE + "/test", new NotificationCommands.TestSend("SMS", "011 234 5678", null))
                .andExpect(status().isConflict());
        command(admin, BASE + "/test", new NotificationCommands.TestSend("FAX", "0771234567", null))
                .andExpect(status().isConflict());
        deliver(admin.tenant());

        var all = get(admin, BASE + "/messages?limit=2");
        assertThat(list(all, "items")).hasSize(2);
        assertThat(str(all, "next")).isNotEmpty();
        var rest = get(admin, BASE + "/messages?limit=2&before=" + str(all, "next"));
        assertThat(list(rest, "items")).hasSize(1);
        assertThat(list(get(admin, BASE + "/messages?channel=EMAIL"), "items"))
                .singleElement()
                .satisfies(m -> assertThat(m)
                        .containsEntry("recipient_masked", "o•••@example.lk")
                        .containsEntry("status", "SENT")
                        .containsEntry("event_label", "Test message")
                        .doesNotContainKey("body")
                        .doesNotContainKey("recipient"));
        assertThat(list(get(admin, BASE + "/messages?status=SENT&event=TEST_MESSAGE"), "items"))
                .hasSize(3);
        assertThat(list(get(admin, BASE + "/messages?q=567"), "items")).hasSize(1);
        assertThat(list(get(admin, BASE + "/messages?status=FAILED"), "items")).isEmpty();
        String today = Store.today().toString();
        assertThat(list(get(admin, BASE + "/messages?from=" + today + "&to=" + today), "items"))
                .hasSize(3);
        query(admin, BASE + "/messages?status=LOST").andExpect(status().isConflict());
        query(admin, BASE + "/messages?from=2026-13-01").andExpect(status().isBadRequest());

        var inbox = list(get(admin, BASE + "/inbox?channel=SMS"), "items");
        assertThat(inbox).singleElement().satisfies(m -> {
            assertThat(m).containsEntry("recipient", "+94771234567").containsEntry("sender", null);
            assertThat(str(m, "body")).contains("පරීක්ෂණ");
        });
        assertThat(count(
                        "SELECT COUNT(*) FROM audit_events WHERE tenant_id=? AND action='NOTIFY_TEST_SENT'",
                        admin.tenant()))
                .isEqualTo(3);
        assertThat(str(
                        row(
                                "SELECT detail FROM audit_events WHERE tenant_id=? AND action='NOTIFY_TEST_SENT' AND detail LIKE 'SMS%'",
                                admin.tenant()),
                        "detail"))
                .contains("+9477•••567")
                .doesNotContain("1234567");
    }

    @Test
    void workspacesSeeOnlyTheirOwnMessagesOptOutsAndInbox() throws Exception {
        var other = createUser(createTenant("Other Bakery").id(), "ADMIN");
        ok(admin, BASE + "/test", new NotificationCommands.TestSend("SMS", "0771234567", null));
        var optOut = ok(admin, BASE + "/opt-outs", new NotificationCommands.OptOut("0779998888", null));
        command(admin, BASE + "/opt-outs", new NotificationCommands.OptOut("077 999 8888", null))
                .andExpect(status().isConflict());
        deliver(admin.tenant());
        assertThat(list(get(other, BASE + "/messages"), "items")).isEmpty();
        assertThat(list(get(other, BASE + "/inbox"), "items")).isEmpty();
        assertThat(list(get(other, BASE + "/opt-outs"), "items")).isEmpty();
        command(other, BASE + "/opt-outs/" + str(optOut, "id") + "/remove", null)
                .andExpect(status().isNotFound());
        assertThat(list(get(admin, BASE + "/opt-outs"), "items")).hasSize(1);
        ok(admin, BASE + "/opt-outs/" + str(optOut, "id") + "/remove", null);
        assertThat(list(get(admin, BASE + "/opt-outs"), "items")).isEmpty();
    }

    @Test
    void customersOptOutAndChooseTheirLanguage() throws Exception {
        String customer = customer("0771234567", "nethmi@example.lk");
        var saved = ok(
                sales,
                "/api/partners/" + customer + "/messaging",
                new NotificationCommands.CustomerMessaging(true, false, "ta"));
        assertThat(saved)
                .containsEntry("phoneOptOut", true)
                .containsEntry("emailOptOut", false)
                .containsEntry("language", "ta");
        assertThat(count(
                        "SELECT COUNT(*) FROM notification_opt_outs WHERE tenant_id=? AND partner_id=?",
                        admin.tenant(),
                        customer))
                .isEqualTo(1);
        ok(
                sales,
                "/api/partners/" + customer + "/messaging",
                new NotificationCommands.CustomerMessaging(false, true, null));
        assertThat(get(sales, "/api/partners/" + customer + "/messaging"))
                .containsEntry("phoneOptOut", false)
                .containsEntry("emailOptOut", true)
                .containsEntry("language", null);
        String noPhone = customer(null, null);
        command(
                        sales,
                        "/api/partners/" + noPhone + "/messaging",
                        new NotificationCommands.CustomerMessaging(true, false, null))
                .andExpect(status().isConflict());
        var other = createUser(createTenant("Other Bakery").id(), "SALES");
        query(other, "/api/partners/" + customer + "/messaging").andExpect(status().isNotFound());
    }

    @Test
    void theDailySummaryCountsTheDayAndItsJobRunsOnlyAtTheConfiguredTime() throws Exception {
        ok(admin, BASE + "/settings", settings(0, "21:00"));
        command(admin, BASE + "/summary", null).andExpect(status().isConflict());
        ok(admin, BASE + "/events/OWNER_DAILY_SUMMARY", new NotificationCommands.SaveEvent(List.of("SMS", "EMAIL")));
        command(admin, BASE + "/events/CAKE_ORDER_READY", new NotificationCommands.SaveEvent(List.of("EMAIL")))
                .andExpect(status().isConflict());
        command(admin, BASE + "/events/PASSWORD_RESET", new NotificationCommands.SaveEvent(List.of("EMAIL")))
                .andExpect(status().isConflict());
        command(admin, BASE + "/events/NO_SUCH_EVENT", new NotificationCommands.SaveEvent(List.of("SMS")))
                .andExpect(status().isNotFound());

        // The chain: one booked run at the configured time (summary), none for reminders (off).
        var booked = rows(
                "SELECT deduplication_key,payload::text AS payload FROM background_jobs WHERE tenant_id=? AND kind='NOTIFY_DAILY'",
                admin.tenant());
        assertThat(booked)
                .singleElement()
                .satisfies(j -> assertThat(str(j, "deduplication_key"))
                        .startsWith("SUMMARY:")
                        .endsWith(":21:00"));

        LocalDate today = Store.today();
        var figures = TenantContext.call(
                admin.tenant(),
                () -> new TransactionTemplate(transactions).execute(status -> daily.figures(admin.tenant(), today)));
        assertThat(figures)
                .containsEntry("sales", "0.00")
                .containsEntry("receipts", "0")
                .containsEntry("cash_difference", "0.00")
                .containsEntry("cakes_tomorrow", "0")
                .containsEntry("pending_transfers", "0")
                .containsKey("low_stock");

        var run = ok(admin, BASE + "/summary", null);
        assertThat(list(run, "messages")).hasSize(2);
        deliver(admin.tenant());
        var inbox = list(get(admin, BASE + "/inbox"), "items");
        assertThat(inbox).extracting(m -> m.get("channel")).containsExactlyInAnyOrder("SMS", "EMAIL");
        assertThat(inbox.stream()
                        .filter(m -> m.get("channel").equals("EMAIL"))
                        .findFirst()
                        .orElseThrow())
                .satisfies(m -> {
                    assertThat(m).containsEntry("recipient", "owner@example.lk");
                    // Sinhala, the workspace's default language.
                    assertThat(str(m, "subject")).contains("දින අවසාන සාරාංශය");
                });

        // A run booked for another time (the settings changed since) does nothing and books nothing.
        long before = count("SELECT COUNT(*) FROM notification_messages WHERE tenant_id=?", admin.tenant());
        var json = new ObjectMapper();
        TenantContext.run(
                admin.tenant(),
                () -> new TransactionTemplate(transactions)
                        .executeWithoutResult(status -> daily.run(new BackgroundJob(
                                java.util.UUID.randomUUID(),
                                admin.tenant(),
                                NotificationDailyJob.KIND,
                                json.createObjectNode()
                                        .put("task", "SUMMARY")
                                        .put("date", today.toString())
                                        .put("time", "06:15"),
                                1))));
        assertThat(count("SELECT COUNT(*) FROM notification_messages WHERE tenant_id=?", admin.tenant()))
                .isEqualTo(before);
        // The run at the configured time sends the day's summary once, however often it runs.
        for (int i = 0; i < 2; i++)
            TenantContext.run(
                    admin.tenant(),
                    () -> new TransactionTemplate(transactions)
                            .executeWithoutResult(status -> daily.run(new BackgroundJob(
                                    java.util.UUID.randomUUID(),
                                    admin.tenant(),
                                    NotificationDailyJob.KIND,
                                    json.createObjectNode()
                                            .put("task", "SUMMARY")
                                            .put("date", today.toString())
                                            .put("time", "21:00"),
                                    1))));
        assertThat(count("SELECT COUNT(*) FROM notification_messages WHERE tenant_id=?", admin.tenant()))
                .isEqualTo(before + 2);
    }

    /** Sends every queued message of the workspace now (the development provider). */
    private void deliver(String tenant) {
        update(
                "UPDATE background_jobs SET next_action_at=now() + interval '1 hour' WHERE tenant_id=? AND kind='NOTIFY_SEND' AND status='QUEUED'",
                tenant);
        for (var m : rows(
                "SELECT id FROM notification_messages WHERE tenant_id=? AND status='QUEUED' ORDER BY created_at",
                tenant)) NotificationTestSupport.send(context, tenant, str(m, "id"));
    }

    @Autowired
    org.springframework.context.ApplicationContext context;

    private String customer(String phone, String email) {
        String id = id();
        update(
                "INSERT INTO partners(id,tenant_id,name,type,phone,email) VALUES(?,?,'Nethmi Perera','CUSTOMER',?,?)",
                id,
                admin.tenant(),
                phone,
                email);
        return id;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> body, String key) {
        return (Map<String, Object>) body.get(key);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> body, String key) {
        return (List<Map<String, Object>>) body.get(key);
    }
}
