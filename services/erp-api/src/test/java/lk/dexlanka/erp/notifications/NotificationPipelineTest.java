package lk.dexlanka.erp.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import lk.dexlanka.erp.IntegrationTestBase;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.notifications.Senders.DeliveryFailure;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * V124 delivery pipeline: the queue and the NOTIFY_SEND job in the message's workspace context (fails closed without
 * one), the development inbox, retries with backoff, permanent failures, idempotency per event and recipient,
 * opt-outs, the hourly limit and the minimal log (no address or text once final).
 */
class NotificationPipelineTest extends IntegrationTestBase {
    @Autowired
    NotificationQueue queue;

    @Autowired
    NotificationSendJob job;

    @Autowired
    NotificationChannels channels;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    AccountMail accountMail;

    Actor admin;

    @BeforeEach
    void workspace() {
        admin = createUser(createTenant("Pipeline Bakery").id(), "ADMIN");
    }

    @AfterEach
    void providers() {
        channels.override(null, null);
    }

    private Map<String, Object> enqueue(String tenant, String phone, String dedupe) {
        return TenantContext.call(
                tenant,
                () -> new TransactionTemplate(transactions)
                        .execute(status -> queue.enqueue(
                                tenant,
                                new NotificationQueue.Request(
                                        NotificationEvent.CAKE_ORDER_READY,
                                        Channel.SMS,
                                        phone,
                                        null,
                                        null,
                                        Map.of("customer", "Nethmi", "order", "CK-1", "balance", "500.00"),
                                        "POS_PICKUP",
                                        "p1",
                                        "CK-1",
                                        dedupe,
                                        null))));
    }

    private Map<String, Object> held(String tenant, String phone, String dedupe) {
        var m = enqueue(tenant, phone, dedupe);
        hold(tenant);
        return m;
    }

    /** The scheduled worker leaves this workspace's send jobs to the test (it sends them explicitly). */
    private void hold(String tenant) {
        update(
                "UPDATE background_jobs SET next_action_at=now() + interval '1 hour' WHERE tenant_id=? AND kind=? AND status='QUEUED'",
                tenant,
                NotificationQueue.SEND_KIND);
    }

    private void send(String tenant, String id) {
        hold(tenant);
        TenantContext.run(
                tenant, () -> new TransactionTemplate(transactions).executeWithoutResult(s -> job.send(tenant, id)));
    }

    private Map<String, Object> message(String id) {
        return row("SELECT * FROM notification_messages WHERE id=?", id);
    }

    @Test
    void aQueuedMessageIsSentOnceToTheDevelopmentInboxAndKeepsNoTextAfterwards() {
        var first = held(admin.tenant(), "077 123 4567", "pickup:p1:ready");
        assertThat(first).containsEntry("status", "QUEUED").containsEntry("recipient", "+9477•••567");
        String id = str(first, "id");
        var again = enqueue(admin.tenant(), "+94771234567", "pickup:p1:ready");
        assertThat(again).containsEntry("id", id).containsEntry("duplicate", true);
        assertThat(count(
                        "SELECT COUNT(*) FROM background_jobs WHERE tenant_id=? AND kind='NOTIFY_SEND'",
                        admin.tenant()))
                .isEqualTo(1);

        send(admin.tenant(), id);
        send(admin.tenant(), id);
        var m = message(id);
        assertThat(m)
                .containsEntry("status", "SENT")
                .containsEntry("attempts", 1)
                .containsEntry("provider", "dev")
                .containsEntry("recipient", null)
                .containsEntry("body", null);
        assertThat(str(m, "provider_message_id")).startsWith("dev-sms-");
        var inbox = rows("SELECT * FROM notification_dev_inbox WHERE tenant_id=?", admin.tenant());
        assertThat(inbox).hasSize(1);
        assertThat(inbox.getFirst())
                .containsEntry("recipient", "+94771234567")
                .containsEntry("sender", null)
                .containsEntry("message_id", id);
        assertThat(str(inbox.getFirst(), "body"))
                .isEqualTo(
                        "Pipeline Bakery: Hi Nethmi, your cake CK-1 is ready for pickup. Balance due Rs. 500.00. See you soon!");
        // A final message never changes again (V124 trigger).
        assertThatThrownBy(() -> update("UPDATE notification_messages SET status='FAILED' WHERE id=?", id))
                .hasMessageContaining("final");
    }

    @Test
    void retryableFailuresBackOffUntilTheLastAttemptThenFail() {
        var calls = new AtomicInteger();
        channels.override(Channel.SMS, new FakeSms(calls, new DeliveryFailure("HTTP_503", "Gateway busy", true)));
        String id = str(held(admin.tenant(), "0771234567", "retry"), "id");
        Instant before = Instant.now();
        send(admin.tenant(), id);
        var m = message(id);
        assertThat(m).containsEntry("status", "RETRYING").containsEntry("attempts", 1);
        assertThat(str(m, "last_error")).isEqualTo("HTTP_503: Gateway busy");
        Instant next = ((java.sql.Timestamp) m.get("next_attempt_at")).toInstant();
        assertThat(next).isBetween(before.plusSeconds(25), Instant.now().plusSeconds(35));
        assertThat(count(
                        "SELECT COUNT(*) FROM background_jobs WHERE tenant_id=? AND kind='NOTIFY_SEND' AND deduplication_key=?",
                        admin.tenant(),
                        id + ":2"))
                .isEqualTo(1);

        // An early job (the retry is not due) sends nothing.
        send(admin.tenant(), id);
        assertThat(calls).hasValue(1);
        for (int attempt = 2; attempt <= NotificationQueue.MAX_ATTEMPTS; attempt++) {
            update("UPDATE notification_messages SET next_attempt_at=now() - interval '1 second' WHERE id=?", id);
            send(admin.tenant(), id);
        }
        m = message(id);
        assertThat(calls).hasValue(NotificationQueue.MAX_ATTEMPTS);
        assertThat(m)
                .containsEntry("status", "FAILED")
                .containsEntry("status_reason", "HTTP_503")
                .containsEntry("attempts", NotificationQueue.MAX_ATTEMPTS)
                .containsEntry("recipient", null)
                .containsEntry("body", null);
        assertThat(m.get("finished_at")).isNotNull();
    }

    @Test
    void permanentFailuresFailAtOnceAndUnconfiguredChannelsAreSkipped() {
        var calls = new AtomicInteger();
        channels.override(Channel.SMS, new FakeSms(calls, new DeliveryFailure("HTTP_401", "Refused", false)));
        String id = str(held(admin.tenant(), "0771234567", "permanent"), "id");
        send(admin.tenant(), id);
        assertThat(message(id))
                .containsEntry("status", "FAILED")
                .containsEntry("status_reason", "HTTP_401")
                .containsEntry("attempts", 1);

        channels.override(Channel.SMS, new FakeSms(calls, null, false));
        assertThat(enqueue(admin.tenant(), "0771234567", "unconfigured"))
                .containsEntry("status", "SKIPPED")
                .containsEntry("statusReason", "NOT_CONFIGURED");
        assertThat(enqueue(admin.tenant(), "", "nobody"))
                .containsEntry("status", "SKIPPED")
                .containsEntry("statusReason", "NO_RECIPIENT");
        assertThat(enqueue(admin.tenant(), "011 234 5678", "landline"))
                .containsEntry("status", "SKIPPED")
                .containsEntry("statusReason", "INVALID_ADDRESS");
        assertThat(count(
                        "SELECT COUNT(*) FROM notification_messages WHERE tenant_id=? AND status='SKIPPED' AND body IS NULL AND recipient IS NULL",
                        admin.tenant()))
                .isEqualTo(3);
    }

    @Test
    void optedOutCustomersAreNeverMessaged() throws Exception {
        command(
                        admin,
                        "/api/admin/notifications/opt-outs",
                        new NotificationCommands.OptOut("077-123-4567", "Asked at the till"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status()
                        .isOk());
        assertThat(enqueue(admin.tenant(), "+94 77 123 4567", "opted"))
                .containsEntry("status", "SKIPPED")
                .containsEntry("statusReason", "OPTED_OUT");
        assertThat(count("SELECT COUNT(*) FROM notification_dev_inbox WHERE tenant_id=?", admin.tenant()))
                .isZero();
        // The opt-out keeps only a hash and the masked number.
        assertThat(row(
                        "SELECT address_masked,address_kind FROM notification_opt_outs WHERE tenant_id=?",
                        admin.tenant()))
                .containsEntry("address_masked", "+9477•••567")
                .containsEntry("address_kind", "PHONE");
    }

    @Test
    void theHourlyLimitDefersMessagesWithoutUsingAnAttempt() {
        update("""
                INSERT INTO notification_settings(tenant_id,sms_hourly_limit,updated_at) VALUES(?,1,now())
                """, admin.tenant());
        String first = str(held(admin.tenant(), "0771234567", "limit-1"), "id");
        String second = str(held(admin.tenant(), "0771234568", "limit-2"), "id");
        send(admin.tenant(), first);
        send(admin.tenant(), second);
        assertThat(message(first)).containsEntry("status", "SENT");
        var waiting = message(second);
        assertThat(waiting)
                .containsEntry("status", "QUEUED")
                .containsEntry("attempts", 0)
                .containsEntry("deferrals", 1);
        Instant next = ((java.sql.Timestamp) waiting.get("next_attempt_at")).toInstant();
        assertThat(next).isAfter(Instant.now().plusSeconds(3500));
        assertThat(count(
                        "SELECT COUNT(*) FROM background_jobs WHERE tenant_id=? AND deduplication_key=?",
                        admin.tenant(),
                        second + ":w1"))
                .isEqualTo(1);
    }

    @Test
    void sendingNeedsTheMessagesWorkspaceContextAndFailsClosedWithoutIt() {
        var other = createUser(createTenant("Other Bakery").id(), "ADMIN");
        String mine = str(held(admin.tenant(), "0771234567", "mine"), "id");
        String theirs = str(held(other.tenant(), "0771234567", "theirs"), "id");

        // No workspace context: refused before any read, and the database itself refuses the table (V120, 42501).
        assertThatThrownBy(() ->
                        new TransactionTemplate(transactions).executeWithoutResult(s -> job.send(admin.tenant(), mine)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TransactionTemplate(transactions)
                        .executeWithoutResult(status -> s.db().queryForList("SELECT id FROM notification_messages")))
                .hasStackTraceContaining("No workspace context");

        // A job of one workspace naming another workspace's message finds nothing and sends nothing.
        TenantContext.run(
                admin.tenant(),
                () -> new TransactionTemplate(transactions)
                        .executeWithoutResult(status -> job.run(new BackgroundJob(
                                java.util.UUID.randomUUID(),
                                admin.tenant(),
                                NotificationQueue.SEND_KIND,
                                new com.fasterxml.jackson.databind.ObjectMapper()
                                        .createObjectNode()
                                        .put("messageId", theirs),
                                1))));
        assertThat(message(theirs)).containsEntry("status", "QUEUED").containsEntry("attempts", 0);
        assertThat(message(mine)).containsEntry("status", "QUEUED");
        assertThat(count(
                        "SELECT COUNT(*) FROM notification_dev_inbox WHERE tenant_id IN (?,?)",
                        admin.tenant(),
                        other.tenant()))
                .isZero();
    }

    @Test
    void accountEmailsAreSensitiveAndForgetTheLinkOnceSent() {
        var mail = TenantContext.call(
                admin.tenant(),
                () -> new TransactionTemplate(transactions)
                        .execute(status -> accountMail.passwordReset(
                                admin.tenant(),
                                "kasun@example.lk",
                                "Kasun",
                                "Pipeline Bakery",
                                "https://erp.example.lk/reset#token=secret-token",
                                Instant.parse("2026-12-26T08:35:00Z"),
                                "reset-1")));
        String id = str(mail, "id");
        assertThat(message(id)).containsEntry("sensitive", true).containsEntry("channel", "EMAIL");
        send(admin.tenant(), id);
        var m = message(id);
        assertThat(m)
                .containsEntry("status", "SENT")
                .containsEntry("subject", null)
                .containsEntry("body", null);
        assertThat(str(row("SELECT body FROM notification_dev_inbox WHERE message_id=?", id), "body"))
                .contains("https://erp.example.lk/reset#token=secret-token")
                .contains("26 Dec 2026, 2:05 PM");
    }

    /** A provider double: fails with {@code failure} (or succeeds when null); {@code configured} false = not set up. */
    private record FakeSms(AtomicInteger calls, DeliveryFailure failure, boolean configured)
            implements Senders.SmsSender {
        FakeSms(AtomicInteger calls, DeliveryFailure failure) {
            this(calls, failure, true);
        }

        @Override
        public String provider() {
            return "fake";
        }

        @Override
        public String detail() {
            return "Fake gateway";
        }

        @Override
        public Senders.Sent send(Senders.Text message) throws DeliveryFailure {
            calls.incrementAndGet();
            if (failure != null) throw failure;
            return new Senders.Sent("fake-" + calls.get());
        }
    }
}
