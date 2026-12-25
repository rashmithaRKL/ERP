package lk.dexlanka.erp.notifications;

import static lk.dexlanka.erp.platform.Store.require;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Actor;
import lk.dexlanka.erp.platform.Store;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Administration → Notifications reads (ADMIN): channel status (never a credential), settings, event switches,
 * templates, the delivery log (masked addresses, no message text), opt-outs and, in the demo and development only,
 * the development inbox. Plus a customer's message settings (SALES, ADMIN).
 */
@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class NotificationQuery {
    static final Set<String> STATUSES = Set.of("QUEUED", "RETRYING", "SENT", "FAILED", "SKIPPED");
    private static final String ZONE = "Asia/Colombo";

    private final Store s;
    private final NotificationSettings settings;
    private final NotificationChannels channels;
    private final NotificationService service;

    NotificationQuery(
            Store s, NotificationSettings settings, NotificationChannels channels, NotificationService service) {
        this.s = s;
        this.settings = settings;
        this.channels = channels;
        this.service = service;
    }

    public Map<String, Object> overview(Actor a) {
        a.allow();
        var st = settings.settings(a.tenant());
        var out = new LinkedHashMap<String, Object>();
        out.put("channels", channels.status());
        out.put("devInbox", channels.devInbox());
        var set = new LinkedHashMap<String, Object>();
        set.put("shop", st.shop());
        set.put("senderName", st.senderName());
        set.put("smsSenderId", st.smsSenderId());
        set.put("defaultSmsSenderId", channels.defaultSenderId().isEmpty() ? null : channels.defaultSenderId());
        set.put("replyTo", st.replyTo());
        set.put("defaultLanguage", st.defaultLanguage());
        set.put("ownerPhone", st.ownerPhone());
        set.put("ownerEmail", st.ownerEmail());
        set.put("summaryTime", DateTimeFormatter.ofPattern("HH:mm").format(st.summaryTime()));
        set.put("reminderTime", DateTimeFormatter.ofPattern("HH:mm").format(st.reminderTime()));
        set.put("smsHourlyLimit", st.limit(Channel.SMS));
        set.put("whatsappHourlyLimit", st.limit(Channel.WHATSAPP));
        set.put("emailHourlyLimit", st.limit(Channel.EMAIL));
        set.put("version", st.version());
        out.put("settings", set);
        var events = new ArrayList<Map<String, Object>>();
        for (NotificationEvent e : NotificationEvent.values()) {
            var row = new LinkedHashMap<String, Object>();
            row.put("key", e.name());
            row.put("label", e.label());
            row.put("description", e.description());
            row.put("audience", e.audience().name());
            row.put("toggleable", e.toggleable());
            row.put("channels", NotificationService.names(e.channels()));
            row.put("formats", List.copyOf(e.formats()));
            row.put("enabled", NotificationService.names(settings.enabled(a.tenant(), e)));
            row.put("variables", e.variables());
            events.add(row);
        }
        out.put("events", events);
        out.put(
                "languages",
                Templates.LANGUAGES.stream()
                        .map(l -> Map.of("code", l, "label", Templates.LANGUAGE_LABELS.get(l)))
                        .toList());
        out.put("last24h", s.one("""
                SELECT COUNT(*) FILTER (WHERE status='SENT') AS sent,
                       COUNT(*) FILTER (WHERE status='FAILED') AS failed,
                       COUNT(*) FILTER (WHERE status IN ('QUEUED','RETRYING')) AS waiting,
                       COUNT(*) FILTER (WHERE status='SKIPPED') AS skipped
                FROM notification_messages WHERE tenant_id=? AND created_at > now() - interval '24 hours'
                """, a.tenant()));
        return out;
    }

    /** Every event's template per format and language: the workspace's own or the built-in one. */
    public Map<String, Object> templates(Actor a) {
        a.allow();
        var custom = new LinkedHashMap<String, Map<String, Object>>();
        for (var row : s.list(
                "SELECT event_key,format,language,subject,body,whatsapp_template,updated_at FROM notification_templates WHERE tenant_id=?",
                a.tenant()))
            custom.put(row.get("event_key") + "|" + row.get("format") + "|" + row.get("language"), row);
        var items = new ArrayList<Map<String, Object>>();
        for (NotificationEvent e : NotificationEvent.values())
            for (String format : e.formats())
                for (String language : Templates.LANGUAGES) {
                    var own = custom.get(e.name() + "|" + format + "|" + language);
                    var builtIn = Templates.builtIn(e, format, language);
                    var row = new LinkedHashMap<String, Object>();
                    row.put("event", e.name());
                    row.put("format", format);
                    row.put("language", language);
                    row.put("custom", own != null);
                    row.put("subject", own != null ? own.get("subject") : builtIn.subject());
                    row.put("body", own != null ? own.get("body") : builtIn.body());
                    row.put("whatsappTemplate", own != null ? own.get("whatsapp_template") : null);
                    row.put("defaultSubject", builtIn.subject());
                    row.put("defaultBody", builtIn.body());
                    items.add(row);
                }
        return Map.of("items", items);
    }

    /** The text rendered with sample values, the SMS segments, and any problem (nothing is saved). */
    public Map<String, Object> preview(Actor a, NotificationCommands.Preview c) {
        a.allow();
        var event = NotificationEvent.of(c.event());
        var out = new LinkedHashMap<String, Object>();
        String problem = null;
        try {
            Templates.validate(event, c.format(), c.subject(), c.body());
        } catch (ResponseStatusException e) {
            problem = e.getReason();
        }
        var values = new LinkedHashMap<>(NotificationEvent.SAMPLES);
        values.put("shop", settings.settings(a.tenant()).shop());
        String body = Templates.render(c.body(), values);
        out.put("subject", "EMAIL".equals(c.format()) ? Templates.render(c.subject(), values) : null);
        out.put("body", body);
        out.put("sms", "TEXT".equals(c.format()) ? Templates.segments(body) : null);
        out.put("variables", Templates.variables((c.subject() == null ? "" : c.subject()) + "\n" + c.body()));
        out.put("problem", problem);
        return out;
    }

    /** The delivery log, newest first, keyset-paged; {@code q} matches the source reference or the masked address. */
    public Map<String, Object> messages(
            Actor a,
            String status,
            String channel,
            String event,
            String q,
            String from,
            String to,
            int limit,
            String before) {
        a.allow();
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String st = blank(status);
        require(st == null || STATUSES.contains(st), "Unknown message status");
        String ch = blank(channel);
        if (ch != null) Channel.of(ch);
        String ev = blank(event);
        if (ev != null) NotificationEvent.of(ev);
        String f = blank(from);
        String t = blank(to);
        LocalDate fromDate = date(f, "from");
        LocalDate toDate = date(t, "to");
        require(
                fromDate == null || toDate == null || !toDate.isBefore(fromDate),
                "The end date must be on or after the start date");
        String like = like(q);
        String cursor = blank(before);
        var rows = s.list(
                """
                SELECT m.id,m.event_key,m.channel,m.audience,m.source_type,m.source_ref,m.recipient_masked,m.language,
                       CASE WHEN m.sensitive THEN NULL ELSE m.subject END AS subject,m.status,m.status_reason,m.attempts,
                       m.max_attempts,m.next_attempt_at,m.provider,m.provider_message_id,m.last_error,m.created_at,m.sent_at,
                       u.name AS created_by_name
                FROM notification_messages m
                LEFT JOIN users u ON u.tenant_id=m.tenant_id AND u.id=m.created_by
                WHERE m.tenant_id=?
                  AND (?::text IS NULL OR m.status=?)
                  AND (?::text IS NULL OR m.channel=?)
                  AND (?::text IS NULL OR m.event_key=?)
                  AND (?::text IS NULL OR m.source_ref ILIKE ? OR m.recipient_masked ILIKE ?)
                  AND (?::date IS NULL OR m.created_at >= (?::date)::timestamp AT TIME ZONE '%1$s')
                  AND (?::date IS NULL OR m.created_at < ((?::date) + 1)::timestamp AT TIME ZONE '%1$s')
                  AND (?::text IS NULL OR (m.created_at,m.id) <
                       (SELECT c.created_at,c.id FROM notification_messages c WHERE c.tenant_id=m.tenant_id AND c.id=?))
                ORDER BY m.created_at DESC,m.id DESC
                LIMIT ?""".formatted(ZONE),
                a.tenant(),
                st,
                st,
                ch,
                ch,
                ev,
                ev,
                like,
                like,
                like,
                f,
                f,
                t,
                t,
                cursor,
                cursor,
                limit + 1);
        for (var row : rows) {
            var e = NotificationEvent.valueOf(Store.str(row, "event_key"));
            row.put("event_label", e.label());
        }
        return page(rows, limit);
    }

    /** The development inbox (demo and development only; 404 elsewhere), newest first. */
    public Map<String, Object> inbox(Actor a, String channel, int limit, String before) {
        a.allow();
        if (!channels.devInbox())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no test inbox here");
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String ch = blank(channel);
        if (ch != null) Channel.of(ch);
        String cursor = blank(before);
        var rows = s.list("""
                SELECT i.id,i.message_id,i.channel,i.recipient,i.sender,i.subject,i.body,i.whatsapp_template,
                       i.provider_message_id,i.created_at,m.event_key
                FROM notification_dev_inbox i
                JOIN notification_messages m ON m.tenant_id=i.tenant_id AND m.id=i.message_id
                WHERE i.tenant_id=? AND (?::text IS NULL OR i.channel=?)
                  AND (?::text IS NULL OR (i.created_at,i.id) <
                       (SELECT c.created_at,c.id FROM notification_dev_inbox c WHERE c.tenant_id=i.tenant_id AND c.id=?))
                ORDER BY i.created_at DESC,i.id DESC LIMIT ?
                """, a.tenant(), ch, ch, cursor, cursor, limit + 1);
        for (var row : rows)
            row.put(
                    "event_label",
                    NotificationEvent.valueOf(Store.str(row, "event_key")).label());
        return page(rows, limit);
    }

    public Map<String, Object> optOuts(Actor a, int limit, String before) {
        a.allow();
        require(limit >= 1 && limit <= 200, "Choose a page size between 1 and 200");
        String cursor = blank(before);
        var rows = s.list("""
                SELECT o.id,o.address_kind,o.address_masked,o.reason,o.created_at,o.partner_id,p.name AS partner_name,
                       u.name AS created_by_name
                FROM notification_opt_outs o
                LEFT JOIN partners p ON p.tenant_id=o.tenant_id AND p.id=o.partner_id
                LEFT JOIN users u ON u.tenant_id=o.tenant_id AND u.id=o.created_by
                WHERE o.tenant_id=?
                  AND (?::text IS NULL OR (o.created_at,o.id) <
                       (SELECT c.created_at,c.id FROM notification_opt_outs c WHERE c.tenant_id=o.tenant_id AND c.id=?))
                ORDER BY o.created_at DESC,o.id DESC LIMIT ?
                """, a.tenant(), cursor, cursor, limit + 1);
        return page(rows, limit);
    }

    /** A customer's message settings (SALES, ADMIN). */
    public Map<String, Object> customer(Actor a, String partnerId) {
        a.allow(NotificationService.CUSTOMER_EDITORS);
        return service.customer(a.tenant(), partnerId);
    }

    static Map<String, Object> page(List<Map<String, Object>> rows, int limit) {
        boolean more = rows.size() > limit;
        var items = more ? rows.subList(0, limit) : rows;
        return Map.of("items", items, "next", more ? items.getLast().get("id") : "");
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String like(String q) {
        String text = blank(q);
        if (text == null) return null;
        return "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    }

    private static LocalDate date(String value, String name) {
        if (value == null) return null;
        try {
            return LocalDate.parse(value);
        } catch (DateTimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a yyyy-MM-dd date for '" + name + "'");
        }
    }
}
