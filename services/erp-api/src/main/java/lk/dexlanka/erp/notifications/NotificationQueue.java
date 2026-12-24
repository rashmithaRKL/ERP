package lk.dexlanka.erp.notifications;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.dexlanka.erp.jobs.BackgroundJobQueue;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Puts a message in the delivery log and hands it to the {@code NOTIFY_SEND} job, in the caller's transaction and
 * workspace context. One message per event, channel, source and recipient ({@code dedupe_key}): asking again returns
 * the first. A message that cannot go (no or an invalid address, an opted-out customer, a channel without a provider)
 * is logged as SKIPPED with the reason and never reaches a provider.
 */
@Service
public class NotificationQueue {
    static final String SEND_KIND = "NOTIFY_SEND";
    static final int JOB_ATTEMPTS = 3;
    static final int MAX_ATTEMPTS = 5;

    /** What to send. {@code dedupe} identifies the source occurrence (e.g. {@code pickup:<id>:ready}). */
    public record Request(
            NotificationEvent event,
            Channel channel,
            String address,
            String partnerId,
            String language,
            Map<String, String> values,
            String sourceType,
            String sourceId,
            String sourceRef,
            String dedupe,
            String createdBy) {}

    private final JdbcTemplate db;
    private final NotificationSettings settings;
    private final NotificationChannels channels;
    private final BackgroundJobQueue jobs;
    private final ObjectMapper json;

    NotificationQueue(
            JdbcTemplate db,
            NotificationSettings settings,
            NotificationChannels channels,
            BackgroundJobQueue jobs,
            ObjectMapper json) {
        this.db = db;
        this.settings = settings;
        this.channels = channels;
        this.jobs = jobs;
        this.json = json;
    }

    /** {@code {id, status, statusReason, recipient, duplicate}}; {@code recipient} is masked. */
    @Transactional(propagation = Propagation.MANDATORY)
    public Map<String, Object> enqueue(String tenant, Request r) {
        var event = r.event();
        var channel = r.channel();
        if (!event.channels().contains(channel))
            throw new IllegalArgumentException(event + " is not sent by " + channel);
        String raw = r.address() == null ? "" : r.address().strip();
        String address = Addresses.forChannel(channel, raw);
        String hash = Addresses.hash(tenant, address != null ? address : raw);
        String dedupe = event.name() + ":" + channel.name() + ":" + r.dedupe() + ":" + hash.substring(0, 16);
        var existing = find(tenant, dedupe);
        if (existing != null) return existing;

        var st = settings.settings(tenant);
        String language = r.language() != null && Templates.LANGUAGES.contains(r.language())
                ? r.language()
                : settings.language(tenant, r.partnerId(), st);
        var values = new HashMap<String, String>();
        values.put("shop", st.shop());
        if (r.values() != null) r.values().forEach((k, v) -> values.put(k, v == null ? "" : v));
        var template = settings.template(tenant, event, channel.format(), language);
        String subject = clip(Templates.render(template.subject(), values), 300);
        String body = clip(Templates.render(template.body(), values), channel == Channel.EMAIL ? 6000 : 1600);
        String whatsapp = channel == Channel.WHATSAPP ? settings.whatsappTemplate(tenant, event, language) : null;
        List<String> parameters = whatsapp == null ? null : Templates.parameters(template.body(), values);

        String status = "QUEUED";
        String reason = null;
        if (address == null) {
            status = "SKIPPED";
            reason = raw.isEmpty() ? "NO_RECIPIENT" : "INVALID_ADDRESS";
        } else if (event.audience() == NotificationEvent.Audience.CUSTOMER && optedOut(tenant, hash)) {
            status = "SKIPPED";
            reason = "OPTED_OUT";
        } else if (!channels.ready(channel)) {
            status = "SKIPPED";
            reason = "NOT_CONFIGURED";
        }
        boolean queued = status.equals("QUEUED");
        String id = Store.id();
        var inserted = db.queryForList(
                """
                INSERT INTO notification_messages(id,tenant_id,event_key,channel,audience,source_type,source_id,source_ref,
                    dedupe_key,partner_id,recipient,recipient_hash,recipient_masked,language,subject,body,whatsapp_template,
                    template_values,sensitive,status,status_reason,max_attempts,next_attempt_at,provider,created_by,
                    finished_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,CAST(? AS jsonb),?,?,?,?,?,?,?,?)
                ON CONFLICT (tenant_id,dedupe_key) DO NOTHING RETURNING id
                """,
                String.class,
                id,
                tenant,
                event.name(),
                channel.name(),
                event.audience().name(),
                r.sourceType(),
                clip(r.sourceId(), 120),
                clip(r.sourceRef(), 120),
                clip(dedupe, 300),
                r.partnerId(),
                queued ? address : null,
                hash,
                Addresses.mask(address != null ? address : raw.isEmpty() ? null : "?"),
                language,
                queued ? subject : null,
                queued ? body : null,
                queued ? whatsapp : null,
                queued && parameters != null ? json.valueToTree(parameters).toString() : null,
                event.sensitive(),
                status,
                reason,
                MAX_ATTEMPTS,
                queued ? java.sql.Timestamp.from(Instant.now()) : null,
                channels.providerName(channel),
                r.createdBy(),
                queued ? null : java.sql.Timestamp.from(Instant.now()));
        if (inserted.isEmpty()) return find(tenant, dedupe);
        if (queued) schedule(tenant, id, "1", Instant.now());
        var out = new LinkedHashMap<String, Object>();
        out.put("id", id);
        out.put("status", status);
        out.put("statusReason", reason);
        out.put("recipient", Addresses.mask(address));
        out.put("channel", channel.name());
        out.put("duplicate", false);
        return out;
    }

    /** The channels an event is switched on for and whose provider is ready, in channel order. */
    public List<Channel> available(String tenant, NotificationEvent event) {
        return settings.enabled(tenant, event).stream().filter(channels::ready).toList();
    }

    void schedule(String tenant, String messageId, String step, Instant due) {
        jobs.enqueue(
                tenant,
                SEND_KIND,
                messageId + ":" + step,
                json.createObjectNode().put("messageId", messageId),
                due,
                JOB_ATTEMPTS);
    }

    boolean optedOut(String tenant, String hash) {
        return !db.queryForList(
                        "SELECT 1 FROM notification_opt_outs WHERE tenant_id=? AND address_hash=?",
                        Integer.class,
                        tenant,
                        hash)
                .isEmpty();
    }

    private Map<String, Object> find(String tenant, String dedupe) {
        var rows = db.queryForList(
                "SELECT id,status,status_reason,recipient_masked,channel FROM notification_messages WHERE tenant_id=? AND dedupe_key=?",
                tenant,
                clip(dedupe, 300));
        if (rows.isEmpty()) return null;
        var r = rows.getFirst();
        var out = new LinkedHashMap<String, Object>();
        out.put("id", r.get("id"));
        out.put("status", r.get("status"));
        out.put("statusReason", r.get("status_reason"));
        out.put("recipient", r.get("recipient_masked"));
        out.put("channel", r.get("channel"));
        out.put("duplicate", true);
        return out;
    }

    static String clip(String s, int max) {
        if (s == null) return null;
        if (s.length() <= max) return s;
        int end = max - 1;
        if (Character.isHighSurrogate(s.charAt(end - 1))) end--;
        return s.substring(0, end) + "…";
    }
}
