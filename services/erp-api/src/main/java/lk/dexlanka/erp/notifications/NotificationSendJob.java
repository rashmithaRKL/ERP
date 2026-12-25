package lk.dexlanka.erp.notifications;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.jobs.BackgroundJob;
import lk.dexlanka.erp.jobs.BackgroundJobHandler;
import lk.dexlanka.erp.notifications.Senders.DeliveryFailure;
import lk.dexlanka.erp.notifications.Senders.Sent;
import lk.dexlanka.erp.platform.Store;
import lk.dexlanka.erp.platform.TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * {@code NOTIFY_SEND}: sends one queued message. The job queue runs it in the message's workspace context (MB-1e), so
 * a job naming another workspace's message finds nothing; without a context the first read fails closed (V120).
 *
 * <p>Per workspace and channel at most the configured number of messages leave per hour; a message over the limit
 * waits (without using an attempt) and fails after a day of waiting. A provider failure is retried after 30 seconds,
 * 2, 10 and 30 minutes when the provider says it may succeed later, up to {@link NotificationQueue#MAX_ATTEMPTS}
 * attempts; anything else fails the message at once. A final message keeps no address and no text.
 */
@Component
class NotificationSendJob implements BackgroundJobHandler {
    static final List<Duration> BACKOFF =
            List.of(Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10), Duration.ofMinutes(30));
    static final Duration MAX_WAIT = Duration.ofHours(24);

    private final JdbcTemplate db;
    private final NotificationChannels channels;
    private final NotificationSettings settings;
    private final NotificationQueue queue;
    private final ObjectMapper json;

    NotificationSendJob(
            JdbcTemplate db,
            NotificationChannels channels,
            NotificationSettings settings,
            NotificationQueue queue,
            ObjectMapper json) {
        this.db = db;
        this.channels = channels;
        this.settings = settings;
        this.queue = queue;
        this.json = json;
    }

    @Override
    public String kind() {
        return NotificationQueue.SEND_KIND;
    }

    @Override
    public void run(BackgroundJob job) {
        send(job.tenantId(), job.payload().path("messageId").asText(""));
    }

    /** Sends the message if it is due; the caller's transaction holds the message row until it commits. */
    void send(String tenant, String messageId) {
        if (!tenant.equals(TenantContext.current())) throw new IllegalStateException("No workspace context");
        var rows = db.queryForList(
                "SELECT * FROM notification_messages WHERE tenant_id=? AND id=? FOR UPDATE", tenant, messageId);
        if (rows.isEmpty()) return;
        var m = rows.getFirst();
        if (m.get("finished_at") != null) return;
        Instant due = instant(m.get("next_attempt_at"));
        if (due != null && due.isAfter(Instant.now().plusSeconds(1))) return;

        var channel = Channel.valueOf(Store.str(m, "channel"));
        var st = settings.settings(tenant);
        db.query("SELECT pg_advisory_xact_lock(hashtext(?),hashtext(?))", rs -> {}, tenant, "notify:" + channel);
        var window = db.queryForMap("""
                SELECT COUNT(*) AS sent, MIN(sent_at) AS oldest FROM notification_messages
                WHERE tenant_id=? AND channel=? AND status='SENT' AND sent_at > clock_timestamp() - interval '1 hour'
                """, tenant, channel.name());
        if (((Number) window.get("sent")).intValue() >= st.limit(channel)) {
            wait(tenant, m, instant(window.get("oldest")));
            return;
        }

        int attempts = ((Number) m.get("attempts")).intValue() + 1;
        try {
            Sent sent = deliver(tenant, channel, m, st);
            db.update(
                    """
                    UPDATE notification_messages SET status='SENT',status_reason=NULL,attempts=?,provider=?,
                        provider_message_id=?,last_error=NULL,sent_at=clock_timestamp(),finished_at=clock_timestamp(),
                        next_attempt_at=NULL,recipient=NULL,body=NULL,subject=CASE WHEN sensitive THEN NULL ELSE subject END,
                        template_values=NULL,updated_at=clock_timestamp()
                    WHERE tenant_id=? AND id=?
                    """,
                    attempts,
                    channels.providerName(channel),
                    NotificationQueue.clip(sent.providerMessageId(), 200),
                    tenant,
                    messageId);
        } catch (DeliveryFailure failure) {
            String error = NotificationQueue.clip(failure.code() + ": " + failure.getMessage(), 300);
            int max = ((Number) m.get("max_attempts")).intValue();
            if (failure.retryable() && attempts < max) {
                Instant next = Instant.now().plus(BACKOFF.get(Math.min(attempts, BACKOFF.size()) - 1));
                db.update(
                        """
                        UPDATE notification_messages SET status='RETRYING',attempts=?,last_error=?,next_attempt_at=?,
                            provider=?,updated_at=clock_timestamp()
                        WHERE tenant_id=? AND id=?
                        """, attempts, error, Timestamp.from(next), channels.providerName(channel), tenant, messageId);
                queue.schedule(tenant, messageId, String.valueOf(attempts + 1), next);
            } else {
                finish(tenant, messageId, "FAILED", reason(failure.code()), attempts, error);
            }
        }
    }

    private Sent deliver(String tenant, Channel channel, Map<String, Object> m, NotificationSettings.Settings st)
            throws DeliveryFailure {
        String id = Store.str(m, "id");
        if (channel == Channel.EMAIL)
            return channels.send(new Senders.Email(
                    id,
                    tenant,
                    Store.str(m, "recipient"),
                    st.shop(),
                    st.replyTo(),
                    Store.str(m, "subject"),
                    Store.str(m, "body")));
        String senderId =
                st.smsSenderId() == null || st.smsSenderId().isBlank() ? channels.defaultSenderId() : st.smsSenderId();
        return channels.send(
                channel,
                new Senders.Text(
                        id,
                        tenant,
                        Store.str(m, "recipient"),
                        senderId,
                        Store.str(m, "body"),
                        (String) m.get("whatsapp_template"),
                        Store.str(m, "language"),
                        parameters(m.get("template_values"))));
    }

    /** Over the hourly limit: wait until the oldest message of the window is an hour old, without using an attempt. */
    private void wait(String tenant, Map<String, Object> m, Instant oldest) {
        String id = Store.str(m, "id");
        Instant created = instant(m.get("created_at"));
        if (created != null && created.plus(MAX_WAIT).isBefore(Instant.now())) {
            finish(
                    tenant,
                    id,
                    "FAILED",
                    "RATE_LIMITED",
                    ((Number) m.get("attempts")).intValue(),
                    "RATE_LIMITED: over the hourly limit for a day");
            return;
        }
        Instant next = (oldest == null ? Instant.now() : oldest.plus(Duration.ofHours(1))).plusSeconds(5);
        int deferrals = ((Number) m.get("deferrals")).intValue() + 1;
        db.update("""
                UPDATE notification_messages SET deferrals=?,next_attempt_at=?,last_error='RATE_LIMITED: waiting for the hourly limit',
                    updated_at=clock_timestamp()
                WHERE tenant_id=? AND id=?
                """, deferrals, Timestamp.from(next), tenant, id);
        queue.schedule(tenant, id, "w" + deferrals, next);
    }

    private void finish(String tenant, String id, String status, String reason, int attempts, String error) {
        db.update("""
                UPDATE notification_messages SET status=?,status_reason=?,attempts=?,last_error=?,finished_at=clock_timestamp(),
                    next_attempt_at=NULL,recipient=NULL,body=NULL,subject=CASE WHEN sensitive THEN NULL ELSE subject END,
                    template_values=NULL,updated_at=clock_timestamp()
                WHERE tenant_id=? AND id=?
                """, status, reason, attempts, error, tenant, id);
    }

    private List<String> parameters(Object stored) {
        if (stored == null) return List.of();
        try {
            JsonNode node = json.readTree(stored.toString());
            var out = new ArrayList<String>();
            node.forEach(v -> out.add(v.asText()));
            return out;
        } catch (Exception e) {
            return List.of();
        }
    }

    static String reason(String code) {
        String c = code == null ? "" : code.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
        if (c.isEmpty() || !Character.isLetter(c.charAt(0))) c = "PROVIDER_" + c;
        if (c.length() < 2) c = "PROVIDER_ERROR";
        return c.length() > 41 ? c.substring(0, 41) : c;
    }

    private static Instant instant(Object v) {
        if (v instanceof Timestamp t) return t.toInstant();
        if (v instanceof OffsetDateTime o) return o.toInstant();
        if (v instanceof Instant i) return i;
        return null;
    }
}
