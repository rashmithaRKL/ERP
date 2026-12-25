package lk.dexlanka.erp.notifications;

import java.time.LocalTime;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import lk.dexlanka.erp.platform.Store;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** A workspace's notification settings, event switches and templates (the defaults where it has none). */
@Component
class NotificationSettings {
    record Settings(
            String shop,
            String senderName,
            String smsSenderId,
            String replyTo,
            String defaultLanguage,
            String ownerPhone,
            String ownerEmail,
            LocalTime summaryTime,
            LocalTime reminderTime,
            Map<Channel, Integer> hourlyLimits,
            int version) {

        int limit(Channel channel) {
            return hourlyLimits.getOrDefault(channel, 200);
        }
    }

    private final JdbcTemplate db;

    NotificationSettings(JdbcTemplate db) {
        this.db = db;
    }

    Settings settings(String tenant) {
        var rows = db.queryForList("""
                SELECT t.name AS tenant_name,n.*
                FROM tenants t LEFT JOIN notification_settings n ON n.tenant_id=t.id
                WHERE t.id=?
                """, tenant);
        if (rows.isEmpty()) throw new IllegalStateException("Workspace not found");
        var r = rows.getFirst();
        String senderName = (String) r.get("sender_name");
        var limits = new EnumMap<Channel, Integer>(Channel.class);
        limits.put(Channel.SMS, intOr(r.get("sms_hourly_limit"), 200));
        limits.put(Channel.WHATSAPP, intOr(r.get("whatsapp_hourly_limit"), 200));
        limits.put(Channel.EMAIL, intOr(r.get("email_hourly_limit"), 500));
        return new Settings(
                senderName == null || senderName.isBlank() ? Store.str(r, "tenant_name") : senderName,
                senderName,
                (String) r.get("sms_sender_id"),
                (String) r.get("reply_to"),
                r.get("default_language") == null
                        ? "en"
                        : r.get("default_language").toString(),
                (String) r.get("owner_phone"),
                (String) r.get("owner_email"),
                time(r.get("summary_time"), LocalTime.of(21, 0)),
                time(r.get("reminder_time"), LocalTime.of(10, 0)),
                Map.copyOf(limits),
                intOr(r.get("version"), 0));
    }

    /** The channels an event is switched on for. */
    Set<Channel> enabled(String tenant, NotificationEvent event) {
        var out = EnumSet.noneOf(Channel.class);
        for (String c : db.queryForList(
                "SELECT channel FROM notification_event_channels WHERE tenant_id=? AND event_key=? AND enabled",
                String.class,
                tenant,
                event.name())) out.add(Channel.valueOf(c));
        out.retainAll(event.channels());
        return out;
    }

    /** The workspace's own template, or the built-in one. */
    Templates.Template template(String tenant, NotificationEvent event, String format, String language) {
        var rows = db.queryForList(
                "SELECT subject,body FROM notification_templates WHERE tenant_id=? AND event_key=? AND format=? AND language=?",
                tenant,
                event.name(),
                format,
                language);
        if (rows.isEmpty()) return Templates.builtIn(event, format, language);
        return new Templates.Template((String) rows.getFirst().get("subject"), (String)
                rows.getFirst().get("body"));
    }

    /** The approved WhatsApp template name of a workspace's TEXT template, or null. */
    String whatsappTemplate(String tenant, NotificationEvent event, String language) {
        var rows = db.queryForList(
                "SELECT whatsapp_template FROM notification_templates WHERE tenant_id=? AND event_key=? AND format='TEXT' AND language=?",
                String.class,
                tenant,
                event.name(),
                language);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** The customer's chosen language, else the workspace's default. */
    String language(String tenant, String partnerId, Settings settings) {
        if (partnerId != null) {
            var rows = db.queryForList(
                    "SELECT language FROM notification_customer_prefs WHERE tenant_id=? AND partner_id=?",
                    String.class,
                    tenant,
                    partnerId);
            if (!rows.isEmpty()) return rows.getFirst();
        }
        return settings.defaultLanguage();
    }

    private static int intOr(Object v, int fallback) {
        return v == null ? fallback : ((Number) v).intValue();
    }

    private static LocalTime time(Object v, LocalTime fallback) {
        if (v instanceof java.sql.Time t) return t.toLocalTime();
        if (v instanceof LocalTime t) return t;
        return fallback;
    }
}
